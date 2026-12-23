package com.mipatrimonio.app.domain

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.calc.InvestmentStats
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.ui.home.savingRate
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatsCrossVersionTest {
    @Test
    fun `los casos compartidos usan los calculos reales`() {
        val casos = JSONArray(javaClass.classLoader!!.getResource("casos_estadisticas.json")!!.readText(Charsets.UTF_8))
        for (index in 0 until casos.length()) {
            val caso = casos.getJSONObject(index)
            val nombre = caso.getString("nombre")
            val hoy = LocalDate.parse(caso.getString("hoy"))
            val mes = YearMonth.parse(caso.getString("mes"))
            val cuentas = accounts(caso.getJSONArray("cuentas_app"))
            val categorias = categories(caso.getJSONArray("categorias"))
            val flows = mapInvestmentCashFlows(movements(caso.getJSONArray("movimientos")), cuentas)
            val weighted = AccountShare.weightedTransactions(
                transactions(caso.getJSONArray("apuntes"), cuentas) + InvestmentStats.statTransactions(flows, categorias),
                cuentas,
            )
            val totals = StatsCalculator.totals(weighted, "EUR", StatsCalculator.monthRange(mes), hoy, categorias)
            val expected = caso.getJSONObject("esperado")
            assertEquals(nombre, minor(expected.getString("ingresos")), totals.incomeMinor)
            assertEquals(nombre, minor(expected.getString("gastos")), totals.expenseMinor)
            assertEquals(nombre, minor(expected.getString("ahorro")), totals.balanceMinor)
            assertEquals(nombre, expected.getInt("excluidos"), totals.excludedCount)
            assertEquals(nombre, expected.textOrNull("tasa_ahorro")?.let(::BigDecimal), savingRate(totals))
            val spending = StatsCalculator.expenseByCategory(weighted, categorias, "EUR", StatsCalculator.monthRange(mes), hoy)
            val expectedSpending = expected.getJSONArray("por_categoria")
            assertEquals(nombre, expectedSpending.length(), spending.size)
            spending.forEachIndexed { at, category ->
                val row = expectedSpending.getJSONObject(at)
                assertEquals(nombre, row.textOrNull("id"), category.categoryId)
                assertEquals(nombre, minor(row.getString("importe")), category.amountMinor)
            }
            val included = cuentas.filter { !it.archived && it.useInApp && it.currency == "EUR" }.mapTo(hashSetOf(), Account::id)
            val investments = InvestmentStats.breakdownMinor(flows, StatsCalculator.monthRange(mes), included)
            assertEquals(nombre, minor(expected.getString("invertido")), investments.investedMinor)
            assertEquals(nombre, minor(expected.getString("retirado")), investments.withdrawnMinor)
            val dividendIds = flows.filter { it.kind == InvestmentKind.DIVIDENDO }.mapTo(hashSetOf()) { "inversion:${it.id}" }
            val returns = StatsCalculator.totals(
                weighted.filter { it.id in dividendIds }, "EUR", StatsCalculator.monthRange(mes), hoy, categorias,
            ).incomeMinor
            assertEquals(nombre, minor(expected.getString("rendimientos")), returns)
            val series = StatsCalculator.monthlySeries(weighted, "EUR", mes, caso.getInt("meses"), hoy, categorias)
            val expectedSeries = expected.getJSONArray("serie")
            assertEquals(nombre, expectedSeries.length(), series.size)
            series.forEachIndexed { at, month ->
                val row = expectedSeries.getJSONObject(at)
                assertEquals(nombre, row.getString("mes"), month.month.toString())
                assertEquals(nombre, minor(row.getString("ingresos")), month.incomeMinor)
                assertEquals(nombre, minor(row.getString("gastos")), month.expenseMinor)
            }
        }
    }

    private fun minor(value: String) = BigDecimal(value).movePointRight(2).longValueExact()
    private fun JSONObject.textOrNull(key: String) = if (isNull(key) || !has(key)) null else getString(key)
    private fun JSONArray.rows() = (0 until length()).map { getJSONObject(it) }.filter { it.textOrNull("deleted_at") == null }

    private fun accounts(rows: JSONArray) = rows.rows().map { row ->
        Account(row.getString("id"), row.getString("nombre"), AccountType.OTRA, row.getString("moneda"),
            0L, row.optBoolean("archivada", false), 0L, useInApp = row.optBoolean("uso_app", true),
            shareBasisPoints = row.optInt("parte_patrimonio", 10_000))
    }

    private fun categories(rows: JSONArray) = rows.rows().map { row ->
        Category(row.getString("id"), row.getString("nombre"), row.textOrNull("padre_id"),
            row.optLong("color_argb", 0L), row.optBoolean("archivada", false),
            row.textOrNull("icono"), row.textOrNull("tipo_inversion")?.let { InvestmentKind.valueOf(it) })
    }

    private fun transactions(rows: JSONArray, accounts: List<Account>): List<Transaction> {
        val currencyById = accounts.associate { it.id to it.currency }
        return rows.rows().map { row ->
            val accountId = row.getString("cuenta_id")
            val currency = row.optString("moneda", currencyById[accountId] ?: "EUR")
            Transaction(row.getString("id"), TransactionType.valueOf(row.getString("tipo")),
                minor(row.getString("importe")), currency, LocalDate.parse(row.getString("fecha")),
                accountId, row.textOrNull("categoria_id"), row.optString("descripcion", ""),
                row.optString("comercio", ""), row.optString("notas", ""),
                TransactionSource.valueOf(row.optString("origen", "MANUAL")), 0L, 0L,
                row.textOrNull("grupo_padre_id"))
        }
    }

    private fun movements(rows: JSONArray) = rows.rows().map { row ->
        SyncMovimientoEntity(row.getString("id"), "perfil", "producto", LocalDate.parse(row.getString("fecha")).toEpochDay(),
            row.getString("tipo"), "0", minor(row.getString("importe")), null,
            row.textOrNull("cuenta_id")?.let { SyncRepository.accountIdToRemoteId(it) },
            row.optString("origen", "escritorio"), row.textOrNull("nota"), null, "1970-01-01T00:00:00Z")
    }
}
