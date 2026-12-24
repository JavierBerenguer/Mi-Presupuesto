package com.mipatrimonio.app.aprobacion

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupJson
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.toDomain
import com.mipatrimonio.app.data.importer.CsvParser
import com.mipatrimonio.app.data.importer.ImportRecord
import com.mipatrimonio.app.data.importer.TradeRepublicCsvAdapter
import com.mipatrimonio.app.data.importer.TradeRepublicImportPlanner
import com.mipatrimonio.app.data.importer.TradeRepublicPlanningContext
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioSummaryParser
import com.mipatrimonio.app.data.sync.PortfolioSummaryResult
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
import com.mipatrimonio.app.data.sync.mapLiquidityMovements
import com.mipatrimonio.app.domain.calc.AccountBalance
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.InvestmentStats
import com.mipatrimonio.app.domain.calc.NetWorthCalculator
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.usecase.HistoryCalculator
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.home.buildHomeState
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AprobacionEscenarioTest {
    @get:Rule val settingsRule = SettingsStoreRule()

    private lateinit var db: AppDatabase
    private lateinit var escenario: EscenarioAprobacion
    private lateinit var ledger: LedgerRepository

    @Before
    fun preparar() = runTest {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        escenario = EscenarioAprobacion.leer()
        escenario.cargarEn(db)
        ledger = LedgerRepository(db, clock = { RELOJ_FIJO })
        settingsRule.repository.setBaseCurrency("EUR")
        settingsRule.repository.setSyncProfile(escenario.perfiles.single().id)
    }

    @After
    fun cerrar() {
        db.close()
    }

    @Test
    fun `aprueba saldos historial patrimonio estadisticas presupuesto redondeo cartera inicio y comparables`() = runTest {
        val datos = datosDominio()
        val liquidez = mapLiquidityMovements(escenario.movimientos, datos.cuentas)
        val flujos = mapInvestmentCashFlows(escenario.movimientos, datos.cuentas)
        val saldos = datos.cuentas.map { cuenta ->
            AccountBalance(
                cuenta,
                BalanceCalculator.balance(
                    cuenta, datos.apuntes, datos.transferencias, escenario.fecha,
                    liquidez.entries, datos.saldosAnotados,
                ),
            )
        }
        val historia = HistoryCalculator.netWorthSeries(
            "EUR", datos.cuentas, datos.apuntes, datos.transferencias,
            listOf(
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30),
                LocalDate.of(2026, 11, 20), escenario.fecha,
            ),
            escenario.fecha, datos.saldosAnotados,
        )
        Aprobar.verificar(
            "movil_saldos_historial",
            mapOf(
                "fecha" to escenario.fecha,
                "saldos" to saldos.sortedBy { it.account.id }.map {
                    mapOf(
                        "cuenta_id" to it.account.id,
                        "archivada" to it.account.archived,
                        "moneda" to it.account.currency,
                        "saldo_minor" to it.balanceMinor,
                        "uso_app" to it.account.useInApp,
                    )
                },
                "historial_patrimonio" to historia.map { mapOf("fecha" to it.date, "total_minor" to it.totalMinor) },
                "liquidez_ignorada_por_divisa" to liquidez.ignoredForeignCurrencyIds.sorted(),
            ),
        )

        val patrimonio = NetWorthCalculator.compute("EUR", saldos)
        Aprobar.verificar(
            "movil_patrimonio",
            mapOf(
                "base" to patrimonio.baseCurrency,
                "efectivo_minor" to patrimonio.cashMinor,
                "por_tipo_minor" to patrimonio.cashByType.entries.associate { it.key.name to it.value },
                "divisas_excluidas" to patrimonio.excludedCurrencies.sorted(),
                "parcial" to patrimonio.isPartial,
            ),
        )

        val mes = StatsCalculator.totals(
            datos.apuntes, "EUR", StatsCalculator.monthRange(YearMonth.of(2026, 12)), escenario.fecha, datos.categorias,
        )
        val anio = StatsCalculator.totals(
            datos.apuntes, "EUR", LocalDate.of(2026, 1, 1)..escenario.fecha, escenario.fecha, datos.categorias,
        )
        Aprobar.verificar(
            "movil_estadisticas",
            mapOf(
                "mes" to totales(mes),
                "anio" to totales(anio),
                "gasto_mes_por_categoria" to StatsCalculator.expenseByCategory(
                    datos.apuntes, datos.categorias, "EUR", StatsCalculator.monthRange(YearMonth.of(2026, 12)),
                    escenario.fecha,
                ).map { mapOf("categoria_id" to it.categoryId, "importe_minor" to it.amountMinor) },
            ),
        )

        val movimientosPresupuesto = BudgetCalculator.prepareTransactions(datos.apuntes, datos.cuentas, flujos, datos.categorias)
        val presupuestos = datos.presupuestos.map {
            val estado = BudgetCalculator.status(it, movimientosPresupuesto, datos.categorias, escenario.fecha, escenario.fecha)
            mapOf(
                "id" to it.id, "nombre" to it.name, "gastado_minor" to estado.spentMinor,
                "restante_minor" to estado.remainingMinor, "porcentaje" to estado.percentage,
                "nivel" to estado.level, "aplica" to estado.applies,
                "desde" to estado.range.start, "hasta" to estado.range.endInclusive,
                "categorias" to it.categoryRules.map { rule ->
                    mapOf("id" to rule.categoryId, "incluye_subcategorias" to rule.includeSubcategories)
                },
            )
        }
        Aprobar.verificar("movil_presupuestos", presupuestos)
        Aprobar.verificar(
            "movil_redondeo_pendiente",
            datos.cuentas.filter { it.roundUpMultiplier > 0 }.map {
                mapOf(
                    "cuenta_id" to it.id, "multiplicador" to it.roundUpMultiplier,
                    "ultimo_estimado_minor" to it.roundUpLastEstimatedMinor,
                    "ultimo_real_minor" to it.roundUpLastRealMinor,
                    "pendiente_calculable_minor" to 0,
                )
            },
        )

        val cartera = resumenWeb()
        Aprobar.verificar(
            "movil_cartera",
            mapOf(
                "generado" to cartera.generated,
                "moneda" to cartera.currency,
                "total" to mapOf(
                    "valor_minor" to cartera.total.valueMinor,
                    "aportado_minor" to cartera.total.contributedMinor,
                    "ganancia_minor" to cartera.total.gainMinor,
                    "rentabilidad" to cartera.total.returnRate,
                    "tir" to cartera.total.irr,
                    "realizado_minor" to cartera.total.realizedMinor,
                ),
                "clases" to cartera.classes.map {
                    mapOf("clase" to it.name, "valor_minor" to it.valueMinor, "peso" to it.weight)
                },
                "productos" to cartera.products.map {
                    mapOf(
                        "id" to it.id, "valor_minor" to it.valueMinor,
                        "aportado_minor" to it.contributedMinor, "ganancia_minor" to it.gainMinor,
                        "rentabilidad" to it.returnRate, "tir" to it.irr,
                        "unidades" to it.units, "precio_minor" to it.priceMinor, "peso" to it.weight,
                    )
                },
                "avisos" to cartera.warnings,
                "historial_puntos" to cartera.history?.size,
                "historial_ultimo" to cartera.history?.lastOrNull()?.let {
                    mapOf("fecha" to it.date, "inversion_minor" to it.investmentMinor)
                },
            ),
        )

        val inicio = buildHomeState(
            baseCurrency = "EUR", accounts = datos.cuentas, transactions = datos.apuntes,
            transfers = datos.transferencias, categories = datos.categorias, budgets = datos.presupuestos,
            today = escenario.fecha, period = Period.ANIO, liquidityMovements = liquidez.entries,
            investmentCashFlows = flujos, portfolioSummary = cartera, accountBalanceRecords = datos.saldosAnotados,
        )
        Aprobar.verificar(
            "movil_inicio",
            mapOf(
                "cuentas" to inicio.accountCount,
                "patrimonio_mostrado_minor" to inicio.displayedNetWorthMinor,
                "liquidez_mostrada_minor" to inicio.displayedCashMinor,
                "ingresos_mes_minor" to inicio.monthTotals.incomeMinor,
                "gastos_mes_minor" to inicio.monthTotals.expenseMinor,
                "tasa_ahorro" to inicio.savingRatePercent,
                "presupuesto_restante_minor" to inicio.budgetRemaining?.remainingMinor,
                "invertido_mes_minor" to inicio.investedThisMonthMinor,
                "retirado_mes_minor" to inicio.withdrawnThisMonthMinor,
                "rendimientos_mes_minor" to inicio.returnsThisMonthMinor,
                "invertido_periodo_minor" to inicio.investedInPeriodMinor,
                "retirado_periodo_minor" to inicio.withdrawnInPeriodMinor,
                "rendimientos_periodo_minor" to inicio.returnsInPeriodMinor,
                "redondeo_pendiente_minor" to inicio.roundUpPendingMinor,
                "colchon" to inicio.liquidityCushion?.let {
                    mapOf(
                        "liquidez_minor" to it.liquidCashMinor,
                        "gasto_vida_medio_minor" to it.averageLivingExpenseMinor,
                        "gasto_total_medio_minor" to it.averageTotalExpenseMinor,
                        "meses_sin_invertir" to it.coveredMonthsWithoutInvesting,
                        "meses_invirtiendo" to it.coveredMonthsContinuingInvesting,
                    )
                },
                "inversiones" to inicio.investments?.let {
                    mapOf("valor_minor" to it.valueMinor, "ganancia_minor" to it.gainMinor, "tir" to it.irr)
                },
            ),
        )
        Aprobar.verificar(
            "movil_comparables",
            mapOf(
                "dividendos_mes" to flujos.filter {
                    it.kind.name == "DIVIDENDO" && YearMonth.from(it.date) == YearMonth.of(2026, 12)
                }.sumOf { it.amountMinor },
                "fondo_emergencia" to null,
                "inversiones_aportado" to cartera.total.contributedMinor,
                "inversiones_ganancia" to cartera.total.gainMinor,
                "inversiones_valor" to cartera.total.valueMinor,
                "invertido_mes" to InvestmentStats.breakdownMinor(
                    flujos, StatsCalculator.monthRange(YearMonth.of(2026, 12)), datos.cuentas.mapTo(hashSetOf()) { it.id },
                ).investedMinor,
                "liquidez" to inicio.displayedCashMinor,
                "patrimonio_total" to inicio.displayedNetWorthMinor,
                "saldo_por_cuenta" to saldos.filter { !it.account.archived }.associate {
                    it.account.id to it.balanceMinor
                },
            ),
        )
    }

    @Test
    fun `aprueba importacion copia y filas de sincronizacion`() = runTest {
        val tabla = CsvParser.parse(CSV_TRADE_REPUBLIC.trimIndent())
        val previa = TradeRepublicCsvAdapter().parse(tabla)
        val plan = TradeRepublicImportPlanner.plan(
            previa,
            TradeRepublicPlanningContext(
                accountId = escenario.cuentas.first().id,
                accountCurrency = "EUR",
                existingRecordIds = emptySet(),
                now = RELOJ_FIJO,
                products = escenario.productos,
                hasSyncSession = true,
            ),
        )
        Aprobar.verificar(
            "movil_importacion_trade_republic",
            mapOf(
                "crear" to plan.toCreate, "ya_importadas" to plan.alreadyImported,
                "revisar" to plan.toReview, "ignoradas" to plan.ignored,
                "entradas_minor" to plan.incomingMinor, "salidas_minor" to plan.outgoingMinor,
                "incidencias" to plan.issues.map { mapOf("linea" to it.lineNumber, "mensaje" to it.message) },
                "filas" to plan.rows.map { fila ->
                    mapOf(
                        "id" to fila.source.externalId, "estado" to fila.status, "motivo" to fila.reason,
                        "efecto_caja_minor" to fila.cashEffectMinor,
                        "registro" to when (val registro = fila.record) {
                            is ImportRecord.Movement -> mapOf(
                                "tipo" to "apunte", "id" to registro.id,
                                "movimiento_tipo" to registro.value.type, "importe_minor" to registro.value.amountMinor,
                                "categoria_id" to registro.value.categoryId,
                            )
                            is ImportRecord.InvestmentDividend -> mapOf(
                                "tipo" to "dividendo", "id" to registro.id,
                                "producto_id" to registro.productId, "neto_minor" to registro.netMinor,
                                "retencion_minor" to registro.withholdingMinor,
                            )
                            null -> null
                        },
                    )
                },
            ),
        )

        val copia = BackupRepository(db, settingsRule.repository, "aprobacion", clock = { RELOJ_FIJO }).export()
        val copiaJson = JSONObject(BackupJson().encode(copia).toString(Charsets.UTF_8))
        Aprobar.verificar("movil_copia_seguridad", copiaJson)

        settingsRule.repository.setSyncAccountHistorySupported(true)
        settingsRule.repository.setSyncAccountShareSupported(true)
        val sync = SyncRepository(
            db, settingsRule.repository, ledger,
            authFactory = { _, _ -> error("La aprobación no usa red") },
            clock = { RELOJ_FIJO }, today = { escenario.fecha },
        )
        sync.publishAccounts()
        sync.publishAccountBalances()
        val outbox = db.syncDao().observeOutbox().first()
        Aprobar.verificar(
            "movil_filas_supabase",
            outbox.map {
                mapOf(
                    "tabla" to it.tabla, "fila_id" to it.filaId,
                    "json" to JSONObject(it.json), "intentos" to it.intentos, "creado_en" to it.creadoAt,
                )
            },
        )
    }

    private suspend fun datosDominio(): DatosDominio = DatosDominio(
        cuentas = ledger.accounts.first(),
        saldosAnotados = ledger.accountBalances.first(),
        categorias = ledger.categories.first(),
        apuntes = ledger.transactions.first(),
        transferencias = ledger.transfers.first(),
        presupuestos = ledger.budgets.first(),
    )

    private fun resumenWeb(): PortfolioSummary = when (val result = PortfolioSummaryParser.parse(escenario.resumenWeb)) {
        is PortfolioSummaryResult.Success -> result.summary
        is PortfolioSummaryResult.Error -> error(result.message)
    }

    private fun totales(value: com.mipatrimonio.app.domain.calc.PeriodTotals) = mapOf(
        "ingresos_minor" to value.incomeMinor,
        "gastos_minor" to value.expenseMinor,
        "balance_minor" to value.balanceMinor,
        "excluidos" to value.excludedCount,
    )

    private data class DatosDominio(
        val cuentas: List<Account>,
        val saldosAnotados: List<AccountBalanceRecord>,
        val categorias: List<Category>,
        val apuntes: List<Transaction>,
        val transferencias: List<Transfer>,
        val presupuestos: List<Budget>,
    )

    private companion object {
        const val RELOJ_FIJO = 1_765_785_600_000L
        const val CSV_TRADE_REPUBLIC = """
            transaction_id,date,category,amount,type,currency,description,counterparty_name,symbol,name,fee,tax
            tr-tarjeta,2026-12-10,CASH,-23.45,CARD_TRANSACTION,EUR,Cena inventada,Comercio Inventado,,,,
            tr-interes,2026-12-11,CASH,1.50,INTEREST_PAYMENT,EUR,Interés inventado,Trade Republic,,,,
            tr-dividendo,2026-12-12,CASH,10.00,DIVIDEND,EUR,Dividendo inventado,,US0000000001,Acción Exterior Inventada,0,-1.90
            tr-inversion,2026-12-13,TRADING,-50.00,BUY,EUR,Compra inventada,,US0000000001,Acción Exterior Inventada,0,0
        """
    }
}
