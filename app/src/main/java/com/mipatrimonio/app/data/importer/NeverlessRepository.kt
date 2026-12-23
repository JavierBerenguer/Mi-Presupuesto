package com.mipatrimonio.app.data.importer

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AccountBalanceEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.SyncSessionExpiredException
import com.mipatrimonio.app.data.sync.encodePathSegment
import com.mipatrimonio.app.domain.model.MoneyMath
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class NeverlessError { SESSION, PROFILE, CONNECTION, NO_ACCOUNT, MULTIPLE_ACCOUNTS, CHANGED, INVALID, SAVE }

class NeverlessException(val reason: NeverlessError) : IllegalStateException()

class NeverlessPreview(
    val plan: NeverlessPlan,
    val accountName: String,
    internal val csv: String,
    internal val profileId: String,
    internal val accountId: String,
)

internal suspend fun neverlessPages(client: SyncAuthClient, path: String): List<JSONObject> {
    val result = mutableListOf<JSONObject>()
    val limit = 1000
    do {
        val response = client.authorized(SyncHttpRequest("GET", "$path&limit=$limit&offset=${result.size}"))
        if (response.status == 401) throw NeverlessException(NeverlessError.SESSION)
        if (response.status !in 200..299) throw NeverlessException(NeverlessError.CONNECTION)
        val rows = JSONArray(response.body)
        repeat(rows.length()) { result.add(rows.getJSONObject(it)) }
    } while (rows.length() == limit)
    return result
}

private fun matchesName(name: String): Boolean {
    val normalized = Normalizer.normalize(name.trim(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase()
    return normalized == "neverless" || normalized.startsWith("neverless ")
}

private fun stableId(key: String) = UUID.nameUUIDFromBytes(key.toByteArray()).toString()

internal fun mergedMovements(
    profile: String,
    remote: List<JSONObject>,
    pending: List<SyncOutboxEntity>,
): List<JSONObject> {
    val rows = remote.associateByTo(linkedMapOf()) { it.getString("id") }
    for (item in pending.sortedBy { it.id }) {
        val row = JSONObject(item.json)
        if (row.optString("perfil_id") != profile) continue
        if (!row.isNull("deleted_at")) {
            rows.remove(item.filaId)
        } else {
            if (!row.has("extra")) rows[item.filaId]?.optJSONObject("extra")?.let { row.put("extra", it) }
            rows[item.filaId] = row
        }
    }
    return rows.values.toList()
}

class NeverlessRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val sync: SyncRepository,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val dao = db.syncDao()

    suspend fun preview(csv: String): NeverlessPreview = prepare(csv, null)

    suspend fun confirm(preview: NeverlessPreview): NeverlessPlan = mutex.withLock {
        val plan = prepare(preview.csv, preview).plan
        if (plan.operations.isNotEmpty() || plan.balances.isNotEmpty()) sync.scheduleNeverlessSync()
        plan
    }

    private suspend fun localAccount() = db.accountDao().getAllForBackup().filter {
        it.deletedAt == null && !it.archived && it.currency == "EUR" && matchesName(it.name)
    }.let {
        if (it.size > 1) throw NeverlessException(NeverlessError.MULTIPLE_ACCOUNTS)
        it.singleOrNull() ?: throw NeverlessException(NeverlessError.NO_ACCOUNT)
    }

    private suspend fun prepare(csv: String, previous: NeverlessPreview?) = withContext(Dispatchers.IO) {
        if (validateNeverlessCsv(csv.toByteArray()) !is NeverlessCsvValidation.Valid) {
            throw NeverlessException(NeverlessError.INVALID)
        }
        val table = CsvParser.parse(csv)
        val client = sync.authenticatedClient() ?: throw NeverlessException(NeverlessError.SESSION)
        val profile = settings.settings.first().syncProfileId ?: throw NeverlessException(NeverlessError.PROFILE)
        val account = localAccount()
        val remoteId = SyncRepository.accountIdToRemoteId(account.id)
        if (previous != null && (previous.profileId != profile || previous.accountId != account.id)) {
            throw NeverlessException(NeverlessError.CHANGED)
        }
        val filter = "perfil_id=eq.${encodePathSegment(profile)}&deleted_at=is.null&order=id.asc"
        // Una fila puede salir de la cola mientras se leen las páginas.
        val before = dao.outboxFor("movimientos")
        val cloud = safely(NeverlessError.CONNECTION) {
            val accounts = neverlessPages(client, "/rest/v1/cuentas_app?select=id,nombre&moneda=eq.EUR&archivada=eq.false&$filter")
                .filter { matchesName(it.getString("nombre")) }
            if (accounts.size > 1) throw NeverlessException(NeverlessError.MULTIPLE_ACCOUNTS)
            if (accounts.singleOrNull()?.getString("id") != remoteId) throw NeverlessException(NeverlessError.NO_ACCOUNT)
            val products = neverlessPages(client, "/rest/v1/productos?select=*&$filter")
            val movements = neverlessPages(client, "/rest/v1/movimientos?select=id,producto_id,fecha,tipo," +
                "unidades::text,importe::text,comision::text,nota,cuenta_id,extra,destino_id,unidades_destino::text&$filter")
            val balances = neverlessPages(client, "/rest/v1/saldos_cuenta?select=fecha,saldo::text&cuenta_id=eq.$remoteId" +
                "&deleted_at=is.null&order=id.asc").associate {
                LocalDate.parse(it.getString("fecha")) to MoneyMath.toMinor(it.getString("saldo").toBigDecimal(), "EUR")
            }
            Cloud(products, movements, balances, neverlessRates(client, NeverlessPlanner.interestDates(table)))
        }
        if (settings.settings.first().syncProfileId != profile || sync.authenticatedClient() !== client) {
            throw NeverlessException(NeverlessError.CHANGED)
        }
        safely(NeverlessError.SAVE) {
            db.withTransaction {
                if (localAccount().id != account.id) throw NeverlessException(NeverlessError.CHANGED)
                val pending = (before + dao.outboxFor("movimientos")).distinctBy { it.id }
                val existing = mergedMovements(profile, cloud.movements, pending)
                val balances = db.accountBalanceDao().getAllForBackup()
                    .filter { it.accountId == account.id && it.deletedAt == null }
                    .associate { LocalDate.ofEpochDay(it.epochDay) to it.balanceMinor } + cloud.balances
                val plan = NeverlessPlanner.plan(table, remoteId, cloud.products, existing, balances, cloud.rates)
                if (previous != null) {
                    val approved = previous.plan.operations.toSet()
                    if (plan.operations.any { it !in approved } || plan.balances.any { previous.plan.balances[it.key] != it.value }) {
                        throw NeverlessException(NeverlessError.CHANGED)
                    }
                    save(profile, account.id, remoteId, plan, cloud.products)
                }
                NeverlessPreview(plan, account.name, csv, profile, account.id)
            }
        }
    }

    private suspend fun save(profile: String, account: String, remoteId: String, plan: NeverlessPlan, products: List<JSONObject>) {
        val timestamp = now()
        val used = plan.operations.mapTo(mutableSetOf()) { it.productId }
        products.filter { it.getString("id") in used }.forEach { sync.cacheNeverlessProduct(it) }
        plan.operations.forEach { op ->
            val id = stableId("neverless:$profile:${op.type}:${op.neverlessId}")
            val row = SyncMovimientoEntity(
                id, profile, op.productId, op.date.toEpochDay(), op.type, op.units.toPlainString(),
                op.amountMinor, op.feeMinor, remoteId, "importacion", op.note, null, Instant.ofEpochMilli(timestamp).toString(),
            )
            sync.enqueueNeverless(row, op.neverlessId)
        }
        plan.balances.forEach { (date, minor) ->
            require(minor >= 0)
            val id = stableId("neverless:saldo:$remoteId:$date")
            sync.enqueueNeverlessBalance(AccountBalanceEntity(id, account, date.toEpochDay(), minor, timestamp))
        }
    }

    private class Cloud(
        val products: List<JSONObject>,
        val movements: List<JSONObject>,
        val balances: Map<LocalDate, Long>,
        val rates: Map<LocalDate, java.math.BigDecimal>,
    )

    private suspend fun <T> safely(error: NeverlessError, block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (known: NeverlessException) {
        throw known
    } catch (_: SyncSessionExpiredException) {
        throw NeverlessException(NeverlessError.SESSION)
    } catch (_: Exception) {
        throw NeverlessException(error)
    }
}
