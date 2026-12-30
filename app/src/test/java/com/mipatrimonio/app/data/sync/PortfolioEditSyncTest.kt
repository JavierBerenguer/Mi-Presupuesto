package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncResumenEntity
import com.mipatrimonio.app.data.db.SyncSerieEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.motor.REFERENCIAS
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import java.math.BigDecimal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class PortfolioEditSyncTest : PortfolioSyncTest() {
    @Test fun valorDesplazadoEditadoDeNuevo() = displaced()
    @Test fun valorDesplazadoBorrado() = displaced(delete = true)
    @Test fun valoresIntercambianFechas() = displaced(swap = true)
    @Test fun valorDesplazadoEditadoDeNuevoCifrado() { encrypted(); displaced() }
    @Test fun valorDesplazadoBorradoCifrado() { encrypted(); displaced(delete = true) }
    @Test fun valoresIntercambianFechasCifrados() { encrypted(); displaced(swap = true) }

    @Test fun unValorYaMovidoPorOtroEnvioNoSeBorra() = runBlocking {
        profile()
        cloudProduct()
        val first = day.minusDays(1)
        seed("valoraciones", """{"id":"v1","perfil_id":"p","producto_id":"web","fecha":"$first","valor":1}""")
        connect()
        sync.portfolioEditor.saveValuation("v1", "web", day, 300)
        sync.portfolioEditor.saveValuation(null, "web", first, 400)
        val outbox = dao.outboxFor("valoraciones")
        dao.deleteOutbox(outbox.first().id)
        dao.upsertOutbox(outbox.first().copy(id = outbox.last().id + 1))
        transport = SyncTransport { request ->
            // Otro envío mueve v1 justo antes de que llegue esta retirada.
            if (request.method == "PATCH") server.rows("valoraciones").getValue("v1").put("fecha", "$day")
            server.handle(request)
        }
        sync.processNextOutbox()
        assertTrue(server.events.contains("PATCH valoraciones"))
        assertTrue(read("valoraciones", "v1").isNull("deleted_at"))
    }

    private fun displaced(delete: Boolean = false, swap: Boolean = false) = runBlocking {
        profile()
        cloudProduct()
        val first = day.minusDays(2)
        val second = day.minusDays(1)
        seed("valoraciones", """{"id":"v1","perfil_id":"p","producto_id":"web","fecha":"$first","valor":1}""")
        if (swap) seed("valoraciones", """{"id":"v2","perfil_id":"p","producto_id":"web","fecha":"$second","valor":2}""")
        connect()
        val portfolio = sync.portfolioEditor
        portfolio.saveValuation("v1", "web", day, 300)
        portfolio.saveValuation(if (swap) "v2" else null, "web", first, 400)
        if (delete) portfolio.deleteValuation("v1")
        else portfolio.saveValuation("v1", "web", if (swap) second else day, 500)
        val expected = portfolio.valuations.first().associateBy { it.id }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch(limit = 10))
        assertTrue(sync.outbox.first().isEmpty())
        assertEquals(expected, server.rows("valoraciones").filterValues { it.isNull("deleted_at") }.keys
            .map { read("valoraciones", it).toValuation() }.associateBy { it.id })
    }

    @Test fun borrarProductoQuitaPesosSinPisarCambiosDeLaWeb() = runBlocking {
        encrypted()
        profile()
        cloudProduct()
        fun seedGoals(other: Int) = seed("ajustes_cartera", """{"perfil_id":"p","datos":{
            "comparador":[{"real":true},{"pesos":{"web":100}},{"pesos":{"web":30,"otro":$other}}],
            "objetivoReparto":{"por":"producto","pesos":{"Web":30,"Otro":$other},"cuenta":{"web":true,"otro":false}}
        }}""")
        fun checkGoals(data: JSONObject, other: Int) {
            val rows = data.getJSONArray("comparador")
            assertEquals(2, rows.length())
            assertTrue(rows.getJSONObject(0).getBoolean("real"))
            val weights = rows.getJSONObject(1).getJSONObject("pesos")
            assertFalse(weights.has("web"))
            assertEquals(other, weights.getInt("otro"))
            // Como la web: el reparto no se toca, y así sigue sumando 100.
            val allocation = data.getJSONObject("objetivoReparto")
            assertEquals(30, allocation.getJSONObject("pesos").getInt("Web"))
            assertEquals(other, allocation.getJSONObject("pesos").getInt("Otro"))
            assertTrue(allocation.getJSONObject("cuenta").getBoolean("web"))
        }
        seedGoals(70)
        connect()
        sync.portfolioEditor.deleteProduct("web")
        checkGoals(dao.dataFor("p"), 70)
        seedGoals(80)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        checkGoals(read("ajustes_cartera", "p").getJSONObject("datos"), 80)
    }

    @Test fun borrarProductoActualizaSaldoAlVaciarLaCola() = runBlocking {
        profile()
        cloudProduct()
        LedgerRepository(db) { 1000L }.saveAccount(Account(account, "Banco", AccountType.OTRA, "EUR", 50000, false, 1))
        connect()
        sync.crearCompra("web", day, 10000, BigDecimal.ONE, cuentaId = account)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(400, read("cuentas_app", account).getInt("saldo"))
        sync.portfolioEditor.deleteProduct("web")
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(500, read("cuentas_app", account).getInt("saldo"))
    }

    @Test fun edicionSinRedConCuenta() = offlineEdits()
    @Test fun edicionSinRedConCuentaCifrada() { encrypted(); offlineEdits() }

    private fun offlineEdits() = runBlocking {
        profile()
        connect()
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        val portfolio = sync.portfolioEditor
        val id = portfolio.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 10000, BigDecimal.ONE)
        val valuation = portfolio.saveValuation(null, id, day, 12345, 10000)
        portfolio.saveProduct(id, fund.copy(nombre = "Editado"))
        assertEquals(id, dao.firstOutbox()?.filaId)
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        assertEquals("Editado", sync.productos.first().single().nombre)
        assertEquals(12345L, portfolio.valuations.first().single().valorMinor)
        assertTrue(sync.currentPortfolio.first() is PortfolioSummaryResult.Success)
        transport = SyncTransport { server.handle(it) }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertSent("productos", """{"id":"$id","perfil_id":"p","nombre":"Editado","corto":"Editado","tipo":"fondo",
            "fuente":"manual","codigo":null,"identificador":null,"moneda":"EUR","extra":{"slot":1,"largoPlazo":true}}""")
        assertSent("movimientos", """{"id":"$buy","perfil_id":"p","producto_id":"$id","fecha":"$day","tipo":"compra",
            "unidades":1,"importe":100,"comision":null,"cuenta_id":null,"origen":"movil","nota":null,"deleted_at":null}""")
        assertSent("valoraciones", """{"id":"$valuation","perfil_id":"p","producto_id":"$id","fecha":"$day",
            "deleted_at":null,"valor":123.45,"aportado":100}""")
        portfolio.deleteProduct(id)
        listOf("productos" to id, "movimientos" to buy, "valoraciones" to valuation).forEach { (table, key) ->
            assertTrue(dao.pendingCount(table, key) > 0)
            sync.pullTable(table)
        }
        assertTrue(sync.productos.first().isEmpty())
        assertTrue(sync.movimientos.first().isEmpty())
        assertTrue(portfolio.valuations.first().isEmpty())
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        for (table in listOf("productos", "movimientos", "valoraciones")) {
            assertFalse(server.rows(table).values.single().isNull("deleted_at"))
        }
    }

    @Test fun recuperaValorOmitidoAlLiberarLaFecha() = runBlocking {
        profile()
        cloudProduct()
        connect()
        val pending = sync.portfolioEditor.saveValuation(null, "web", day, 12345)
        seed("valoraciones", """{"id":"remoto","perfil_id":"p","producto_id":"web","fecha":"$day","valor":75}""")
        seed("valoraciones", """{"id":"otro","perfil_id":"p","producto_id":"web","fecha":"${day.minusDays(2)}","valor":80}""")
        sync.pullTable("valoraciones")
        assertNull(dao.cursor("valoraciones"))
        assertNull(dao.valuation("remoto"))
        sync.portfolioEditor.saveValuation(pending, "web", day.minusDays(1), 12345)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        sync.pullTable("valoraciones")
        assertEquals(7500L, dao.valuation("remoto")?.valorMinor)
    }

    @Test fun edicionDeProductoYValorWeb() = webEdits()
    @Test fun edicionDeProductoYValorWebCifrados() { encrypted(); webEdits() }

    private fun webEdits() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","moneda":"EUR",
            "fuente":"yahoo","codigo":"WEB","identificador":"a","extra":{"otro":{"web":true}}}""")
        connect()
        val portfolio = sync.portfolioEditor
        dao.upsertPrecios(listOf(SyncPrecioEntity("web", day.toString(), "1", "Fondos", "2026-01-02T00:00:00Z")))
        portfolio.saveProduct("web", fund)
        assertTrue(dao.allPrecios().isEmpty())
        sync.pullTable("productos")
        assertEquals(fund.nombre, sync.productos.first().single().nombre)
        val fresh = portfolio.saveValuation(null, "web", day, 5678)
        seed("valoraciones", """{"id":"anterior","perfil_id":"p","producto_id":"web","fecha":"$day","valor":5,"aportado":4}""")
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val product = read("productos", "web")
        assertTrue(product.getJSONObject("extra").getJSONObject("otro").getBoolean("web"))
        assertTrue(product.isNull("codigo"))
        assertTrue(product.isNull("identificador"))
        assertFalse(server.rows("valoraciones").containsKey(fresh))
        assertSent("valoraciones", """{"id":"anterior","perfil_id":"p","producto_id":"web","fecha":"$day",
            "deleted_at":null,"valor":56.78,"aportado":null}""")
        assertEquals("anterior", portfolio.valuations.first().single().id)
        val other = portfolio.saveValuation(null, "web", day.minusDays(1), 8900)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val beforeMove = server.writes.size
        portfolio.saveValuation(other, "web", day, 9000)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(listOf("PATCH", "POST"), server.writes.drop(beforeMove).map { it.method })
        assertFalse(read("valoraciones", "anterior").isNull("deleted_at"))
        assertEquals(day.toString(), read("valoraciones", other).getString("fecha"))
    }

    @Test fun ajustesBorradosBloqueanElAltaTrasConflicto() = runBlocking {
        profile()
        connect()
        seed("ajustes_cartera", """{"perfil_id":"p","deleted_at":"2026-01-01T00:00:00Z","datos":{}}""")
        sync.portfolioEditor.goals.saveMilestones(listOf(12345L))
        transport = SyncTransport {
            if (it.method == "POST" && it.pathAndQuery.endsWith("/ajustes_cartera")) SyncHttpResponse(409, "")
            else server.handle(it)
        }
        assertEquals(OutboxResult.BLOCKED, sync.processNextOutbox())
        assertEquals(1, dao.firstOutbox()?.intentos)
    }

    @Test fun hitosWebYEscrituraConcurrenteDeAjustes() = editGoals()
    @Test fun hitosWebYEscrituraConcurrenteDeAjustesCifrados() { encrypted(); editGoals() }

    @Test fun dosReglasSinRedConservanLosCambiosWeb() = offlinePurchases()
    @Test fun dosReglasSinRedConservanLosCambiosWebCifrados() { encrypted(); offlinePurchases() }

    private fun offlinePurchases() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","fuente":"manual","moneda":"EUR"}""")
        fun web(amount: Int) = seed("ajustes_cartera", """{"perfil_id":"p","datos":{"periodicas":[
            {"tipo":"alquiler","producto":"piso","dia":2,"importe":$amount},
            {"producto":"otro","dia":1,"importe":$amount,"ultima":"2025-02-01"}]}}""")
        web(10)
        connect()
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        val editor = sync.portfolioEditor
        editor.createPeriodic(PeriodicRequest("web", "10", "1", day.minusDays(1), day))
        editor.createPeriodic(PeriodicRequest("web", "20", "2", day, day))
        val pending = dao.outboxFor("ajustes_cartera")
        assertEquals(setOf("p:periodicas:web:1", "p:periodicas:web:2"), pending.map { it.filaId }.toSet())
        pending.forEach {
            assertEquals(1, JSONObject(it.json).getJSONObject("datos").getJSONArray("periodicas").length())
        }
        web(30)
        transport = SyncTransport { server.handle(it) }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch(limit = 10))
        val rules = read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("periodicas")
        assertEquals(4, rules.length())
        val amounts = (0 until rules.length()).associate {
            val rule = rules.getJSONObject(it)
            (rule.getString("producto") to rule.getInt("dia")) to rule.getInt("importe")
        }
        assertEquals(mapOf(("piso" to 2) to 30, ("otro" to 1) to 30, ("web" to 1) to 10, ("web" to 2) to 20), amounts)
    }

    private fun editGoals() = runBlocking {
        profile()
        connect()
        val goals = sync.portfolioEditor.goals
        goals.saveMilestones(listOf(12345L))
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertSent("ajustes_cartera", """{"perfil_id":"p","titular":null,"moneda":"EUR","datos":{"hitos":[123.45]}}""")
        fun data() = read("ajustes_cartera", "p").getJSONObject("datos")
        fun web(periodic: Int) = seed("ajustes_cartera", """{"perfil_id":"p","titular":"Ana","moneda":"EUR",
            "datos":{"hitos":[250,500.75],"periodicas":[{"dia":$periodic}],"otra":"web"}}""")
        web(1)
        sync.pullTable("ajustes_cartera")
        assertEquals(listOf(25000L, 50075L), goals.load().milestonesMinor)
        goals.saveFund(FundGoal.Amount(120000L))
        val delta = JSONObject(dao.outboxFor("ajustes_cartera").single().json).getJSONObject("datos")
        assertEquals("colchon", delta.keys().asSequence().single())
        sync.pullTable("ajustes_cartera")
        assertEquals(FundGoal.Amount(120000L), goals.load().fund)
        var attempts = 0
        transport = SyncTransport { request ->
            if (request.method == "PATCH" && "/ajustes_cartera?" in request.pathAndQuery) {
                assertTrue("updated_at=eq." in request.pathAndQuery)
                if (++attempts == 1) web(9)
            }
            server.handle(request)
        }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(2, attempts)
        assertEquals("Ana", read("ajustes_cartera", "p").getString("titular"))
        assertEquals("importe", data().getJSONObject("colchon").getString("modo"))
        assertEquals(1200, data().getJSONObject("colchon").getInt("importe"))
        goals.saveFund(null)
        goals.saveAllocation(AllocationGoal(weights = mapOf("Fondos" to BigDecimal(100))))
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertFalse(data().has("colchon"))
        assertEquals(100, data().getJSONObject("objetivoReparto").getJSONObject("pesos").getInt("Fondos"))
        assertEquals(9, data().getJSONArray("periodicas").getJSONObject(0).getInt("dia"))
        assertEquals("web", data().getString("otra"))
        assertEquals("[250,500.75]", data().getJSONArray("hitos").toString())
        val target = WealthTarget(true, 1_234_567L, "Entrada del piso")
        goals.saveTarget(target)
        val patch = JSONObject(dao.outboxFor("ajustes_cartera").single().json).getJSONObject("datos")
        assertEquals("objetivo", patch.keys().asSequence().single())
        attempts = 0
        web(3)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(2, attempts)
        assertEquals(9, data().getJSONArray("periodicas").getJSONObject(0).getInt("dia"))
        assertEquals(target, GoalRules.readTarget(data()))
        assertTrue(data().getJSONObject("objetivo").getBoolean("elegido"))
    }

    @Test fun editarHitosConservaPaisesYSectores() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","fuente":"manual","moneda":"EUR"}""")
        seed("valoraciones", """{"id":"v","perfil_id":"p","producto_id":"web","fecha":"$day","valor":75,"aportado":70}""")
        connect()
        val at = "2026-01-02T10:00:00Z"
        val json = """{"version":1,"generado":"$at","total":{"valor":75,"aportado":70,"ganancia":5,"rentabilidad":0,"realizado":0},
            "productos":[{"id":"web","nombre":"Web","tipo":"Fondo","valor":75,"aportado":70,"ganancia":5,
            "rentabilidad":0,"unidades":0,"peso":1,"reparto":{"regiones":[["Europa",1]],"paises":[["España",1]],"sectores":[["Salud",1]]}}]}"""
        dao.upsertResumen(SyncResumenEntity("p", json, at, at))
        sync.portfolioEditor.goals.saveMilestones(listOf(12345L))
        val summary = (sync.currentPortfolio.first() as PortfolioSummaryResult.Success).summary
        assertEquals(PortfolioSource.OWN, summary.source)
        val exposure = requireNotNull(summary.products.single { it.id == "web" }.exposure)
        assertEquals("España", exposure.countries.single().name)
        assertEquals("Salud", exposure.sectors.single().name)
    }

    @Test fun cambiarValorRecalculaAunqueElOrdenadorTengaPreciosMasRecientes() = runBlocking {
        profile()
        cloudProduct()
        seed("movimientos", """{"id":"m","perfil_id":"p","producto_id":"web","fecha":"2026-01-01",
            "tipo":"compra","importe":100,"unidades":1,"origen":"escritorio"}""")
        connect()
        val at = "2026-01-02T10:00:00Z"
        val json = """{"version":1,"generado":"$at","preciosActualizados":"$at",
            "total":{"valor":0,"aportado":0,"ganancia":0,"rentabilidad":0,"realizado":0},"productos":[]}"""
        dao.upsertResumen(SyncResumenEntity("p", json, at, at))
        dao.upsertPrecios(listOf(SyncPrecioEntity("web", "2026-01-01", "1", "Fondos", "2026-01-01T10:00:00Z")))
        // El cálculo propio exige las series de referencia desde la primera operación.
        dao.upsertHistorico(REFERENCIAS.map { SyncHistoricoEntity("s:$it", "2024-01-01") })
        dao.upsertSeries(REFERENCIAS.map { SyncSerieEntity(it, "2025-12-01", "5") })
        suspend fun summary() = (sync.currentPortfolio.first() as PortfolioSummaryResult.Success).summary
        assertEquals(PortfolioSource.PUBLISHED, summary().source)
        sync.portfolioEditor.saveValuation(null, "web", day, 12345, 10000)
        assertEquals(PortfolioSource.OWN, summary().source)
        assertEquals(12345L, summary().total.valueMinor)
        dao.upsertResumen(SyncResumenEntity("p", json, at, "2026-01-02T11:00:00Z"))
        assertEquals(12345L, summary().total.valueMinor)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(12345L, summary().total.valueMinor)
        assertEquals(1, sync.localPortfolio.allocationCandidates().size)
    }

    @Test fun traspasoImportadoSinExtraNoSePuedeBorrar() = runBlocking {
        profile()
        cloudProduct()
        seed("movimientos", """{"id":"m","perfil_id":"p","producto_id":"web","fecha":"$day",
            "tipo":"traspaso","importe":10,"unidades":1,"origen":"importacion"}""")
        connect()
        assertFalse(requireNotNull(dao.movimiento("m")).copy(extra = null).canDeleteFromPortfolio())
    }

    @Test fun laVersionLiteConservaLosTraspasosYAjustesHastaQueSeDesactiva() = runBlocking {
        profile()
        cloudProduct()
        val types = listOf("traspaso", "ajuste")
        for (type in types) seed("movimientos", """{"id":"$type","perfil_id":"p","producto_id":"web",
            "fecha":"$day","tipo":"$type","importe":10,"unidades":1,"origen":"escritorio","extra":{"web":1}}""")
        connect()
        settings.repository.setLiteMode(true)
        for (id in types) assertEquals("La versión lite no permite este cambio.",
            runCatching { sync.borrarMovimientoInversion(id) }.exceptionOrNull()?.message)
        assertTrue(sync.outbox.first().isEmpty())
        settings.repository.setLiteMode(false)
        for (id in types) sync.borrarMovimientoInversion(id)
        assertTrue(sync.movimientos.first().isEmpty())
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        for (id in types) {
            val remote = read("movimientos", id)
            assertFalse(remote.isNull("deleted_at"))
            assertEquals(1, remote.getJSONObject("extra").getInt("web"))
        }
    }

    @Test fun lasCuentasDeLiquidezNoSeEditanComoProductos() = runBlocking {
        profile()
        connect()
        val id = "cuenta_app:$account"
        val portfolio = sync.portfolioEditor
        for (change in listOf<suspend () -> Unit>(
            { portfolio.saveProduct(id, fund) }, { portfolio.saveValuation(null, id, day, 123) }, { portfolio.deleteProduct(id) },
        )) assertEquals("Ese producto ya no existe.", runCatching { change() }.exceptionOrNull()?.message)
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun vaciarLasInversionesSigueSiendoSoloSinCuenta() = runBlocking {
        profile()
        connect()
        assertEquals("Las inversiones locales requieren cerrar sesión.",
            runCatching { sync.portfolioEditor.clearEffect() }.exceptionOrNull()?.message)
    }

    @Test fun cambiarLaDivisaQuitaLaMarcaDeLaWeb() = changeCurrency()
    @Test fun cambiarLaDivisaQuitaLaMarcaDeLaWebCifrada() { encrypted(); changeCurrency() }

    private fun changeCurrency() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","moneda":"EUR",
            "extra":{"__rumbo_ausentes":["moneda"]}}""")
        connect()
        // El servidor de pruebas redondea los decimales largos: se anota aquí.
        dao.upsertProducto(requireNotNull(dao.producto("web"))
            .copy(extra = """{"__rumbo_ausentes":["moneda"],"raro":0.1234567890123456789}"""))
        val portfolio = sync.portfolioEditor
        fun extra() = read("productos", "web").getJSONObject("extra")
        portfolio.saveProduct("web", fund)
        assertTrue("0.1234567890123456789" in requireNotNull(dao.producto("web")?.extra))
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertTrue(extra().has("__rumbo_ausentes"))
        assertFalse(extra().has("raro"))
        portfolio.saveProduct("web", fund.copy(moneda = "USD"))
        portfolio.saveProduct("web", fund.copy(moneda = "USD", nombre = "Otra edición"))
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertFalse(extra().has("__rumbo_ausentes"))
        assertEquals("Otra edición", read("productos", "web").getString("nombre"))
        assertTrue(server.writes.none { PRODUCT_CHANGES in it.body.orEmpty() })
    }
}
