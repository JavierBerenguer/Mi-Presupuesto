package com.mipatrimonio.app.aprobacion

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupCrypto
import com.mipatrimonio.app.data.backup.BackupJson
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.AccountBalance
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.NetWorthCalculator
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Aprobación con datos reales, solo en local. Se omite si faltan las variables de entorno
 * APROBACION_REAL (carpeta de salida fuera de Git), APROBACION_COPIA (archivo .mipatrimonio)
 * y APROBACION_CLAVE. Descifra y restaura en memoria; nada descifrado se escribe en disco.
 * Fecha de referencia: APROBACION_FECHA (AAAA-MM-DD) o 2026-12-15.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatosRealesAprobacionTest {
    @get:Rule val settingsRule = SettingsStoreRule()

    @Test
    fun `aprueba los calculos con la copia real`() = runTest {
        val salida = System.getenv("APROBACION_REAL")
        val copia = System.getenv("APROBACION_COPIA")
        val clave = System.getenv("APROBACION_CLAVE")
        assumeTrue("Sin datos reales: APROBACION_REAL, APROBACION_COPIA y APROBACION_CLAVE", !salida.isNullOrBlank() && !copia.isNullOrBlank() && !clave.isNullOrBlank())
        val fecha = System.getenv("APROBACION_FECHA")?.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: LocalDate.of(2026, 12, 15)
        val carpeta = Paths.get(salida!!, "movil")

        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val datos = BackupJson().decode(BackupCrypto().decrypt(Files.readAllBytes(Paths.get(copia!!)), clave!!.toCharArray()))
            BackupRepository(db, settingsRule.repository, "aprobacion", clock = { 1_765_785_600_000L }).restore(datos)
            val ledger = LedgerRepository(db, clock = { 1_765_785_600_000L })
            val cuentas = ledger.accounts.first()
            val anotados = ledger.accountBalances.first()
            val categorias = ledger.categories.first()
            val apuntes = ledger.transactions.first()
            val transferencias = ledger.transfers.first()
            val presupuestos = ledger.budgets.first()
            val base = "EUR"

            val saldos = cuentas.map {
                AccountBalance(it, BalanceCalculator.balance(it, apuntes, transferencias, fecha, emptyList(), anotados))
            }
            Aprobar.verificar(
                "movil_real_saldos",
                saldos.sortedBy { it.account.id }.map {
                    mapOf("cuenta_id" to it.account.id, "moneda" to it.account.currency, "archivada" to it.account.archived, "saldo_minor" to it.balanceMinor)
                },
                carpeta,
            )
            val patrimonio = NetWorthCalculator.compute(base, saldos)
            Aprobar.verificar(
                "movil_real_patrimonio",
                mapOf(
                    "efectivo_minor" to patrimonio.cashMinor,
                    "por_tipo_minor" to patrimonio.cashByType.entries.associate { it.key.name to it.value },
                    "divisas_excluidas" to patrimonio.excludedCurrencies.sorted(),
                    "parcial" to patrimonio.isPartial,
                ),
                carpeta,
            )
            val mes = StatsCalculator.totals(apuntes, base, StatsCalculator.monthRange(YearMonth.from(fecha)), fecha, categorias)
            val anio = StatsCalculator.totals(apuntes, base, LocalDate.of(fecha.year, 1, 1)..fecha, fecha, categorias)
            Aprobar.verificar(
                "movil_real_estadisticas",
                mapOf(
                    "mes" to mapOf("ingresos_minor" to mes.incomeMinor, "gastos_minor" to mes.expenseMinor, "excluidos" to mes.excludedCount),
                    "anio" to mapOf("ingresos_minor" to anio.incomeMinor, "gastos_minor" to anio.expenseMinor, "excluidos" to anio.excludedCount),
                ),
                carpeta,
            )
            val ponderados = AccountShare.weightedTransactions(apuntes, cuentas)
            val serie = ponderados.map { YearMonth.from(it.date) }.distinct().sorted().map { periodo ->
                val rango = StatsCalculator.monthRange(periodo)
                val totales = StatsCalculator.totals(ponderados, base, rango, fecha, categorias)
                mapOf(
                    "mes" to periodo.toString(),
                    "ingresos_minor" to totales.incomeMinor,
                    "gastos_minor" to totales.expenseMinor,
                    "por_categoria" to StatsCalculator.expenseByCategory(ponderados, categorias, base, rango, fecha).map {
                        mapOf("id" to it.categoryId, "importe_minor" to it.amountMinor)
                    },
                )
            }
            Aprobar.verificar("movil_real_serie_mensual", serie, carpeta)
            val movimientosPresupuesto = BudgetCalculator.prepareTransactions(apuntes, cuentas, emptyList(), categorias)
            Aprobar.verificar(
                "movil_real_presupuestos",
                presupuestos.sortedBy { it.id }.map {
                    val estado = BudgetCalculator.status(it, movimientosPresupuesto, categorias, fecha, fecha)
                    mapOf("id" to it.id, "gastado_minor" to estado.spentMinor, "restante_minor" to estado.remainingMinor, "nivel" to estado.level)
                },
                carpeta,
            )
            Aprobar.verificar(
                "movil_real_contenido_copia",
                mapOf(
                    "cuentas" to datos.accounts.size, "categorias" to datos.categories.size,
                    "apuntes" to datos.transactions.size, "transferencias" to datos.transfers.size,
                    "presupuestos" to datos.budgets.size, "recurrentes" to datos.recurringRules.size,
                ),
                carpeta,
            )
        } finally {
            db.close()
        }
    }
}
