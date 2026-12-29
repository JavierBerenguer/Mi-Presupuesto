package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.LocalInvestments
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Una instancia por pantalla. Los archivos y las respuestas solo se conservan hasta confirmar o salir. */
internal class LocalImport(
    private val db: AppDatabase,
    private val local: LocalInvestments,
    private val market: () -> MercadoImportacion,
    private val completeHistory: suspend () -> Unit,
) {
    private val dao = db.syncDao()
    private val lock = Mutex()
    private var session: Session? = null

    private data class Input(val myInvestor: Boolean, val files: List<Pair<String, ByteArray>>, val text: String?)

    private class Session(val input: Input, val rows: ImportRows, val quotes: ImportQuotes) {
        private val ids = mutableListOf<String>()
        var preview: ResultadoImportacion? = null
        var answers: Map<String, Registro> = emptyMap()

        suspend fun calculate(current: ImportRows, replies: Map<String, Registro>): ResultadoImportacion {
            // Los fondos nuevos de un extracto pueden ser el origen de otro.
            var index = 0
            return importarInversiones(current.portfolio, quotes, current.accounts,
                input.myInvestor, input.files, input.text, replies, nuevoId = {
                    if (index == ids.size) ids += UUID.randomUUID().toString()
                    ids[index++]
                })
        }
    }

    suspend fun preview(
        myInvestor: Boolean, archivos: List<Pair<String, ByteArray>>, texto: String?,
        respuestas: Map<String, Registro> = emptyMap(),
    ): ResultadoImportacion = withContext(Dispatchers.IO) {
        lock.withLock {
            val rows = local.write { db.importRows() }
            val input = Input(myInvestor, archivos, texto)
            val previous = session
            session = null
            val draft = if (previous != null && previous.input == input && respuestas.isNotEmpty()) {
                require(previous.rows == rows) { CHANGED }
                previous
            } else Session(input, rows, ImportQuotes(market()))
            val result = draft.calculate(rows, respuestas).checkStorage()
            draft.answers = respuestas
            draft.preview = result
            session = draft
            result
        }
    }

    suspend fun confirm(
        myInvestor: Boolean, archivos: List<Pair<String, ByteArray>>, texto: String?,
        respuestas: Map<String, Registro> = emptyMap(),
    ): ResultadoImportacion = withContext(Dispatchers.IO) {
        val result = lock.withLock {
            val draft = requireNotNull(session) { CHANGED }
            require(draft.input == Input(myInvestor, archivos, texto) && respuestas == draft.answers) { CHANGED }
            val preview = requireNotNull(draft.preview)
            require((preview.previa["errores"] as List<*>).isEmpty()) { "Corrige los errores antes de importar." }
            draft.quotes.frozen = true
            local.write {
                val current = db.importRows()
                require(current == draft.rows) { CHANGED }
                val checked = draft.calculate(current, respuestas)
                require(checked == preview) { CHANGED }
                dao.persistImport(current.portfolio, checked.cartera)
                checked
            }.also { session = null }
        }
        try {
            completeHistory()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // La operación ya está confirmada. La actualización periódica reintenta el historial.
        }
        result
    }

    private fun ResultadoImportacion.checkStorage(): ResultadoImportacion {
        val issues = mutableListOf<Registro>()
        for (row in cartera.movimientos + cartera.valoraciones) {
            if (listOf("producto", "destino").none { row.str(it).startsWith("cuenta_app:") }) continue
            issues += mapOf("fila" to row["fecha"], "mensaje" to
                "Usa la columna cuenta para enlazar una operación. Los saldos de cuentas se anotan en Cuentas.")
        }
        if (issues.isEmpty()) return this
        val errors = previa["errores"] as List<*>
        return copy(previa = previa + ("errores" to errors + issues.distinct()))
    }

    private suspend fun linked() = dao.movimientosOf(LOCAL_PROFILE).count { it.deletedAt == null && it.cuentaId != null }

    suspend fun linkedCount(): Int = local.write { linked() }

    suspend fun clear(expectedLinkedCount: Int) = local.write {
        require(linked() == expectedLinkedCount) { "Ha cambiado el número de operaciones enlazadas. Revisa el aviso." }
        val profiles = listOf(LOCAL_PROFILE)
        dao.deleteProductPrices(dao.productosForBackup(LOCAL_PROFILE).map { it.id })
        dao.deleteAttempt(LOCAL_PROFILE)
        dao.deleteAjustes(LOCAL_PROFILE)
        dao.deleteMovimientosOf(profiles)
        dao.deleteValoracionesOf(profiles)
        dao.deleteProductosOf(profiles)
    }

    private companion object {
        const val CHANGED = "Los datos han cambiado. Vuelve a revisar la importación."
    }
}
