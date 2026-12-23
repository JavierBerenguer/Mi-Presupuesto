package com.mipatrimonio.app.domain

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.InvestmentStats
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.math.BigDecimal
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BudgetCrossVersionTest {
    @Test
    fun casosCompartidosUsanLaListaReal() {
        val casos = JSONArray(javaClass.classLoader!!.getResource("casos_presupuestos.json")!!.readText(Charsets.UTF_8))
        for (index in 0 until casos.length()) {
            val caso = casos.getJSONObject(index)
            val nombre = caso.getString("nombre")
            val hoy = LocalDate.parse(caso.getString("hoy"))
            val mes = LocalDate.parse(caso.getString("mes") + "-01")
            val cuentas = accounts(caso.getJSONArray("cuentas_app"))
            val categorias = categories(caso.getJSONArray("categorias"))
            val movimientos = movements(caso.getJSONArray("movimientos"))
            val transactions = AccountShare.weightedTransactions(
                transactions(caso.getJSONArray("apuntes"), cuentas) +
                    InvestmentStats.statTransactions(mapInvestmentCashFlows(movimientos, cuentas), categorias),
                cuentas,
            )
            val budgets = budgets(caso, caso.getJSONArray("presupuestos"))
            val statuses = budgets.filterNot(Budget::archived)
                .map { BudgetCalculator.status(it, transactions, categorias, mes, hoy) }
                .filter { it.applies }
            val expected = caso.getJSONArray("esperado")
            assertEquals(nombre, expected.length(), statuses.size)
            statuses.forEachIndexed { at, status ->
                val row = expected.getJSONObject(at)
                assertEquals(nombre, row.getString("id"), status.budget.id)
                assertEquals(nombre, row.getString("desde"), status.range.start.toString())
                assertEquals(nombre, row.getString("hasta"), status.range.endInclusive.toString())
                assertEquals(nombre, minor(row.getString("gastado")), status.spentMinor)
                assertEquals(nombre, minor(row.getString("restante")), status.remainingMinor)
                assertEquals(nombre, row.getInt("porcentaje"), status.percentage)
                assertEquals(nombre, row.getString("nivel"), status.level.name)
                assertEquals(nombre, row.getInt("excluidos"), status.excludedCount)
            }
        }
    }

    @Test
    fun ventanasAncladasEHistorial() {
        val casos = JSONArray(javaClass.classLoader!!.getResource("casos_presupuestos.json")!!.readText(Charsets.UTF_8))
        val caso = casos.getJSONObject(0)
        val budget = budgets(caso, caso.getJSONArray("presupuestos")).first()
        val marzo = BudgetCalculator.windowFor(budget, LocalDate.parse("2026-03-01"))!!
        assertEquals(LocalDate.parse("2026-02-28"), marzo.start)
        assertEquals(LocalDate.parse("2026-03-30"), marzo.endInclusive)
        assertEquals(listOf("2026-03-31", "2026-02-28"),
            BudgetCalculator.recentWindows(budget, LocalDate.parse("2026-03-31"), 2).map { it.start.toString() })
        val anual = budgets(casos.getJSONObject(2), casos.getJSONObject(2).getJSONArray("presupuestos")).single()
        assertEquals(LocalDate.parse("2025-02-28"),
            BudgetCalculator.windowFor(anual, LocalDate.parse("2025-03-01"))!!.start)
    }

    private fun minor(value: String) = BigDecimal(value).movePointRight(2).longValueExact()
    private fun JSONObject.textOrNull(key: String) = if (!has(key) || isNull(key)) null else getString(key)
    private fun JSONArray.rows() = (0 until length()).map { getJSONObject(it) }.filter { it.textOrNull("deleted_at") == null }

    private fun accounts(rows: JSONArray) = rows.rows().map { row ->
        Account(row.getString("id"), row.getString("nombre"), AccountType.OTRA, row.getString("moneda"),
            0L, row.optBoolean("archivada", false), 0L,
            shareBasisPoints = row.optInt("parte_patrimonio", 10_000))
    }

    private fun categories(rows: JSONArray) = rows.rows().map { row ->
        Category(row.getString("id"), row.getString("nombre"), row.textOrNull("padre_id"),
            0L, false, investmentKind = row.textOrNull("tipo_inversion")?.let(InvestmentKind::valueOf))
    }

    private fun budgets(caso: JSONObject, rows: JSONArray): List<Budget> {
        val rules = caso.getJSONArray("presupuesto_categorias").rows()
        return rows.rows().map { row ->
            Budget(row.getString("id"), row.getString("nombre"), minor(row.getString("limite")),
                row.getString("moneda"), BudgetPeriod.valueOf(row.getString("periodo")),
                LocalDate.parse(row.getString("fecha_inicio")), row.textOrNull("fecha_fin")?.let(LocalDate::parse),
                row.getInt("umbral_alerta_porcentaje"),
                rules.filter { it.getString("presupuesto_id") == row.getString("id") }.map {
                    BudgetCategoryRule(it.getString("categoria_id"), it.optBoolean("incluye_subcategorias"))
                }, row.optBoolean("archivado", false))
        }
    }

    private fun transactions(rows: JSONArray, accounts: List<Account>): List<Transaction> {
        val currencyById = accounts.associate { it.id to it.currency }
        return rows.rows().map { row ->
            val accountId = row.getString("cuenta_id")
            Transaction(row.getString("id"), TransactionType.valueOf(row.getString("tipo")),
                minor(row.getString("importe")), row.optString("moneda", currencyById[accountId] ?: "EUR"),
                LocalDate.parse(row.getString("fecha")), accountId, row.textOrNull("categoria_id"),
                "", "", "", TransactionSource.MANUAL, 0L, 0L, row.textOrNull("grupo_padre_id"))
        }
    }

    private fun movements(rows: JSONArray) = rows.rows().map { row ->
        SyncMovimientoEntity(row.getString("id"), "perfil", "producto", LocalDate.parse(row.getString("fecha")).toEpochDay(),
            row.getString("tipo"), "0", minor(row.getString("importe")), null,
            row.textOrNull("cuenta_id")?.let(SyncRepository::accountIdToRemoteId),
            "escritorio", null, null, "1970-01-01T00:00:00Z")
    }
}
