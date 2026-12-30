package com.mipatrimonio.app.data.sync

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class InvestmentOutboxMergeTest : PortfolioSyncTest() {
    @Test fun altaSiFaltaLaFilaYCompatibilidadConLaColaAnterior() = completeRows()
    @Test fun filasCompletasCifradas() { encrypted(); completeRows() }

    private fun completeRows() = runBlocking {
        profile()
        connect()
        val editor = sync.portfolioEditor
        val original = fund.copy(gestora = "Gestora")
        val id = editor.saveProduct(product = original)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        editor.saveProduct(id, original.copy(nombre = "Renombrado"))
        server.tables.getValue("productos").remove(id)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals("Gestora", read("productos", id).getJSONObject("extra").getString("gestora"))

        editor.saveProduct(id, original.copy(gestora = "Otra"))
        val legacy = JSONObject(dao.outboxFor("productos").single().json)
        assertNotNull(legacy.remove(PRODUCT_CHANGES))
        dao.replaceOutbox("productos", id, legacy.toString(), 1L)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals("Otra", read("productos", id).getJSONObject("extra").getString("gestora"))
        assertEquals("POST", server.writes.last { it.pathAndQuery.startsWith("/rest/v1/productos") }.method)
        assertTrue(server.writes.none { PRODUCT_CHANGES in it.body.orEmpty() })
    }

    @Test fun cambiosPorMes() = monthlyChanges(rename = false)
    @Test fun cambiosPorMesCifrados() { encrypted(); monthlyChanges(rename = false) }
    @Test fun soloNombre() = monthlyChanges(rename = true)
    @Test fun soloNombreCifrado() { encrypted(); monthlyChanges(rename = true) }

    private fun monthlyChanges(rename: Boolean) = runBlocking {
        profile()
        connect()
        val editor = sync.portfolioEditor
        val product = LocalProduct("Capital", "private_equity", gestora = "Primera")
        val id = editor.saveProduct(product = product)
        val edited = product.copy(nombre = "Capital privado")
        editor.saveProduct(id, edited)
        sync.crearCompra(id, LocalDate.of(2025, 3, 1), 10000, BigDecimal.ONE)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        fun remote() = read("productos", id)
        fun rates() = remote().getJSONObject("extra").getJSONObject("rendimientos")
        assertEquals(edited.nombre, remote().getString("nombre"))
        assertEquals("Primera", remote().getJSONObject("extra").getString("gestora"))
        assertEquals(1, server.writes.count { it.pathAndQuery.startsWith("/rest/v1/productos") && it.method == "POST" })

        fun web(april: Int) = seed("productos", """{
            "id":"$id","perfil_id":"p","nombre":"Nombre de la web","corto":"Capital","tipo":"private_equity","fuente":"manual",
            "moneda":"EUR","extra":{"gestora":"Nueva","rendimientos":{"2025-04":$april},
            "expoManual":{"paises":[["España",40],["Francia",60]]}}
        }""")
        web(2)
        if (rename) {
            editor.saveProduct(id, edited.copy(nombre = "Capital revisado"))
            assertEquals("""{"nombre":"Capital revisado","corto":"Capital revisado"}""",
                JSONObject(dao.outboxFor("productos").single().json).getJSONObject(PRODUCT_CHANGES).toString())
            assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
            assertEquals("Capital revisado", remote().getString("nombre"))
            assertEquals(2, rates().getInt("2025-04"))
            assertEquals("Nueva", remote().getJSONObject("extra").getString("gestora"))
            assertEquals(40, remote().getJSONObject("extra").getJSONObject("expoManual").getJSONArray("paises").getJSONArray(0).getInt(1))
            assertTrue(server.writes.none { PRODUCT_CHANGES in it.body.orEmpty() })
            return@runBlocking
        }
        editor.saveReturn(id, "2025-05", "3", "103")
        val delta = JSONObject(dao.outboxFor("productos").single().json).getJSONObject(PRODUCT_CHANGES)
        assertEquals(setOf("extra"), delta.keys().asSequence().toSet())
        editor.saveReturn(id, "2025-06", "1", "104")
        val months = JSONObject(dao.outboxFor("productos").single().json).getJSONObject(PRODUCT_CHANGES)
            .getJSONObject("extra").getJSONObject("rendimientos")
        assertEquals(setOf("2025-05", "2025-06"), months.keys().asSequence().toSet())
        var attempts = 0
        transport = SyncTransport { request ->
            if (request.method == "PATCH" && request.pathAndQuery.startsWith("/rest/v1/productos") &&
                attempts++ == 0) web(4)
            server.handle(request)
        }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(2, attempts)
        assertEquals(4, rates().getInt("2025-04"))
        assertEquals(3, rates().getInt("2025-05"))
        assertEquals(1, rates().getInt("2025-06"))
        assertEquals("Nombre de la web", remote().getString("nombre"))
        assertEquals("Nombre de la web", dao.producto(id)?.nombre)

        editor.deleteReturn(id, "2025-05")
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertEquals(4, rates().getInt("2025-04"))
        assertFalse(rates().has("2025-05"))
        assertTrue(server.writes.none { PRODUCT_CHANGES in it.body.orEmpty() })
    }

    @Test fun renombrarNoReescribeElRepartoDeLaWeb() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Fondo","tipo":"fondo","fuente":"manual","moneda":"EUR","extra":{"clase":"Fondo","expoManual":{"paises":[["España",100]]}}}""")
        connect()
        val local = requireNotNull(dao.producto("web")).toLocalProduct()
        sync.portfolioEditor.saveProduct("web", local.copy(nombre = "Otro", corto = "Otro"))
        val changes = JSONObject(dao.outboxFor("productos").single().json).getJSONObject(PRODUCT_CHANGES)
        assertEquals(setOf("nombre", "corto"), changes.keys().asSequence().toSet())
        sync.portfolioEditor.saveProduct("web", local.copy(paises = emptyList()))
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertFalse(read("productos", "web").getJSONObject("extra").has("expoManual"))
    }

    @Test fun corregirLaCompraEstimada() = purchase()
    @Test fun corregirLaCompraEstimadaCifrada() { encrypted(); purchase() }

    private fun purchase() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Fondo","tipo":"fondo",
            "fuente":"yahoo","codigo":"ABC","moneda":"EUR"}""")
        fun seedPurchase(note: String) = seed("movimientos", """{
            "id":"m","perfil_id":"p","producto_id":"web","fecha":"$day","tipo":"compra",
            "unidades":5,"importe":100,"origen":"notificacion",
            "extra":{"aviso":"$note","unidadesEstimadas":true,"precioEstimacion":20}
        }""")
        seedPurchase("original")
        connect()
        sync.editarMovimientoInversion("m", day, 10000, BigDecimal("5.000"), null, null, "Nota")
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        val previous = read("movimientos", "m")
        assertEquals("Nota", previous.getString("nota"))
        assertTrue(ESTIMATED_UNITS.all(previous.getJSONObject("extra")::has))

        sync.editarMovimientoInversion("m", day, 10000, BigDecimal("6.25"), null, null, "Nota")
        var attempts = 0
        transport = SyncTransport { request ->
            if (request.method == "PATCH" && attempts++ == 0) seedPurchase("actualizado")
            server.handle(request)
        }
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals(2, attempts)
        val saved = read("movimientos", "m")
        assertEquals(0, saved.getString("unidades").toBigDecimal().compareTo(BigDecimal("6.25")))
        val extra = saved.getJSONObject("extra")
        assertEquals("actualizado", extra.getString("aviso"))
        assertFalse(ESTIMATED_UNITS.any(extra::has))
        assertTrue(dao.outboxFor("movimientos").isEmpty())
    }

    @Test fun conservarDatosWeb() = product()
    @Test fun conservarDatosWebCifrados() { encrypted(); product() }

    private fun product() = runBlocking {
        profile()
        fun seedProduct(value: String) = seed("productos", """{
            "id":"web","perfil_id":"p","nombre":"Fondo","tipo":"fondo","fuente":"manual",
            "moneda":"EUR","extra":{"gestora":"Anterior","web":{"campo":"$value"}}
        }""")
        seedProduct("original")
        connect()
        sync.portfolioEditor.saveProduct("web", fund.copy(gestora = null))
        seedProduct("cambio simultáneo")
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        val saved = read("productos", "web")
        assertEquals(fund.nombre, saved.getString("nombre"))
        for (extra in listOf(saved.getJSONObject("extra"), JSONObject(requireNotNull(dao.producto("web")?.extra)))) {
            assertFalse(extra.has("gestora"))
            assertEquals("cambio simultáneo", extra.getJSONObject("web").getString("campo"))
        }
        assertTrue(dao.outboxFor("productos").isEmpty())
    }
}
