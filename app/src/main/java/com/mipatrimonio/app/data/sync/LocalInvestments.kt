package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.repository.SettingsRepository
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

const val LOCAL_PROFILE = "local"
internal val LOCAL_PRODUCT_TYPES = setOf(
    "fondo", "etf", "accion", "cripto", "commodity", "bono", "pension", "inmueble", "p2p", "private_equity", "otro",
)
private val sources = mapOf(
    "manual" to "Valor anotado a mano", "yahoo" to "Yahoo Finance",
    "morningstar" to "Morningstar", "coingecko" to "CoinGecko",
)
internal val LOCAL_PRODUCT_SOURCES = sources.keys

class LocalInvestmentsException : IllegalStateException(
    "Este móvil tiene inversiones guardadas solo aquí y todavía no se pueden pasar a la cuenta. " +
        "Haz una copia de seguridad y elimínalas antes de conectar.",
)

data class LocalProduct(
    val nombre: String,
    val tipo: String,
    val corto: String = "",
    val fuente: String = "manual",
    val codigo: String = "",
    val moneda: String = "EUR",
    val identificador: String? = null,
    /** Campos de productos.extra en formato de almacenamiento. Un valor nulo quita la clave. */
    val extra: JSONObject = JSONObject(),
)

class LocalInvestments internal constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val today: () -> LocalDate,
    private val now: () -> String,
) {
    private val dao = db.syncDao()
    val valuations: Flow<List<SyncValoracionEntity>> = settings.settings.flatMapLatest {
        if (it.localOnly) dao.observeValoraciones(LOCAL_PROFILE) else flowOf(emptyList())
    }

    private suspend fun <T> write(block: suspend () -> T): T = settings.investmentModeLock.withLock {
        check(settings.settings.first().localOnly) { "Las inversiones locales requieren cerrar sesión." }
        db.withTransaction { block() }
    }

    private suspend fun product(id: String) = requireNotNull(
        dao.producto(id)?.takeIf { it.perfilId == LOCAL_PROFILE && it.deletedAt == null },
    ) { "Ese producto ya no existe." }

    suspend fun saveProduct(id: String? = null, product: LocalProduct): String = write {
        val old = id?.let { this.product(it) }
        val name = product.nombre.trim().take(200)
        require(name.isNotEmpty()) { "Ponle un nombre al producto." }
        require(product.tipo in LOCAL_PRODUCT_TYPES) { "Elige de qué tipo es el producto." }
        val source = if (product.tipo == "private_equity") "manual" else product.fuente.ifBlank { "manual" }
        require(source in sources) { "Elige de dónde sale el precio." }
        val code = product.codigo.trim().take(200).takeUnless { source == "manual" }
        require(code == null || code.isNotEmpty()) {
            "Falta el código del producto en ${sources[source]}. Búscalo con el buscador o elige «a mano»."
        }
        val currency = product.moneda.trim().ifBlank { "EUR" }.let { if (it == "GBp") it else it.uppercase() }
        require(currency.matches(Regex("[A-Z]{3}|GBp"))) {
            "La divisa «$currency» no es válida: usa un código de tres letras, como EUR o USD."
        }
        val extra = old?.extra?.let { JSONObject(it) } ?: JSONObject()
        for (key in product.extra.keys()) {
            val value = product.extra.get(key)
            if (value == JSONObject.NULL || value == "") extra.remove(key) else extra.put(key, value)
        }
        if (source == "manual") {
            extra.remove("respaldo")
            extra.remove("respaldoMoneda")
        }
        if (product.tipo == "private_equity") {
            extra.remove("tipoDetalle")
            extra.remove("vivo")
            if (extra.optString("clase").isBlank()) extra.put("clase", "Private equity")
        }
        if (extra.has("ter")) require((extra.get("ter").toString().toBigDecimalOrNull()?.signum() ?: -1) >= 0) {
            "La comisión anual no puede ser menor que 0."
        }
        if (extra.has("riesgo")) require((extra.get("riesgo").toString().toIntOrNull() ?: 0) in 1..7) {
            "El nivel de riesgo va de 1 a 7."
        }
        val row = SyncProductoEntity(
            id ?: UUID.randomUUID().toString(), LOCAL_PROFILE, name, product.corto.trim().ifEmpty { name.take(24) },
            product.tipo, currency, product.identificador?.trim() ?: old?.identificador, null, now(), source,
            extra.nullableString("clase"), extra.nullableString("entidad"), code, extra.toString(),
        )
        if (old != null && (old.fuente != source || old.codigo != code || old.moneda != currency)) clearPrices(old.id)
        dao.upsertProducto(row)
        row.id
    }

    private suspend fun clearPrices(id: String) {
        dao.deletePrecios(listOf(id))
        dao.deleteCierres(listOf(id))
    }

    suspend fun deleteProduct(id: String) = write {
        val at = now()
        dao.upsertProducto(product(id).copy(deletedAt = at, updatedAt = at))
        dao.markProductMovementsDeleted(LOCAL_PROFILE, id, at)
        dao.deleteProductValuations(LOCAL_PROFILE, id)
        clearPrices(id)
    }

    suspend fun saveValuation(
        id: String? = null, productId: String, date: LocalDate, valueMinor: Long, contributedMinor: Long? = null,
    ): String = write {
        product(productId)
        require(valueMinor >= 0) { "El valor no puede ser menor que 0." }
        require(contributedMinor == null || contributedMinor >= 0) { "Lo aportado no puede ser menor que 0." }
        val formatted = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        require(date <= today()) { "La fecha $formatted es futura." }
        require(date.year in 1950..2100) { "La fecha $formatted parece un error." }
        require(id == null || dao.hasValuation(LOCAL_PROFILE, id)) { "Ese valor ya no existe." }
        val existing = dao.valuationOn(LOCAL_PROFILE, productId, date.toString())
        val key = id ?: existing ?: UUID.randomUUID().toString()
        if (existing != null && existing != key) dao.deleteValoracion(existing)
        dao.upsertValoracion(SyncValoracionEntity(key, LOCAL_PROFILE, productId, date.toString(), valueMinor, contributedMinor))
        key
    }

    suspend fun deleteValuation(id: String) = write {
        require(dao.hasValuation(LOCAL_PROFILE, id)) { "Ese valor ya no existe." }
        dao.deleteValoracion(id)
    }
}
