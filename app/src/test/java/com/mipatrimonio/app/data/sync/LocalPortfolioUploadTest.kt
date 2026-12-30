package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.importer.NeverlessCsvValidation
import com.mipatrimonio.app.data.importer.NeverlessRepository
import com.mipatrimonio.app.data.importer.validateNeverlessCsv
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class LocalPortfolioUploadTest : PortfolioSyncTest() {
    @Test fun neverlessConservaElIdentificadorYElSaldoAlSubirYReimportar() = runBlocking {
        profile()
        LedgerRepository(db) { 1000L }.saveAccount(
            Account(account, "Neverless", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false),
        )
        sync.portfolioEditor.saveProduct(
            product = LocalProduct("Bitcoin", "cripto", fuente = "yahoo", codigo = "BTC-EUR"),
        )
        val csv = """
            ID,Date,Type,Asset received,Amount received,Asset sent,Amount sent,Asset of the fee,Fee,Description,USD price of asset received,USD price of asset sent
            cash,2025-12-01,Deposit,EUR,100
            buy,2025-12-02,Trade,BTC,0.01,EUR,40
        """.trimIndent()
        val table = (validateNeverlessCsv(csv.toByteArray()) as NeverlessCsvValidation.Valid).table
        val importer = NeverlessRepository(db, settings.repository, sync, now = { 1767355200000L })
        val saved = importer.confirm(importer.preview(table))
        assertEquals(1, saved.operations.size)
        assertEquals(6000L, saved.balances.values.single())

        connect()
        assertTrue(sync.uploadLocalPortfolio())
        val movement = server.rows("movimientos").values.single()
        val extra = movement.getJSONObject("extra")
        assertEquals("neverless", extra.getString("origen"))
        assertEquals("buy", extra.getString(NEVERLESS_ID))
        val balance = server.rows("saldos_cuenta").values.single()
        assertEquals(account, balance.getString("cuenta_id"))
        assertEquals("2025-12-02", balance.getString("fecha"))
        assertEquals(6000L, MoneyMath.toMinor(balance.getString("saldo").toBigDecimal(), "EUR"))

        val repeated = importer.confirm(importer.preview(table))
        assertTrue(repeated.operations.isEmpty())
        assertTrue(repeated.balances.isEmpty())
        assertEquals(1, repeated.duplicates)
        assertEquals(1, repeated.existingBalances)
        assertEquals(0, repeated.changed)
        assertEquals(0, repeated.changedBalances)
    }

    @Test fun conservaLaCarteraAlConectar() = isolation()
    @Test fun conservaLaCarteraAlConectarConCifrado() { encrypted(); isolation() }

    private fun isolation() = runBlocking {
        profile()
        cloudProduct()
        val id = sync.portfolioEditor.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        sync.portfolioEditor.saveValuation(null, id, day, 130, 100)
        sync.portfolioEditor.goals.saveMilestones(listOf(12300L))
        val date = day.toString()
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, date, "1", "Fondos", "2026-01-02T00:00:00Z")))
        dao.upsertCierres(listOf(SyncCierreEntity(id, date, "1")))
        dao.upsertHistorico(listOf(SyncHistoricoEntity("p:$id", date)))
        val original = dao.producto(id)
        connect()
        // El refresco de precios solo conoce el catálogo remoto.
        dao.deleteProductPrices(listOf(id))
        assertEquals("web", sync.productos.first().single().id)
        assertFalse(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        assertFalse(sync.uploadLocalPortfolio())
        assertTrue(server.writes.isEmpty())
        sync.signOut()
        assertEquals(original, sync.productos.first().single())
        assertEquals(op, sync.movimientos.first().single().id)
        assertEquals(130L, sync.portfolioEditor.valuations.first().single().valorMinor)
        assertEquals(listOf(12300L), sync.portfolioEditor.goals.load().milestonesMinor)
        assertEquals(id, dao.allPrecios().single().productoId)
        assertEquals(id, dao.cierreIds().single())
        assertEquals("p:$id", dao.historico().single().clave)
    }

    @Test fun productoNuevoEntreLaSincronizacionYElEnvio() = runBlocking {
        profile()
        val id = sync.portfolioEditor.saveProduct(product = fund)
        connect()
        assertTrue(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        transport = SyncTransport { request ->
            server.handle(request).also {
                if (request.pathAndQuery.startsWith("/rest/v1/ajustes_cartera?")) cloudProduct()
            }
        }
        assertFalse(sync.uploadLocalPortfolio())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }

    @Test fun subeEnviosSinReemplazarLosAjustesDeLaWeb() = uploadMoves()
    @Test fun subeEnviosConCifrado() { encrypted(); uploadMoves() }
    @Test fun reintentaEnviosTrasPerderLaRespuesta() = uploadMoves(interrupt = true)
    @Test fun reintentaEnviosCifradosTrasPerderLaRespuesta() { encrypted(); uploadMoves(interrupt = true) }

    private fun uploadMoves(interrupt: Boolean = false) = runBlocking {
        profile()
        val editor = sync.portfolioEditor
        val ledger = LedgerRepository(db) { 1000L }
        for (id in listOf(account, "destino")) {
            ledger.saveAccount(Account(id, id, AccountType.OTRA, "EUR", 50000, false, 1, institution = id))
        }
        val destination = SyncRepository.accountIdToRemoteId("destino")
        val product = editor.saveProduct(product = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F"))
        sync.crearCompra(product, day, 10000, BigDecimal.TEN, cuentaId = account)
        editor.goals.saveMilestones(listOf(12300L))
        repeat(2) { editor.accountMoves.move(product, day, BigDecimal.ONE, account, destination) }
        val ids = editor.accountMoves.moves(product, day).rows.map { it.id }.toSet()
        assertEquals(2, ids.size)
        seed("ajustes_cartera", """{"perfil_id":"p","datos":{"hitos":[200],"traspasosCartera":[
            {"id":"web","producto":"$product","fecha":"$day","unidades":1,"desde":"$account","hasta":"$destination"}]}}""")
        connect()
        if (interrupt) {
            transport = SyncTransport { request ->
                val response = server.handle(request)
                if (request.method == "PATCH" && "/ajustes_cartera?" in request.pathAndQuery) {
                    throw SyncConnectionException("Respuesta perdida")
                }
                response
            }
        }
        assertTrue(sync.uploadLocalPortfolio())
        assertNull(dao.goalsFor(LOCAL_PROFILE))
        if (interrupt) {
            val pending = dao.outboxFor("ajustes_cartera")
            assertEquals(ids.map { "p:$MOVES:$it" }.toSet(), pending.map { it.filaId }.toSet())
            assertEquals(2, read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray(MOVES).length())
            assertEquals(ids + "web", editor.accountMoves.observe(product, day).first().rows.map { it.id }.toSet())
            transport = SyncTransport { server.handle(it) }
            sync.synchronize()
        }
        assertTrue(dao.outboxFor("ajustes_cartera").isEmpty())
        val data = read("ajustes_cartera", "p").getJSONObject("datos")
        assertEquals(200, data.getJSONArray("hitos").getInt(0))
        val rows = data.getJSONArray(MOVES)
        assertEquals(3, rows.length())
        assertEquals(ids + "web", (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }.toSet())
    }

    @Test fun subeObjetivoYComprasSinPerderElAlquilerCifrado() = runBlocking {
        encrypted()
        profile()
        seed("ajustes_cartera", """{"perfil_id":"p","datos":{"objetivo":{"activo":false,"importe":null,"etiqueta":"Mi objetivo"},"hitos":[200],"periodicas":[
            {"tipo":"alquiler","producto":"piso","dia":2},{"producto":"otro","dia":1,"importe":5,"ultima":"2025-02-01"}
        ]}}""")
        val editor = sync.portfolioEditor
        val id = editor.saveProduct(product = fund)
        editor.goals.saveTarget(WealthTarget(true, 450000L, "Viaje"))
        editor.createPeriodic(PeriodicRequest(id, "12.34", "2", day, day))
        connect()
        assertTrue(sync.uploadLocalPortfolio())
        val data = read("ajustes_cartera", "p").getJSONObject("datos")
        assertEquals(200, data.getJSONArray("hitos").getInt(0))
        assertEquals("Viaje", data.getJSONObject("objetivo").getString("etiqueta"))
        val rules = data.getJSONArray("periodicas")
        assertEquals(3, rules.length())
        assertEquals("alquiler", rules.getJSONObject(0).getString("tipo"))
        assertEquals("otro", rules.getJSONObject(1).getString("producto"))
        assertEquals(id, rules.getJSONObject(2).getString("producto"))
    }

    @Test fun conservaElObjetivoCreadoEnLaWebDuranteLaSubida() = runBlocking {
        encrypted()
        profile()
        sync.portfolioEditor.saveProduct(product = fund)
        sync.portfolioEditor.goals.saveTarget(WealthTarget(true, 450000L, "Viaje"))
        connect()
        transport = SyncTransport { request ->
            if (request.method == "POST" && "/productos?" in request.pathAndQuery) {
                seed("ajustes_cartera", """{"perfil_id":"p","datos":{
                    "objetivo":{"activo":true,"importe":123,"etiqueta":"Web","elegido":true}}}""")
            }
            server.handle(request)
        }
        assertTrue(sync.uploadLocalPortfolio())
        val data = read("ajustes_cartera", "p").getJSONObject("datos")
        assertEquals(WealthTarget(true, 12300L, "Web"), GoalRules.readTarget(data))
        assertEquals(GoalRules.readTarget(data), sync.portfolioEditor.goals.load().target)
        assertTrue(dao.outboxFor("ajustes_cartera").isEmpty())
    }

    @Test fun conservaObjetivosExistentes() = runBlocking {
        profile()
        seed("ajustes_cartera", """{"perfil_id":"p","datos":{"hitos":[200],
            "objetivo":{"activo":true,"importe":123,"etiqueta":"Web","elegido":true}}}""")
        sync.portfolioEditor.saveProduct(product = fund)
        sync.portfolioEditor.goals.saveTarget(WealthTarget(true, 450000L, "Viaje"))
        sync.portfolioEditor.goals.saveMilestones(listOf(12300L))
        connect()
        assertTrue(sync.uploadLocalPortfolio())
        assertEquals(200, read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("hitos").getInt(0))
        assertEquals(WealthTarget(true, 12300L, "Web"), sync.portfolioEditor.goals.load().target)
    }

    @Test fun productoBorradoEnLaCuentaTambienImpideLaSubida() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","deleted_at":"2026-01-01T00:00:00Z"}""")
        val id = sync.portfolioEditor.saveProduct(product = fund)
        connect()
        assertFalse(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        assertFalse(sync.uploadLocalPortfolio())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }

    @Test fun dividendoRepetidoNoDetieneCuentasNiApuntes() = runBlocking {
        profile()
        cloudProduct()
        val id = sync.portfolioEditor.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        dao.upsertMovimiento(requireNotNull(dao.movimiento(op)).copy(tipo = "dividendo", unidades = "0"))
        seed("movimientos", """{"id":"$op","perfil_id":"p","producto_id":"web","tipo":"dividendo",
            "fecha":"$day","unidades":0,"importe":2,"origen":"importacion"}""")
        seed("cuentas_app", """{"id":"$account","perfil_id":"p","nombre":"Banco"}""")
        val entry = "22222222-2222-2222-2222-222222222222"
        seed("apuntes", """{"id":"$entry","tipo":"GASTO","importe":5,"moneda":"EUR","fecha":"$day",
            "cuenta_id":"$account","descripcion":"Pan","origen":"MANUAL","editado_en":"2026-01-02T00:00:00Z"}""")
        settings.repository.setSyncLedgerEnabled(true)
        connect()
        assertEquals(1, sync.localPortfolioOffer.first()?.collisions)
        assertNull(dao.cursor("movimientos"))
        assertEquals(LOCAL_PROFILE, dao.movimiento(op)?.perfilId)
        assertEquals("Banco", db.accountDao().getById(account)?.name)
        assertEquals(500L, db.transactionDao().getById(entry)?.amountMinor)
        sync.signOut()
        sync.portfolioEditor.clear(sync.portfolioEditor.clearEffect())
        server.events.clear()
        connect()
        assertEquals(1, server.events.count { it == "GET productos" })
        assertEquals(200L, sync.movimientos.first().single().importeMinor)
    }

    @Test fun referenciasAusentesImpidenInclusoCrearElPerfil() = runBlocking {
        val id = sync.portfolioEditor.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        val row = requireNotNull(dao.movimiento(op))
        connect()
        for (invalid in listOf(row.copy(tipo = "traspaso"), row.copy(tipo = "traspaso", destinoId = "ausente"),
            row.copy(cuentaId = account), row.copy(productoId = "ausente"))) {
            dao.upsertMovimiento(invalid)
            assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is PortfolioReferenceException)
            assertEquals(invalid, dao.movimiento(op))
            assertTrue(sync.outbox.first().isEmpty())
            assertTrue(server.writes.isEmpty())
        }
    }

    @Test fun subidaConPerfil() { profile(); roundTrip() }
    @Test fun subidaSinPerfil() = roundTrip()
    @Test fun subidaCifradaConPerfil() { encrypted(); profile(); roundTrip() }
    @Test fun subidaCifradaSinPerfil() { encrypted(); roundTrip() }

    private suspend fun saveAccount() {
        val ledger = LedgerRepository(db) { 1000L }
        ledger.saveAccount(Account(account, "Banco", AccountType.OTRA, "EUR", 50000, false, 1, useInApp = false))
        ledger.saveAccountBalance(AccountBalanceRecord("balance", account, day.minusDays(6), 50000, 1))
    }

    private fun roundTrip() = runBlocking {
        saveAccount()
        val local = sync.portfolioEditor
        val id = local.saveProduct(product = fund)
        val target = local.saveProduct(product = fund.copy(nombre = "Destino"))
        dao.upsertProducto(requireNotNull(dao.producto(id)).copy(extra = """{"otra":42}"""))
        val buy = sync.crearCompra(id, day.minusDays(5), 10000, BigDecimal("10.1234567891"), cuentaId = account)
        val base = requireNotNull(dao.movimiento(buy)).copy(cuentaId = null, unidades = "1", importeMinor = 1000)
        dao.upsertMovimiento(requireNotNull(dao.movimiento(buy)).copy(extra = """{"fechaEstimada":true}"""))
        dao.upsertMovimiento(base.copy(id = "sale", fecha = day.minusDays(4).toEpochDay(), tipo = "venta", origen = "importado"))
        dao.upsertMovimiento(base.copy(id = "div", fecha = day.minusDays(3).toEpochDay(), tipo = "dividendo",
            unidades = "0", retencionMinor = 190, origen = "myinvestor"))
        dao.upsertMovimiento(base.copy(id = "transfer", fecha = day.minusDays(2).toEpochDay(), tipo = "traspaso",
            destinoId = target, unidadesDestino = "2.1234567891", origen = "myinvestor-traspaso",
            extra = """{"paraTraspaso":true,"fechaEstimada":true}"""))
        dao.upsertMovimiento(base.copy(id = "adjust", fecha = day.minusDays(1).toEpochDay(), tipo = "ajuste", total = "true"))
        val valuation = local.saveValuation(null, id, day, 12000, 8000)
        local.goals.saveMilestones(listOf(12300L))
        val ledger = LedgerRepository(db)
        val accounts = ledger.accounts.first()
        val before = BalanceCalculator.balance(accounts.single(), emptyList(), emptyList(), day,
            mapLiquidityMovements(sync.accountMovements.first(), accounts).entries, ledger.accountBalances.first())
        assertEquals(40000L, before)
        fun published() = MoneyMath.toMinor(read("cuentas_app", account).getString("saldo").toBigDecimal(), "EUR")
        connect()
        assertEquals(2, requireNotNull(sync.localPortfolioOffer.first()).count)
        assertTrue(server.rows("productos").isEmpty())
        if (server.rows("perfiles").isNotEmpty()) assertEquals(before, published())
        assertTrue(sync.uploadLocalPortfolio())
        assertEquals(before, published())
        assertTrue(sync.outbox.first().isEmpty())
        val profile = server.rows("perfiles").keys.single()
        assertEquals("Principal", read("perfiles", profile).getString("nombre"))
        val expected = listOf("cuentas_app", "saldos_cuenta", "productos", "movimientos", "valoraciones", "ajustes_cartera")
        assertEquals(expected, server.events.filter { it.startsWith("POST ") }.map { it.removePrefix("POST ") }
            .filter { it in expected }.distinct())
        assertEquals(setOf(id, target), server.rows("productos").keys)
        assertEquals(42, read("productos", id).getJSONObject("extra").getInt("otra"))
        assertEquals(account, read("movimientos", buy).getString("cuenta_id"))
        assertEquals("10.1234567891", read("movimientos", buy).getString("unidades"))
        assertTrue(read("movimientos", "adjust").getBoolean("total"))
        for ((key, origin) in mapOf("sale" to "importado", "div" to "myinvestor", "transfer" to "myinvestor-traspaso")) {
            val row = read("movimientos", key)
            assertEquals("importacion", row.getString("origen"))
            assertEquals(origin, row.getJSONObject("extra").getString("origen"))
        }
        val transfer = read("movimientos", "transfer")
        assertTrue(transfer.getJSONObject("extra").getBoolean("paraTraspaso"))
        assertTrue(transfer.getJSONObject("extra").getBoolean("fechaEstimada"))
        assertEquals(target, transfer.getString("destino_id"))
        assertEquals("2.1234567891", transfer.getString("unidades_destino"))
        assertEquals(123, read("ajustes_cartera", profile).getJSONObject("datos").getJSONArray("hitos").getInt(0))
        assertEquals(80, read("valoraciones", valuation).getInt("aportado"))
        sync.synchronize()
        val secondDb = database()
        try {
            val second = repository(secondDb, otherSettings, device())
            connect(second)
            assertEquals(sync.productos.first(), second.productos.first())
            val rows = second.movimientos.first().associateBy { it.id }
            assertEquals(setOf(buy, "sale", "transfer", "div", "adjust"), rows.keys)
            assertEquals(190L, rows.getValue("div").retencionMinor)
            assertEquals(sync.movimientos.first().associateBy { it.id }, rows)
            assertEquals(dao.valoracionesForBackup(profile), secondDb.syncDao().valoracionesForBackup(profile))
            val summary = (sync.currentPortfolio.first() as PortfolioSummaryResult.Success).summary
            assertEquals(summary.total, (second.currentPortfolio.first() as PortfolioSummaryResult.Success).summary.total)
        } finally {
            secondDb.close()
        }
        sync.editarMovimientoInversion(buy, day.minusDays(5), 10001, BigDecimal("10.1234567891"), null, account, "Cambio")
        assertFalse(JSONObject(dao.outboxFor("movimientos").single().json).has("extra"))
        sync.synchronize()
        val edited = read("movimientos", buy)
        assertEquals("Cambio", edited.getString("nota"))
        assertTrue(edited.getJSONObject("extra").getBoolean("fechaEstimada"))
    }

    @Test fun reinicioTrasCadaEnvio() = restarts()
    @Test fun reinicioTrasCadaEnvioCifrado() { encrypted(); restarts() }

    private fun restarts() = runBlocking {
        val local = sync.portfolioEditor
        val id = local.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day.minusDays(1), 100, BigDecimal.ONE)
        val row = requireNotNull(dao.movimiento(buy))
        repeat(200) { dao.upsertMovimiento(row.copy(id = "op-$it", fecha = day.toEpochDay())) }
        val valuation = local.saveValuation(null, id, day, 130, 100)
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, day.toString(), "1", "Fondos", "2026-01-02T00:00:00Z")))
        local.goals.saveMilestones(listOf(12300L))
        val backup = BackupRepository(db, settings.repository, "test", clock = { 1L })
        val original = backup.export()
        connect()
        val batches = listOf("perfiles", "productos", "movimientos", "movimientos", "valoraciones", "ajustes_cartera")
        for (index in batches.indices) {
            var movementBatch = 0
            transport = SyncTransport { request ->
                val response = server.handle(request)
                if (request.method == "POST" && request.pathAndQuery.startsWith("/rest/v1/${batches[index]}?")) {
                    if (index != 3 || ++movementBatch == 2) throw SyncConnectionException("Respuesta perdida")
                }
                response
            }
            val error = runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull()
            assertTrue("Lote $index: $error", error is SyncConnectionException)
            assertEquals(original, backup.export().copy(settings = original.settings))
            assertTrue(sync.outbox.first().isEmpty())
            if (index == 2) {
                assertEquals(200, server.rows("movimientos").size)
                seed("movimientos", read("movimientos", buy).put("nota", "Edición web")
                    .put("editado_en", "2026-01-02T13:00:00Z").toString())
            }
            sync.signOut()
            settings.reopen()
            vault = device()
            sync = repository(db, settings, vault)
            connect()
            if (index > 0) assertTrue(requireNotNull(sync.localPortfolioOffer.first()).partial)
        }
        server.writes.clear()
        transport = SyncTransport { request ->
            if (request.method == "GET" && server.writes.isNotEmpty()) throw SyncConnectionException("Sin recepción")
            server.handle(request)
        }
        assertTrue(sync.uploadLocalPortfolio())
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        transport = SyncTransport { server.handle(it) }
        sync.synchronize()
        val sent = server.writes.filter { it.pathAndQuery.startsWith("/rest/v1/movimientos?") }
        val rows = sent.map { JSONArray(it.body.orEmpty()) }
        assertEquals(listOf(200, 1), rows.map { it.length() })
        assertEquals(listOf(buy) + (0 until 200).map { "op-$it" }.sorted(),
            rows.flatMap { batch -> (0 until batch.length()).map { batch.getJSONObject(it).getString("id") } })
        assertEquals(id, server.rows("productos").keys.single())
        assertEquals(201, sync.movimientos.first().size)
        assertEquals(id, dao.allPrecios().single().productoId)
        assertEquals("Edición web", read("movimientos", buy).getString("nota"))
        assertEquals(valuation, server.rows("valoraciones").keys.single())
        val profile = java.util.UUID.nameUUIDFromBytes("mipatrimonio:principal:${server.userId}".toByteArray()).toString()
        assertEquals(profile, server.rows("perfiles").keys.single())
        assertEquals(profile, server.rows("ajustes_cartera").keys.single())
    }

    @Test fun loEditadoEntreDosIntentosLlegaALaCuenta() = editedBetweenAttempts()
    @Test fun loEditadoEntreDosIntentosLlegaCifrado() { encrypted(); editedBetweenAttempts() }

    private fun editedBetweenAttempts() = runBlocking {
        val local = sync.portfolioEditor
        val id = local.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 10000, BigDecimal.ONE)
        val first = requireNotNull(dao.movimiento(buy))
        // Llegaron en este orden, contrario al de sus ids.
        dao.upsertMovimiento(first.copy(id = "z", creadoAt = "2026-01-01T10:00:00.000000001Z"))
        dao.upsertMovimiento(first.copy(id = "a", creadoAt = "2026-01-01T10:00:00.000000002Z"))
        val valuation = local.saveValuation(null, id, day, 130, 100)
        connect()
        transport = SyncTransport { request ->
            val response = server.handle(request)
            if (request.method == "POST" && "/valoraciones?" in request.pathAndQuery) throw SyncConnectionException("Respuesta perdida")
            response
        }
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.isFailure)
        transport = SyncTransport { server.handle(it) }
        sync.signOut()
        dao.upsertProducto(requireNotNull(dao.producto(id)).copy(nombre = "Corregido", updatedAt = "2026-01-02T14:00:00Z"))
        dao.upsertMovimiento(first.copy(importeMinor = 15000, updatedAt = "2026-01-02T14:00:00Z"))
        sync.portfolioEditor.deleteValuation(valuation)
        sync.portfolioEditor.saveValuation(null, id, day, 140, 100)
        vault = device()
        sync = repository(db, settings, vault)
        connect()
        assertTrue(sync.uploadLocalPortfolio())
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertEquals("Corregido", sync.productos.first().single().nombre)
        val rows = sync.movimientos.first().associateBy { it.id }
        assertEquals(15000L, rows.getValue(buy).importeMinor)
        assertEquals(listOf("z", "a", buy), rows.values.sortedWith(movementOrder).map { it.id })
        assertEquals(valuation, server.rows("valoraciones").keys.single())
    }

    @Test fun rechazoPersistentePermiteCopiaYCerrarSesion() = rejection()
    @Test fun rechazoPersistenteConCifrado() { encrypted(); rejection() }

    private fun rejection() = runBlocking {
        profile()
        val id = sync.portfolioEditor.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        connect()
        server.rejectedIds += buy
        repeat(2) {
            val error = runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull()
            assertEquals(IllegalStateException::class.java, error?.javaClass)
            val backup = BackupRepository(db, settings.repository, "test").export()
            assertEquals(id, backup.investmentProducts.single().id)
            assertEquals(buy, backup.investmentMovements.single().id)
            sync.signOut()
            vault = device()
            sync = repository(db, settings, vault)
            connect()
        }
        server.rejectedIds.clear()
        assertTrue(sync.uploadLocalPortfolio())
        assertEquals(buy, server.rows("movimientos").keys.single())
    }

    @Test fun saldoRechazadoImpideEnviarLaCartera() = runBlocking {
        profile()
        saveAccount()
        val id = sync.portfolioEditor.saveProduct(product = fund)
        sync.crearCompra(id, day, 100, BigDecimal.ONE, cuentaId = account)
        server.rejectedIds += "balance"
        connect()
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is PortfolioAccountsPendingException)
        assertTrue(server.rows("productos").isEmpty())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
    }

    @Test fun elEfectivoCuentaLasOperacionesDelMovilAunqueSeVeaLaCuenta() = runBlocking {
        profile()
        cloudProduct()
        LedgerRepository(db) { 1000L }.saveAccount(Account(account, "Banco", AccountType.OTRA, "EUR", 50000, false, 1))
        val id = sync.portfolioEditor.saveProduct(product = fund)
        sync.crearCompra(id, day, 10000, BigDecimal.ONE, cuentaId = account)
        connect()
        assertEquals("web", sync.productos.first().single().id)
        val summary = (sync.currentPortfolio.first { it != null } as PortfolioSummaryResult.Success).summary
        assertEquals(40000L, summary.detail?.netWorthMinor)
        assertEquals(400, read("cuentas_app", account).getInt("saldo"))
    }

    @Test fun movilSinAutorizarNoOfreceNiMueveProductos() = runBlocking {
        server.encryption = "activo"
        server.authorized = false
        val id = sync.portfolioEditor.saveProduct(product = fund)
        connect()
        assertNull(sync.localPortfolioOffer.first())
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is CloudAccessException)
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }

    @Test fun sesionCaducadaAlConfirmar() = runBlocking {
        val id = sync.portfolioEditor.saveProduct(product = fund)
        connect()
        server.sessionExpired = true
        sync = repository(db, settings, vault)
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is SyncSessionExpiredException)
        assertNull(sync.localPortfolioOffer.first())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }
}
