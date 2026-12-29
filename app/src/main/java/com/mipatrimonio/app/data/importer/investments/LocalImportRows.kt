package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.LocalInvestmentRules
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.unpack
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/** Con qué traspaso se reconstruyó una compra y si su fecha es estimada: hacen falta al volver a importar. */
private val IMPORT_EXTRA = setOf("paraTraspaso", "fechaEstimada")

internal data class ImportRows(val portfolio: CarteraImportacion, val accounts: List<Registro>)

internal suspend fun AppDatabase.importRows(): ImportRows {
    val dao = syncDao()
    val accounts = accountDao().getAllForBackup().filter { it.deletedAt == null && !it.archived }.map {
        mapOf("id" to SyncRepository.accountIdToRemoteId(it.id), "nombre" to it.name, "moneda" to it.currency)
    }
    val products = dao.productosForBackup(LOCAL_PROFILE).filter { it.deletedAt == null }.map { p ->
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
    val movements = dao.movimientosOf(LOCAL_PROFILE).filter { it.deletedAt == null }
        .sortedWith(compareBy<SyncMovimientoEntity> { it.fecha }.thenBy(nullsLast<String>()) { it.creadoAt }.thenBy { it.id })
        .map { m ->
            mapOf(
                "id" to m.id, "fecha" to LocalDate.ofEpochDay(m.fecha).toString(), "tipo" to m.tipo,
                "producto" to m.productoId, "destino" to m.destinoId, "cuenta_id" to m.cuentaId,
                "unidades" to m.unidades.toBigDecimal(), "unidadesDestino" to m.unidadesDestino?.toBigDecimal(),
                "importe" to MoneyMath.toDecimal(m.importeMinor, "EUR"), "nota" to m.nota,
                "comision" to m.comisionMinor?.let { MoneyMath.toDecimal(it, "EUR") },
                "retencion" to m.retencionMinor?.let { MoneyMath.toDecimal(it, "EUR") },
                "origen" to m.origen, "total" to m.total?.toBoolean(),
            ).filterValues { it != null } + m.extra?.let(::JSONObject).let { extra ->
                IMPORT_EXTRA.filter { extra?.has(it) == true }.associateWith { extra?.get(it) }
            }
        }
    val valuations = dao.valoracionesForBackup(LOCAL_PROFILE).map { v ->
        mapOf("id" to v.id, "fecha" to v.fecha, "producto" to v.productoId,
            "valor" to v.valorMinor?.let { MoneyMath.toDecimal(it, "EUR") },
            "aportado" to v.aportadoMinor?.let { MoneyMath.toDecimal(it, "EUR") })
    }
    return ImportRows(CarteraImportacion(products, movements, valuations), accounts)
}

private fun Registro.text(key: String) = this[key] as? String
private fun Registro.required(key: String) = requireNotNull(text(key)) { "Falta el campo $key." }
private fun Registro.minor(key: String) = this[key]?.let { MoneyMath.toMinor(it.toString().toBigDecimal(), "EUR") }
private fun Registro.quantity(key: String) = this[key]?.let { MoneyMath.toInput(it.toString().toBigDecimal()) }

private fun Registro.product(at: String): SyncProductoEntity {
    val extra = this - setOf("id", "nombre", "corto", "tipo", "moneda", "identificador", "fuente", "codigo")
    return SyncProductoEntity(
        required("id"), LOCAL_PROFILE, required("nombre"), text("corto"), required("tipo"),
        required("moneda"), text("identificador"), null, at, required("fuente"),
        text("clase"), text("entidad"), text("codigo"), JSONObject(extra).toString(),
    ).also(LocalInvestmentRules::validateProduct)
}

private fun Registro.movement(at: String) = SyncMovimientoEntity(
    id = required("id"), perfilId = LOCAL_PROFILE, productoId = required("producto"),
    fecha = LocalDate.parse(required("fecha")).toEpochDay(), tipo = required("tipo"),
    unidades = quantity("unidades") ?: "0", importeMinor = minor("importe") ?: 0L,
    comisionMinor = minor("comision"), retencionMinor = minor("retencion"), cuentaId = text("cuenta_id"),
    origen = required("origen"), nota = text("nota"), deletedAt = null, updatedAt = at, creadoAt = at,
    destinoId = text("destino"), unidadesDestino = quantity("unidadesDestino"), total = this["total"]?.toString(),
    extra = filterKeys { it in IMPORT_EXTRA }.ifEmpty { null }?.let { JSONObject(it).toString() },
)

/** Siempre con los mismos decimales: se ordena como texto. */
private val createdAt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'").withZone(ZoneOffset.UTC)

internal suspend fun SyncDao.persistImport(before: CarteraImportacion, after: CarteraImportacion) {
    val now = Instant.now()
    val products = before.productos.mapTo(hashSetOf()) { it["id"] }
    for (row in after.productos) {
        if (row["id"] !in products) upsertProducto(row.product(now.toString()))
    }
    val removed = before.movimientos.associateByTo(hashMapOf()) { it.required("id") }
    after.movimientos.forEachIndexed { index, row ->
        val old = removed.remove(row.required("id"))
        if (old != null && old != row) {
            // De una operación que ya estaba, importar solo completa las unidades.
            upsertMovimiento(checkNotNull(movimiento(row.required("id")))
                .copy(unidades = checkNotNull(row.quantity("unidades")), updatedAt = now.toString()))
        } else if (old == null) {
            upsertMovimiento(row.movement(createdAt.format(now.plusNanos(index.toLong()))))
        }
    }
    for (id in removed.keys) deleteMovement(id)
    val valuations = before.valoraciones.associateBy { it["id"] }
    for (row in after.valoraciones) {
        if (row == valuations[row["id"]]) continue
        upsertValoracion(SyncValoracionEntity(
            row.required("id"), LOCAL_PROFILE, row.required("producto"), row.required("fecha"),
            requireNotNull(row.minor("valor")), row.minor("aportado"),
        ))
    }
}
