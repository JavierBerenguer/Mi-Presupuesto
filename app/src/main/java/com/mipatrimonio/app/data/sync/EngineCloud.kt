package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.prices.PriceRefreshResult
import com.mipatrimonio.app.domain.model.MoneyMath
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal suspend fun SyncDao.receiveProduct(value: SyncProductoEntity) {
    val old = producto(value.id)
    if (value.deletedAt != null || old != null &&
        (old.fuente != value.fuente || old.codigo != value.codigo || old.moneda != value.moneda)) {
        deletePrecios(listOf(value.id))
        deleteCierres(listOf(value.id))
        deleteHistorico("p:${value.id}")
    }
    upsertProducto(value)
}

internal suspend fun SyncDao.receiveGoals(row: JSONObject) {
    val profile = row.getString("perfil_id")
    require(profile != LOCAL_PROFILE)
    if (!row.isNull("deleted_at")) {
        deleteAjustes(profile)
        return
    }
    val data = row.getJSONObject("datos")
    upsertAjustes(SyncAjustesEntity(profile, CloudCipher.json(data), row.getString("updated_at")))
}

internal fun JSONObject.toValuation(): SyncValoracionEntity {
    fun minor(key: String) = nullableString(key)?.let { MoneyMath.toMinor(it.toBigDecimal(), "EUR") }
    return SyncValoracionEntity(getString("id"), getString("perfil_id"), getString("producto_id"),
        getString("fecha"), minor("valor"), minor("aportado"))
}

internal suspend fun refreshPortfolioData(
    local: Boolean, sync: suspend () -> Unit, refresh: suspend () -> PriceRefreshResult,
): PriceRefreshResult {
    val syncFailure = if (local) null else try {
        sync()
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        failure
    }
    val prices = try {
        refresh()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        PriceRefreshResult(catalogUnavailable = true)
    }
    if (syncFailure != null) throw syncFailure
    return prices
}
