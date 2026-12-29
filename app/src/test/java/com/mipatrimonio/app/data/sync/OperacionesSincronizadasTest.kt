package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.PositionMovement
import com.mipatrimonio.app.domain.calc.calculatePositions
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Móvil, nube y ordenador simulados: en cualquier orden, cada operación cuenta una vez y solo una. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
open class OperacionesSincronizadasTest {
    protected open val encrypted = false
    private val codec = CloudCipher(ByteArray(32) { it.toByte() })
    @get:Rule val settings = SettingsStoreRule()
    private val cloud = FakeSupabase()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private var online = true
    /** El móvil y la nube van a la misma hora. */
    private val clock get() = lastWrite().toEpochMilli() - slow
    private var slow = 0L
    private val today = LocalDate.of(2026, 12, 22)
    private val price = BigDecimal.TEN

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        settings.repository.setSyncConfiguration("https://example.test", "test")
        val vault = FakeVault()
        if (encrypted) {
            vault.record.write(JSONObject().put("owner", cloud.userId).put("id", "m")
                .put("key", java.util.Base64.getEncoder().encodeToString(codec.key)).toString())
            cloud.encryption = "activo"
            cloud.device = JSONObject().put("id", "m").put("estado", "autorizado")
        }
        val client = cloud.client(vault, SyncTransport { if (online) cloud.handle(it) else throw SyncConnectionException("sin red") })
        sync = SyncRepository(db, settings.repository, LedgerRepository(db) { clock }, { _, _ -> client }, clock = { clock }, today = { today })
        seed("perfiles", JSONObject("""{"id":"perfil","nombre":"Yo","orden":0,"deleted_at":null}"""))
        for (id in listOf("p", "q")) seed("productos", JSONObject(
            """{"id":"$id","perfil_id":"perfil","nombre":"$id","tipo":"etf","fuente":"yahoo","codigo":"$id","moneda":"EUR","deleted_at":null,"extra":{}}"""))
        db.syncDao().upsertPrecios(listOf("p", "q").map { SyncPrecioEntity(it, "2026-01-01", "10", "Renta variable", "2026-01-01T00:00:00Z") })
        seed("productos", JSONObject(
            """{"id":"m","perfil_id":"perfil","nombre":"m","tipo":"inmueble","fuente":"manual","moneda":"EUR","deleted_at":null,"extra":{}}"""))
        publish(computer())
        sync.synchronize()
        check("al empezar")
    }

    @After fun tearDown() = db.close()

    @Test fun ajustesDelPerfilSoloSeReciben() = runBlocking {
        val data = JSONObject("""{"hitos":[1000,2000],"otra":{"clave":"dato"}}""")
        val row = JSONObject().put("perfil_id", "perfil").put("datos", data)
        seed("ajustes_cartera", row)
        sync.synchronize()
        val saved = checkNotNull(db.syncDao().observeAjustes("perfil").first())
        assertEquals("dato", JSONObject(saved.datosJson).getJSONObject("otra").getString("clave"))
        seed("ajustes_cartera", row.put("deleted_at", "2026-12-22T11:00:00Z"))
        sync.synchronize()
        assertEquals(null, db.syncDao().observeAjustes("perfil").first())
        assertTrue("POST ajustes_cartera" !in cloud.events)
    }

    @Test fun `una compra cuenta una vez antes y despues de que el ordenador la reciba`() = runBlocking {
        val id = buy("p")
        check("sin enviar")
        val late = computer()
        sync.synchronize(); sync.synchronize(); check("enviada dos veces")
        publish(late); sync.synchronize(); check("resumen sin la compra")
        publish(computer()); check("resumen publicado y sin descargar")
        sync.synchronize(); sync.synchronize(); check("resumen con la compra")
        assertEquals(0, summary().pendingOperations)

        online = false
        sync.editarMovimientoInversion(id, today, 5_000, BigDecimal(5), null, null, null)
        check("editada sin conexion")
        online = true
        publish(computer()); sync.pullTable("resumen_cartera"); check("resumen con la version anterior")
        sync.synchronize(); publish(computer()); sync.synchronize(); check("resumen con la edicion")

        online = false
        sync.borrarMovimientoInversion(id); check("borrada sin conexion")
        online = true
        sync.synchronize(); check("borrado enviado")
        publish(computer()); sync.synchronize(); check("resumen sin la borrada")
        assertEquals(0L, summary().total.valueMinor)
    }

    @Test fun `repetir una importacion o perder la respuesta no duplica`() = runBlocking {
        repeat(2) { buy("p", "importada"); check("importacion $it") }
        cloud.disconnectAfterWrite = true
        runCatching { sync.synchronize() }
        check("respuesta perdida")
        publish(computer()); sync.synchronize(); check("resumen tras reintentar")
        buy("p", "importada"); check("importada otra vez")
        assertEquals(1, cloud.rows("movimientos").size)
    }

    @Test fun `el ordenador cuenta un envio cuya respuesta se perdio`() = runBlocking {
        for (type in listOf("compra", "dividendo")) {
            sync.crearMovimientoInversion(type, "m", today, 10_000, null, null, null, null)
            cloud.disconnectAfterWrite = true
            runCatching { sync.synchronize() }
            publish(computer())
            sync.pullTable("movimientos"); sync.pullTable("resumen_cartera")
            check("$type recibida sin saberlo")
            sync.synchronize(); check("$type reenviada")
        }
    }

    @Test fun `lo anotado en la web en el mismo segundo del calculo no se suma otra vez`() = runBlocking {
        for (type in listOf("compra", "dividendo")) {
            seed("movimientos", JSONObject("""{"id":"web-$type","perfil_id":"perfil","producto_id":"m","fecha":"$today","tipo":"$type",
                "unidades":"0","importe":"100.00","origen":"escritorio","deleted_at":null,"extra":{}}"""))
            publish(computer()); sync.synchronize(); check("$type de la web")
            assertEquals(0, summary().pendingOperations)
        }
    }

    @Test fun `una fila que llega despues de su resumen no se suma otra vez`() = runBlocking {
        val id = buy("m"); sync.synchronize()
        publish(computer())
        sync.pullTable("resumen_cartera"); sync.pullTable("movimientos"); sync.synchronize()
        check("resumen antes que la fila")
        sync.borrarMovimientoInversion(id); check("borrada")
    }

    @Test fun `un borrado cuya respuesta se perdio no se resta dos veces`() = runBlocking {
        val id = buy("m"); buy("m")
        sync.synchronize(); publish(computer()); sync.synchronize()
        sync.borrarMovimientoInversion(id)
        cloud.disconnectAfterWrite = true
        runCatching { sync.synchronize() }
        publish(computer())
        repeat(3) { sync.synchronize(); check("vuelta $it") }
    }

    @Test fun `volver a importar algo borrado lo recupera una sola vez`() = runBlocking {
        for (product in listOf("p", "m")) {
            val id = buy(product, "neverless-$product")
            sync.synchronize(); publish(computer()); sync.synchronize()
            sync.borrarMovimientoInversion(id)
            sync.synchronize(); publish(computer()); sync.synchronize(); check("$product borrada")
            val row = db.syncDao().movimiento(id)!!
            sync.enqueueImportedMovement(row.copy(deletedAt = null, updatedAt = Instant.ofEpochMilli(clock).toString()), JSONObject())
            check("$product importada otra vez")
            repeat(3) { sync.synchronize(); check("$product, vuelta $it") }
            publish(computer()); sync.synchronize(); check("$product en el resumen")
        }
    }

    @Test fun `con el reloj del movil atrasado lo enviado sigue contando`() = runBlocking {
        slow = 3_600_000
        buy("m"); check("anotada")
        repeat(3) { sync.synchronize(); check("vuelta $it") }
        publish(computer()); sync.synchronize(); check("en el resumen")
    }

    @Test fun `un movil recien conectado no suma otra vez lo editado ni conserva lo borrado`() = runBlocking {
        val edited = buy("p"); val deleted = buy("m")
        sync.synchronize(); publish(computer())
        sync.editarMovimientoInversion(edited, today, 5_000, BigDecimal(5), null, null, null)
        sync.borrarMovimientoInversion(deleted)
        sync.synchronize()
        check("antes de reinstalar")
        db.clearAllTables()
        sync.synchronize()
        assertEquals(10_000L, summary().total.valueMinor) // la edición espera al próximo cálculo; nada se duplica
        publish(computer()); sync.synchronize()
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("p", "2026-01-01", "10", "Renta variable", "2026-01-01T00:00:00Z")))
        check("tras el cálculo")
    }

    @Test fun `en cualquier orden las cifras coinciden y no hay duplicados`() = runBlocking {
        for (seed in 1..8) {
            val random = Random(seed)
            val computers = ArrayDeque<Published>()
            val log = mutableListOf<String>()
            repeat(60) { step ->
                val live = local()
                val name = "semilla $seed, paso $step"
                val action = random.nextInt(12)
                val before = live.associateBy { it.id }
                when (action) {
                    0, 1, 2 -> buy(PRODUCTS.random(random), day = random.nextLong(0, 40), units = random.nextInt(1, 9))
                    3 -> buy("p", "importada-${random.nextInt(4)}-$seed")
                    4 -> live.filter { it.tipo == "compra" }.randomOrNull(random)?.let {
                        val units = random.nextInt(9, 15)
                        sync.editarMovimientoInversion(it.id, it.fecha, units * 1_100L, if (it.producto == "m") null else BigDecimal(units), 100, null, null)
                    }
                    5 -> live.filter { row -> row.tipo == "compra" && live.none { it.tipo == "venta" && it.producto == row.producto } }
                        .randomOrNull(random)?.let { sync.borrarMovimientoInversion(it.id) }
                    6 -> live.filter { it.tipo != "compra" }.randomOrNull(random)?.let { sync.borrarMovimientoInversion(it.id) }
                    7 -> PRODUCTS.random(random).let { product ->
                        val units = live.filter { it.producto == product && it.tipo == "compra" && it.fecha <= today }.size
                        if (units > 0 && product != "m" && live.none { it.producto == product && it.tipo == "venta" }) {
                            sync.crearMovimientoInversion("venta", product, today, 900, BigDecimal.ONE, null, null, null)
                        } else sync.crearMovimientoInversion("dividendo", product, today, 150, null, null, null, null)
                    }
                    8 -> online = !online
                    9 -> computers += computer()
                    10 -> computers.removeFirstOrNull()?.let(::publish)
                    else -> runCatching { sync.synchronize() }.onFailure { if (online) throw it }
                }
                val now = local().associateBy { it.id }
                val moved = (before.keys + now.keys).filter { before[it] != now[it] }.map { "${it.take(12)} ${before[it]?.unidades}->${now[it]?.unidades}" }
                log += "$step a$action red=$online cola=${db.syncDao().observeOutbox().first().size} res=${db.syncDao().summaryTimes("perfil")?.generadoAt?.takeLast(14)} $moved ${summary().total.valueMinor}"
                try { check(name) } catch (error: AssertionError) { throw AssertionError(error.message + "\n" + log.takeLast(45).joinToString("\n")) }
            }
            online = true
            sync.synchronize(); publish(computer()); sync.synchronize()
            check("semilla $seed al terminar")
            val end = summary()
            assertEquals("semilla $seed", 0, end.pendingOperations)
            val remote = remote().map { it.id }
            assertEquals("semilla $seed", remote.sorted(), local().map { it.id }.sorted())
            assertEquals("semilla $seed", remote.toSet().size, remote.size)
            assertEquals("semilla $seed", 0, db.syncDao().observeOutbox().first().count { it.tabla == "movimientos" })
        }
    }

    private suspend fun buy(product: String, id: String? = null, day: Long = 0, units: Int = 10) = sync.crearMovimientoInversion(
        "compra", product, today.minusDays(day), units * 1_010L + units * units, if (product == "m") null else BigDecimal(units), 10, null, null,
        if (id == null) "movil" else "importacion", id,
    )

    private suspend fun summary() = (sync.currentPortfolio.first() as PortfolioSummaryResult.Success).summary

    /** Lo que muestra la app debe ser lo que sale de calcular desde cero sus operaciones. */
    private suspend fun check(moment: String) {
        val shown = summary()
        val expected = calculatePositions(PRODUCTS.toSet(), local())
        val value = value(local())
        assertEquals("$moment: valor", value.minor(), shown.total.valueMinor)
        assertCents("$moment: aportado", expected.values.sumOf { it.aportado }.minor(), shown.total.contributedMinor)
        assertCents("$moment: realizado", expected.values.sumOf { it.realizado }.minor(), shown.total.realizedMinor)
        shown.products.forEach { row ->
            assertEquals("$moment: unidades de ${row.id}", 0, row.units.compareTo(expected.getValue(row.id).unidades))
        }
    }

    /** La app suma productos ya redondeados: una venta parcial puede mover un céntimo por cada producto con unidades. */
    private fun assertCents(message: String, expected: Long, actual: Long) =
        assertTrue("$message expected:<$expected> but was:<$actual>", kotlin.math.abs(expected - actual) <= PRODUCTS.size - 1)

    /** El producto a mano vale lo que entró en él; los demás, sus unidades por el precio. */
    private fun value(rows: List<PositionMovement>, product: String? = null): BigDecimal {
        val used = rows.filter { product == null || it.producto == product }
        return used.filter { it.producto == "m" && it.tipo == "compra" }.sumOf { it.importe - it.comision } +
            calculatePositions(PRODUCTS.toSet(), used.filter { it.producto != "m" }).values.sumOf { it.unidades } * price
    }

    private suspend fun local() = sync.movimientos.first().map {
        operation(it.id, it.productoId, LocalDate.ofEpochDay(it.fecha), it.tipo, it.unidades, it.importeMinor, it.comisionMinor)
    }.sortedWith(compareBy({ it.fecha }, { it.id }))

    private fun remote() = cloud.rows("movimientos").values.filter { it.isNull("deleted_at") }
        .map { if (encrypted) codec.decrypt("movimientos", it, true) else it }.map {
        fun cents(name: String) = if (it.isNull(name)) null else BigDecimal(it.getString(name)).minor()
        operation(it.getString("id"), it.getString("producto_id"), LocalDate.parse(it.getString("fecha")), it.getString("tipo"),
            it.getString("unidades"), cents("importe") ?: 0, cents("comision"))
    }.sortedWith(compareBy({ it.fecha }, { it.id }))

    private fun operation(id: String, product: String, day: LocalDate, type: String, units: String, amount: Long, fee: Long?) =
        PositionMovement(id, product, day, type, BigDecimal.valueOf(amount, 2), BigDecimal(units), BigDecimal.valueOf(fee ?: 0, 2))

    private class Published(val time: String, val json: JSONObject)

    private fun seed(table: String, row: JSONObject) = cloud.seed(table, if (encrypted) codec.encrypt(table, row) else row)

    private fun lastWrite() = cloud.tables.values.flatMap { it.values }.maxOf { Instant.parse(it.getString("updated_at")) }

    /** El ordenador lee la nube y calcula; el resumen puede tardar en publicarse. */
    private fun computer(): Published {
        // Su reloj va un segundo atrasado, y la hora se publica sin decimales.
        val time = lastWrite().minusSeconds(1).toString()
        val rows = remote()
        cloud.advance(5)
        val positions = calculatePositions(PRODUCTS.toSet(), rows)
        val used = rows.map { it.producto }.toSet()
        fun money(value: BigDecimal) = value.setScale(2, java.math.RoundingMode.HALF_EVEN)
        val products = positions.filterKeys { it in used }.map { (id, it) ->
            val value = value(rows, id)
            JSONObject().put("id", id).put("nombre", id).put("tipo", "ETF").put("valor", money(value)).put("aportado", money(it.aportado))
                .put("ganancia", if (it.aportado.signum() > 0) money(value - it.aportado) else 0).put("rentabilidad", 0)
                .put("unidades", it.unidades).put("precio", if (id == "m") JSONObject.NULL else price).put("peso", 0)
        }
        val total = value(rows)
        val cost = positions.values.sumOf { it.aportado }
        return Published(time, JSONObject().put("version", 1).put("generado", time).put("moneda", "EUR")
            .put("total", JSONObject().put("valor", money(total)).put("aportado", money(cost)).put("ganancia", money(total - cost))
                .put("rentabilidad", 0).put("realizado", money(positions.values.sumOf { it.realizado })))
            .put("productos", JSONArray(products)))
    }

    private fun publish(summary: Published) {
        val last = cloud.rows("resumen_cartera")["perfil"]?.getString("generado_at")
        if (last == null || summary.time > last) seed("resumen_cartera",
            JSONObject().put("perfil_id", "perfil").put("generado_at", summary.time).put("version", 1).put("datos", summary.json))
    }

    private fun BigDecimal.minor() = movePointRight(2).setScale(0, java.math.RoundingMode.HALF_EVEN).toLong()

    private companion object { val PRODUCTS = listOf("p", "q", "m") }
}

/** Lo mismo con la nube cifrada, como la usa la app cuando se activa. */
class OperacionesSincronizadasCifradasTest : OperacionesSincronizadasTest() {
    override val encrypted = true
}
