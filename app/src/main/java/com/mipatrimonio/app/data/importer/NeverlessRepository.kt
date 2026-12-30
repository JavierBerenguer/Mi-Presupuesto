package com.mipatrimonio.app.data.importer

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AccountBalanceEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import com.mipatrimonio.app.data.importer.investments.createdAt
import com.mipatrimonio.app.data.prices.MarketHttp
import com.mipatrimonio.app.data.prices.RestrictedMarketHttp
import com.mipatrimonio.app.data.prices.fxKey
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.CloudAccessException
import com.mipatrimonio.app.data.sync.CloudCipher
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.NEVERLESS_ID
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.SyncSessionExpiredException
import com.mipatrimonio.app.data.sync.encodePathSegment
import com.mipatrimonio.app.data.sync.nullableString
import com.mipatrimonio.app.data.sync.toSyncMovement
import com.mipatrimonio.app.domain.model.MoneyMath
import java.io.IOException
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
    internal val table: CsvTable,
    internal val profileId: String,
    internal val accountId: String,
)

internal suspend fun neverlessPages(client: SyncAuthClient, path: String): List<JSONObject> {
    val result = mutableListOf<JSONObject>()
    val limit = 1000
    do {
        val response = try {
            client.authorized(SyncHttpRequest("GET", "$path&limit=$limit&offset=${result.size}"))
        } catch (_: IOException) {
            throw NeverlessException(NeverlessError.CONNECTION)
        }
        if (response.status == 401) throw NeverlessException(NeverlessError.SESSION)
        if (response.status !in 200..299) throw NeverlessException(NeverlessError.CONNECTION)
        val rows = CloudCipher.parseJson(response.body) as JSONArray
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

internal fun JSONObject.neverlessProduct(): NeverlessProduct? {
    if (!isNull("deleted_at")) return null
    return NeverlessProduct(
        getString("id"), nullableString("codigo").orEmpty(), nullableString("identificador").orEmpty(),
        getString("tipo"), nullableString("fuente") != "manual",
    )
}

internal fun JSONObject.neverlessMovement(): NeverlessMovement? {
    if (!isNull("deleted_at")) return null
    return liveMovement(getString("updated_at"))
}

private fun JSONObject.liveMovement(updatedAt: String): NeverlessMovement {
    val extra = if (isNull("extra")) null else getJSONObject("extra")
    return NeverlessMovement(toSyncMovement(updatedAt), extra?.nullableString(NEVERLESS_ID)?.takeIf(String::isNotBlank))
}

private fun mergedMovements(
    profile: String,
    remote: List<NeverlessMovement>,
    pending: List<SyncOutboxEntity>,
): List<NeverlessMovement> {
    val rows = remote.associateByTo(linkedMapOf()) { it.row.id }
    for (item in pending.sortedBy { it.id }) {
        val row = CloudCipher.parseJson(item.json) as JSONObject
        if (row.getString("perfil_id") != profile) continue
        if (!row.isNull("deleted_at")) {
            rows.remove(item.filaId)
        } else {
            val movement = row.liveMovement(updatedAt = "")
            rows[item.filaId] = if (row.has("extra")) movement else {
                movement.copy(neverlessId = rows[item.filaId]?.neverlessId)
            }
        }
    }
    return rows.values.toList()
}

class NeverlessRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val sync: SyncRepository,
    private val market: MarketHttp = RestrictedMarketHttp(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val dao = db.syncDao()

    suspend fun preview(table: CsvTable): NeverlessPreview = process(table, null)

    suspend fun confirm(preview: NeverlessPreview): NeverlessPlan = mutex.withLock {
        val plan = process(preview.table, preview).plan
        if (preview.profileId != LOCAL_PROFILE && (plan.operations.isNotEmpty() || plan.balances.isNotEmpty())) {
            sync.publishAccounts()
            sync.scheduleSync()
        }
        plan
    }

    private suspend fun process(table: CsvTable, approved: NeverlessPreview?) = withContext(Dispatchers.IO) {
        val local = settings.settings.first().localOnly
        if (approved != null && local != (approved.profileId == LOCAL_PROFILE)) changed()
        val today = Instant.ofEpochMilli(now()).atZone(ZoneId.systemDefault()).toLocalDate()
        val dates = NeverlessPlanner.interestDates(table, today)
        if (!local) {
            val source = queryCloud(dates, today)
            safely(NeverlessError.SAVE) {
                db.withTransaction { applyPlan(source, table, approved, null) }
            }
        } else safely(NeverlessError.SAVE) {
            val editor = sync.portfolioEditor
            val saved = if (dates.isEmpty()) emptyMap() else editor.read { profile ->
                if (profile != LOCAL_PROFILE) changed()
                localAccount()
                val code = fxKey("USD").code
                dao.observeSeries().first().filter { it.clave == code }
                    .associate { LocalDate.parse(it.fecha) to it.valor.toBigDecimal() }
                    .filterValues { it.signum() > 0 }
            }
            val rates = neverlessRates(saved, dates, market)
            if (!editor.isLocal()) changed()
            if (approved == null) editor.read { profile ->
                applyPlan(queryLocal(profile, rates, today), table, null, null)
            } else editor.edit {
                applyPlan(queryLocal(profile, rates, today), table, approved, this)
            }
        }
    }

    private fun changed(): Nothing = throw NeverlessException(NeverlessError.CHANGED)

    private suspend fun queryLocal(profile: String, rates: NeverlessRates, today: LocalDate): Source {
        if (profile != LOCAL_PROFILE) changed()
        val account = localAccount()
        val products = dao.productosForBackup(profile).filter { it.deletedAt == null }.map {
            NeverlessProduct(it.id, it.codigo.orEmpty(), it.identificador.orEmpty(), it.tipo, it.fuente != "manual")
        }
        val movements = dao.movimientosOf(profile).filter { it.deletedAt == null }.map { row ->
            val id = row.extra?.let { JSONObject(it).nullableString(NEVERLESS_ID) }
            NeverlessMovement(row, id?.takeIf(String::isNotBlank))
        }
        return Source(null, profile, account.id, account.name, SyncRepository.accountIdToRemoteId(account.id),
            emptyList(), emptyList(), products, movements, emptyList(), rates, today)
    }

    private suspend fun applyPlan(
        source: Source, table: CsvTable, approved: NeverlessPreview?, edit: PortfolioEditor.Edit?,
    ): NeverlessPreview {
        if (approved != null && (approved.profileId != source.profile || approved.accountId != source.account)) changed()
        val plan = prepare(source, table)
        if (approved != null) {
            val operations = approved.plan.operations.toSet()
            if (plan.operations.any { it !in operations } ||
                plan.balances.any { approved.plan.balances[it.key] != it.value }
            ) changed()
            if (edit == null) save(source, plan, sync::enqueueImportedMovement, sync::enqueueImportedBalance)
            else saveLocal(source, plan, edit)
        }
        return NeverlessPreview(plan, source.name, table, source.profile, source.account)
    }

    private suspend fun localAccount() = db.accountDao().getAllForBackup().filter {
        it.deletedAt == null && !it.archived && it.currency == "EUR" && matchesName(it.name)
    }.let {
        if (it.size > 1) throw NeverlessException(NeverlessError.MULTIPLE_ACCOUNTS)
        it.singleOrNull() ?: throw NeverlessException(NeverlessError.NO_ACCOUNT)
    }

    private suspend fun queryCloud(dates: Set<LocalDate>, today: LocalDate): Source {
        val client = sync.authenticatedClient() ?: throw NeverlessException(NeverlessError.SESSION)
        val profile = settings.settings.first().syncProfileId ?: throw NeverlessException(NeverlessError.PROFILE)
        val account = localAccount()
        val remoteId = SyncRepository.accountIdToRemoteId(account.id)
        val filter = "perfil_id=eq.${encodePathSegment(profile)}&deleted_at=is.null&order=id.asc"
        // Una fila puede salir de la cola mientras se leen las páginas.
        val before = dao.outboxFor("movimientos")
        return safely(NeverlessError.INVALID) {
            val encrypted = client.isEncrypted()
            val fields = if (encrypted) "id,nombre,moneda" else "id,nombre&moneda=eq.EUR"
            val accounts = neverlessPages(client, "/rest/v1/cuentas_app?select=$fields&archivada=eq.false&$filter")
                .filter { (!encrypted || it.optString("moneda") == "EUR") && matchesName(it.getString("nombre")) }
            if (accounts.size > 1) throw NeverlessException(NeverlessError.MULTIPLE_ACCOUNTS)
            if (accounts.singleOrNull()?.getString("id") != remoteId) throw NeverlessException(NeverlessError.NO_ACCOUNT)
            val products = neverlessPages(client, "/rest/v1/productos?select=*&$filter")
            val movements = neverlessPages(client, "/rest/v1/movimientos?select=id,perfil_id,producto_id,fecha,tipo," +
                "unidades::text,importe::text,comision::text,nota,cuenta_id,extra,destino_id,unidades_destino::text," +
                "origen,updated_at,deleted_at,retencion::text&$filter")
            val balances = neverlessPages(client, "/rest/v1/saldos_cuenta?select=id,fecha,saldo::text&cuenta_id=eq.$remoteId" +
                "&deleted_at=is.null&order=id.asc").map {
                Balance(it.getString("id"), LocalDate.parse(it.getString("fecha")),
                    MoneyMath.toMinor(it.get("saldo").toString().toBigDecimal(), "EUR"))
            }
            Source(client, profile, account.id, account.name, remoteId, before, products,
                products.mapNotNull { it.neverlessProduct() }, movements.mapNotNull { it.neverlessMovement() },
                balances, neverlessRates(cloudRates(client, dates), dates, market), today)
        }
    }

    private suspend fun prepare(source: Source, table: CsvTable): NeverlessPlan {
        val existing = if (source.client == null) source.movements else {
            if (settings.settings.first().syncProfileId != source.profile ||
                sync.authenticatedClient() !== source.client || localAccount().id != source.account
            ) changed()
            val pending = (source.before + dao.outboxFor("movimientos")).distinctBy { it.id }
            mergedMovements(source.profile, source.movements, pending)
        }
        val balances = db.accountBalanceDao().getAllForBackup()
            .filter { it.accountId == source.account && it.deletedAt == null }
            .associate { LocalDate.ofEpochDay(it.epochDay) to it.balanceMinor } +
            source.balances.associate { it.date to it.minor }
        val plan = NeverlessPlanner.plan(table, source.remoteId, source.products, existing, balances, source.rates.values, source.today)
        val (failed, warnings) = plan.warnings.partition {
            it.kind == NeverlessIssue.MISSING_RATE && it.date in source.rates.failed
        }
        return if (failed.isEmpty()) plan else {
            plan.copy(warnings = warnings + NeverlessWarning(NeverlessIssue.RATE_FAILED, 0, null))
        }
    }

    private suspend fun saveLocal(source: Source, plan: NeverlessPlan, edit: PortfolioEditor.Edit) {
        var at = Instant.ofEpochMilli(now())
        save(source, plan, { row, extra ->
            edit.addMovement(row.copy(extra = extra.toString(), creadoAt = createdAt.format(at)))
            at = at.plusNanos(1)
        }, db.accountBalanceDao()::upsert)
    }

    private suspend fun save(
        source: Source,
        plan: NeverlessPlan,
        addMovement: suspend (SyncMovimientoEntity, JSONObject) -> Unit,
        addBalance: suspend (AccountBalanceEntity) -> Unit,
    ) {
        val timestamp = now()
        val used = plan.operations.mapTo(mutableSetOf()) { it.productId }
        source.productRows.filter { it.getString("id") in used }.forEach { sync.cacheProduct(it) }
        plan.operations.forEach { op ->
            val id = stableId("neverless:${source.profile}:${op.type}:${op.neverlessId}")
            val row = op.toMovement(id, source.profile, Instant.ofEpochMilli(timestamp).toString())
            val extra = JSONObject().put("origen", "neverless").put(NEVERLESS_ID, op.neverlessId)
            addMovement(row, extra)
        }
        val occupied = source.balances.mapTo(mutableSetOf()) { it.id }
        plan.balances.forEach { (date, minor) ->
            require(minor >= 0)
            val derived = stableId("neverless:saldo:${source.remoteId}:$date")
            val local = db.accountBalanceDao().getById(derived)
            val id = if (derived in occupied || (local != null && local.deletedAt == null)) {
                UUID.randomUUID().toString()
            } else derived
            addBalance(AccountBalanceEntity(id, source.account, date.toEpochDay(), minor, timestamp))
        }
    }

    private class Balance(val id: String, val date: LocalDate, val minor: Long)

    private class Source(
        val client: SyncAuthClient?,
        val profile: String,
        val account: String,
        val name: String,
        val remoteId: String,
        val before: List<SyncOutboxEntity>,
        val productRows: List<JSONObject>,
        val products: List<NeverlessProduct>,
        val movements: List<NeverlessMovement>,
        val balances: List<Balance>,
        val rates: NeverlessRates,
        val today: LocalDate,
    )

    private suspend fun <T> safely(error: NeverlessError, block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (known: NeverlessException) {
        throw known
    } catch (_: SyncSessionExpiredException) {
        throw NeverlessException(NeverlessError.SESSION)
    } catch (_: CloudAccessException) {
        throw NeverlessException(NeverlessError.SESSION)
    } catch (_: IOException) {
        throw NeverlessException(NeverlessError.CONNECTION)
    } catch (_: Exception) {
        throw NeverlessException(error)
    }
}
