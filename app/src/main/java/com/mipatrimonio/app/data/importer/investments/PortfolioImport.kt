package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.sync.MovementExtras
import com.mipatrimonio.app.data.sync.PortfolioEditor
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Una instancia por pantalla. Los archivos y las respuestas solo se conservan hasta confirmar o salir. */
internal class PortfolioImport(
    private val db: AppDatabase,
    private val portfolio: PortfolioEditor,
    /** Pone la cartera al día con la nube. Se llama fuera de la transacción porque usa la red. */
    private val receive: suspend () -> MovementExtras,
    private val market: () -> MercadoImportacion,
) {
    private val lock = Mutex()
    private var session: Session? = null

    private data class Input(val myInvestor: Boolean, val files: List<Pair<String, ByteArray>>, val text: String?)

    private class Session(val input: Input, val rows: ImportRows, val quotes: ImportQuotes) {
        private val ids = mutableListOf<String>()
        var preview: ResultadoImportacion? = null
        private var answers: Map<String, Registro> = emptyMap()

        suspend fun calculate(replies: Map<String, Registro> = answers): ResultadoImportacion {
            answers = replies
            // Los fondos nuevos de un extracto pueden ser el origen de otro.
            var index = 0
            return importarInversiones(rows.portfolio, quotes, rows.accounts,
                input.myInvestor, input.files, input.text, replies, nuevoId = {
                    if (index == ids.size) ids += UUID.randomUUID().toString()
                    ids[index++]
                }).checkStorage()
        }
    }

    suspend fun preview(
        myInvestor: Boolean, archivos: List<Pair<String, ByteArray>>, texto: String?,
        respuestas: Map<String, Registro> = emptyMap(),
    ): ResultadoImportacion = withContext(Dispatchers.IO) {
        lock.withLock {
            val extras = receive()
            val rows = portfolio.read { db.importRows(it, extras) }
            val input = Input(myInvestor, archivos, texto)
            val draft = session?.takeIf { it.input == input && it.rows == rows } ?: Session(input, rows, ImportQuotes(market()))
            // Si falla, se conserva lo ya consultado, pero no hay nada que confirmar.
            draft.preview = null
            session = draft
            val result = try {
                draft.calculate(respuestas)
            } catch (e: ImportPricesException) {
                throw IllegalArgumentException(e.message, e)
            }
            draft.preview = result
            result
        }
    }

    /** Guarda lo que enseñó la última vista previa. */
    suspend fun confirm(): ResultadoImportacion = withContext(Dispatchers.IO) {
        lock.withLock {
            val draft = requireNotNull(session) { CHANGED }
            val preview = requireNotNull(draft.preview) { CHANGED }
            require((preview.previa["errores"] as List<*>).isEmpty()) { "Corrige los errores antes de importar." }
            val extras = receive()
            portfolio.edit {
                require(db.importRows(profile, extras) == draft.rows) { CHANGED }
                val checked = draft.quotes.withoutNetwork { draft.calculate() }
                require(checked == preview) { CHANGED }
                persistImport(draft.rows.portfolio, checked.cartera, extras)
                checked
            }.also { session = null }
        }
    }

    private companion object {
        const val CHANGED = "Los datos han cambiado. Vuelve a revisar la importación."

        /** Lo que la web admite y la app todavía no puede enseñar o guardar. */
        fun ResultadoImportacion.checkStorage(): ResultadoImportacion {
            val types = cartera.productos.associate { it["id"] to it["tipo"] }
            @Suppress("UNCHECKED_CAST")
            val issues = (previa["filas"] as List<Registro>).mapNotNull { row ->
                val message = when {
                    row["estado"] != "nuevo" -> null
                    row.str("producto").startsWith("cuenta_app:") ->
                        "«${row["productoNombre"]}» es una cuenta: su saldo se anota en Cuentas. Para enlazar una operación con ella, usa la columna cuenta."
                    types[row["producto"]] == "deuda" -> "«${row["productoNombre"]}» es una deuda, y la app todavía no las lleva."
                    else -> null
                }
                message?.let { mapOf("fila" to row["fila"], "mensaje" to it) }
            }
            if (issues.isEmpty()) return this
            return copy(previa = previa + ("errores" to previa["errores"] as List<*> + issues))
        }
    }
}
