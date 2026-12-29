package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONObject

internal const val PORTFOLIO_UPLOAD_CURSOR = "subida_cartera"

data class LocalPortfolio(val count: Int, val canUpload: Boolean)
class PortfolioReferenceException : IllegalStateException()
class LocalUploadPendingException : IllegalStateException()

internal suspend fun SyncDao.purgeLocalTombstones() {
    purgeDeletedMovements(LOCAL_PROFILE)
    purgeDeletedProducts(LOCAL_PROFILE)
}

internal fun SyncProductoEntity.uploadRow() = JSONObject()
    .put("id", id).put("perfil_id", perfilId).put("nombre", nombre)
    .put("corto", corto).put("tipo", tipo).put("fuente", fuente)
    .put("codigo", codigo).put("moneda", moneda).put("identificador", identificador)
    .put("extra", CloudCipher.parseJson(extra ?: "{}"))

internal fun SyncValoracionEntity.uploadRow() = JSONObject()
    .put("id", id).put("perfil_id", perfilId).put("producto_id", productoId)
    .put("fecha", fecha).put("valor", MoneyMath.toDecimal(valorMinor ?: 0L, "EUR"))
    .put("aportado", aportadoMinor?.let { MoneyMath.toDecimal(it, "EUR") } ?: JSONObject.NULL)

internal fun SyncAjustesEntity.uploadRow() = JSONObject()
    .put("perfil_id", perfilId).put("datos", CloudCipher.parseJson(datosJson))

internal fun String.cloudUnits(): BigDecimal =
    toBigDecimal().setScale(10, RoundingMode.HALF_EVEN).stripTrailingZeros()

internal fun String.cloudOrigin() = when (this) {
    "escritorio", "movil", "notificacion", "importacion" -> this
    else -> "importacion"
}
