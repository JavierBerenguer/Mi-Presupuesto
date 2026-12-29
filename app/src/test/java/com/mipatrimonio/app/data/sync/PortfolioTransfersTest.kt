package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import java.math.BigDecimal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class PortfolioTransfersTest : PortfolioSyncTest() {
    private val editor get() = sync.portfolioEditor
    private val goals get() = editor.goals
    private val one = BigDecimal.ONE
    private val two = BigDecimal("2")

    private suspend fun quoted(name: String) = editor.saveProduct(
        product = LocalProduct(name, "fondo", fuente = "yahoo", codigo = name),
    )

    private suspend fun rejects(text: String, block: suspend () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue("Se esperaba «$text», se obtuvo $error", error?.message.orEmpty().contains(text))
    }

    private suspend fun units(id: String) = InvestmentMovementRules.unitsAt(id, day, sync.movimientos.first())

    @Test fun propuestaConElUltimoCierreDisponibleEseDia() {
        val market = PortfolioMarket(emptyList(), emptyList(), listOf(
            SyncCierreEntity("a", day.toString(), "100"),
            SyncCierreEntity("a", day.minusDays(2).toString(), "6.123"),
            SyncCierreEntity("b", day.minusDays(1).toString(), "3"),
        ))
        val date = day.minusDays(1)
        val amount = InvestmentMovementRules.suggestedAmount(two, market.priceAt("a", date))
        assertEquals(BigDecimal("12.25"), amount)
        assertEquals(BigDecimal("4.083333"), InvestmentMovementRules.suggestedUnits(amount, market.priceAt("b", date)))
        assertNull(InvestmentMovementRules.suggestedAmount(one, market.priceAt("a", day.minusDays(3))))
    }

    @Test fun losTraspasosDeMyInvestorSeCorrigenConLaImportacion() = runBlocking {
        val source = quoted("Origen")
        val target = quoted("Destino")
        val buy = sync.crearCompra(target, day, 10000, one, nota = "MyInvestor · traspaso")
        assertTrue(InvestmentMovementRules.hasImportedLots(target, sync.movimientos.first()))
        val imported = requireNotNull(dao.movimiento(buy)).copy(
            id = "importado", productoId = source, destinoId = target, tipo = "traspaso",
            origen = "importacion", extra = """{"origen":"myinvestor"}""",
        )
        dao.upsertMovimiento(imported)
        assertTrue(runCatching { editor.deleteMovement(imported.id) }.isFailure)
        rejects("ya no existe") { editor.saveTransfer(source, target, day, 10000, one, one, true, "", imported.id) }
        assertEquals(imported, dao.movimiento(imported.id))
    }

    @Test fun todasConDecimalesYEdicionSinContarElPropioTraspaso() = runBlocking {
        val source = quoted("Origen")
        val target = quoted("Destino")
        val manual = editor.saveProduct(product = fund)
        sync.crearCompra(source, day, 10000, BigDecimal("2.1234567891"))
        rejects("solo tenías") { editor.saveTransfer(source, target, day, 10000, BigDecimal("2.124"), one, false, "") }
        assertEquals(1, sync.movimientos.first().size)
        val id = editor.saveTransfer(source, target, day, 10000, units(source), one, false, "")
        val movement = requireNotNull(dao.movimiento(id))
        assertEquals("2.12345679", movement.unidades)
        assertEquals("true", movement.total)
        assertEquals(one, units(target))
        assertFalse(goals.moves(target, day).allowed)
        assertEquals(id, editor.saveTransfer(source, manual, day, 10000, BigDecimal("2.1235"), null, false, "", id))
        assertEquals(BigDecimal.ZERO, units(target))
        val updated = requireNotNull(dao.movimiento(id))
        assertEquals(manual, updated.destinoId)
        assertEquals("true", updated.total)
        assertEquals("2.12345679", updated.unidades)
        assertEquals(0, requireNotNull(updated.unidadesDestino).toBigDecimal().signum())
        assertEquals(2, sync.movimientos.first().size)
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun origenManualYProductosNoAdmitidos() = runBlocking {
        val manual = editor.saveProduct(product = fund)
        val target = quoted("Destino")
        val id = editor.saveTransfer(manual, target, day, 12500, null, two, true, "Todo")
        val row = requireNotNull(dao.movimiento(id))
        assertEquals(0, row.unidades.toBigDecimal().signum())
        assertEquals("true", row.total)
        assertEquals(two, units(target))
        rejects("mismo producto") { editor.saveTransfer(target, target, day, 500, one, one, false, "") }
        rejects("se valora a mano") { editor.saveAdjustment(manual, day, one, "") }
    }

    @Test fun laVentaPosteriorNoReduceLasUnidadesDeLaFechaDelTraspaso() = runBlocking {
        val source = quoted("Origen")
        val target = quoted("Destino")
        val yesterday = day.minusDays(1)
        sync.crearCompra(source, yesterday, 10000, two)
        sync.crearMovimientoInversion("venta", source, day, 5000, one, null, null, null)
        editor.saveTransfer(source, target, yesterday, 7500, BigDecimal("1.5"), one, false, "")
        assertEquals(BigDecimal("0.5"), InvestmentMovementRules.unitsAt(source, yesterday, sync.movimientos.first()))
        assertEquals(one, units(target))
    }

    @Test fun ajusteACeroTrasCompraElMismoDia() = runBlocking {
        val source = quoted("Origen")
        sync.crearCompra(source, day, 10000, two)
        val id = editor.saveAdjustment(source, day, BigDecimal.ZERO, "")
        assertEquals(BigDecimal.ZERO, units(source))
        val row = requireNotNull(dao.movimiento(id))
        assertEquals("Mi Patrimonio calculaba 2", row.nota)
        assertEquals(0L, row.importeMinor)
        editor.saveAdjustment(source, day, one, "", id)
        assertEquals("Mi Patrimonio calculaba 2", dao.movimiento(id)?.nota)
        assertEquals(one, units(source))
    }

    @Test fun operacionesSinRed() = offline()
    @Test fun operacionesSinRedCifradas() { encrypted(); offline() }

    private fun offline() = runBlocking {
        profile()
        connect()
        val source = quoted("Origen")
        val target = quoted("Destino")
        sync.crearCompra(source, day, 10000, two)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        val id = editor.saveTransfer(source, target, day, 12345, two, one, false, "Cambio")
        val adjustment = editor.saveAdjustment(target, day, BigDecimal.ZERO, "")
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        assertEquals(BigDecimal.ZERO, units(source))
        assertEquals(BigDecimal.ZERO, units(target))
        assertEquals(2, dao.outboxFor("movimientos").size)
        transport = SyncTransport { server.handle(it) }
        val before = server.events.count { it == "POST movimientos" }
        repeat(2) { assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch()) }
        assertEquals(before + 2, server.events.count { it == "POST movimientos" })
        val transfer = read("movimientos", id)
        assertEquals("traspaso", transfer.getString("tipo"))
        assertEquals("importacion", transfer.getString("origen"))
        assertEquals("origen", transfer.getJSONObject("extra").getJSONArray("__rumbo_ausentes").getString(0))
        assertEquals(source, transfer.getString("producto_id"))
        assertEquals(target, transfer.getString("destino_id"))
        assertEquals(2, transfer.getInt("unidades"))
        assertEquals(1, transfer.getInt("unidades_destino"))
        assertTrue(transfer.getBoolean("total"))
        assertEquals("Cambio", transfer.getString("nota"))
        assertEquals(BigDecimal("123.45"), transfer.getString("importe").toBigDecimal())
        val correction = read("movimientos", adjustment)
        assertEquals("ajuste", correction.getString("tipo"))
        assertEquals(0, correction.getInt("importe"))
        assertEquals("Mi Patrimonio calculaba 1", correction.getString("nota"))
        seed("movimientos", transfer.put("extra", JSONObject().put("otro", 42)).toString())
        seed("movimientos", correction.put("extra", JSONObject().put("otro", 43)).toString())
        sync.pullTable("movimientos")
        editor.saveTransfer(source, target, day, 12345, two, one, false, "Editado", id)
        editor.saveAdjustment(target, day, one, "Editado", adjustment)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(42, read("movimientos", id).getJSONObject("extra").getInt("otro"))
        assertEquals(43, read("movimientos", adjustment).getJSONObject("extra").getInt("otro"))
        seed("movimientos", correction.put("deleted_at", "2026-01-02T12:00:00Z").toString())
        sync.pullTable("movimientos")
        rejects("ya no existe") { editor.saveAdjustment(target, day, one, "", adjustment) }
        assertTrue(sync.outbox.first().isEmpty())
    }

    private suspend fun broker(id: String, name: String, archived: Boolean = false) {
        LedgerRepository(db) { 1000L }.saveAccount(Account(id, id, AccountType.OTRA, "EUR", 50000, archived, 1, institution = name))
    }

    private val destination = SyncRepository.accountIdToRemoteId("destino")

    @Test fun elSaldoSeCompartePorBrokerYLasArchivadasNoSeOfrecen() = runBlocking {
        broker(account, "Banco")
        broker("otra", "BANCO")
        broker("destino", "Destino")
        broker("antigua", "Antigua", archived = true)
        val product = quoted("Fondo")
        sync.crearCompra(product, day, 5000, one, cuentaId = account)
        sync.crearCompra(product, day, 5000, two, cuentaId = "otra")
        val other = SyncRepository.accountIdToRemoteId("otra")
        val archived = SyncRepository.accountIdToRemoteId("antigua")
        val available = goals.moves(product, day).accounts.associate { it.id to it.units }
        assertEquals(setOf(account, other, destination), available.keys)
        assertEquals(BigDecimal("3"), available[account])
        assertEquals(available[account], available[other])
        rejects("carteras distintas") { goals.move(product, day, one, account, other) }
        rejects("carteras distintas") { goals.move(product, day, one, account, archived) }
        goals.move(product, day, two, account, destination)
        val moved = goals.moves(product, day)
        assertEquals(one, moved.accounts.single { it.id == other }.units)
        assertEquals(two, moved.accounts.single { it.id == destination }.units)
        rejects("cartera de origen") { goals.move(product, day, two, other, destination) }
        goals.deleteMove(moved.rows.single().id)
        assertEquals(available, goals.moves(product, day).accounts.associate { it.id to it.units })
        assertEquals(2, sync.movimientos.first().size)
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun envioSimultaneoConLaWeb() = concurrentMove()
    @Test fun envioSimultaneoConLaWebCifrado() { encrypted(); concurrentMove() }

    private fun concurrentMove() = runBlocking {
        broker(account, "Banco")
        broker("destino", "Destino")
        profile()
        seed("ajustes_cartera", """{"perfil_id":"p","datos":{"hitos":[100]}}""")
        connect()
        val product = quoted("Fondo")
        sync.crearCompra(product, day, 10000, two, cuentaId = account)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        goals.move(product, day, one, account, destination)
        val local = goals.moves(product, day).rows.single()
        var attempts = 0
        transport = SyncTransport { request ->
            if (request.method == "PATCH" && "/ajustes_cartera?" in request.pathAndQuery && ++attempts == 1) {
                seed("ajustes_cartera", """{"perfil_id":"p","datos":{"hitos":[200],"traspasosCartera":[
                    {"id":"web","producto":"$product","fecha":"$day","unidades":1,"desde":"$account","hasta":"$destination"}]}}""")
            }
            server.handle(request)
        }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(2, attempts)
        val data = read("ajustes_cartera", "p").getJSONObject("datos")
        assertEquals(200, data.getJSONArray("hitos").getInt(0))
        val rows = data.getJSONArray("traspasosCartera")
        assertEquals(listOf("web", local.id), (0 until rows.length()).map { rows.getJSONObject(it).getString("id") })
        val saved = rows.getJSONObject(1)
        assertEquals(setOf("id", "producto", "fecha", "unidades", "desde", "hasta"), saved.keys().asSequence().toSet())
        assertEquals(local.id, saved.getString("id"))
        assertEquals(product, saved.getString("producto"))
        assertEquals(day.toString(), saved.getString("fecha"))
        assertEquals(account, saved.getString("desde"))
        assertEquals(destination, saved.getString("hasta"))
        assertEquals(1, saved.getInt("unidades"))
        goals.deleteMove(local.id)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals("web", read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("traspasosCartera")
            .let { assertEquals(1, it.length()); it.getJSONObject(0).getString("id") })
        assertEquals("web", goals.moves(product, day).rows.single().id)
        // Dos seguidos sin conexión llegan los dos; uno anotado y borrado antes de enviarse, no.
        editor.goals.deleteMove("web")
        repeat(2) { goals.move(product, day, BigDecimal("0.5"), account, destination) }
        goals.deleteMove(goals.moves(product, day).rows.first().id)
        val last = goals.moves(product, day).rows.single().id
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(last, read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("traspasosCartera")
            .let { assertEquals(1, it.length()); it.getJSONObject(0).getString("id") })
    }
}
