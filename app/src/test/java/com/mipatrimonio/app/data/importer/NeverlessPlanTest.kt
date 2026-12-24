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

// Para regenerar casos_neverless.json, usa el CSV, la cuenta, los productos, los cambios y los saldos ficticios del archivo.
// En app/importar.py ejecuta preparar_neverless, aplicar y anotar_saldos_neverless y guarda el plan y las operaciones en expected.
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
    ) = NeverlessPlanner.plan(
        source, account, products.mapNotNull { it.neverlessProduct() }, existing.mapNotNull { it.neverlessMovement() },
        recorded, rates, LocalDate.of(2024, 3, 1),
    )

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
            assertEquals(if (row.isNull("nota")) null else row.getString("nota"), op.note)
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
            it.kind in setOf(NeverlessIssue.INVALID_DATE, NeverlessIssue.MISSING_RATE, NeverlessIssue.INVALID_AMOUNT)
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

    private fun JSONObject.remoteRow() = put("perfil_id", "perfil").put("origen", "importacion")
        .put("updated_at", "2024-03-01T10:00:00Z")

    private fun webRows() = expected.rows("operations").map {
        it.remoteRow().put("id", it.getString("neverlessId") + it.getString("tipo")).put("producto_id", it.getString("producto"))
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
        rows.first { it.getString("neverlessId") == "c" }.put("comision", 0).put("nota", "")
        assertEquals(0, plan(rows).changed)
        assertEquals(initial.operations.drop(5), plan(rows.take(5)).operations)
        rows.first().put("nota", "Corregida")
        assertEquals(1, plan(rows).changed)
        rows.first().put("deleted_at", "2024-05-01")
        assertEquals(initial.operations.take(1), plan(rows).operations)
        rows.last().put("extra", JSONObject.NULL)
        assertEquals(2, plan(rows).operations.size)
    }

    @Test
    fun malformedNumbersExcludeTheWholeRowFromOperationsBalancesAndUnits() {
        val trade = table.rows.single { it["ID"] == "c" }
        val withoutTrade = plan(source = table.copy(rows = table.rows - trade))
        for (field in listOf("Amount received", "Amount sent", "Fee")) {
            val invalid = trade.copy(values = trade.values + (field to "0,5"))
            val source = table.copy(rows = table.rows.map { if (it == trade) invalid else it })

            val result = plan(source = source)

            assertEquals(field, withoutTrade.operations, result.operations)
            assertEquals(field, emptyMap<LocalDate, Long>(), result.balances)
            assertEquals(field, withoutTrade.units, result.units)
            assertEquals(field, NeverlessIssue.INVALID_NUMBER, result.warnings.single { it.line == trade.lineNumber }.kind)
        }
        // El precio en dólares solo hace falta en los intereses.
        val withoutPrice = trade.copy(values = trade.values + ("USD price of asset received" to "N/A"))
        val priced = plan(source = table.copy(rows = table.rows.map { if (it == trade) withoutPrice else it }))
        assertEquals(plan(source = table).operations, priced.operations)
        assertEquals(plan(source = table).balances, priced.balances)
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
        val original = table.rows.first { it["ID"] == "g" }
        val second = original.copy(lineNumber = 15, values = original.values + ("Date" to "2024-02-02"))
        val repeated = table.copy(rows = table.rows + second)
        val result = plan(source = repeated)
        assertEquals(plan().operations, result.operations)
        assertEquals(0, result.duplicates)
        assertEquals(plan().units.getValue("ETH") + BigDecimal("0.02"), result.units.getValue("ETH"))
        assertEquals(15, result.warnings.single { it.kind == NeverlessIssue.REPEATED_ROW }.line)
        assertEquals(0, result.changed)
    }

    @Test
    fun repeatedPurchaseStillCountsTowardsStatementTotalsAndLastDate() {
        val result = plan(source = statement(
            "d,2024-01-01,Deposit,EUR,100",
            "x,2024-01-02,Trade,BTC,2,EUR,40",
            "x,2024-01-03,Trade,BTC,1,EUR,30",
        ))
        assertEquals(4000L, result.operations.single().amountMinor)
        assertEquals(NeverlessIssue.REPEATED_ROW, result.warnings.single().kind)
        assertEquals(mapOf(LocalDate.of(2024, 1, 3) to 3000L), result.balances)
        assertEquals(BigDecimal("3"), result.units.getValue("BTC"))
    }

    @Test
    fun interestWithAnEarlierPurchaseIdAddsNeitherPurchaseNorDividend() {
        val result = plan(source = statement(
            "d,2024-02-01,Deposit,EUR,100",
            "x,2024-02-01,Trade,ETH,2,EUR,40",
            "x,2024-02-01,Deposit,ETH,1,,,,,prime interest,2",
        ))
        assertEquals(4000L, result.operations.single().amountMinor)
        assertEquals(NeverlessIssue.REPEATED_ROW, result.warnings.single().kind)
        assertEquals(BigDecimal("3"), result.units.getValue("ETH"))
    }

    @Test
    fun saleNeedsSufficientHoldings() {
        val sale = table.copy(rows = table.rows.filter { it["ID"] == "e" })
        val result = plan(source = sale)
        assertTrue(result.operations.isEmpty())
        assertEquals(NeverlessIssue.INSUFFICIENT_UNITS, result.warnings.single().kind)
        val transfer = JSONObject().remoteRow().put("id", "transfer").put("tipo", "traspaso").put("fecha", "2024-01-31")
            .put("producto_id", "eth").put("unidades", "1").put("importe", "100")
            .put("destino_id", "btc").put("unidades_destino", "0.00499")
        assertEquals(BigDecimal("0.00499000"), plan(listOf(transfer), sale).operations.single().units)
    }

    private fun statement(vararg rows: String) = CsvParser.parse(
        (listOf(table.headers.joinToString(",")) + rows).joinToString("\n"),
    )

    @Test
    fun datesOutsideRangeDoNotChangeBalancesOrRequestRates() {
        val source = statement(
            "a,1949-12-31,Deposit,ETH,1,,,,,prime interest,2",
            "b,2024-03-02,Deposit,EUR,20",
            "c,1950-01-01,Deposit,EUR,5",
            "d,2024-03-01,Deposit,EUR,10",
        )
        val result = plan(source = source)
        assertEquals(listOf(2, 3), result.warnings.filter { it.kind == NeverlessIssue.INVALID_DATE }.map { it.line })
        assertEquals(listOf(500L, 1500L), result.balances.values.toList())
        assertTrue(NeverlessPlanner.interestDates(source, LocalDate.of(2024, 3, 1)).isEmpty())
    }

    @Test
    fun cashAcceptsOnlyDividendAndDebtRejectsBothInterestEntries() {
        val source = table.copy(rows = table.rows.filter { it["ID"] == "g" })
        products.last().put("tipo", "efectivo")
        assertEquals("dividendo", plan(source = source).operations.single().type)
        products.last().put("tipo", "deuda")
        val debt = plan(source = source)
        assertTrue(debt.operations.isEmpty())
        assertEquals(2, debt.warnings.count { it.kind == NeverlessIssue.INVALID_PRODUCT })
    }

    @Test
    fun saleUsesClosingAdjustmentEvenOnTheSameDay() {
        val source = statement(
            "a,2024-01-01,Trade,BTC,2,EUR,100",
            "b,2024-01-01,Trade,EUR,50,BTC,1",
        )
        val adjustment = JSONObject().remoteRow().put("id", "adj").put("tipo", "ajuste").put("fecha", "2024-01-01")
            .put("producto_id", "btc").put("unidades", "0").put("importe", "0")
        val result = plan(listOf(adjustment), source)
        assertEquals("a", result.operations.single().neverlessId)
        assertEquals(3, result.warnings.single { it.kind == NeverlessIssue.INSUFFICIENT_UNITS }.line)

        val sale = statement("c,2024-01-01,Trade,EUR,50,BTC,3")
        val withUnits = plan(listOf(adjustment.put("unidades", "5")), sale)
        assertEquals("c", withUnits.operations.single().neverlessId)
    }

    @Test
    fun invalidCommissionAndZeroUnitsAreReported() {
        val source = statement(
            "a,2024-01-01,Trade,BTC,1,EUR,0,EUR,2",
            "b,2024-01-01,Trade,BTC,1,EUR,20,BTC,1",
        )
        val result = plan(source = source)
        assertTrue(result.operations.isEmpty())
        assertEquals(2, result.warnings.single { it.kind == NeverlessIssue.INVALID_FEE }.line)
        assertEquals(3, result.warnings.single { it.kind == NeverlessIssue.INVALID_UNITS }.line)
    }

    @Test(expected = NumberFormatException::class)
    fun malformedRemoteUnitsAreNotTreatedAsZero() {
        plan(listOf(webRows().first().put("unidades", "ilegible")))
    }
}
