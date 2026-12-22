package com.mipatrimonio.app.aprobacion

import com.mipatrimonio.app.data.db.AccountBalanceEntity
import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPerfilEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncResumenEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject

internal data class EscenarioAprobacion(
    val fecha: LocalDate,
    val cuentas: List<AccountEntity>,
    val saldos: List<AccountBalanceEntity>,
    val categorias: List<CategoryEntity>,
    val apuntes: List<TransactionEntity>,
    val transferencias: List<TransferEntity>,
    val presupuestos: List<BudgetEntity>,
    val reglasPresupuesto: List<BudgetCategoryEntity>,
    val perfiles: List<SyncPerfilEntity>,
    val productos: List<SyncProductoEntity>,
    val movimientos: List<SyncMovimientoEntity>,
    val resumenWeb: String,
) {
    suspend fun cargarEn(db: AppDatabase) {
        db.accountDao().insertAllForRestore(cuentas)
        db.accountBalanceDao().insertAllForRestore(saldos)
        db.categoryDao().insertAllForRestore(categorias)
        db.budgetDao().insertAllForRestore(presupuestos)
        db.budgetDao().insertAllRulesForRestore(reglasPresupuesto)
        db.transactionDao().insertAllForRestore(apuntes)
        db.transferDao().insertAllForRestore(transferencias)
        perfiles.forEach { db.syncDao().upsertPerfil(it) }
        productos.forEach { db.syncDao().upsertProducto(it) }
        movimientos.forEach { db.syncDao().upsertMovimiento(it) }
        perfiles.singleOrNull()?.let {
            db.syncDao().upsertResumen(SyncResumenEntity(it.id, resumenWeb, fecha.atStartOfDay().toString(), ISO_FIJO))
        }
    }

    companion object {
        fun leer(): EscenarioAprobacion {
            val root = JSONObject(recurso("aprobacion/escenario.json"))
            val movil = root.getJSONObject("movil")
            val fecha = LocalDate.parse(root.getString("fecha_referencia"))
            val cuentas = root.getJSONArray("cuentas_app").objetos().map(::cuenta)
            val categorias = movil.getJSONArray("categorias").objetos().mapIndexed(::categoria)
            val presupuestos = movil.getJSONArray("presupuestos").objetos().map(::presupuesto)
            return EscenarioAprobacion(
                fecha = fecha,
                cuentas = cuentas,
                saldos = root.getJSONArray("saldos_cuenta").objetos().map { saldo(it, cuentas) },
                categorias = categorias,
                apuntes = movil.getJSONArray("apuntes").objetos().map(::apunte),
                transferencias = movil.getJSONArray("transferencias").objetos().map(::transferencia),
                presupuestos = presupuestos,
                reglasPresupuesto = movil.getJSONArray("presupuesto_categorias").objetos().map(::reglaPresupuesto),
                perfiles = root.getJSONArray("perfiles").objetos().map(::perfil),
                productos = root.getJSONArray("productos").objetos().map(::producto),
                movimientos = root.getJSONArray("movimientos").objetos().map(::movimiento),
                resumenWeb = recurso("aprobacion/aprobados/web_resumen_cartera.aprobado.json"),
            )
        }

        private fun recurso(nombre: String): String = requireNotNull(
            EscenarioAprobacion::class.java.classLoader?.getResourceAsStream(nombre),
        ) { "No existe el recurso $nombre" }.bufferedReader(Charsets.UTF_8).use { it.readText() }

        private fun cuenta(j: JSONObject): AccountEntity {
            val currency = j.getString("moneda")
            val updated = millis(j.getString("editado_en"))
            return AccountEntity(
                id = j.getString("id"),
                name = j.getString("nombre"),
                type = j.getString("tipo").uppercase(),
                currency = currency,
                initialBalanceMinor = minor(j.get("saldo_inicial"), currency),
                archived = j.getBoolean("archivada"),
                createdAt = updated,
                updatedAt = updated,
                shortName = j.textoNulo("corto"),
                institution = j.textoNulo("entidad"),
                color = j.enteroNulo("color"),
                liquidity = j.optBoolean("liquidez", true),
                useInApp = j.optBoolean("uso_app", true),
                remoteUpdatedAt = j.getString("editado_en"),
                roundUpMultiplier = j.optInt("multiplicador_redondeo"),
                roundUpLastEstimatedMinor = j.decimalNulo("ultimo_redondeo_estimado")?.let { MoneyMath.toMinor(it, currency) },
                roundUpLastRealMinor = j.decimalNulo("ultimo_redondeo_real")?.let { MoneyMath.toMinor(it, currency) },
                shareBasisPoints = j.optInt("parte_patrimonio", 10_000),
            )
        }

        private fun saldo(j: JSONObject, cuentas: List<AccountEntity>): AccountBalanceEntity {
            val cuenta = cuentas.single { it.id == j.getString("cuenta_id") }
            return AccountBalanceEntity(
                id = j.getString("id"),
                accountId = cuenta.id,
                epochDay = LocalDate.parse(j.getString("fecha")).toEpochDay(),
                balanceMinor = minor(j.get("saldo"), cuenta.currency),
                updatedAt = millis(j.getString("editado_en")),
                remoteUpdatedAt = j.getString("editado_en"),
            )
        }

        private fun categoria(index: Int, j: JSONObject) = CategoryEntity(
            id = j.getString("id"), name = j.getString("nombre"), kind = "GASTO",
            parentId = j.textoNulo("padre_id"), colorArgb = j.getLong("color_argb"),
            archived = j.getBoolean("archivada"), sortOrder = j.optInt("orden", index), updatedAt = 0,
            icon = j.textoNulo("icono"),
        )

        private fun apunte(j: JSONObject): TransactionEntity {
            val updated = millis(j.getString("editado_en"))
            return TransactionEntity(
                id = j.getString("id"), type = j.getString("tipo"),
                amountMinor = minor(j.get("importe"), j.getString("moneda")),
                currency = j.getString("moneda"), epochDay = LocalDate.parse(j.getString("fecha")).toEpochDay(),
                accountId = j.getString("cuenta_id"), categoryId = j.textoNulo("categoria_id"),
                description = j.optString("descripcion"), merchant = j.optString("comercio"),
                notes = j.optString("notas"), source = j.getString("origen"),
                createdAt = updated, updatedAt = updated, groupParentId = j.textoNulo("grupo_padre_id"),
            )
        }

        private fun transferencia(j: JSONObject): TransferEntity {
            val updated = millis(j.getString("editado_en"))
            return TransferEntity(
                id = j.getString("id"), fromAccountId = j.getString("cuenta_origen_id"),
                toAccountId = j.getString("cuenta_destino_id"),
                fromAmountMinor = minor(j.get("importe_origen"), "EUR"),
                toAmountMinor = minor(j.get("importe_destino"), "USD"),
                epochDay = LocalDate.parse(j.getString("fecha")).toEpochDay(),
                description = j.getString("descripcion"), createdAt = updated, updatedAt = updated,
                categoryId = j.textoNulo("categoria_id"),
            )
        }

        private fun presupuesto(j: JSONObject): BudgetEntity = BudgetEntity(
            id = j.getString("id"), categoryId = j.textoNulo("categoria_id"),
            period = j.getString("periodo"), limitMinor = minor(j.get("limite"), j.getString("moneda")),
            currency = j.getString("moneda"), archived = j.getBoolean("archivado"),
            createdAt = millis(j.getString("editado_en")), name = j.getString("nombre"),
            startEpochDay = LocalDate.parse(j.getString("fecha_inicio")).toEpochDay(),
            endEpochDay = j.textoNulo("fecha_fin")?.let { LocalDate.parse(it).toEpochDay() },
            alertThresholdPct = j.getInt("umbral_alerta_porcentaje"), updatedAt = 0,
        )

        private fun reglaPresupuesto(j: JSONObject) = BudgetCategoryEntity(
            j.getString("presupuesto_id"), j.getString("categoria_id"), j.getBoolean("incluye_subcategorias"), updatedAt = 0,
        )

        private fun perfil(j: JSONObject) = SyncPerfilEntity(
            j.getString("id"), j.getString("nombre"), j.optInt("orden"), null, j.getString("editado_en"),
        )

        private fun producto(j: JSONObject) = SyncProductoEntity(
            id = j.getString("id"), perfilId = j.getString("perfil_id"), nombre = j.getString("nombre"),
            corto = j.textoNulo("corto"), tipo = j.getString("tipo"), moneda = j.optString("moneda", "EUR"),
            identificador = j.textoNulo("identificador"), deletedAt = null, updatedAt = ISO_FIJO,
            fuente = j.textoNulo("fuente"),
        )

        private fun movimiento(j: JSONObject) = SyncMovimientoEntity(
            id = j.getString("id"), perfilId = j.getString("perfil_id"), productoId = j.getString("producto_id"),
            fecha = LocalDate.parse(j.getString("fecha")).toEpochDay(), tipo = j.getString("tipo"),
            unidades = BigDecimal(j.get("unidades").toString()).toPlainString(),
            importeMinor = minor(j.get("importe"), "EUR"),
            comisionMinor = j.decimalNulo("comision")?.let { MoneyMath.toMinor(it, "EUR") },
            cuentaId = j.textoNulo("cuenta_id"), origen = j.getString("origen"), nota = j.textoNulo("nota"),
            deletedAt = null, updatedAt = ISO_FIJO, destinoId = j.textoNulo("destino_id"),
            unidadesDestino = j.decimalNulo("unidades_destino")?.toPlainString(),
            retencionMinor = j.decimalNulo("retencion")?.let { MoneyMath.toMinor(it, "EUR") },
        )

        private fun minor(value: Any, currency: String) = MoneyMath.toMinor(BigDecimal(value.toString()), currency)
        private fun millis(value: String) = OffsetDateTime.parse(value).toInstant().toEpochMilli()
        private const val ISO_FIJO = "2026-12-15T08:00:00+00:00"
    }
}

private fun JSONArray.objetos(): List<JSONObject> = List(length()) { getJSONObject(it) }
private fun JSONObject.textoNulo(nombre: String): String? =
    if (!has(nombre) || isNull(nombre)) null else getString(nombre)
private fun JSONObject.enteroNulo(nombre: String): Int? =
    if (!has(nombre) || isNull(nombre)) null else getInt(nombre)
private fun JSONObject.decimalNulo(nombre: String): BigDecimal? =
    if (!has(nombre) || isNull(nombre)) null else BigDecimal(get(nombre).toString())
