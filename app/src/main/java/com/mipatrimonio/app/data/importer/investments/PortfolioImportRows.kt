package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.LocalInvestmentRules
import com.mipatrimonio.app.data.sync.ESTIMATED_UNITS
import com.mipatrimonio.app.data.sync.MovementExtras
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.unpack
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/** Lo que hace falta al volver a importar: el traspaso con que se reconstruyó una compra y si su fecha o sus unidades son estimadas. */
private val IMPORT_EXTRA = setOf("paraTraspaso", "fechaEstimada") + ESTIMATED_UNITS

internal data class ImportRows(val profile: String, val portfolio: CarteraImportacion, val accounts: List<Registro>)

internal suspend fun AppDatabase.importRows(profile: String, extras: MovementExtras): ImportRows {
    val dao = syncDao()
    val accounts = accountDao().getAllForBackup().filter { it.deletedAt == null && !it.archived }.map {
        mapOf("id" to SyncRepository.accountIdToRemoteId(it.id), "nombre" to it.name, "moneda" to it.currency)
    }
    val products = dao.productosForBackup(profile).filter { it.deletedAt == null }.map { p ->
        val extra = JSONObject(p.extra ?: "{}")
        extra.keys().asSequence().associateWith { unpack(extra.get(it)) } + mapOf(
            "id" to p.id, "nombre" to p.nombre, "corto" to p.corto, "tipo" to p.tipo,
            "moneda" to p.moneda, "fuente" to p.fuente, "codigo" to p.codigo,
            "identificador" to p.identificador,
        )
    } + accounts.map {
        it + mapOf("id" to "cuenta_app:${it["id"]}", "tipo" to "efectivo", "fuente" to "manual",
            "corto" to it["nombre"], "largoPlazo" to false, "cuentaApp" to true, "cuentaAppId" to it["id"])
    }
    val movements = dao.movimientosOf(profile).filter { it.deletedAt == null }
        .sortedWith(compareBy<SyncMovimientoEntity> { it.fecha }.thenBy(nullsLast<String>()) { it.creadoAt }.thenBy { it.id })
        .map { m ->
            val extra = extras[m.id] ?: m.extra?.let(::JSONObject) ?: JSONObject()
            mapOf(
                "id" to m.id, "fecha" to LocalDate.ofEpochDay(m.fecha).toString(), "tipo" to m.tipo,
                "producto" to m.productoId, "destino" to m.destinoId, "cuenta_id" to m.cuentaId,
                "unidades" to m.unidades.toBigDecimal(), "unidadesDestino" to m.unidadesDestino?.toBigDecimal(),
                "importe" to MoneyMath.toDecimal(m.importeMinor, "EUR"), "nota" to m.nota,
                "comision" to m.comisionMinor?.let { MoneyMath.toDecimal(it, "EUR") },
                "retencion" to m.retencionMinor?.let { MoneyMath.toDecimal(it, "EUR") },
                // La columna de la nube no admite el nombre del extracto: viaja en los datos adicionales.
                "origen" to (extra.opt("origen") ?: m.origen), "total" to m.total?.toBoolean(),
            ).filterValues { it != null } + IMPORT_EXTRA.filter(extra::has).associateWith(extra::get)
        }
    val valuations = dao.valoracionesForBackup(profile).map { v ->
        mapOf("id" to v.id, "fecha" to v.fecha, "producto" to v.productoId,
            "valor" to v.valorMinor?.let { MoneyMath.toDecimal(it, "EUR") },
            "aportado" to v.aportadoMinor?.let { MoneyMath.toDecimal(it, "EUR") })
    }
    return ImportRows(profile, CarteraImportacion(products, movements, valuations), accounts)
}

private fun Registro.text(key: String) = this[key] as? String
private fun Registro.required(key: String) = requireNotNull(text(key)) { "Falta el campo $key." }
private fun Registro.minor(key: String) = this[key]?.let { MoneyMath.toMinor(it.toString().toBigDecimal(), "EUR") }
private fun Registro.quantity(key: String) = this[key]?.let { MoneyMath.toInput(it.toString().toBigDecimal()) }

private fun Registro.product(profile: String, at: String): SyncProductoEntity {
    val extra = this - setOf("id", "nombre", "corto", "tipo", "moneda", "identificador", "fuente", "codigo")
    return SyncProductoEntity(
        required("id"), profile, required("nombre"), text("corto"), required("tipo"),
        required("moneda"), text("identificador"), null, at, required("fuente"),
        text("clase"), text("entidad"), text("codigo"), JSONObject(extra).toString(),
    ).also(LocalInvestmentRules::validateProduct)
}

private fun Registro.movement(profile: String, at: String) = SyncMovimientoEntity(
    id = required("id"), perfilId = profile, productoId = required("producto"),
    fecha = LocalDate.parse(required("fecha")).toEpochDay(), tipo = required("tipo"),
    unidades = quantity("unidades") ?: "0", importeMinor = minor("importe") ?: 0L,
    comisionMinor = minor("comision"), retencionMinor = minor("retencion"), cuentaId = text("cuenta_id"),
    origen = required("origen"), nota = text("nota"), deletedAt = null, updatedAt = at, creadoAt = at,
    destinoId = text("destino"), unidadesDestino = quantity("unidadesDestino"), total = this["total"]?.toString(),
    extra = filterKeys { it in IMPORT_EXTRA }.ifEmpty { null }?.let { JSONObject(it).toString() },
)

/** Siempre con los mismos decimales: se ordena como texto. */
internal val createdAt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'").withZone(ZoneOffset.UTC)

internal suspend fun PortfolioEditor.Edit.persistImport(before: CarteraImportacion, after: CarteraImportacion, extras: MovementExtras) {
    val now = Instant.now()
    val products = before.productos.mapTo(hashSetOf()) { it["id"] }
    for (row in after.productos) {
        if (row["id"] !in products) storeProduct(row.product(profile, now.toString()))
    }
    val removed = before.movimientos.associateByTo(hashMapOf()) { it.required("id") }
    after.movimientos.forEachIndexed { index, row ->
        val old = removed.remove(row.required("id"))
        if (old != null && old != row) {
            // De una operación que ya estaba, importar solo completa las unidades.
            val id = row.required("id")
            completeMovement(id, checkNotNull(row.quantity("unidades")), now.toString(), extras[id])
        } else if (old == null) {
            addMovement(row.movement(profile, createdAt.format(now.plusNanos(index.toLong()))))
        }
    }
    for (id in removed.keys) dropMovement(id, now.toString())
    val valuations = before.valoraciones.associateBy { it["id"] }
    for (row in after.valoraciones) {
        if (row == valuations[row["id"]]) continue
        storeValuation(SyncValoracionEntity(
            row.required("id"), profile, row.required("producto"), row.required("fecha"),
            requireNotNull(row.minor("valor")), row.minor("aportado"),
        ))
    }
}
