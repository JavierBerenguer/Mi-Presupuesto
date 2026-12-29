package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.prices.PriceRefreshRepository
import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.calc.accountHistoryValues
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.LiquidityMovement
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

internal const val NEVERLESS_ID = "neverlessId"

private typealias ImportedIndex = Map<Pair<String, String>, List<JSONObject>>

private class LookupFailure(val response: SyncHttpResponse) : Exception()

internal class ImportedBatch {
    private val byProfile = mutableMapOf<Pair<SyncAuthClient, String>, ImportedIndex>()

    suspend fun matches(client: SyncAuthClient, profile: String, type: String, externalId: String): List<JSONObject> {
        val index = byProfile.getOrPut(client to profile) { download(client, profile) }
        return index[type to externalId].orEmpty()
    }

    private suspend fun download(client: SyncAuthClient, profile: String): ImportedIndex {
        val path = "/rest/v1/movimientos?select=*&perfil_id=eq.${encodePathSegment(profile)}&deleted_at=is.null"
        val groups = mutableMapOf<Pair<String, String>, MutableList<JSONObject>>()
        val limit = 1000
        var offset = 0
        do {
            val page = "$path&order=id.asc&limit=$limit&offset=$offset"
            val response = client.authorized(SyncHttpRequest("GET", page))
            if (response.status !in 200..299) throw LookupFailure(response)
            val rows = CloudCipher.parseJson(response.body) as JSONArray
            repeat(rows.length()) { i ->
                val movement = rows.getJSONObject(i)
                val id = movement.optJSONObject("extra")?.presentText(NEVERLESS_ID) ?: return@repeat
                groups.getOrPut(movement.getString("tipo") to id) { mutableListOf() }.add(movement)
            }
            offset += rows.length()
        } while (rows.length() == limit)
        return groups
    }
}

enum class OutboxResult { EMPTY, SENT, RETRY, BLOCKED }

class SyncRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val ledger: LedgerRepository,
    private val authFactory: (String, String) -> SyncAuthClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
    private val onOutboxEnqueued: () -> Unit = {},
    /** Lo que otros guardan de la cuenta, como las claves de los proveedores. */
    private val forgetAccount: () -> Unit = {},
    private val noBackupFilesDir: File? = null,
    private val productTypes: Map<String, String> = emptyMap(),
    private val missingClose: (LocalDate, String) -> String = { date, name -> "$date · $name" },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val dao = db.syncDao()
    private val ledgerSync = LedgerSync(db, settings, clock)
    private val legacyPanelCleanup = Mutex()
    private var legacyPanelCleared = false
    @Volatile private var auth: SyncAuthClient? = null

    private val synchronization = Mutex()
    private val offer = MutableStateFlow<LocalPortfolioOffer?>(null)
    val localPortfolioOffer: Flow<LocalPortfolioOffer?> = offer

    val accountMovements = settings.settings.map { it.investmentProfile }.distinctUntilChanged()
        .flatMapLatest { dao.accountMovements(it, LOCAL_PROFILE) }

    val perfiles: Flow<List<SyncPerfilEntity>> = dao.observePerfiles()

    /** El móvil sincroniza solo con el perfil principal de Rumbo: el llamado «Principal» o, si no existe, el primero por orden. */
    fun principalProfile(profiles: List<SyncPerfilEntity>): SyncPerfilEntity? =
        profiles.firstOrNull { it.nombre.trim().equals("Principal", ignoreCase = true) } ?: profiles.firstOrNull()
    val localInvestments = LocalInvestments(db, settings, today, ::nowIso, clock) { accountTouched ->
        if (accountTouched) publishAccounts()
        onOutboxEnqueued()
    }
    val localPortfolio = EnginePortfolioSource(localInvestments, ledger, db, clock, today, productTypes, missingClose)

    val productos: Flow<List<SyncProductoEntity>> = settings.settings.flatMapLatest { value ->
        value.investmentProfile?.let(dao::observeProductos) ?: flowOf(emptyList())
    }
    val movimientos: Flow<List<SyncMovimientoEntity>> = settings.settings.flatMapLatest { value ->
        value.investmentProfile?.let(dao::observeMovimientos) ?: flowOf(emptyList())
    }
    private fun published(profileId: String): Flow<PortfolioSummaryResult?> = dao.observeResumen(profileId)
        .onEach { raw -> raw?.let { dao.ensureBase(it.perfilId) } }
        .flatMapLatest { raw ->
            val parsed = raw?.let { PortfolioSummaryParser.parse(it.datosJson) }
            if (raw == null || parsed !is PortfolioSummaryResult.Success) return@flatMapLatest flowOf(parsed)
            val profile = raw.perfilId
            val market = combine(dao.observePrecios(), dao.observeAllProductos(), dao.observeCierres(), dao.observeLastValuations()) { prices, catalog, closes, valued ->
                PortfolioMarket(catalog.filter { it.perfilId == profile }, prices, closes, productTypes,
                    valued.associate { it.productoId to LocalDate.parse(it.fecha) })
            }
            combine(dao.observeBase(profile).distinctUntilChanged(), dao.observeMovimientos(profile), market, ledger.accounts) { base, rows, quotes, accounts ->
                val summary = if (base == null || base.generadoAt != raw.generadoAt) parsed.summary else {
                    val brokers = accounts.filterNot(Account::archived).associate { accountIdToRemoteId(it.id) to it.institution }
                    try {
                        applyMovements(parsed.summary, base.movimientos, rows, quotes, brokers, missingClose)
                    } catch (error: RuntimeException) {
                        // Mejor el resumen tal como llegó que quedarse sin la pantalla de inversiones.
                        android.util.Log.e("SyncRepository", "No se han podido sumar las operaciones al resumen", error)
                        parsed.summary
                    }
                }
                PortfolioSummaryResult.Success(revaluePortfolio(summary, quotes.prices, quotes.products))
            }
        }.flowOn(Dispatchers.Default)

    /** Cada lectura calcula con lo guardado; [portfolioSummary] puede dar primero su último valor. */
    internal val currentPortfolio: Flow<PortfolioSummaryResult?> = settings.settings.map { it.investmentProfile }.distinctUntilChanged().flatMapLatest { profile ->
        if (profile == null) flowOf(null) else localPortfolio.summary(profile, published(profile))
    }.flowOn(Dispatchers.Default)
    val portfolioSummary: Flow<PortfolioSummaryResult?> = currentPortfolio.shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    suspend fun refreshPortfolio(prices: PriceRefreshRepository) =
        refreshPortfolioData(settings.settings.first().localOnly, ::synchronize, prices::refresh)

    val outbox: Flow<List<SyncOutboxEntity>> = dao.observeOutbox()
    /** Avance del envío de apuntes, transferencias, categorías y presupuestos (primera subida incluida). */
    val ledgerProgress: Flow<LedgerProgress> = ledgerSync.progress

    suspend fun signIn(projectUrl: String, publishableKey: String, email: String, password: String): SyncSession {
        val (client, session) = settings.investmentModeLock.withLock {
            offer.value = null
            SupabaseHttpTransport.validateConfiguration(projectUrl, publishableKey)
            val client = authFactory(projectUrl, publishableKey)
            val session = client.signIn(email.trim(), password)
            settings.setSyncConfiguration(projectUrl, publishableKey)
            settings.setSyncEmail(session.email ?: email.trim())
            forgetAccount()   // la sesión anterior pudo caducar sin cerrarse
            auth = client
            db.withTransaction {
                dao.purgeDeletedMovements(LOCAL_PROFILE)
                dao.purgeDeletedProducts(LOCAL_PROFILE)
            }
            client to session
        }
        if (client.devicePrompt(force = false) == null) synchronize()
        return session
    }

    internal suspend fun devicePrompt(force: Boolean = true) = authenticatedClient()?.devicePrompt(force)

    internal suspend fun requestDevice(name: String) {
        (authenticatedClient() ?: throw SyncSessionExpiredException()).requestDevice(name)
    }

    internal suspend fun acceptCloudRemoval() {
        (authenticatedClient() ?: throw SyncSessionExpiredException()).acceptCloudRemoval()
    }

    internal suspend fun unlockDevice(password: String) {
        (authenticatedClient() ?: throw SyncSessionExpiredException()).unlockDevice(password)
        synchronize()
    }

    suspend fun canRecordInvestments(): Boolean = settings.settings.first().localOnly || hasSession()

    suspend fun hasSession(): Boolean = configuredAuth()?.hasSession() == true

    suspend fun authenticatedClient(): SyncAuthClient? = configuredAuth()?.takeIf { it.hasSession() }

    /** Una vez empezado termina, aunque se salga de la pantalla: a medias dejaría datos de la cuenta. */
    suspend fun signOut() = withContext(NonCancellable) {
        settings.investmentModeLock.withLock { disconnect() }
    }

    private suspend fun disconnect() {
        offer.value = null
        configuredAuth()?.signOut()
        auth = null
        forgetAccount()
        clearLegacyPanel(force = true)
        db.withTransaction {
            dao.clearOutbox()
            dao.clearResumen()
            dao.clearBases()
            clearAccountPrices()
            dao.clearOtherMovements(LOCAL_PROFILE)
            dao.clearOtherValuations(LOCAL_PROFILE)
            dao.clearOtherProducts(LOCAL_PROFILE)
            dao.clearOtherGoals(LOCAL_PROFILE)
            dao.clearPerfiles()
            dao.clearCursors(); dao.clearFingerprints()
        }
        settings.setSyncProfile(null)
        settings.setSyncEmail(null)
        // Otra cuenta no debe heredar la puerta abierta: el usuario la enciende de nuevo.
        settings.setSyncLedgerEnabled(false)
        settings.setSyncAccountHistorySupported(false)
        settings.setSyncAccountShareSupported(false)
    }

    suspend fun uploadLocalPortfolio(): Boolean = settings.investmentModeLock.withLock {
        synchronization.withLock { uploadConfirmedPortfolio() }
    }

    private suspend fun uploadConfirmedPortfolio(): Boolean {
        val client = authenticatedClient() ?: throw SyncSessionExpiredException()
        val products = dao.productIds(LOCAL_PROFILE).toSet()
        syncAccount(products)
        if (offer.value?.canUpload != true) return false
        val upload = PortfolioUpload(dao.movimientosOf(LOCAL_PROFILE), dao.valoracionesForBackup(LOCAL_PROFILE))
        upload.validate(db, products)
        if (perfiles.first().isEmpty()) {
            client.createPrincipal()
            syncAccount(products)
        }
        val profile = principalProfile(perfiles.first())?.id ?: throw PortfolioAccountsPendingException()
        offer.value = client.offer(products)
        if (offer.value?.canUpload != true) return false
        // Salir de la pantalla no debe dejar la subida a medias.
        withContext(NonCancellable) {
            upload.send(db, client, profile, Instant.ofEpochMilli(clock()))
            db.withTransaction {
                localInvestments.deleteAllRows()
                INVESTMENT_TABLES.forEach { dao.deleteCursor(it) }
            }
        }
        try {
            syncAccount()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // La nube ya confirmó la subida. La siguiente sincronización completará la recepción.
        }
        return true
    }

    suspend fun selectProfile(id: String) = settings.setSyncProfile(id)

    private suspend fun clearAccountPrices() {
        if (!dao.hasInvestments(LOCAL_PROFILE)) {
            db.clearPriceCache()
            return
        }
        dao.clearOtherPrices(LOCAL_PROFILE)
        dao.clearOtherCloses(LOCAL_PROFILE)
        dao.clearOtherHistory(LOCAL_PROFILE)
        dao.clearOtherAttempts(LOCAL_PROFILE)
    }

    suspend fun synchronize() = synchronization.withLock { syncAccount() }

    private suspend fun syncAccount(localProducts: Set<String>? = null) {
        offer.value = null
        clearLegacyPanel()
        if (settings.settings.first().localOnly && !hasSession()) return
        val client = configuredAuth() ?: return
        dropVanishedProfiles(client)
        dao.resetOutboxAttempts()
        pullTable("perfiles", client)
        val ids = localProducts ?: dao.productIds(LOCAL_PROFILE).toSet()
        val local = client.offer(ids)
        var collisions = 0
        if (local?.partial != true) {
            pullTable("productos", client, ids)
            val movements = if (local == null) emptySet() else dao.movementIds(LOCAL_PROFILE).toSet()
            collisions = pullTable("movimientos", client, movements)
            pullTable("valoraciones", client, if (local == null) emptySet() else dao.valuationIds(LOCAL_PROFILE).toSet())
        }
        pullTable("resumen_cartera", client)
        pullTable("cuentas_app", client)
        dropStaleBalanceOutbox()
        pullTable("saldos_cuenta", client)
        if (local?.partial != true) pullTable("ajustes_cartera", client)
        probeAccountHistorySupport(client)
        probeAccountShareSupport(client)
        val profiles = perfiles.first()
        val config = settings.settings.first()
        principalProfile(profiles)?.let { if (it.id != config.syncProfileId) settings.setSyncProfile(it.id) }
        settings.settings.first().syncProfileId?.let { dropStaleAccountRows(it) }
        // La puerta se comprueba solo aquí: apagada, ni se envían ni se reciben las tablas del libro.
        val ledgerEnabled = settings.settings.first().syncLedgerEnabled
        if (ledgerEnabled) ledgerSync.beginRun()
        try {
            val ledgerReceived = ledgerEnabled && runLedgerStep("recepción") { pullLedgerTables(client) }
            dao.dropSupersededOutbox()
            publishAccounts()
            if (profiles.isNotEmpty() || local == null) publishAccountBalances()
            processOutboxBatch()
            // Primero la recepción completa del libro y solo después el envío (también cubre un móvil sin marcas).
            if (ledgerReceived) runLedgerStep("envío") { publishLedgerNow(client) }
        } finally {
            if (ledgerEnabled) ledgerSync.endRun() // también tras un corte de red o de sesión
        }
        settings.setSyncLastSuccessAt(clock())
        if (local != null && client.hasSession()) offer.value = local.copy(collisions = collisions)
    }

    /** Enciende o apaga la puerta de las tablas del libro (apagada por defecto). Encender no sincroniza por sí solo. */
    suspend fun setLedgerEnabled(enabled: Boolean) = settings.setSyncLedgerEnabled(enabled)

    private suspend fun pullLedgerTables(client: SyncAuthClient) = LedgerTable.entries.forEach { pullLedgerTable(it, client) }

    /** Recibe una tabla del libro (sin comprobar la puerta: lo hace [synchronize]; las pruebas la llaman directamente). */
    internal suspend fun pullLedgerTable(table: LedgerTable, client: SyncAuthClient) = ledgerSync.pull(table, client, ::remoteError)

    /**
     * Envía lo pendiente del libro por lotes. Los cortes de red o de sesión se propagan (lo enviado queda marcado y
     * se reanuda). Las filas rechazadas por el servidor se cuentan y se muestran en [ledgerProgress]; no hacen fallar la
     * sincronización ni se reintentan hasta que la fila cambie.
     */
    internal suspend fun publishLedgerNow(client: SyncAuthClient) = ledgerSync.push(client, ::remoteError)

    /**
     * Un fallo de las tablas del libro (p. ej. aún sin crear en el servidor) no impide el resto de la sincronización:
     * se anota en el progreso y la vuelta termina con éxito. Los cortes de red, de sesión y la cancelación se propagan.
     */
    private suspend fun runLedgerStep(step: String, block: suspend () -> Unit): Boolean = try { block(); true }
    catch (error: kotlin.coroutines.cancellation.CancellationException) { throw error }
    catch (error: SyncConnectionException) { throw error }
    catch (error: SyncSessionExpiredException) { throw error }
    catch (error: CloudAccessException) { throw error }
    catch (error: Exception) { ledgerSync.recordFailure(step, error.message ?: "error desconocido"); false }

    /**
     * Si un perfil local ya no existe en el servidor (p. ej. tras vaciar Supabase), se olvida con su réplica
     * y se rehace la sincronización desde cero: cursores y huellas a cero, así las cuentas se vuelven a publicar.
     */
    private suspend fun dropVanishedProfiles(client: SyncAuthClient) {
        val response = client.authorized(SyncHttpRequest("GET", "/rest/v1/perfiles?select=id"))
        if (response.status !in 200..299) throw remoteError(response)
        val remote = JSONArray(response.body).let { rows -> (0 until rows.length()).mapTo(mutableSetOf()) { rows.getJSONObject(it).getString("id") } }
        val vanished = dao.perfilIds().filter { it !in remote }
        if (vanished.isEmpty()) return
        db.withTransaction {
            vanished.forEach { dao.deleteAjustes(it) }
            dao.deleteBasesOf(vanished)
            clearAccountPrices()
            dao.deleteResumenOf(vanished); dao.deleteMovimientosOf(vanished); dao.deleteValoracionesOf(vanished); dao.deleteProductosOf(vanished); dao.deletePerfiles(vanished)
            for (table in INVESTMENT_TABLES) {
                dao.outboxFor(table).filter { JSONObject(it.json).optString("perfil_id") in vanished }
                    .forEach { dao.deleteOutbox(it.id) }
            }
            dao.clearSyncCursors(); dao.clearFingerprints()
        }
        if (settings.settings.first().syncProfileId in vanished) settings.setSyncProfile(null)
    }

    /** Una cuenta pendiente con otro perfil nunca entrará (clave foránea): se descarta y se vuelve a publicar con el actual. */
    private suspend fun dropStaleAccountRows(profileId: String) {
        val localIds = db.accountDao().getAllForBackup().map { it.id }
        dao.outboxFor("cuentas_app").forEach { row ->
            val perfil = JSONObject(row.json).optString("perfil_id", "")
            if (perfil.isNotEmpty() && perfil != "null" && perfil != profileId) {
                dao.deleteOutbox(row.id)
                remoteIdToAccountId(row.filaId, localIds)?.let { dao.deleteFingerprint(it) }
            }
        }
    }

    suspend fun pullTable(table: String, authClient: SyncAuthClient? = null) {
        val ids = when (table) {
            "productos" -> dao.productIds(LOCAL_PROFILE)
            "movimientos" -> dao.movementIds(LOCAL_PROFILE)
            "valoraciones" -> dao.valuationIds(LOCAL_PROFILE)
            else -> emptyList()
        }
        pullTable(table, authClient, ids.toSet())
    }

    private suspend fun pullTable(table: String, authClient: SyncAuthClient?, localIds: Set<String>): Int {
        require(table in PULL_TABLES)
        var skipped = 0
        if (table == "movimientos") dao.summaryProfiles().forEach { dao.ensureBase(it) }
        val client = authClient ?: configuredAuth() ?: throw SyncSessionExpiredException()
        val cursor = dao.cursor(table)?.ultimoUpdatedAt ?: EPOCH_CURSOR
        var offset = 0
        val deferCursor = localIds.isNotEmpty() || client.isEncrypted() || table == "ajustes_cartera"
        var replay = false
        var greatest = cursor
        do {
            val encoded = URLEncoder.encode(cursor, "UTF-8")
            val path = "/rest/v1/$table?select=*&updated_at=gte.$encoded&order=updated_at.asc&limit=$PAGE_SIZE&offset=$offset"
            val response = client.authorized(SyncHttpRequest("GET", path))
            if (response.status !in 200..299) throw remoteError(response)
            val rows = CloudCipher.parseJson(response.body) as JSONArray
            detectAccountHistorySupport(table, rows)
            detectAccountShareSupport(table, rows)
            db.withTransaction {
                repeat(rows.length()) { index ->
                    val row = rows.getJSONObject(index)
                    if (row.optString("id") in localIds) {
                        skipped++
                        return@repeat
                    }
                    if (!upsertDownloaded(table, row)) replay = true
                    greatest = maxOf(greatest, row.getString("updated_at"))
                }
                if (replay) dao.deleteCursor(table)
                else if (!deferCursor && greatest != cursor) dao.upsertCursor(SyncCursorEntity(table, greatest))
            }
            offset += rows.length()
        } while (rows.length() == PAGE_SIZE)
        if (skipped > 0) return skipped
        if (!replay && deferCursor && (greatest != cursor || table == "ajustes_cartera")) dao.upsertCursor(SyncCursorEntity(table, greatest))
        return 0
    }

    suspend fun crearCompra(
        productoId: String, fecha: LocalDate, importeMinor: Long, unidades: BigDecimal?,
        comisionMinor: Long? = null, cuentaId: String? = null, origen: String = "movil", nota: String? = null,
    ): String {
        require(importeMinor > 0) { "El importe debe ser mayor que cero" }
        require(comisionMinor == null || comisionMinor >= 0) { "La comisión no puede ser negativa" }
        require(comisionMinor == null || comisionMinor < importeMinor) { "La comisión debe ser menor que el importe" }
        require(origen == "movil" || origen == "notificacion") { "El origen de la operación no es válido" }
        require(!fecha.isAfter(today())) { "La fecha no puede ser futura" }
        val product = dao.producto(productoId) ?: throw IllegalArgumentException("El producto no existe")
        require(product.deletedAt == null) { "El producto ya no está disponible" }
        validateLiquidityAccount(cuentaId)
        val account = cuentaId?.let { id -> ledger.accounts.first().firstOrNull { it.id == id } }
        val values = InvestmentMovementRules.validate(
            InvestmentMovementType.PURCHASE, product, fecha, importeMinor, unidades, comisionMinor,
            cuentaId, account, dao.allMovimientos(), today(), note = nota,
            // Un aviso del banco puede llegar sin unidades; a mano, private equity siempre las lleva.
            allowMissingPurchaseUnits = origen == "notificacion" || !InvestmentMovementRules.isPrivateEquity(product),
        )
        val id = UUID.randomUUID().toString()
        val updated = OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(clock()), ZoneOffset.UTC).toString()
        val entity = SyncMovimientoEntity(id, product.perfilId, productoId, fecha.toEpochDay(), "compra",
            values.units?.stripTrailingZeros()?.toPlainString() ?: "0", importeMinor, comisionMinor,
            cuentaId?.let(::accountIdToRemoteId), origen,
            values.note, null, updated)
        saveMovement(entity)
        return id
    }

    suspend fun crearMovimientoInversion(
        tipo: String, productoId: String, fecha: LocalDate, importeMinor: Long, unidades: BigDecimal?,
        comisionMinor: Long?, cuentaId: String?, nota: String?, origen: String = "movil", id: String? = null,
        retencionMinor: Long? = null,
    ): String {
        require(origen == "movil" || origen == "importacion" || origen == "notificacion") { "El origen de la operación no es válido" }
        if (id != null && dao.movimiento(id) != null) return id
        val product = dao.producto(productoId)
        val account = cuentaId?.let { id -> ledger.accounts.first().firstOrNull { it.id == id } }
        val movementType = InvestmentMovementType.fromWireName(tipo)
        val values = InvestmentMovementRules.validate(
            type = movementType, product = product, date = fecha,
            amountMinor = importeMinor, units = unidades, commissionMinor = comisionMinor,
            accountId = cuentaId, account = account, movements = dao.allMovimientos(), today = today(), note = nota,
            allowMissingPurchaseUnits = id != null && movementType == InvestmentMovementType.PURCHASE,
            withholdingMinor = retencionMinor,
        )
        val movementId = id ?: UUID.randomUUID().toString()
        val entity = SyncMovimientoEntity(
            id = movementId, perfilId = values.product.perfilId, productoId = values.product.id,
            fecha = values.date.toEpochDay(), tipo = tipo,
            unidades = values.units?.stripTrailingZeros()?.toPlainString() ?: "0",
            importeMinor = values.amountMinor, comisionMinor = values.commissionMinor,
            cuentaId = cuentaId?.let(::accountIdToRemoteId), origen = origen,
            nota = values.note, deletedAt = null, updatedAt = nowIso(), retencionMinor = values.withholdingMinor,
        )
        saveMovement(entity)
        return movementId
    }

    suspend fun editarMovimientoInversion(
        id: String, fecha: LocalDate, importeMinor: Long, unidades: BigDecimal?, comisionMinor: Long?, cuentaId: String?, nota: String?,
    ) = editInvestmentMovement(id, fecha, importeMinor, unidades, comisionMinor, cuentaId, nota, null, false)

    suspend fun editarMovimientoInversion(
        id: String, fecha: LocalDate, importeMinor: Long, unidades: BigDecimal?, comisionMinor: Long?, cuentaId: String?, nota: String?,
        retencionMinor: Long?,
    ) = editInvestmentMovement(id, fecha, importeMinor, unidades, comisionMinor, cuentaId, nota, retencionMinor, true)

    private suspend fun editInvestmentMovement(
        id: String, fecha: LocalDate, importeMinor: Long, unidades: BigDecimal?, comisionMinor: Long?, cuentaId: String?, nota: String?,
        retencionMinor: Long?, updateWithholding: Boolean,
    ) {
        if (dao.movimiento(id)?.perfilId != LOCAL_PROFILE) configuredAuth()?.let { client ->
            try {
                if (client.hasSession()) pullTable("movimientos", client)
            } catch (_: SyncConnectionException) {
                // La edición sigue siendo local y se enviará desde outbox al recuperar la red.
            }
        }
        val old = editableMovement(id)
        require(old.deletedAt == null) { "Esta operación ya no existe" }
        require(importeMinor > 0 && (comisionMinor == null || comisionMinor >= 0)) { "Los importes deben ser válidos" }
        require(comisionMinor == null || comisionMinor < importeMinor) { "La comisión debe ser menor que el importe" }
        require(!fecha.isAfter(today())) { "La fecha no puede ser futura" }
        validateLiquidityAccount(cuentaId)
        val product = dao.producto(old.productoId)
        val account = cuentaId?.let { accountId -> ledger.accounts.first().firstOrNull { it.id == accountId } }
        val values = InvestmentMovementRules.validate(
            type = InvestmentMovementType.fromWireName(old.tipo), product = product, date = fecha,
            amountMinor = importeMinor, units = unidades, commissionMinor = comisionMinor,
            accountId = cuentaId, account = account, movements = dao.allMovimientos(), today = today(),
            editingId = id, note = nota,
            withholdingMinor = if (updateWithholding) retencionMinor else old.retencionMinor,
        )
        val value = old.copy(fecha = fecha.toEpochDay(), importeMinor = importeMinor,
            unidades = values.units?.stripTrailingZeros()?.toPlainString() ?: "0", comisionMinor = comisionMinor,
            cuentaId = cuentaId?.let(::accountIdToRemoteId), nota = values.note,
            retencionMinor = values.withholdingMinor, updatedAt = nowIso())
        val clearedWithholding = updateWithholding && old.retencionMinor != null && value.retencionMinor == null
        saveMovement(value, old, clearedWithholding)
    }

    suspend fun borrarMovimientoInversion(id: String) {
        val movement = dao.movimiento(id)
        if (movement != null && movement.canDeleteFromPortfolio()) {
            localInvestments.deleteMovement(id)
            return
        }
        val old = editableMovement(id)
        val value = old.copy(deletedAt = nowIso(), updatedAt = nowIso())
        saveMovement(value, old)
    }

    private suspend fun saveMovement(
        value: SyncMovimientoEntity, old: SyncMovimientoEntity? = null, clearedWithholding: Boolean = false,
    ) {
        if (value.perfilId == LOCAL_PROFILE) return localInvestments.saveMovement(value, old)
        db.withTransaction {
            if (old != null) dao.ensureBase(value.perfilId)
            dao.replaceMovimiento(value)
            enqueueMovement(value, sendNullWithholding = clearedWithholding)
        }
        onOutboxEnqueued()
        if (old?.cuentaId != null || value.cuentaId != null) publishAccounts()
    }

    suspend fun publishAccounts() {
        val config = settings.settings.first()
        val profileId = config.syncProfileId ?: return
        val accounts = ledger.accounts.first()
        val transactions = ledger.transactions.first()
        val transfers = ledger.transfers.first()
        val balanceRecords = ledger.accountBalances.first()
        val liquidityMovements = mapLiquidityMovements(accountMovements.first(), accounts).entries
        val roundUpPending = RoundUpCalculator.pendingByAccount(
            accounts, transactions, ledger.roundUpRecords.first(), ledger.roundUpStructures.first(),
        )
        var enqueued = false
        accounts.forEach { account ->
            val remoteId = accountIdToRemoteId(account.id)
            val json = JSONObject().put("id", remoteId).put("perfil_id", profileId).put("nombre", account.name)
                .put("tipo", account.type.name.lowercase()).put("moneda", account.currency)
                .put("corto", account.shortName ?: JSONObject.NULL).put("entidad", account.institution ?: JSONObject.NULL)
                .put("color", account.color ?: JSONObject.NULL).put("liquidez", account.liquidity).put("uso_app", account.useInApp)
                .put("saldo_inicial", MoneyMath.toDecimal(account.initialBalanceMinor, account.currency))
                .put("saldo", MoneyMath.toDecimal(BalanceCalculator.balance(
                    account, transactions, transfers, today(), liquidityMovements, balanceRecords,
                ), account.currency))
                .put("redondeo_pendiente", MoneyMath.toDecimal(roundUpPending[account.id] ?: 0L, account.currency))
                .put("saldo_fecha", nowIso()).put("archivada", account.archived)
                .put("deleted_at", JSONObject.NULL)
            if (config.syncAccountHistorySupported) {
                json.put("historial", accountHistory(account, transactions, transfers, liquidityMovements, balanceRecords))
            }
            if (config.syncAccountShareSupported) json.put("parte_patrimonio", account.shareBasisPoints)
            val payload = CloudCipher.queueJson(json)
            val fingerprint = digestText(payload.replace(Regex("\"saldo_fecha\":\"[^\"]+\""), "\"saldo_fecha\":null"))
            if (dao.fingerprint(account.id)?.fingerprint != fingerprint) {
                dao.deletePendingFor("cuentas_app", remoteId); dao.upsertOutbox(SyncOutboxEntity(tabla = "cuentas_app", filaId = remoteId, json = payload, creadoAt = clock()))
                dao.upsertFingerprint(SyncAccountFingerprintEntity(account.id, fingerprint))
                enqueued = true
            }
        }
        val currentIds = accounts.mapTo(mutableSetOf()) { it.id }
        dao.allFingerprints().filter {
            !it.accountId.startsWith("balance:") && it.accountId !in currentIds && it.fingerprint != DELETED_FINGERPRINT
        }.forEach { missing ->
            val remoteId = accountIdToRemoteId(missing.accountId)
            val json = JSONObject().put("id", remoteId).put("deleted_at", nowIso())
            dao.deletePendingFor("cuentas_app", remoteId); dao.upsertOutbox(SyncOutboxEntity(tabla = "cuentas_app", filaId = remoteId, json = CloudCipher.queueJson(json), creadoAt = clock()))
            dao.upsertFingerprint(missing.copy(fingerprint = DELETED_FINGERPRINT))
            enqueued = true
        }
        if (enqueued) onOutboxEnqueued()
    }

    /**
     * Pregunta directamente si existe `cuentas_app.historial`: bajar filas solo lo descubre si alguna cambió
     * después de la migración. 200 = existe; 400 (columna desconocida) u otro fallo = todavía no, sin bloquear nada.
     */
    private suspend fun probeAccountHistorySupport(client: SyncAuthClient) {
        if (settings.settings.first().syncAccountHistorySupported) return
        val response = try {
            client.authorized(SyncHttpRequest("GET", "/rest/v1/cuentas_app?select=historial&limit=1"))
        } catch (_: SyncConnectionException) { return }
        if (response.status !in 200..299) return
        settings.setSyncAccountHistorySupported(true)
        dao.clearFingerprints()
    }

    private suspend fun detectAccountHistorySupport(table: String, rows: JSONArray) {
        if (table != "cuentas_app") return
        val supported = (0 until rows.length()).any { rows.getJSONObject(it).has("historial") }
        if (!supported || settings.settings.first().syncAccountHistorySupported) return
        settings.setSyncAccountHistorySupported(true)
        dao.clearFingerprints()
    }

    private suspend fun probeAccountShareSupport(client: SyncAuthClient) {
        if (settings.settings.first().syncAccountShareSupported) return
        val response = try {
            client.authorized(SyncHttpRequest("GET", "/rest/v1/cuentas_app?select=parte_patrimonio&limit=1"))
        } catch (_: SyncConnectionException) { return }
        if (response.status !in 200..299) return
        settings.setSyncAccountShareSupported(true)
        dao.clearFingerprints()
    }

    private suspend fun detectAccountShareSupport(table: String, rows: JSONArray) {
        if (table != "cuentas_app") return
        val supported = (0 until rows.length()).any { rows.getJSONObject(it).has("parte_patrimonio") }
        if (!supported || settings.settings.first().syncAccountShareSupported) return
        settings.setSyncAccountShareSupported(true)
        dao.clearFingerprints()
    }

    private fun accountHistory(
        account: Account,
        transactions: List<Transaction>,
        transfers: List<Transfer>,
        liquidityMovements: List<LiquidityMovement>,
        balanceRecords: List<AccountBalanceRecord>,
    ): JSONArray {
        val history = JSONArray()
        for ((date, balance) in accountHistoryValues(account, transactions, transfers, liquidityMovements, balanceRecords, today())) {
            history.put(JSONObject().put("fecha", date.toString()).put("saldo", MoneyMath.toDecimal(balance, account.currency)))
        }
        return history
    }

    /**
     * Sube los saldos anotados o borrados en el móvil, también los borrados. Un saldo bajado de la nube y
     * no tocado aquí (remoteUpdatedAt no nulo) no se sube: si se borró en la nube, reenviarlo lo resucitaba.
     */
    suspend fun publishAccountBalances() {
        var enqueued = false
        val accounts = ledger.accounts.first()
        db.accountBalanceDao().getAllForBackup().filter { it.remoteUpdatedAt == null }.forEach { balance ->
            val currency = accounts.firstOrNull { it.id == balance.accountId }?.currency ?: "EUR"
            if (enqueueBalance(balance, currency)) enqueued = true
        }
        if (enqueued) onOutboxEnqueued()
    }

    private suspend fun enqueueBalance(balance: AccountBalanceEntity, currency: String): Boolean {
        val json = JSONObject().put("id", balance.id)
            .put("cuenta_id", accountIdToRemoteId(balance.accountId))
            .put("fecha", LocalDate.ofEpochDay(balance.epochDay).toString())
            .put("saldo", MoneyMath.toDecimal(balance.balanceMinor, currency))
            .put("deleted_at", balance.deletedAt?.let { instantIso(it) } ?: JSONObject.NULL)
        val key = "balance:${balance.id}"
        val payload = CloudCipher.queueJson(json)
        val fingerprint = digestText(payload)
        if (dao.fingerprint(key)?.fingerprint != fingerprint) {
            dao.deletePendingFor("saldos_cuenta", balance.id); dao.upsertOutbox(SyncOutboxEntity(tabla = "saldos_cuenta", filaId = balance.id, json = payload, creadoAt = clock()))
            dao.upsertFingerprint(SyncAccountFingerprintEntity(key, fingerprint))
            return true
        }
        return false
    }

    internal suspend fun cacheProduct(product: JSONObject) = upsertDownloaded("productos", product)

    /** El importador llama dentro de la misma transacción que comprueba los pendientes. */
    internal suspend fun enqueueImportedMovement(value: SyncMovimientoEntity, extra: JSONObject) {
        dao.replaceMovimiento(value)
        enqueueMovement(value, extra = extra)
    }

    internal suspend fun enqueueImportedBalance(balance: AccountBalanceEntity) {
        dao.deleteFingerprint("balance:${balance.id}")
        db.accountBalanceDao().upsert(balance)
        enqueueBalance(balance, "EUR")
    }

    internal fun scheduleSync() = onOutboxEnqueued()

    suspend fun processNextOutbox(): OutboxResult = processNextOutbox(ImportedBatch())

    internal suspend fun processOutboxBatch(limit: Int = Int.MAX_VALUE): OutboxResult {
        val imported = ImportedBatch()
        repeat(limit) {
            val result = processNextOutbox(imported)
            if (result != OutboxResult.SENT) return result
        }
        return OutboxResult.SENT
    }

    private suspend fun processNextOutbox(imported: ImportedBatch): OutboxResult {
        val row = dao.firstOutbox() ?: return OutboxResult.EMPTY
        if (row.intentos >= MAX_ATTEMPTS) return OutboxResult.BLOCKED
        val client = configuredAuth() ?: return OutboxResult.RETRY
        val response = try {
            if (row.tabla == "movimientos") resolveImportedMovement(row, client, imported)?.let { return it }
            val request = when {
                row.tabla == "ajustes_cartera" -> return sendGoal(row, client)
                row.tabla in INVESTMENT_TABLES && row.isRetirement() -> {
                    val body = JSONObject().put("deleted_at", JSONObject(row.json).getString("deleted_at"))
                    SyncHttpRequest("PATCH", "/rest/v1/${row.tabla}?id=eq.${encodePathSegment(row.filaId)}", body = body.toString())
                }
                else -> SyncHttpRequest("POST", "/rest/v1/${row.tabla}?on_conflict=id", body = row.json,
                    headers = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"))
            }
            var result = client.authorizedRequest(request, outboxId = row.id)
            if (result.status == 409 && row.tabla == "valoraciones" && request.method == "POST") {
                resolveValuation(row, client, result)?.let { return it }
                result = client.authorizedRequest(request, outboxId = row.id)
            }
            result
        } catch (_: SyncConnectionException) { return OutboxResult.RETRY }
        return when {
            response.status in 200..299 -> {
                when (row.tabla) {
                    "movimientos" -> dao.movementSent(row.id, row.filaId, nowIso())
                    "productos", "valoraciones" -> db.withTransaction {
                        dao.markEdited(JSONObject(row.json).getString("perfil_id"))
                        dao.deleteOutbox(row.id)
                    }
                    else -> dao.deleteOutbox(row.id)
                }
                OutboxResult.SENT
            }
            response.status == 409 && row.tabla == "saldos_cuenta" -> resolveBalanceConflict(row, client, response)
            response.status in 400..499 -> failedResponse(row, response)
            else -> { dao.markOutboxFailed(row.id, row.ultimoError); OutboxResult.RETRY }
        }
    }

    private fun SyncOutboxEntity.isRetirement(): Boolean {
        val fields = JSONObject(json)
        return !fields.isNull("deleted_at") && !fields.has("tipo")
    }

    private suspend fun sendGoal(row: SyncOutboxEntity, client: SyncAuthClient): OutboxResult {
        val change = CloudCipher.parseJson(row.json) as JSONObject
        val profile = change.getString("perfil_id")
        val delta = change.getJSONObject("datos")
        val key = delta.keys().asSequence().single()
        val path = "/rest/v1/ajustes_cartera"
        val filter = "perfil_id=eq.${encodePathSegment(profile)}&deleted_at=is.null"
        var conflict: SyncHttpResponse? = null
        repeat(3) {
            val read = client.authorized(SyncHttpRequest("GET", "$path?select=*&$filter&limit=1"))
            if (read.status !in 200..299) return failedResponse(row, read)
            val current = (CloudCipher.parseJson(read.body) as JSONArray).optJSONObject(0)
            if (current == null) conflict?.let { return failedResponse(row, it) }
            val data = current?.optJSONObject("datos") ?: JSONObject()
            if (delta.isNull(key)) data.remove(key) else data.put(key, delta.get(key))
            val body = JSONObject().put("datos", data)
            val request = if (current == null) {
                body.put("perfil_id", profile).put("titular", JSONObject.NULL).put("moneda", "EUR")
                SyncHttpRequest("POST", path, body = CloudCipher.json(body))
            } else {
                // El cliente usa el perfil como identificador autenticado al cifrar datos.
                if (client.isEncrypted()) body.put("perfil_id", profile)
                val version = encodePathSegment(current.getString("updated_at"))
                SyncHttpRequest("PATCH", "$path?$filter&updated_at=eq.$version", body = CloudCipher.json(body),
                    headers = mapOf("Prefer" to "return=representation"))
            }
            val result = client.authorizedRequest(request, row.id)
            if (current == null && result.status == 409) {
                conflict = result
                return@repeat
            }
            if (result.status !in 200..299) return failedResponse(row, result)
            val saved = if (current == null) null else {
                (CloudCipher.parseJson(result.body) as JSONArray).optJSONObject(0) ?: return@repeat
            }
            db.withTransaction {
                if (dao.outboxFor(row.tabla).none { it.id == row.id }) return@withTransaction
                dao.deleteOutbox(row.id)
                dao.markEdited(profile)
                if (saved != null && !hasPendingGoals(profile)) dao.receiveGoals(saved)
            }
            return OutboxResult.SENT
        }
        return OutboxResult.RETRY
    }

    /** El id de la nube sustituye al provisional también en Room, antes de reintentar el envío. */
    private suspend fun resolveValuation(
        row: SyncOutboxEntity, client: SyncAuthClient, conflict: SyncHttpResponse,
    ): OutboxResult? {
        val value = (CloudCipher.parseJson(row.json) as JSONObject).toValuation()
        val path = "/rest/v1/valoraciones?select=*&perfil_id=eq.${encodePathSegment(value.perfilId)}" +
            "&producto_id=eq.${encodePathSegment(value.productoId)}&fecha=eq.${value.fecha}&deleted_at=is.null"
        val response = client.authorized(SyncHttpRequest("GET", path))
        if (response.status !in 200..299) return failedResponse(row, response)
        val remote = JSONArray(response.body).optJSONObject(0)?.getString("id")
        if (remote == null || remote == row.filaId) return failedResponse(row, conflict)
        if (dao.pendingCount(row.tabla, remote) > 0) {
            val retired = client.authorizedRequest(SyncHttpRequest("PATCH",
                "/rest/v1/valoraciones?id=eq.${encodePathSegment(remote)}",
                body = JSONObject().put("deleted_at", nowIso()).toString()), row.id)
            return if (retired.status in 200..299) null else failedResponse(row, retired)
        }
        return db.withTransaction {
            if (dao.outboxFor(row.tabla).none { it.id == row.id }) return@withTransaction OutboxResult.SENT
            if (dao.pendingCount(row.tabla, remote) > 0 || dao.valuation(remote)?.perfilId == LOCAL_PROFILE) {
                return@withTransaction OutboxResult.RETRY
            }
            val edit = localInvestments.Edit(value.perfilId)
            edit.retireValuation(value.id, nowIso())
            dao.upsertValoracion(value.copy(id = remote))
            edit.queue(row.tabla, remote, CloudCipher.parseJson(row.json) as JSONObject)
            OutboxResult.SENT
        }
    }

    private suspend fun failedResponse(row: SyncOutboxEntity, response: SyncHttpResponse): OutboxResult {
        dao.markOutboxFailed(row.id, "El servidor rechazó los datos (${response.status}): " + response.body.take(300))
        return if (response.status in 400..499) OutboxResult.BLOCKED else OutboxResult.RETRY
    }

    private suspend fun resolveBalanceConflict(
        row: SyncOutboxEntity, client: SyncAuthClient, response: SyncHttpResponse,
    ): OutboxResult {
        // El cierre que impide el alta puede ser anterior al cursor actual.
        dao.deleteCursor(row.tabla)
        try {
            pullTable(row.tabla, client)
        } catch (_: SyncConnectionException) {
            return OutboxResult.RETRY
        }
        if (dao.pendingCount(row.tabla, row.filaId) > 0) return failedResponse(row, response)
        publishAccounts()
        return OutboxResult.SENT
    }

    private suspend fun resolveImportedMovement(
        row: SyncOutboxEntity, client: SyncAuthClient, imported: ImportedBatch,
    ): OutboxResult? {
        val payload = CloudCipher.parseJson(row.json) as JSONObject
        val externalId = payload.optJSONObject("extra")?.presentText(NEVERLESS_ID) ?: return null
        val profile = payload.getString("perfil_id")
        val type = payload.getString("tipo")
        val path = "/rest/v1/movimientos?select=*&perfil_id=eq.${encodePathSegment(profile)}"
        val existing = try {
            val matches = if (client.isEncrypted()) {
                imported.matches(client, profile, type, externalId)
            } else {
                val filtered = "$path&tipo=eq.${encodePathSegment(type)}" +
                    "&${encodePathSegment("extra->>$NEVERLESS_ID")}=eq.${encodePathSegment(externalId)}&deleted_at=is.null"
                val response = client.authorized(SyncHttpRequest("GET", filtered))
                if (response.status !in 200..299) return failedResponse(row, response)
                val rows = CloudCipher.parseJson(response.body) as JSONArray
                List(rows.length()) { rows.getJSONObject(it) }
            }
            if (matches.isEmpty() || matches.any { it.getString("id") == row.filaId }) return null
            matches.first().toSyncMovement()
        } catch (error: LookupFailure) {
            return failedResponse(row, error.response)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: CloudAccessException) {
            throw error
        } catch (error: SyncSessionExpiredException) {
            throw error
        } catch (error: SyncConnectionException) {
            throw error
        } catch (_: Exception) {
            dao.markOutboxFailed(row.id, "No se pudo leer la operación de la nube.")
            return OutboxResult.BLOCKED
        }
        db.withTransaction {
            applyRemoteMovement(existing)
            dao.deletePendingFor(row.tabla, row.filaId)
            dao.deleteMovement(row.filaId)
        }
        publishAccounts()
        return OutboxResult.SENT
    }

    private suspend fun editableMovement(id: String): SyncMovimientoEntity {
        val value = dao.movimiento(id) ?: throw IllegalArgumentException("La operación no existe")
        InvestmentMovementType.fromWireName(value.tipo)
        return value
    }

    private suspend fun validateLiquidityAccount(id: String?) {
        if (id == null) return
        val account = ledger.accounts.first().firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("La cuenta no existe")
        require(account.currency == "EUR") { "La cuenta de liquidez debe estar en EUR" }
        require(!account.archived) { "La cuenta de liquidez está archivada" }
    }

    private suspend fun enqueueMovement(
        value: SyncMovimientoEntity,
        sendNullWithholding: Boolean = false,
        extra: JSONObject? = null,
    ) {
        val json = JSONObject().put("id", value.id).put("perfil_id", value.perfilId).put("producto_id", value.productoId)
            .put("fecha", LocalDate.ofEpochDay(value.fecha).toString()).put("tipo", value.tipo).put("unidades", BigDecimal(value.unidades))
            .put("importe", MoneyMath.toDecimal(value.importeMinor, "EUR"))
            .put("comision", value.comisionMinor?.let { MoneyMath.toDecimal(it, "EUR") } ?: JSONObject.NULL)
            .put("cuenta_id", value.cuentaId ?: JSONObject.NULL).put("origen", value.origen)
            .put("nota", value.nota ?: JSONObject.NULL).put("deleted_at", value.deletedAt ?: JSONObject.NULL)
        // Tras el primer envío se omite extra para que el upsert conserve el de la nube.
        val metadata = extra ?: if (value.origen == "importacion") {
            dao.latestMovementPayload(value.id)?.let { (CloudCipher.parseJson(it) as JSONObject).optJSONObject("extra") }
        } else null
        if (metadata != null) json.put("extra", metadata)
        if (value.retencionMinor != null) {
            json.put("retencion", MoneyMath.toDecimal(value.retencionMinor, "EUR"))
        } else if (sendNullWithholding || metadata != null) {
            // Al recuperar una operación borrada, omitir el campo conservaría la retención anterior.
            json.put("retencion", JSONObject.NULL)
        }
        dao.upsertOutbox(SyncOutboxEntity(tabla = "movimientos", filaId = value.id, json = CloudCipher.queueJson(json), creadoAt = clock()))
    }

    private suspend fun hasPendingGoals(profile: String) = dao.outboxFor("ajustes_cartera").any {
        JSONObject(it.json).getString("perfil_id") == profile
    }

    private suspend fun upsertDownloaded(table: String, row: JSONObject): Boolean {
        if (table == "productos" || table == "valoraciones") {
            if (dao.pendingCount(table, row.getString("id")) > 0) return true
            if (table == "valoraciones" && row.isNull("deleted_at")) {
                val existing = dao.valuationOn(row.getString("perfil_id"), row.getString("producto_id"), row.getString("fecha"))
                if (existing != null && dao.pendingCount(table, existing) > 0) return false
            }
        }
        if (table == "ajustes_cartera" && hasPendingGoals(row.getString("perfil_id"))) return true
        val deleted = row.nullableString("deleted_at")
        val updated = row.getString("updated_at")
        when (table) {
            "perfiles" -> dao.upsertPerfil(SyncPerfilEntity(row.getString("id"), row.getString("nombre"), row.optInt("orden"), deleted, updated))
            "productos" -> dao.receiveProduct(
                SyncProductoEntity(
                    row.getString("id"), row.getString("perfil_id"), row.getString("nombre"),
                    row.nullableString("corto"), row.getString("tipo"), row.optString("moneda", "EUR"),
                    row.nullableString("identificador"), deleted, updated, row.nullableString("fuente"),
                    clase = row.optJSONObject("extra")?.presentText("clase"),
                    entidad = row.optJSONObject("extra")?.presentText("entidad"),
                    codigo = row.nullableString("codigo"),
                    extra = row.optJSONObject("extra")?.toString(),
                ),
            )
            "movimientos" -> applyRemoteMovement(row.toSyncMovement(updated))
            "valoraciones" -> if (deleted != null) dao.deleteValoracion(row.getString("id")) else dao.upsertValoracion(row.toValuation())
            "ajustes_cartera" -> dao.receiveGoals(row)
            "resumen_cartera" -> db.withTransaction {
                val profile = row.getString("perfil_id")
                val data = row.optJSONObject("datos")?.let { CloudCipher.json(it) } ?: "{}"
                dao.upsertResumen(SyncResumenEntity(profile, data, row.nullableString("generado_at").orEmpty(), updated))
                dao.ensureBase(profile)
            }
            "cuentas_app" -> applyRemoteAccount(row, deleted, updated)
            "saldos_cuenta" -> applyRemoteBalance(row, deleted, updated)
        }
        return true
    }

    /**
     * Elimina las cuentas fantasma que creaba [applyRemoteAccount] al bajar una cuenta borrada: borradas, con los
     * textos "null"/"NULL" y sin nada que dependa de ellas. Cualquier otra cuenta queda intacta.
     */
    suspend fun removeGhostAccounts(): Int = db.withTransaction {
        val ghosts = db.accountDao().getAllForBackup().filter { account ->
            account.deletedAt != null && account.name == "null" && account.type == "NULL" && account.currency == "null" &&
                db.transactionDao().countForAccount(account.id) == 0 &&
                db.transferDao().countForAccount(account.id) == 0 &&
                db.accountBalanceDao().countForAccount(account.id) == 0 &&
                dao.countMovementsForAccount(accountIdToRemoteId(account.id)) == 0 &&
                db.notificationDao().countAuthorizationsForAccount(account.id) == 0 &&
                db.notificationDao().countPendingProposalsForAccount(account.id) == 0 &&
                db.recurringRuleDao().countForAccount(account.id) == 0 &&
                // T-139: la purga física borraría marcas de borrado que Supabase aún no ha recibido.
                dao.countUnsentRowsOfAccountIncludingDeleted(account.id) == 0
        }
        ghosts.forEach { db.accountDao().deleteById(it.id) }
        if (ghosts.isNotEmpty()) android.util.Log.i("SyncRepository", "Cuentas fantasma eliminadas: ${ghosts.size}")
        ghosts.size
    }

    private suspend fun applyRemoteAccount(row: JSONObject, deleted: String?, updated: String) {
        val id = row.getString("id")
        if (dao.pendingCount("cuentas_app", id) > 0) return
        val localId = remoteIdToAccountId(id, db.accountDao().getAllForBackup().map { it.id }) ?: id
        val local = db.accountDao().getById(localId)
        if (local?.remoteUpdatedAt != null && local.remoteUpdatedAt >= updated) return
        // Una fila remota borrada sin cuenta viva en el móvil no crea nada: así nacía la cuenta fantasma «null».
        if (local == null && deleted != null) return
        val name = row.presentText("nombre") ?: local?.name ?: return
        val currency = row.presentText("moneda") ?: local?.currency ?: "EUR"
        val entries = if (local == null) 0 else
            db.transactionDao().countForAccount(localId) + db.transferDao().countForAccount(localId)
        val hasHistory = local != null && entries + dao.countMovementsForAccount(id) > 0
        // Solo los apuntes y transferencias obligan a «Uso en app»; los movimientos de inversión, no
        // (ADR-002, enmienda del 2026-11-02). Antes, importar Neverless lo activaba solo.
        val hasEntries = entries > 0
        val deletedAt = deleted?.let(::isoToMillis)
        db.accountDao().upsert(
            AccountEntity(
                id = localId,
                name = name,
                type = (row.presentText("tipo") ?: local?.type ?: "otra").uppercase(),
                currency = currency,
                initialBalanceMinor = row.nullableDecimal("saldo_inicial")?.let { MoneyMath.toMinor(it, currency) }
                    ?: local?.initialBalanceMinor ?: 0L,
                archived = row.optBoolean("archivada", false) || (deletedAt != null && hasHistory),
                createdAt = local?.createdAt ?: clock(),
                updatedAt = isoToMillis(updated),
                shortName = row.nullableString("corto"), institution = row.nullableString("entidad"),
                color = if (!row.has("color") || row.isNull("color")) null else row.getInt("color"),
                liquidity = row.optBoolean("liquidez", true),
                useInApp = if (hasEntries) true else row.optBoolean("uso_app", true),
                remoteUpdatedAt = updated, deletedAt = if (hasHistory) null else deletedAt,
                roundUpMultiplier = local?.roundUpMultiplier ?: 0,
                roundUpSettledAt = local?.roundUpSettledAt,
                roundUpLastEstimatedMinor = local?.roundUpLastEstimatedMinor,
                roundUpLastRealMinor = local?.roundUpLastRealMinor,
                shareBasisPoints = row.takeIf { it.has("parte_patrimonio") && !it.isNull("parte_patrimonio") }
                    ?.let { remote -> runCatching { remote.getInt("parte_patrimonio") }.getOrNull() }
                    ?.takeIf { it in 0..10_000 }
                    ?: local?.shareBasisPoints ?: 10_000,
            ),
        )
    }

    /**
     * Las versiones anteriores encolaban también saldos bajados de la nube. Si siguen en la cola, se quitan
     * y se vuelven a bajar todos los saldos, para aplicar los borrados que se ignoraron mientras esperaban.
     */
    private suspend fun dropStaleBalanceOutbox() {
        val stale = dao.outboxFor("saldos_cuenta").filter { db.accountBalanceDao().getById(it.filaId)?.remoteUpdatedAt != null }
        if (stale.isEmpty()) return
        stale.forEach { dao.deletePendingFor("saldos_cuenta", it.filaId) }
        dao.deleteCursor("saldos_cuenta")
    }

    private suspend fun applyRemoteMovement(movement: SyncMovimientoEntity) {
        // Con un envío pendiente manda lo del móvil, pero un resumen puede haberse calculado con esta versión.
        if (dao.pendingCount("movimientos", movement.id) == 0) dao.replaceMovimiento(movement) else dao.keepVersion(movement)
    }

    private suspend fun applyRemoteBalance(row: JSONObject, deleted: String?, updated: String) {
        val id = row.getString("id")
        val local = db.accountBalanceDao().getById(id)
        if (dao.pendingCount("saldos_cuenta", id) > 0) {
            // Un cambio del móvil pendiente de subir manda; uno bajado de la nube que quedó en la cola, no.
            if (local?.remoteUpdatedAt == null) return
            dao.deletePendingFor("saldos_cuenta", id)
        }
        if (local?.remoteUpdatedAt != null && local.remoteUpdatedAt > updated) return
        val accountId = row.getString("cuenta_id")
        val localAccountId = remoteIdToAccountId(accountId, db.accountDao().getAllForBackup().map { it.id }) ?: accountId
        val account = db.accountDao().getById(localAccountId) ?: return
        val day = LocalDate.parse(row.getString("fecha")).toEpochDay()
        if (deleted == null) {
            // Incluso un cierre ya descargado puede chocar con otro creado después en el móvil.
            dao.conflictingBalances(localAccountId, day, id).forEach { conflict ->
                dao.deletePendingFor("saldos_cuenta", conflict)
                dao.deleteFingerprint("balance:$conflict")
                dao.deleteBalance(conflict)
            }
        }
        if (local?.remoteUpdatedAt == updated) return
        db.accountBalanceDao().upsert(
            AccountBalanceEntity(
                id, localAccountId, day,
                MoneyMath.toMinor(BigDecimal(row.get("saldo").toString()), account.currency),
                isoToMillis(updated), deleted?.let(::isoToMillis), updated,
            ),
        )
    }

    private suspend fun configuredAuth(): SyncAuthClient? {
        auth?.let { return it }
        val value = settings.settings.first()
        if (value.syncProjectUrl.isBlank() || value.syncPublishableKey.isBlank()) return null
        return authFactory(value.syncProjectUrl, value.syncPublishableKey).also { auth = it }
    }

    private suspend fun clearLegacyPanel(force: Boolean = false): Unit = legacyPanelCleanup.withLock {
        if (force || !legacyPanelCleared) {
            legacyPanelCleared = withContext(Dispatchers.IO) {
                runCatching { noBackupFilesDir?.resolve("panel_rumbo")?.deleteRecursively() != false }
                    .getOrDefault(false)
            }
        }
    }

    private fun nowIso() = OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(clock()), ZoneOffset.UTC).toString()
    private fun instantIso(value: Long) = OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(value), ZoneOffset.UTC).toString()
    private fun isoToMillis(value: String) = OffsetDateTime.parse(value).toInstant().toEpochMilli()

    companion object {
        private val PULL_TABLES = setOf("perfiles", "productos", "movimientos", "valoraciones", "resumen_cartera", "cuentas_app", "saldos_cuenta", "ajustes_cartera")
        private val INVESTMENT_TABLES = setOf("productos", "movimientos", "valoraciones", "ajustes_cartera")
        private const val PAGE_SIZE = 1000
        private const val MAX_ATTEMPTS = 10
        private const val EPOCH_CURSOR = "1970-01-01T00:00:00Z"
        private const val DELETED_FINGERPRINT = "deleted"
        fun accountIdToRemoteId(id: String): String = runCatching { UUID.fromString(id).toString() }
            .getOrElse { UUID.nameUUIDFromBytes("mipatrimonio:cuenta:$id".toByteArray(Charsets.UTF_8)).toString() }
        fun remoteIdMatchesAccount(remoteId: String, accountId: String) = accountIdToRemoteId(accountId) == remoteId
        fun remoteIdToAccountId(remoteId: String, localAccountIds: Iterable<String>): String? =
            localAccountIds.firstOrNull { accountIdToRemoteId(it) == remoteId }
    }
}

internal fun encodePathSegment(value: String): String =
    URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

internal fun JSONObject.toSyncMovement(updatedAt: String = getString("updated_at")) = SyncMovimientoEntity(
    getString("id"), getString("perfil_id"), getString("producto_id"),
    LocalDate.parse(getString("fecha")).toEpochDay(), getString("tipo"),
    BigDecimal(get("unidades").toString()).toPlainString(),
    MoneyMath.toMinor(BigDecimal(get("importe").toString()), "EUR"),
    nullableDecimal("comision")?.let { MoneyMath.toMinor(it, "EUR") },
    nullableString("cuenta_id"), getString("origen"), nullableString("nota"),
    nullableString("deleted_at"), updatedAt, nullableString("destino_id"),
    nullableDecimal("unidades_destino")?.toPlainString(),
    nullableDecimal("retencion")?.let { MoneyMath.toMinor(it, "EUR") },
    creadoAt = presentText("created_at") ?: updatedAt, total = nullableString("total"),
    extra = optJSONObject("extra")?.takeIf { getString("tipo") == "traspaso" }?.toString(),
)

internal fun JSONObject.nullableString(name: String): String? = if (!has(name) || isNull(name)) null else getString(name)
/** Texto con contenido; un JSON `null` o un texto vacío cuentan como «no viene» (`optString` devolvería "null"). */
private fun JSONObject.presentText(name: String): String? = nullableString(name)?.takeIf(String::isNotBlank)
private fun JSONObject.nullableDecimal(name: String): BigDecimal? = if (!has(name) || isNull(name)) null else BigDecimal(get(name).toString())

internal fun remoteError(response: SyncHttpResponse): Exception = when {
    response.status == 401 -> SyncSessionExpiredException()
    response.status >= 500 -> SyncConnectionException("El proyecto está pausado o no está accesible")
    else -> IllegalStateException("No se pudo sincronizar (${response.status})")
}
