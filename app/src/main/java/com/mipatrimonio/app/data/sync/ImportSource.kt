package com.mipatrimonio.app.data.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** Los datos adicionales de cada operación, por su id. */
internal typealias MovementExtras = Map<String, JSONObject>

/** Las marcas de `extra` que pone la web cuando calcula las unidades de una compra con el precio de cierre. */
internal val ESTIMATED_UNITS = setOf("unidadesEstimadas", "precioEstimacion")

internal fun JSONObject.removeEstimatedUnits(): Boolean = ESTIMATED_UNITS.count { remove(it) != null } > 0

private val importedTables = setOf("productos", "movimientos", "valoraciones")

/** Si falta por enviar algo de lo que cambia una importación. */
internal val SyncRepository.importUnsent: Flow<Boolean>
    get() = outbox.map { rows -> rows.any { it.tabla in importedTables } }

/**
 * Antes de importar un archivo envía lo pendiente y recibe lo último de la nube: comparado con una cartera atrasada,
 * repetiría lo que ya anotó la web. Devuelve el `extra` de cada operación, que el móvil solo guarda en los traspasos y
 * dice qué extracto la trajo. Sin cuenta no hay nada que recibir.
 */
internal suspend fun SyncRepository.receiveForImport(): MovementExtras {
    if (portfolioEditor.isLocal()) return emptyMap()
    // Lo que se acaba de enviar vuelve tal como lo guarda la nube.
    if (importUnsent.first()) synchronize()
    synchronize()
    require(!importUnsent.first()) {
        "Hay cambios de tus inversiones sin enviar a la cuenta. Revísalos en Sincronización y vuelve a intentarlo."
    }
    require(localPortfolioOffer.first()?.partial != true) {
        "Falta terminar de subir las inversiones de este móvil a la cuenta. Hazlo en Sincronización antes de importar."
    }
    val client = authenticatedClient() ?: throw SyncSessionExpiredException()
    val extras = mutableMapOf<String, JSONObject>()
    val cloud = mutableSetOf<String>()
    client.eachMovement(portfolioEditor.profile()) { row ->
        cloud += row.getString("id")
        row.optJSONObject("extra")?.let { extras[row.getString("id")] = it }
    }
    // Una operación de la nube que el móvil no tenga se importaría otra vez. Si falta por un hueco al recibir, se piden
    // todas de nuevo; si choca con otra del móvil sin subir, seguirá faltando.
    if (!portfolioEditor.liveMovements().containsAll(cloud)) {
        portfolioEditor.forgetReceivedMovements()
        synchronize()
        require(portfolioEditor.liveMovements().containsAll(cloud)) {
            "Hay operaciones de tu cuenta que este móvil aún no muestra. Revísalo en Sincronización y vuelve a intentarlo."
        }
    }
    return extras
}
