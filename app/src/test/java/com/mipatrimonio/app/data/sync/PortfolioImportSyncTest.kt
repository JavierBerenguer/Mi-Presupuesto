package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.importer.investments.ImportCases
import com.mipatrimonio.app.data.importer.investments.PortfolioImport
import com.mipatrimonio.app.data.importer.investments.MercadoImportacion
import com.mipatrimonio.app.data.importer.investments.Registro
import com.mipatrimonio.app.data.importer.investments.ResultadoImportacion
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Importar extractos y la plantilla con la cuenta conectada: la nube queda como si lo hubiera hecho la web. */
internal class PortfolioImportSyncTest : PortfolioSyncTest() {
    private val tables = listOf("productos", "movimientos", "valoraciones")
    private val head = "fecha;isin;movimiento;unidades;importe;cuenta"
    private val market = object : MercadoImportacion {
        override suspend fun buscar(identificador: String): Registro =
            mapOf("fuente" to "yahoo", "codigo" to identificador, "nombre" to "ETF $identificador", "tipo" to "etf")
        override suspend fun serie(producto: Registro) = error("No se esperaba una cotización")
        override suspend fun cambio(moneda: String) = error("No se esperaba una divisa")
    }

    private fun imports(source: MercadoImportacion = market) =
        PortfolioImport(db, sync.portfolioEditor, sync::receiveForImport) { source }

    private suspend fun PortfolioImport.text(value: String) = preview(false, emptyList(), value)

    private suspend fun sendAll() {
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        assertFalse(sync.importUnsent.first())
    }

    private fun live(table: String) = server.rows(table).filterValues { it.isNull("deleted_at") }.keys.map { read(table, it) }

    // Los casos compartidos con la web.

    /** Las filas sin sus ids ni sus horas: cada producto se nombra por lo que es. */
    private fun canonical(rows: Map<String, List<JSONObject>>): Map<String, List<String>> {
        val names = rows.getValue("productos").associate { it.getString("id") to "${it.get("nombre")}/${it.opt("codigo")}/${it.opt("identificador")}" }
        fun text(value: Any?): String? = when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> value.keys().asSequence().toList().sorted().mapNotNull { key -> text(value.get(key))?.let { "$key=$it" } }.toString()
            is JSONArray -> List(value.length()) { text(value.get(it)) }.toString()
            // La web guarda algún porcentaje con el error de sus decimales binarios.
            is Number -> value.toString().toBigDecimal().round(MathContext(12)).let { if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString() }
            else -> names[value] ?: value.toString()
        }
        return tables.associateWith { table ->
            val fields = CloudCipher.columns.getValue(table) + setOf("producto_id", "destino_id", "cuenta_id", "fecha", "perfil_id")
            rows.getValue(table).map { row -> text(JSONObject().apply { fields.filter(row::has).forEach { put(it, row.get(it)) } })!! }.sorted()
        }
    }

    private fun JSONObject.tables() = tables.associateWith { name -> getJSONArray(name).let { rows -> List(rows.length()) { rows.getJSONObject(it) } } }
    private fun cloud() = canonical(tables.associateWith(::live))

    @Suppress("UNCHECKED_CAST")
    private fun sharedCases(names: (String) -> Boolean, encrypt: Boolean = false, atLeast: Int = 1) = runBlocking {
        val source = ImportCases()
        val rows = ImportCases.resource("casos_importar_nube.json.gz")
        val expected = rows.getJSONObject("casos")
        val differences = mutableListOf<String>()
        val accounts = (source.root["cartera"] as Registro)["productos"].let { it as List<Registro> }.filter { it["cuentaAppId"] != null }

        /** Importa el caso en un móvil recién conectado a una nube con esa cartera y devuelve cómo queda. */
        suspend fun import(name: String, start: JSONObject, times: Int = 1): List<Map<String, List<String>>> {
            db.close()
            db = database()
            server = FakeSupabase().apply { checkPortfolioKeys = true }
            if (encrypt) encrypted() else { vault = device(); sync = repository(db, settings, vault) }
            profile()
            for (account in accounts) {
                val id = account["cuentaAppId"].toString()
                db.accountDao().upsert(AccountEntity(id, account["nombre"].toString(), "OTRA", account["moneda"].toString(), 0, false, 0, 0))
                seed("cuentas_app", """{"id":"$id","perfil_id":"p","nombre":"${account["nombre"]}","tipo":"otra","moneda":"${account["moneda"]}"}""")
            }
            start.tables().forEach { (table, values) -> values.forEach { seed(table, it.toString()) } }
            connect()
            val case = source.cases.getValue(name)
            val statement = case["origen"] == "myinvestor"
            return List(times) {
                val repo = imports(source.market)
                val files = source.files(case)
                val text = case["texto"] as String?
                val answers = source.answers(case, repo.preview(statement, files, text).previa)
                repo.preview(statement, files, text, answers)
                repo.confirm()
                sendAll()
                sync.synchronize()
                cloud()
            }.also { sync.signOut() }
        }
        val chosen = expected.keys().asSequence().filter(names).toList()
        assertTrue(chosen.size >= atLeast)
        for (name in chosen) {
            val web = expected.getJSONObject(name)
            val once = canonical(web.getJSONObject("despues").tables())
            val twice = canonical(web.getJSONObject("repetida").tables())
            val results = runCatching {
                import(name, rows.getJSONObject("antes"), times = 2) + import(name, web.getJSONObject("despues"))
            }.getOrElse { throw AssertionError(name, it) }
            for ((label, pair) in mapOf("primera" to (once to results[0]), "repetida" to (twice to results[1]), "tras la web" to (twice to results[2]))) {
                for (table in tables) if (pair.first[table] != pair.second[table]) {
                    differences += "$name, $label, $table\n web ${pair.first.getValue(table) - pair.second.getValue(table).toSet()}\n app ${pair.second.getValue(table) - pair.first.getValue(table).toSet()}"
                }
            }
        }
        assertTrue("${differences.size} de ${chosen.size * 9}\n" + differences.take(6).joinToString("\n"), differences.isEmpty())
    }

    @Test fun plantillasComoLaWeb() = sharedCases({ "extracto" !in it && "traspaso" !in it })
    @Test fun extractosComoLaWeb() = sharedCases({ "extracto" in it || "traspaso" in it })
    @Test fun comoLaWebCifrado() = sharedCases({ it in setOf("variado", "traspaso, estimada", "traspaso, una por lote", "azar 8") }, encrypt = true, atLeast = 4)

    // Cortes, choques y permisos.

    /** El móvil guarda, sin subir, una operación que también está en la cuenta: la recepción la salta. */
    @Test fun unaOperacionQueElMovilNoMuestraNoSeImportaOtraVez() = runBlocking {
        val fund = sync.portfolioEditor.saveProduct(product = LocalProduct("Fondo", "fondo"))
        val op = sync.crearCompra(fund, LocalDate.of(2025, 3, 10), 10_000, BigDecimal("2"))
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"ETF ABC","tipo":"etf","fuente":"yahoo","codigo":"ABC","moneda":"EUR","identificador":"ABC"}""")
        seed("movimientos", """{"id":"$op","perfil_id":"p","producto_id":"web","tipo":"compra","fecha":"2025-03-10",
            "unidades":2,"importe":100,"origen":"importacion"}""")
        connect()
        assertEquals(1, sync.localPortfolioOffer.first()?.collisions)
        val csv = "$head\n10/03/25;ABC;compra;2;100;"
        val error = runCatching { imports().text(csv) }.exceptionOrNull()
        assertTrue(error.toString(), error is IllegalArgumentException && "aún no muestra" in error.message.orEmpty())
        assertEquals(1, server.rows("movimientos").size)
        // Al vaciar las del móvil se recibe y ya consta como anotada.
        sync.signOut()
        sync.portfolioEditor.clear(sync.portfolioEditor.clearEffect())
        connect()
        assertEquals(1, imports().text(csv).previa["repetidos"])
    }

    @Test fun unaOperacionQueFaltabaSeVuelveAPedirAntesDeImportar() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"ETF ABC","tipo":"etf","fuente":"yahoo","codigo":"ABC","moneda":"EUR","identificador":"ABC"}""")
        seed("movimientos", """{"id":"11111111-1111-1111-1111-111111111111","perfil_id":"p","producto_id":"web","tipo":"compra",
            "fecha":"2025-03-10","unidades":2,"importe":100,"origen":"importacion"}""")
        connect()
        // El móvil ya pasó de largo esa hora y no la volvería a recibir.
        dao.deleteMovimientosOf(listOf("p"))
        dao.upsertCursor(SyncCursorEntity("movimientos", "2099-01-01T00:00:00+00:00"))
        sync.synchronize()
        assertTrue(dao.movimientosOf("p").isEmpty())
        assertEquals(1, imports().text("$head\n10/03/25;ABC;compra;2;100;").previa["repetidos"])
    }

    @Test fun unCorteTrasEnviarLosProductosContinuaSinRepetir() = runBlocking {
        profile()
        connect()
        val repo = imports()
        repo.text("$head\n10/03/25;ABC;compra;2;100;\n11/03/25;XYZ;compra;1;50;\n12/03/25;ABC;venta;1;60;")
        repo.confirm()
        assertTrue(sync.importUnsent.first())
        assertTrue(server.rows("productos").isEmpty())
        transport = SyncTransport { request ->
            if (request.method == "POST" && "/movimientos?" in request.pathAndQuery) throw SyncConnectionException("Sin red")
            server.handle(request)
        }
        assertEquals(OutboxResult.RETRY, sync.processOutboxBatch())
        assertEquals(2, server.rows("productos").size)
        assertTrue(server.rows("movimientos").isEmpty())
        // La nube guarda la operación, pero la respuesta no llega.
        transport = SyncTransport { request ->
            if (request.method == "POST" && "/movimientos?" in request.pathAndQuery) server.disconnectAfterWrite = true
            server.handle(request)
        }
        assertEquals(OutboxResult.RETRY, sync.processOutboxBatch())
        transport = SyncTransport { server.handle(it) }
        sync.synchronize()
        sendAll()
        assertEquals(3, live("movimientos").size)
        assertEquals(3, sync.movimientos.first().size)
        assertEquals(dao.movimientosOf("p").map { it.id }.toSet(), server.rows("movimientos").keys)
    }

    @Test fun unCambioEnLaNubeTrasRevisarObligaAVolverAHacerlo() = runBlocking {
        profile()
        cloudProduct()
        connect()
        val repo = imports()
        repo.text("$head\n10/03/25;ABC;compra;2;100;")
        seed("movimientos", """{"id":"m","perfil_id":"p","producto_id":"web","fecha":"2025-01-01","tipo":"compra","unidades":1,"importe":10,"origen":"escritorio"}""")
        val error = runCatching { repo.confirm() }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException && "han cambiado" in error.message.orEmpty())
        assertFalse(sync.importUnsent.first())
        assertEquals(listOf("web"), dao.productosForBackup("p").map { it.id })
        repo.text("$head\n10/03/25;ABC;compra;2;100;")
        repo.confirm()
        sendAll()
        assertEquals(2, live("movimientos").size)
    }

    @Test fun sinRecibirLaNubeNoSeRevisaNiSeConfirma() = runBlocking {
        profile()
        connect()
        val repo = imports()
        val text = "$head\n10/03/25;ABC;compra;2;100;"
        repo.text(text)
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        assertTrue(runCatching { repo.confirm() }.exceptionOrNull() is SyncConnectionException)
        assertTrue(runCatching { repo.text(text) }.exceptionOrNull() is SyncConnectionException)
        transport = SyncTransport { SyncHttpResponse(401, "{}") }
        server.sessionExpired = true
        assertTrue(runCatching { repo.text(text) }.exceptionOrNull() is SyncSessionExpiredException)
        assertTrue(dao.productosForBackup("p").isEmpty())
        assertFalse(sync.importUnsent.first())
    }

    @Test fun sinPoderAbrirElCifradoNoSeImporta() = runBlocking {
        encrypted()
        profile()
        connect()
        val repo = imports()
        repo.text("$head\n10/03/25;ABC;compra;2;100;")
        server.authorized = false
        assertTrue(runCatching { repo.confirm() }.exceptionOrNull() is CloudAccessException)
        assertTrue(dao.productosForBackup("p").isEmpty())
        assertFalse(sync.importUnsent.first())
    }

    @Test fun primeroSaleLoPendienteYSiNoSaleNoSeImporta() = runBlocking {
        profile()
        cloudProduct()
        connect()
        val text = "$head\n10/03/25;ABC;compra;2;100;"
        val first = sync.crearCompra("web", day, 10000, 1.toBigDecimal())
        val repo = imports()
        repo.text(text)
        assertEquals(setOf(first), server.rows("movimientos").keys)
        val second = sync.crearCompra("web", day, 20000, 1.toBigDecimal())
        server.rejectedIds += second
        val error = runCatching { repo.text(text) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException && "sin enviar" in error.message.orEmpty())
        assertTrue(runCatching { repo.confirm() }.isFailure)
        assertEquals(1, dao.productosForBackup("p").size)
    }

    @Test fun elArchivoSustituyeLaEstimacionCifradaYRespetaLaOtraFilaExacta() = runBlocking {
        encrypted()
        profile()
        seed("productos", """{"id":"abc","perfil_id":"p","nombre":"Mi ETF","tipo":"etf","fuente":"yahoo","codigo":"ABC","identificador":"ABC","moneda":"EUR"}""")
        for ((id, units) in listOf("estimada" to 5, "exacta" to 8)) {
            seed("movimientos", """{"id":"$id","perfil_id":"p","producto_id":"abc","fecha":"2025-03-10","tipo":"compra",
                "unidades":$units,"importe":100,"origen":"notificacion","extra":{"aviso":"$id","unidadesEstimadas":true,"precioEstimacion":20}}""")
        }
        connect()
        val repo = imports()
        val csv = "$head\n10/03/25;ABC;compra;7;100;\n10/03/25;ABC;compra;8;100;"
        assertEquals(2, repo.text(csv).previa["completados"])
        repo.confirm()
        sendAll()
        assertEquals(2, live("movimientos").size)
        for ((id, units) in listOf("estimada" to 7, "exacta" to 8)) {
            val row = read("movimientos", id)
            assertEquals(units, row.getInt("unidades"))
            val extra = row.getJSONObject("extra")
            assertEquals(id, extra.getString("aviso"))
            assertFalse(extra.has("unidadesEstimadas"))
            assertFalse(extra.has("precioEstimacion"))
        }
        assertEquals(2, repo.text(csv).previa["repetidos"])
    }

    @Test fun completarUnidadesConservaElRestoYLosSaldosSuId() = completes()
    @Test fun completarUnidadesConservaElRestoYLosSaldosSuIdCifrado() { encrypted(); completes() }

    private fun completes() = runBlocking {
        profile()
        db.accountDao().upsert(AccountEntity(account, "Banco", "OTRA", "EUR", 50000, false, 0, 0))
        seed("productos", """{"id":"abc","perfil_id":"p","nombre":"Mi ETF","tipo":"etf","fuente":"yahoo","codigo":"ABC","identificador":"ABC","moneda":"EUR"}""")
        seed("productos", """{"id":"piso","perfil_id":"p","nombre":"Piso","tipo":"inmueble","fuente":"manual","moneda":"EUR"}""")
        seed("movimientos", """{"id":"m","perfil_id":"p","producto_id":"abc","fecha":"2025-03-10","tipo":"compra","unidades":0,
            "importe":100,"comision":1.5,"origen":"notificacion","nota":"Aviso","extra":{"aviso":"n1"}}""")
        seed("valoraciones", """{"id":"v","perfil_id":"p","producto_id":"piso","fecha":"2025-03-11","valor":10,"aportado":7}""")
        connect()
        val created = read("movimientos", "m").getString("created_at")
        val repo = imports()
        val report = repo.preview(false, emptyList(), "fecha;isin;nombre;tipo producto;movimiento;unidades;importe;cuenta\n" +
            "10/03/25;ABC;;;compra;2;100;\n11/03/25;;Piso;inmueble;saldo;;20;\n12/03/25;ABC;;;venta;1;60;Banco").previa
        assertEquals(listOf(1, 1, 1, emptyList<Any>()), listOf("completados", "añadidos", "saldos", "errores").map(report::get))
        repo.confirm()
        sendAll()
        val movement = read("movimientos", "m")
        assertEquals(listOf("2", "100", "1.5", "notificacion", "Aviso", "n1", created), listOf("unidades", "importe", "comision").map {
            movement.get(it).toString().toBigDecimal().stripTrailingZeros().toPlainString()
        } + movement.getString("origen") + movement.getString("nota") + movement.getJSONObject("extra").getString("aviso") + movement.getString("created_at"))
        val value = live("valoraciones").single()
        assertEquals("v", value.getString("id"))
        assertEquals(listOf(20, 7), listOf(value.getInt("valor"), value.getInt("aportado")))
        // La venta entra en la cuenta y su saldo se vuelve a publicar.
        assertEquals(560, read("cuentas_app", account).getInt("saldo"))
    }

    @Test fun masDeQuinientasFilas() = runBlocking {
        profile()
        connect()
        val rows = (0 until 620).joinToString("\n") { "${day.minusDays(it + 1L)};ABC;compra;1;${100 + it};" }
        repeat(2) {
            val repo = imports()
            repo.text("$head\n$rows")
            if (it == 0) repo.confirm() else assertEquals(620, repo.text("$head\n$rows").previa["repetidos"])
            sendAll()
            assertEquals(620, live("movimientos").size)
        }
    }

    @Test fun laVersionLiteNoImporta() = runBlocking {
        profile()
        connect()
        settings.repository.setLiteMode(true)
        assertTrue(runCatching { imports().text("$head\n10/03/25;ABC;compra;2;100;") }.isFailure)
        assertTrue(dao.productosForBackup("p").isEmpty())
    }
}
