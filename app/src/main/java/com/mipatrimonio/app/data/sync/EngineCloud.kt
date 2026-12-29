package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.LedgerNames
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.prices.PriceRefreshResult
import com.mipatrimonio.app.domain.model.MoneyMath
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal suspend fun SyncDao.markEdited(profile: String) {
    summaryTimes(profile)?.let { upsertCursor(SyncCursorEntity(LedgerNames.EDIT + profile, it.updatedAt)) }
}

internal suspend fun SyncDao.receiveProduct(value: SyncProductoEntity) {
    val old = producto(value.id)
    if (value.deletedAt != null || old != null &&
        (old.fuente != value.fuente || old.codigo != value.codigo || old.moneda != value.moneda)) {
        deleteProductPrices(listOf(value.id))
    }
    upsertProducto(value)
}

internal suspend fun SyncDao.receiveGoals(row: JSONObject) {
    val profile = row.getString("perfil_id")
    if (!row.isNull("deleted_at")) {
        deleteAjustes(profile)
        return
    }
    val data = row.optJSONObject("datos") ?: JSONObject()
    upsertAjustes(SyncAjustesEntity(profile, CloudCipher.json(data), row.getString("updated_at")))
}

internal fun JSONObject.toValuation(): SyncValoracionEntity {
    fun minor(key: String) = nullableString(key)?.let { MoneyMath.toMinor(it.toBigDecimal(), "EUR") }
    return SyncValoracionEntity(getString("id"), getString("perfil_id"), getString("producto_id"),
        getString("fecha"), minor("valor"), minor("aportado"))
}

/** Los precios se piden aunque falle la sincronización; ese fallo se propaga después. */
internal suspend fun refreshPortfolioData(
    local: Boolean, sync: suspend () -> Unit, refresh: suspend () -> PriceRefreshResult,
): PriceRefreshResult {
    if (!local) try {
        sync()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        try { refresh() } catch (other: Exception) { failure.addSuppressed(other) }
        throw failure
    }
    return refresh()
}

/**
 * La composición de los fondos la descarga el ordenador y solo viaja dentro de lo publicado: se añade al cálculo propio,
 * salvo en los productos de [manual], que llevan la suya escrita a mano.
 */
internal fun PortfolioSummary.withComposition(published: PortfolioSummary, manual: Set<String>): PortfolioSummary {
    val exposures = published.products.associate { it.id to it.exposure } - manual
    val inside = published.detail?.profiles.orEmpty().mapValues { it.value.inside }
    fun PortfolioSummary.completed(): PortfolioSummary = copy(
        products = products.map { product ->
            if (product.exposure == null) product else product.copy(exposure = exposures[product.id] ?: product.exposure)
        },
        portfolios = portfolios.map { it.copy(summary = it.summary.completed()) },
        detail = detail?.copy(profiles = detail.profiles?.mapValues { (id, profile) ->
            profile.copy(inside = profile.inside ?: inside[id])
        }),
    )
    return completed()
}
