package com.mipatrimonio.app.data.db

/** Nombres de las tablas del libro y prefijos de las claves que se guardan en `sync_cursor`: el único sitio donde se escriben. */
object LedgerNames {
    /** `edicion:<perfil>` → `updatedAt` del resumen que había al editar: mientras coincida, ese resumen no incluye la edición. */
    const val EDIT = "edicion:"
    const val BASE = "base:"
    /** Marca de envío: `env:<tabla>:<id local>` → huella de lo último aceptado por el servidor. */
    const val MARK = "env:"
    /** Fila recibida que espera a algo de lo que depende: `wait:<tabla>:<id remoto>`. El cursor ya la pasó. */
    const val WAIT = "wait:"
    /** Fila ilegible recibida: `prob:<tabla>:<id remoto>` → motivo. Persiste para verse tras reiniciar. */
    const val PROBLEM = "prob:"
    const val CATEGORIAS = "categorias"
    const val PRESUPUESTOS = "presupuestos"
    const val REGLAS = "presupuesto_categorias"
    const val APUNTES = "apuntes"
    const val TRANSFERENCIAS = "transferencias"
    const val ORDENES = "ordenes_permanentes"
}
