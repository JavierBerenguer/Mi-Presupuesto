package com.mipatrimonio.app.data.sync

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Un texto guardado en el móvil. */
interface TextStore {
    fun read(): String?
    fun write(text: String)
    fun clear()
}

class PlainTextFile(private val file: File) : TextStore {
    override fun read(): String? = if (file.exists()) file.readText() else null
    override fun write(text: String) = file.writeAtomically(text.toByteArray())
    override fun clear() = file.deleteWithTemporary()
}

private val WRITING = Any()
private fun File.temporary() = File("$path.tmp")

/**
 * Un corte a mitad deja el contenido anterior, no uno a medias. De una en una: puede haber varios
 * clientes de sesión sobre el mismo archivo, y todos usan el mismo temporal.
 */
internal fun File.writeAtomically(bytes: ByteArray) = synchronized(WRITING) {
    val temporary = temporary()
    temporary.writeBytes(bytes)
    Files.move(temporary.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    Unit
}

internal fun File.deleteWithTemporary() = synchronized(WRITING) {
    temporary().delete()
    delete()
    Unit
}
