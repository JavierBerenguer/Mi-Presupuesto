package com.mipatrimonio.app.data.importer

import com.mipatrimonio.app.domain.model.MoneyMath
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.math.BigDecimal
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class NeverlessPlanTest {
    private val data = JSONObject(
        requireNotNull(javaClass.getResourceAsStream("/casos_neverless.json")).bufferedReader().use { it.readText() },
    )
    private val table = CsvParser.parse(data.getString("csv"))
    private val expected = data.getJSONObject("expected")
    private val products = data.rows("products")
    private val account = data.getString("account")
    private val rates = data.getJSONObject("rates").let { values ->
        values.keys().asSequence().associate { LocalDate.parse(it) to values.getString(it).toBigDecimal() }
    }
    private val balances = data.rows("balances").associate { it.date() to it.minor("saldo") }

    private fun JSONObject.rows(key: String) = getJSONArray(key).let { array ->
        List(array.length()) { array.getJSONObject(it) }
    }

    private fun JSONObject.date() = LocalDate.parse(getString("fecha"))
    private fun JSONObject.minor(field: String) = MoneyMath.toMinor(getString(field).toBigDecimal(), "EUR")

    private fun plan(
        existing: List<JSONObject> = emptyList(),
        source: CsvTable = table,
        recorded: Map<LocalDate, Long> = balances,
    ) = NeverlessPlanner.plan(source, account, products, existing, recorded, rates)

    @Test
    fun matchesWebPlanAndAppliedMovements() {
        val result = plan()
        val operations = expected.rows("operations")
        assertEquals(operations.size, result.operations.size)
        operations.zip(result.operations).forEach { (row, op) ->
            assertEquals(row.getString("neverlessId"), op.neverlessId)
            assertEquals(row.getString("producto"), op.productId)
            assertEquals(row.getString("tipo"), op.type)
            assertEquals(row.getString("cuenta_id"), op.accountId)
            assertEquals(row.date(), op.date)
            assertEquals(0, row.getString("unidades").toBigDecimal().compareTo(op.units))
            assertEquals(row.minor("importe"), op.amountMinor)
            assertEquals(if (row.has("comision")) row.minor("comision") else null, op.feeMinor)
            assertEquals(row.optString("nota"), op.note.orEmpty())
        }
        assertEquals(expected.getInt("repetidos"), result.duplicates)
        assertEquals(expected.getInt("cambiados"), result.changed)
        assertEquals(expected.rows("saldosNeverless").associate { it.date() to it.minor("saldo") }, result.balances)
        assertEquals(expected.rows("saldosNeverlessDistintos").size, result.changedBalances)
        assertEquals(1, result.existingBalances)
        val units = expected.getJSONObject("unidadesNeverless")
        assertEquals(units.keys().asSequence().toSet(), result.units.keys)
        result.units.forEach { (asset, n) -> assertEquals(0, units.getString(asset).toBigDecimal().compareTo(n)) }
        val errors = result.warnings.filter {
            it.kind in setOf(NeverlessIssue.INVALID_ROW, NeverlessIssue.MISSING_RATE, NeverlessIssue.INVALID_AMOUNT)
        }
        assertEquals(expected.rows("errores").map { it.getInt("fila") }.distinct(), errors.map { it.line }.distinct().sorted())
        assertEquals(NeverlessIssue.MISSING_RATE, errors.first { it.line == 10 }.kind)
        assertEquals(NeverlessIssue.INVALID_AMOUNT, errors.first { it.line == 9 }.kind)
        val notices = result.warnings - errors.toSet()
        assertEquals(expected.getJSONArray("avisos").length(), notices.size)
        assertEquals(listOf(NeverlessIssue.NETWORK, NeverlessIssue.UNKNOWN, NeverlessIssue.NEGATIVE_BALANCE),
            notices.map { it.kind })
        assertEquals(BigDecimal("0.03"), notices.first().amount)
        assertEquals("Other", notices[1].type)
        assertEquals(BigDecimal("-1130.75"), notices.last().amount)
    }

    private fun webRows() = expected.rows("operations").map {
        it.put("producto_id", it.getString("producto"))
            .put("extra", JSONObject().put("neverlessId", it.getString("neverlessId")).put("origen", "neverless"))
    }

    @Test
    fun repeatAfterWebImportOrPartialUploadLeavesExistingDataAlone() {
        val rows = webRows()
        val initial = plan()
        val repeat = plan(rows, recorded = balances + initial.balances)
        assertTrue(repeat.operations.isEmpty())
        assertTrue(repeat.balances.isEmpty())
        assertEquals(rows.size, repeat.duplicates)
        assertEquals(0, repeat.changed)
        assertEquals(initial.operations.drop(5), plan(rows.take(5)).operations)
        rows.first().put("nota", "Corregida")
        assertEquals(1, plan(rows).changed)
        rows.first().put("deleted_at", "2024-05-01")
        assertEquals(initial.operations.take(1), plan(rows).operations)
        rows.last().put("extra", JSONObject.NULL)
        assertEquals(2, plan(rows).operations.size)
    }

    @Test
    fun deletedProductCanBeAddedLater() {
        products.first().put("deleted_at", "2024-05-01")
        val partial = plan()
        assertEquals(setOf("BTC-EUR"), partial.missingProducts)
        assertTrue(partial.operations.all { it.productId == "eth" })
        products.first().remove("deleted_at")
        val rest = plan(webRows().filter { it.getString("producto_id") == "eth" })
        assertEquals(listOf("c", "e"), rest.operations.map { it.neverlessId })
    }

    @Test
    fun sameIdAndTypeAreUniqueWithinOneFile() {
        val repeated = table.copy(rows = table.rows + table.rows.first { it["ID"] == "g" })
        val result = plan(source = repeated)
        assertEquals(plan().operations, result.operations)
        assertEquals(2, result.duplicates)
        assertEquals(0, result.changed)
    }

    @Test
    fun saleNeedsSufficientHoldings() {
        val sale = table.copy(rows = table.rows.filter { it["ID"] == "e" })
        val result = plan(source = sale)
        assertTrue(result.operations.isEmpty())
        assertEquals(NeverlessIssue.INSUFFICIENT_UNITS, result.warnings.single().kind)
        val transfer = JSONObject().put("tipo", "traspaso").put("fecha", "2024-01-31")
            .put("destino_id", "btc").put("unidades_destino", "0.00499")
        assertEquals(BigDecimal("0.00499000"), plan(listOf(transfer), sale).operations.single().units)
    }
}
