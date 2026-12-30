package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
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
    private val moves get() = editor.accountMoves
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

    @Test fun precioConLimiteDeUnaSemanaYPreferenciaPorElMasReciente() {
        val market = PortfolioMarket(emptyList(), listOf(
            SyncPrecioEntity("a", day.toString(), "2", "ultimo", ""),
            SyncPrecioEntity("b", day.minusDays(1).toString(), "1", "ultimo", ""),
        ), listOf(
            SyncCierreEntity("a", day.toString(), "1"),
            SyncCierreEntity("b", day.toString(), "3"),
            SyncCierreEntity("c", day.toString(), "2"),
        ))
        assertEquals(two, market.priceAt("a", day))
        assertEquals(BigDecimal("3"), market.priceAt("b", day))
        for (id in listOf("a", "c")) {
            assertEquals(two, market.priceAt(id, day.plusDays(7)))
            assertNull(market.priceAt(id, day.plusDays(8)))
        }
    }

    @Test fun dosAjustesLocalesDelMismoDia() = sameDay(false)
    @Test fun dosAjustesConCuentaDelMismoDia() = sameDay(true)

    private fun sameDay(cloud: Boolean) = runBlocking {
        if (cloud) {
            profile()
            connect()
        }
        val product = quoted("Fondo")
        val id = editor.saveAdjustment(product, day, one, "")
        if (cloud) assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(id, editor.saveAdjustment(product, day, two, ""))
        assertEquals("Mi Patrimonio calculaba 0", sync.movimientos.first().single().nota)
        assertEquals(two, units(product))
        if (cloud) {
            assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
            assertEquals(setOf(id), server.rows("movimientos").keys)
            assertEquals(2, read("movimientos", id).getInt("unidades"))
        }
    }

    @Test fun actualizaElUltimoAjusteVivoEnOrdenDelMotor() = runBlocking {
        val product = quoted("Fondo")
        val id = editor.saveAdjustment(product, day, one, "Primero")
        val first = requireNotNull(dao.movimiento(id))
        dao.upsertMovimiento(first.copy(id = "z", nota = "Último"))
        dao.upsertMovimiento(first.copy(id = "zz", deletedAt = first.updatedAt))
        assertEquals("z", editor.saveAdjustment(product, day, two, ""))
        assertEquals(first, dao.movimiento(id))
        assertEquals(two, units(product))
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
        rejects("ya no existe") { editor.saveTransfer(source, target, day, 10000, one, one, true, "", imported) }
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
        assertFalse(moves.moves(target, day).allowed)
        assertEquals(id, editor.saveTransfer(source, manual, day, 10000, BigDecimal("2.1235"), null, false, "", movement))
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
        val note = InvestmentMovementRules.adjustmentNote(row.nota)
        assertEquals("", note)
        assertEquals("Manual", InvestmentMovementRules.adjustmentNote("Manual"))
        sync.crearCompra(source, day, 5000, one)
        dao.upsertMovimiento(row.copy(updatedAt = "2026-01-02T12:15:00Z", creadoAt = "2026-01-02T12:00:00Z"))
        editor.saveAdjustment(source, day, one, note, row)
        assertEquals("Mi Patrimonio calculaba 3", dao.movimiento(id)?.nota)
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
        val correction = read("movimientos", adjustment)
        // Filas de nube.movimiento_a_fila con los identificadores del ensayo.
        assertWebRow(transfer, """{"id":"$id","perfil_id":"p","producto_id":"$source","fecha":"2026-01-02",
            "tipo":"traspaso","unidades":2,"importe":123.45,"nota":"Cambio","destino_id":"$target",
            "unidades_destino":1,"total":true,"origen":"importacion","extra":{"__rumbo_ausentes":["origen"]}}""")
        assertWebRow(correction, """{"id":"$adjustment","perfil_id":"p","producto_id":"$target","fecha":"2026-01-02",
            "tipo":"ajuste","unidades":0,"importe":0,"nota":"Mi Patrimonio calculaba 1",
            "origen":"importacion","extra":{"__rumbo_ausentes":["origen"]}}""")
        seed("movimientos", transfer.put("extra", JSONObject().put("otro", 42)).toString())
        seed("movimientos", correction.put("extra", JSONObject().put("otro", 43)).toString())
        sync.pullTable("movimientos")
        val opened = requireNotNull(dao.movimiento(id))
        val adjusted = requireNotNull(dao.movimiento(adjustment))
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        editor.saveTransfer(source, target, day, 12345, two, one, false, "Editado", opened)
        editor.saveAdjustment(target, day, one, "Editado", adjusted)
        assertEquals(2, dao.outboxFor("movimientos").size)
        transport = SyncTransport { server.handle(it) }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(42, read("movimientos", id).getJSONObject("extra").getInt("otro"))
        assertEquals(43, read("movimientos", adjustment).getJSONObject("extra").getInt("otro"))
    }

    private fun assertWebRow(row: JSONObject, expected: String) {
        val web = JSONObject(expected)
        val fields = row.keys().asSequence().filterNot { row.isNull(it) }.toSet() -
            setOf("created_at", "updated_at", "editado_en", "cifrado")
        assertEquals(web.keys().asSequence().toSet(), fields)
        for (key in fields) {
            val value = web.get(key)
            if (value is Number) assertEquals(key, 0, value.toString().toBigDecimal().compareTo(row.getString(key).toBigDecimal()))
            else assertEquals(key, value.toString(), row.get(key).toString())
        }
    }

    @Test fun cambiosWebSinRecibir() = remoteChanges()
    @Test fun cambiosWebSinRecibirCifrados() { encrypted(); remoteChanges() }

    private fun remoteChanges() = runBlocking {
        profile()
        connect()
        val source = quoted("Origen")
        val target = quoted("Destino")
        sync.crearCompra(source, day, 10000, two)
        val id = editor.saveTransfer(source, target, day, 12345, two, one, false, "Cambio")
        val adjustment = editor.saveAdjustment(target, day, BigDecimal.ZERO, "")
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        sync.pullTable("movimientos")
        val opened = requireNotNull(dao.movimiento(id))
        seed("movimientos", read("movimientos", id).put("nota", "Web").toString())
        rejects("Esta operación ha cambiado. Vuelve a abrirla.") {
            editor.saveTransfer(source, target, day, 12345, two, one, false, "Móvil", opened)
        }
        assertEquals("Web", dao.movimiento(id)?.nota)
        val adjusted = requireNotNull(dao.movimiento(adjustment))
        seed("movimientos", read("movimientos", adjustment).put("deleted_at", "2026-01-02T12:00:00Z").toString())
        rejects("Esa operación ya no existe.") { editor.saveAdjustment(target, day, one, "", adjusted) }
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun unAjusteNuevoNoSePierdeSiElDeEseDiaSeBorroEnLaWeb() = newAdjustment(online = true)
    @Test fun unAjusteNuevoNoSePierdeSiElDeEseDiaSeBorroEnLaWebSinRed() = newAdjustment(online = false)
    @Test fun unAjusteNuevoNoSePierdeSiElDeEseDiaSeBorroEnLaWebCifrado() { encrypted(); newAdjustment(online = false) }

    @Test fun editarElAjusteRepetidoSinRedConservaSuReactivacion() = newAdjustment(online = false, edit = true)

    private fun newAdjustment(online: Boolean, edit: Boolean = false) = runBlocking {
        profile()
        connect()
        val product = quoted("Fondo")
        val first = editor.saveAdjustment(product, day, two, "")
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        sync.pullTable("movimientos")
        seed("movimientos", read("movimientos", first).put("deleted_at", "2026-01-02T12:00:00Z").toString())
        if (!online) transport = SyncTransport { throw SyncConnectionException("Sin red") }
        val second = editor.saveAdjustment(product, day, one, "")
        assertEquals(online, first != second)
        if (edit) {
            editor.saveAdjustment(product, day, one, "Revisado", requireNotNull(dao.movimiento(second)))
            val payload = JSONObject(requireNotNull(dao.latestMovementPayload(second)))
            assertTrue(payload.has("deleted_at") && payload.isNull("deleted_at"))
            assertEquals("Revisado", payload.getString("nota"))
        }
        transport = SyncTransport { server.handle(it) }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        sync.pullTable("movimientos")
        assertTrue(read("movimientos", second).isNull("deleted_at"))
        assertEquals(one, units(product))
    }

    @Test fun losCerosQueAnadeLaNubeNoSonUnCambio() = runBlocking {
        profile()
        connect()
        val source = quoted("Origen")
        val target = quoted("Destino")
        sync.crearCompra(source, day, 10000, two)
        val id = editor.saveTransfer(source, target, day, 12345, one, one, false, "Primera")
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val opened = requireNotNull(dao.movimiento(id))
        seed("movimientos", read("movimientos", id).put("unidades", BigDecimal("1.0000000000"))
            .put("unidades_destino", BigDecimal("1.0000000000")).toString())
        assertEquals(id, editor.saveTransfer(source, target, day, 12345, two, one, false, "Segunda", opened))
        assertEquals("Segunda", dao.movimiento(id)?.nota)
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
        val available = moves.moves(product, day).accounts.associate { it.id to it.units }
        assertEquals(setOf(account, other, destination), available.keys)
        assertEquals(BigDecimal("3"), available[account])
        assertEquals(available[account], available[other])
        rejects("carteras distintas") { moves.move(product, day, one, account, other) }
        rejects("carteras distintas") { moves.move(product, day, one, account, archived) }
        moves.move(product, day, two, account, destination)
        editor.saveAdjustment(product, day, BigDecimal("4"), "")
        // almacen.unidades_a incluye el ajuste del día. carteras.unidades_por_cartera aplica antes el envío.
        assertEquals(BigDecimal("4"), units(product))
        val moved = moves.moves(product, day)
        assertEquals(one, moved.accounts.single { it.id == account }.units)
        assertEquals(one, moved.accounts.single { it.id == other }.units)
        assertEquals(two, moved.accounts.single { it.id == destination }.units)
        rejects("cartera de origen") { moves.move(product, day, two, other, destination) }
        moves.deleteMove(moved.rows.single().id)
        assertEquals(available, moves.moves(product, day).accounts.associate { it.id to it.units })
        assertEquals(3, sync.movimientos.first().size)
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun envioSimultaneoConLaWeb() = concurrentMove()
    @Test fun envioSimultaneoConLaWebCifrado() { encrypted(); concurrentMove() }

    private suspend fun productWithBrokers(): String {
        broker(account, "Banco")
        broker("destino", "Destino")
        profile()
        seed("ajustes_cartera", """{"perfil_id":"p","datos":{"hitos":[100]}}""")
        connect()
        val product = quoted("Fondo")
        sync.crearCompra(product, day, 10000, two, cuentaId = account)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        return product
    }

    private fun concurrentMove() = runBlocking {
        val product = productWithBrokers()
        moves.move(product, day, one, account, destination)
        val local = moves.moves(product, day).rows.single()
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
        moves.deleteMove(local.id)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val remaining = read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("traspasosCartera")
        assertEquals(1, remaining.length())
        assertEquals("web", remaining.getJSONObject(0).getString("id"))
        assertEquals("web", moves.moves(product, day).rows.single().id)
    }

    @Test fun enviosEnCola() = queuedMoves()
    @Test fun enviosEnColaCifrados() { encrypted(); queuedMoves() }

    private fun queuedMoves() = runBlocking {
        val product = productWithBrokers()
        repeat(3) { moves.move(product, day, BigDecimal("0.5"), account, destination) }
        moves.deleteMove(moves.moves(product, day).rows.first().id)
        val pending = moves.moves(product, day).rows.map { it.id }.toSet()
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val rows = read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("traspasosCartera")
        assertEquals(2, rows.length())
        assertEquals(pending, (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }.toSet())
    }
}
