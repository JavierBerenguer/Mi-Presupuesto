package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.LedgerNames

/** Tablas del libro en el orden de recepción: categorías y presupuestos antes de lo que las referencia. */
internal enum class LedgerTable(val remote: String) {
    CATEGORIAS(LedgerNames.CATEGORIAS),
    PRESUPUESTOS(LedgerNames.PRESUPUESTOS),
    REGLAS(LedgerNames.REGLAS),
    APUNTES(LedgerNames.APUNTES),
    TRANSFERENCIAS(LedgerNames.TRANSFERENCIAS),
    ORDENES(LedgerNames.ORDENES);

    val markPrefix: String get() = "${LedgerNames.MARK}$remote:"
    val waitPrefix: String get() = "${LedgerNames.WAIT}$remote:"
    val problemPrefix: String get() = "${LedgerNames.PROBLEM}$remote:"

    companion object {
        fun byRemote(name: String): LedgerTable? = entries.firstOrNull { it.remote == name }
    }
}
