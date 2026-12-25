package com.mipatrimonio.app.data.sync

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `varias escrituras a la vez nunca dejan el archivo borrado ni a medias`() {
        val file = File(folder.root, "sesion.bin")
        val texts = List(8) { it.toString().repeat(500) }
        val pool = Executors.newFixedThreadPool(texts.size)
        try {
            repeat(50) {
                pool.invokeAll(texts.map { text -> Callable { PlainTextFile(file).write(text) } }).forEach { it.get() }
                assertTrue(PlainTextFile(file).read() in texts)
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun `borrar quita tambien el temporal de una escritura cortada`() {
        val file = File(folder.root, "claves.bin")
        PlainTextFile(file).write("uno")
        File(folder.root, "claves.bin.tmp").writeText("dos")
        PlainTextFile(file).clear()
        assertFalse(file.exists())
        assertEquals(0, folder.root.list()!!.size)
    }
}
