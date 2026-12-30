package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

internal class PeriodicEditorTest : PortfolioSyncTest() {
    private val editor get() = sync.portfolioEditor
    private fun request(id: String) = PeriodicRequest(id, "100,01", "2", LocalDate.parse("2025-12-02"), day)

    @Test fun ampliaLaSerieHastaQuinceDiasAntesDeLaPrimeraCompra() = runBlocking {
        val id = editor.saveProduct(product = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F"))
        dao.upsertCierres(listOf(SyncCierreEntity(id, "2025-12-01", "10")))
        val plan = editor.reviewPeriodic(request(id)) { since ->
            assertEquals(LocalDate.parse("2025-11-17"), since)
            dao.upsertCierres(listOf(SyncCierreEntity(id, since.toString(), "9")))
        }
        assertEquals(1, plan.newCount)
        assertEquals(plan, editor.reviewPeriodic(request(id)) { fail("Ya hay precios") })
        assertEquals(plan, editor.createPeriodic(request(id)))
        val row = sync.movimientos.first().single()
        assertEquals("10.001", row.unidades)
        assertEquals("Aportación periódica (estimada con el cierre del 01/12/2025)", row.nota)
        val rule = dao.dataFor(LOCAL_PROFILE).getJSONArray("periodicas").getJSONObject(0)
        assertEquals("2026-01-02", rule.getString("ultima"))
    }

    @Test fun laCotizacionDelMotorPrevaleceSobreElCierreDelMismoDia() = runBlocking {
        val id = editor.saveProduct(product = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F"))
        val date = day.toString()
        dao.upsertCierres(listOf(SyncCierreEntity(id, date, "9")))
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, date, "4", "Yahoo", "2026-01-02T10:00:00Z")))
        val plan = editor.reviewPeriodic(request(id).copy(from = day))
        assertEquals("4.000000", plan.lines.single().price?.toPlainString())
        assertEquals("25.002500", plan.lines.single().units?.toPlainString())
    }

    @Test fun sinLaCuentaElegidaNoSeAnotaNingunaCompra() = runBlocking {
        val id = editor.saveProduct(product = fund)
        val input = request(id).copy(accountId = account)
        val failure = runCatching { editor.createPeriodic(input) }.exceptionOrNull()
        assertEquals(R.string.periodic_missing_account, (failure as PeriodicError).resource)
        assertTrue(sync.movimientos.first().isEmpty())
        assertNull(dao.goalsFor(LOCAL_PROFILE))
    }

    @Test fun aManoConCuentaYReglasPrevias() = runBlocking {
        val id = editor.saveProduct(product = fund)
        LedgerRepository(db) { 1000L }.saveAccount(Account(account, "Banco", AccountType.OTRA, "EUR", 50000, false, 1))
        val data = """{"hitos":[200],"periodicas":[
            {"tipo":"alquiler","producto":"$id","dia":2,"extra":42},
            {"producto":"otro","dia":2,"importe":10,"ultima":"2025-01-02"},
            {"producto":"$id","dia":3,"importe":11,"ultima":"2025-01-03"},
            {"producto":"$id","dia":2,"importe":12,"ultima":"2025-01-02"}]}"""
        dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE, data, "2026-01-01T00:00:00Z"))
        val input = request(id).copy(accountId = account)
        assertTrue(editor.reviewPeriodic(input) { fail("Producto manual") }.manual)
        assertEquals(2, editor.createPeriodic(input).newCount)
        assertEquals(0, editor.createPeriodic(input).newCount)
        val rows = sync.movimientos.first()
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.cuentaId == account && it.unidades == "0" && it.nota == "Aportación periódica" })
        val saved = dao.dataFor(LOCAL_PROFILE)
        assertEquals(200, saved.getJSONArray("hitos").getInt(0))
        val rules = saved.getJSONArray("periodicas")
        assertEquals(4, rules.length())
        assertEquals(42, rules.getJSONObject(0).getInt("extra"))
        assertEquals("otro", rules.getJSONObject(1).getString("producto"))
        assertEquals(3, rules.getJSONObject(2).getInt("dia"))
        assertEquals("100.01", rules.getJSONObject(3).getString("importe"))
        assertEquals(day.toString(), rules.getJSONObject(3).getString("ultima"))
    }

    @Test fun elFalloDeLaSegundaCompraRevierteLaPrimeraYLaRegla() = runBlocking {
        val id = editor.saveProduct(product = fund)
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER falla_segunda BEFORE INSERT ON sync_movimiento
            WHEN NEW.fecha = ${day.toEpochDay()}
            BEGIN SELECT RAISE(ABORT, 'segunda'); END
        """.trimIndent())
        val result = runCatching { editor.createPeriodic(request(id)) }
        assertTrue(result.isFailure)
        assertTrue(sync.movimientos.first().isEmpty())
        assertNull(dao.goalsFor(LOCAL_PROFILE))
    }

    @Test fun copiaConReglasDeCompra() {
        val rule = """{"producto":"p","dia":31,"importe":1.25,"ultima":"2024-02-29"}"""
        fun validate(value: String) = GoalRules.validate("""{"periodicas":[$value]}""")
        validate(rule)
        for (invalid in listOf(
            rule.replace("1.25", "0"),
            rule.replace("1.25", "0.001"),
            rule.replace("1.25", "\"1.25\""),
            rule.replace("31", "32"),
            rule.replace("31", "1.5"),
            rule.replace("2024", "2023"),
            rule.replace("\"p\"", "null"),
        )) assertTrue(invalid, runCatching { validate(invalid) }.isFailure)
    }

    @Test fun sinRedGuardaYReintentaSinDuplicar() = runBlocking {
        encrypted()
        profile()
        connect()
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        val input = request(editor.saveProduct(product = fund))
        assertEquals(2, editor.createPeriodic(input).newCount)
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        assertEquals(0, editor.reviewPeriodic(input).newCount)
        val ids = sync.movimientos.first().map { it.id }.toSet()
        assertEquals(2, ids.size)
        transport = SyncTransport { server.handle(it) }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch(limit = 10))
        assertEquals(ids, server.rows("movimientos").keys)
    }

    @Test fun llegaUnaCompraDesdeLaWebDuranteLaRevision() = runBlocking {
        encrypted()
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Fondo","tipo":"fondo","moneda":"EUR","fuente":"manual"}""")
        connect()
        val input = request("web")
        assertEquals(2, editor.reviewPeriodic(input).newCount)
        seed("movimientos", """{"id":"m","perfil_id":"p","producto_id":"web","tipo":"compra",
            "fecha":"2025-12-02","unidades":0,"importe":100,"origen":"escritorio"}""")
        val plan = editor.createPeriodic(input)
        assertEquals(listOf(PeriodicStatus.DUPLICATE, PeriodicStatus.NEW), plan.lines.map { it.status })
        assertEquals(0, editor.createPeriodic(input).newCount)
        assertEquals(1, dao.outboxFor("movimientos").size)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val id = (server.rows("movimientos").keys - "m").single()
        val row = read("movimientos", id)
        assertEquals("importacion", row.getString("origen"))
        assertEquals("origen", row.getJSONObject("extra").getJSONArray("__rumbo_ausentes").getString(0))
        assertEquals("Aportación periódica", row.getString("nota"))
        assertEquals("100.01", row.getString("importe"))
        assertEquals(day.toString(), row.getString("fecha"))
    }

    @Test fun sinComprasNuevasNoSeMarcaLaCarteraYElObjetivoNoDescarga() = runBlocking {
        profile()
        cloudProduct()
        connect()
        var received = 0
        var edited = 0
        val tracked = PortfolioEditor(db, settings.repository, { day }, { "2026-01-02T12:00:00Z" },
            receiveBeforeEdit = { received++ }, onEdited = { edited++ })
        val input = request("web")
        assertEquals(2, tracked.createPeriodic(input).newCount)
        val queued = dao.outboxFor("ajustes_cartera")
        assertEquals(0, tracked.createPeriodic(input).newCount)
        assertEquals(queued, dao.outboxFor("ajustes_cartera"))
        assertEquals(1, edited)
        tracked.goals.saveTarget(WealthTarget(true, 10000L, "Viaje"))
        assertEquals(2, received)
        assertEquals(2, edited)
    }
}
