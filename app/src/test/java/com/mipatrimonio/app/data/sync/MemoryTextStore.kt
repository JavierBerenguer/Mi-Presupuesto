package com.mipatrimonio.app.data.sync

import java.io.IOException

class MemoryTextStore(var text: String? = null, private val broken: Boolean = false) : TextStore {
    override fun read() = text
    override fun write(text: String) { if (broken) throw IOException("bloqueado"); this.text = text }
    override fun clear() { text = null }
}
