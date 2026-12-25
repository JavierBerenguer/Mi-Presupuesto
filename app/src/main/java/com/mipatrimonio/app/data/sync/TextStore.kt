package com.mipatrimonio.app.data.sync

import java.io.File
import java.io.IOException

/** Un texto guardado en el móvil. */
interface TextStore {
    fun read(): String?
    fun write(text: String)
    fun clear()
}

class PlainTextFile(private val file: File) : TextStore {
    override fun read(): String? = if (file.exists()) file.readText() else null
    override fun write(text: String) = file.writeAtomically(text.toByteArray())
    override fun clear() { file.delete() }
}

/** Un corte a mitad deja el contenido anterior, no uno a medias. */
internal fun File.writeAtomically(bytes: ByteArray) {
    val temporary = File("$path.tmp")
    temporary.writeBytes(bytes)
    if (!temporary.renameTo(this) && !(delete() && temporary.renameTo(this))) throw IOException("No se pudo guardar $name")
}
