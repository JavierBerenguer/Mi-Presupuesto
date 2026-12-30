package com.mipatrimonio.app

import android.app.Application
import android.content.Context
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.backup.BackupFileStore
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.backup.BackupService
import com.mipatrimonio.app.data.export.CsvExportFileStore
import com.mipatrimonio.app.data.export.CsvExportRepository
import com.mipatrimonio.app.data.export.CsvExportService
import com.mipatrimonio.app.data.export.InvestmentExcelExport
import com.mipatrimonio.app.data.importer.ImportFileStore
import com.mipatrimonio.app.data.importer.investments.PortfolioImport
import com.mipatrimonio.app.data.importer.investments.ImportMarket
import com.mipatrimonio.app.data.importer.TradeRepublicImportRepository
import com.mipatrimonio.app.data.prices.PriceProviderRepository
import com.mipatrimonio.app.data.prices.ProductSearch
import com.mipatrimonio.app.data.prices.PriceRefreshRepository
import com.mipatrimonio.app.data.prices.ReservePrices
import com.mipatrimonio.app.data.prices.RestrictedMarketHttp
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.work.RecurringReminderScheduler
import com.mipatrimonio.app.data.sync.AndroidKeystoreSessionStore
import com.mipatrimonio.app.data.sync.EncryptedFile
import com.mipatrimonio.app.data.sync.PlainTextFile
import com.mipatrimonio.app.data.sync.SupabaseHttpTransport
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.SyncScheduler
import com.mipatrimonio.app.data.sync.receiveForImport
import com.mipatrimonio.app.data.importer.NeverlessDocumentReader
import com.mipatrimonio.app.data.importer.NeverlessRepository
import com.mipatrimonio.app.data.sync.CloudBackupRepository
import com.mipatrimonio.app.domain.notifications.GenericSpanishParser
import com.mipatrimonio.app.domain.notifications.NotificationEngine
import com.mipatrimonio.app.notifications.PendingAutomationNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** Inyección de dependencias manual: suficiente para el tamaño actual y sin magia de generación de código. */
@OptIn(FlowPreview::class)
class AppContainer(context: Context) {
    private val database = AppDatabase.create(context)
    private val notificationPreferences = context.applicationContext.getSharedPreferences(
        "notification_diagnostics",
        Context.MODE_PRIVATE,
    )
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val ledger = LedgerRepository(database)
    val settings = SettingsRepository(context.applicationContext)
    private val syncSessionStore = AndroidKeystoreSessionStore(context.applicationContext)
    private var currentClient: Pair<Pair<String, String>, SyncAuthClient>? = null

    @Synchronized
    private fun syncClient(url: String, key: String): SyncAuthClient {
        val config = url to key
        currentClient?.takeIf { it.first == config }?.let { return it.second }
        return SyncAuthClient(SupabaseHttpTransport(url, key), syncSessionStore).also {
            currentClient = config to it
        }
    }

    val sync = SyncRepository(
        database, settings, ledger,
        authFactory = ::syncClient,
        productTypes = mapOf(
            "fondo" to context.getString(R.string.portfolio_type_fondo),
            "etf" to context.getString(R.string.portfolio_type_etf),
            "accion" to context.getString(R.string.portfolio_type_accion),
            "cripto" to context.getString(R.string.portfolio_type_cripto),
            "commodity" to context.getString(R.string.portfolio_type_commodity),
            "bono" to context.getString(R.string.portfolio_type_bono),
            "pension" to context.getString(R.string.portfolio_type_pension),
            "efectivo" to context.getString(R.string.portfolio_type_efectivo),
            "inmueble" to context.getString(R.string.portfolio_type_inmueble),
            "deuda" to context.getString(R.string.portfolio_type_deuda),
            "p2p" to context.getString(R.string.portfolio_type_p2p),
            "private_equity" to context.getString(R.string.portfolio_type_private_equity),
            "otro" to context.getString(R.string.portfolio_type_otro),
        ),
        missingClose = { date, name -> context.getString(R.string.portfolio_missing_close, date, name) },
        onOutboxEnqueued = { SyncScheduler.enqueueOutbox(context.applicationContext) },
        forgetAccount = { priceProviders.clear() },
        noBackupFilesDir = context.applicationContext.noBackupFilesDir,
        scope = scope,
    )
    private val marketHttp = RestrictedMarketHttp()
    private val reservePrices = ReservePrices(marketHttp, PlainTextFile(context.applicationContext.noBackupFilesDir.resolve("consultas_reserva.json")))
    val priceProviders: PriceProviderRepository = PriceProviderRepository(
        authProvider = sync::authenticatedClient,
        store = EncryptedFile(context.applicationContext.noBackupFilesDir.resolve("proveedores.bin")),
        reserves = reservePrices,
        market = marketHttp,
        localOnly = { settings.settings.first().localOnly },
    )
    val productSearch = ProductSearch(priceProviders, marketHttp)
    val prices = PriceRefreshRepository(sync::authenticatedClient, database, priceProviders, reservePrices, marketHttp,
        cloudProfile = { settings.settings.first().syncProfileId })
    val neverless = NeverlessRepository(database, settings, sync)
    internal val investmentImport get() = PortfolioImport(
        database, sync.portfolioEditor, sync::receiveForImport,
        market = { ImportMarket(database.syncDao(), productSearch, priceProviders, marketHttp) },
    )
    val cloudBackup = CloudBackupRepository(
        settings = settings,
        authFactory = ::syncClient,
    )
    val neverlessDocuments = NeverlessDocumentReader(context.applicationContext.contentResolver)
    val pendingAutomationNotifier = PendingAutomationNotifier(context.applicationContext, settings)
    val recurring = RecurringRepository(
        database,
        localOnly = { settings.settings.first().localOnly },
        createInvestmentMovement = { id, type, productId, date, amountMinor, units, commissionMinor, withholdingMinor, accountId, note ->
            sync.crearMovimientoInversion(
                tipo = type,
                productoId = productId,
                fecha = date,
                importeMinor = amountMinor,
                unidades = units,
                comisionMinor = commissionMinor,
                retencionMinor = withholdingMinor,
                cuentaId = accountId,
                nota = note,
                origen = "movil",
                id = id,
            )
        },
        notifyInvestmentFailure = { rule, date, reason ->
            RecurringReminderScheduler.notifyFailure(context.applicationContext, rule, date, reason)
        },
    )
    val recurringReminderScheduler = RecurringReminderScheduler(context.applicationContext, recurring)
    val backupFiles = BackupFileStore(context.applicationContext.contentResolver)
    val backup = BackupService(
        BackupRepository(
            database,
            settings,
            context.applicationContext.packageManager
                .getPackageInfo(context.applicationContext.packageName, 0).versionName.orEmpty(),
        ),
        afterRestore = {
            ledger.updateDefaultCategoryCatalogIfNeeded(settings)
            ledger.ensureInvestmentCategories()
            recurring.generatePending(RecurringRepository.generationLimit(java.time.LocalDate.now()))
            recurringReminderScheduler.scheduleAll()
        },
    )
    val csvExportFiles = CsvExportFileStore(context.applicationContext.contentResolver)
    val csvExport = CsvExportService(CsvExportRepository(database))
    val investmentExcelExport = InvestmentExcelExport(database, sync.portfolioEditor)
    val importFiles = ImportFileStore(context.applicationContext.contentResolver)
    val tradeRepublicImport = TradeRepublicImportRepository(
        db = database,
        productsProvider = { sync.productos.first() },
        investmentMovementsProvider = { database.syncDao().allMovimientos() },
        hasSyncSession = sync::canRecordInvestments,
        createInvestmentDividend = { dividend ->
            sync.crearMovimientoInversion(
                tipo = "dividendo",
                productoId = dividend.productId,
                fecha = dividend.date,
                importeMinor = dividend.netMinor,
                unidades = null,
                comisionMinor = null,
                retencionMinor = dividend.withholdingMinor,
                cuentaId = dividend.accountId,
                nota = dividend.note,
                origen = "importacion",
                id = dividend.id,
            )
        },
    )
    val notifications = NotificationRepository(
        database,
        NotificationEngine(listOf(GenericSpanishParser())),
        initialDiagnosticTextEnabled = notificationPreferences.getBoolean(DIAGNOSTIC_TEXT_KEY, false),
        persistDiagnosticTextEnabled = { enabled ->
            notificationPreferences.edit().putBoolean(DIAGNOSTIC_TEXT_KEY, enabled).apply()
        },
        hasSyncSession = sync::canRecordInvestments,
        localOnly = { settings.settings.first().localOnly },
        createInvestmentPurchase = { productId, date, amountMinor, accountId, note ->
            sync.crearCompra(
                productoId = productId,
                fecha = date,
                importeMinor = amountMinor,
                unidades = null,
                comisionMinor = null,
                cuentaId = accountId,
                origen = "notificacion",
                nota = note,
            )
        },
        createInvestmentDividend = { productId, date, amountMinor, accountId, note ->
            sync.crearMovimientoInversion(
                tipo = "dividendo",
                productoId = productId,
                fecha = date,
                importeMinor = amountMinor,
                unidades = null,
                comisionMinor = null,
                cuentaId = accountId,
                nota = note,
                origen = "notificacion",
            )
        },
    )

    init {
        scope.launch {
            ledger.updateDefaultCategoryCatalogIfNeeded(settings)
            ledger.ensureInvestmentCategories()
        }
        scope.launch {
            settings.settings.map { it.localOnly to it.syncLastSuccessAt }.distinctUntilChanged().drop(1).collect { (local, lastSuccess) ->
                if (!local && lastSuccess == null) return@collect
                try {
                    notifications.reprocessPending()
                    recurring.resumePending()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // La siguiente sincronización volverá a revisar los pendientes.
                }
            }
        }
        scope.launch {
            recurring.reminderRules.drop(1).collect { recurringReminderScheduler.scheduleAll() }
        }
        recurringReminderScheduler.createChannel()
        pendingAutomationNotifier.createChannel()
        RecurringReminderScheduler.enqueuePeriodic(context.applicationContext)
        SyncScheduler.schedule(context.applicationContext)
        scope.launch { runCatching { sync.removeGhostAccounts() } }
        clearLegacyMarketSecrets(context.applicationContext)
        scope.launch {
            recurring.generatePending(
                RecurringRepository.generationLimit(java.time.LocalDate.now()),
            )
            recurringReminderScheduler.scheduleAll()
        }
        scope.launch {
            // Al restaurar una copia el historial se vacía, aunque las operaciones sean las mismas.
            val dao = database.syncDao()
            settings.settings.map { it.investmentProfile }.distinctUntilChanged().flatMapLatest { profile ->
                if (profile == null) flowOf(Unit) else combine(
                    dao.observeFirstOperations(profile), dao.observeHasHistory(), dao.observeProductos(profile),
                    ledger.accounts.map { rows -> rows.map { it.currency }.toSet() },
                ) { operations, history, products, currencies -> listOf(operations, history, products, currencies) }.distinctUntilChanged().map { Unit }
            }.debounce(1_000).collect {
                try {
                    prices.completeHistory()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Se vuelve a intentar en la siguiente actualización de precios.
                }
            }
        }
        scope.launch {
            combine(ledger.accounts, ledger.transactions, ledger.transfers, ledger.categories, ledger.budgets) { _, _, _, _, _ -> Unit }
                .combine(database.recurringRuleDao().observeAllIncludingDeleted().distinctUntilChanged()) { _, _ -> Unit }
                .drop(1).debounce(30_000).collect { SyncScheduler.enqueueAccountPublish(context.applicationContext) }
        }
    }

    private companion object {
        const val DIAGNOSTIC_TEXT_KEY = "diagnostic_text_enabled"
        const val LEGACY_MARKET_SECRETS_CLEANED_KEY = "legacy_market_secrets_cleaned"

        fun clearLegacyMarketSecrets(context: Context) {
            val cleanupPreferences = context.getSharedPreferences("app_cleanup", Context.MODE_PRIVATE)
            if (cleanupPreferences.getBoolean(LEGACY_MARKET_SECRETS_CLEANED_KEY, false)) return
            val preferences = context.getSharedPreferences("quote_secrets", Context.MODE_PRIVATE)
            if (preferences.all.isNotEmpty()) preferences.edit().clear().apply()
            runCatching {
                java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            }.getOrNull()?.let { keyStore ->
                runCatching {
                    if (keyStore.containsAlias("mi_patrimonio_quote_secrets")) {
                        keyStore.deleteEntry("mi_patrimonio_quote_secrets")
                    }
                }
            }
            cleanupPreferences.edit().putBoolean(LEGACY_MARKET_SECRETS_CLEANED_KEY, true).apply()
        }
    }
}

class MiPatrimonioApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
