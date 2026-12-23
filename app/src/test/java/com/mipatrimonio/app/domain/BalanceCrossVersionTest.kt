package com.mipatrimonio.app.domain

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapLiquidityMovements
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import java.math.BigDecimal
import java.time.LocalDate
import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BalanceCrossVersionTest {
    @Test
    fun `los casos de saldo coinciden con la regla real del movil`() {
        val casos = JSONArray(javaClass.classLoader!!.getResource("casos_saldo.json")!!.readText())
        for (index in 0 until casos.length()) {
            val caso = casos.getJSONObject(index)
            val cuentaJson = caso.getJSONObject("cuenta")
            val cuenta = Account(
                id = cuentaJson.getString("id"), name = caso.getString("nombre"), type = AccountType.OTRA,
                currency = cuentaJson.getString("moneda"),
                initialBalanceMinor = minor(cuentaJson.getString("saldo_inicial")),
                archived = false, createdAt = 0L, useInApp = cuentaJson.getBoolean("uso_app"),
            )
            val cuentas = listOf(cuenta)
            val movimientos = movimientos(caso.getJSONArray("movimientos"), cuenta)
            val saldo = BalanceCalculator.balance(
                cuenta,
                transactions(caso.getJSONArray("apuntes"), cuenta),
                transfers(caso.getJSONArray("transferencias"), cuenta),
                LocalDate.parse(caso.getString("hoy")),
                mapLiquidityMovements(movimientos, cuentas).entries,
                balances(caso.getJSONArray("saldos_cuenta"), cuenta),
            )
            assertEquals(caso.getString("nombre"), minor(caso.getString("esperado")), saldo)
        }
    }

    private fun minor(value: String): Long = BigDecimal(value).movePointRight(2).longValueExact()

    // Room ya elimina las filas con deleted_at antes de entregar las listas al cálculo.
    private fun transactions(rows: JSONArray, account: Account) = (0 until rows.length()).map { i ->
        val row = rows.getJSONObject(i)
        row
    }.filterNot { it.has("deleted_at") && !it.isNull("deleted_at") }.map { row ->
        Transaction("${row.getString("id")}-${account.id}", TransactionType.valueOf(row.getString("tipo")),
            minor(row.getString("importe")), account.currency, LocalDate.parse(row.getString("fecha")),
            row.getString("cuenta_id"), null, "", "", "", TransactionSource.MANUAL, 0L,
            instant(row.optString("updated_at", "1970-01-01T00:00:00Z")))
    }

    private fun transfers(rows: JSONArray, account: Account) = (0 until rows.length()).map { i ->
        val row = rows.getJSONObject(i)
        row
    }.filterNot { it.has("deleted_at") && !it.isNull("deleted_at") }.map { row ->
        Transfer(row.getString("id"), row.getString("cuenta_origen_id"), row.getString("cuenta_destino_id"),
            minor(row.getString("importe_origen")), minor(row.getString("importe_destino")),
            LocalDate.parse(row.getString("fecha")), "", 0L)
    }

    private fun movimientos(rows: JSONArray, account: Account) = (0 until rows.length()).map { i ->
        val row = rows.getJSONObject(i)
        SyncMovimientoEntity(row.getString("id"), "perfil", "producto", LocalDate.parse(row.getString("fecha")).toEpochDay(),
            row.getString("tipo"), "0", minor(row.getString("importe")),
            row.optString("comision").takeIf { it.isNotEmpty() }?.let(::minor),
            row.optString("cuenta_id").takeIf { it.isNotEmpty() }?.let { SyncRepository.accountIdToRemoteId(it) },
            "escritorio", null,
            row.optString("deleted_at").takeIf { it.isNotEmpty() },
            row.optString("updated_at", "1970-01-01T00:00:00Z"),
            retencionMinor = row.optString("retencion").takeIf { it.isNotEmpty() }?.let(::minor))
    }

    private fun balances(rows: JSONArray, account: Account) = (0 until rows.length()).map { i ->
        val row = rows.getJSONObject(i)
        AccountBalanceRecord(row.getString("id"), row.getString("cuenta_id"), LocalDate.parse(row.getString("fecha")),
            minor(row.getString("saldo")), instant(row.getString("updated_at")),
            row.optString("deleted_at").takeIf { it.isNotEmpty() }?.let(::instant))
    }

    private fun instant(value: String): Long = Instant.parse(value).toEpochMilli()
}
