package com.mipatrimonio.app.data.db

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vigilancia de T-138: toda lectura de `txn`, `transfer`, `category`, `budget` o `budget_category` debe excluir
 * lo marcado (`deletedAt`) o llamarse `...IncludingDeleted` para dejar claro que lo incluye.
 */
class ConsultasSinMarcadosTest {
    private val tablas = Regex("""\b(txn|transfer|category|budget|budget_category)\b""")

    @Test fun `las consultas de lectura excluyen lo marcado o lo dicen en el nombre`() {
        val carpeta = File("src/main/java/com/mipatrimonio/app/data/db")
        assertTrue("No se encuentra ${carpeta.absolutePath}", carpeta.isDirectory)
        var examinadas = 0
        val infractores = carpeta.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.path }.flatMap { file ->
            val texto = file.readText()
            Regex("""@Query\(""").findAll(texto).mapNotNull { inicio ->
                val resto = texto.substring(inicio.range.last + 1)
                val metodo = Regex("""\bfun\s+(\w+)""").find(resto)?.groupValues?.get(1) ?: return@mapNotNull null
                val sql = resto.substring(0, resto.indexOf("fun $metodo"))
                val limpio = sql.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
                    .replace(Regex("""//[^\n]*"""), " ").trimStart().trimStart('"').trimStart()
                val escribe = Regex("""^(UPDATE|DELETE|INSERT)\b""", RegexOption.IGNORE_CASE).containsMatchIn(limpio)
                val tocaTablas = !escribe && tablas.containsMatchIn(limpio)
                if (tocaTablas) examinadas++
                val filtra = Regex("""deletedAt\s+IS\s+NULL""", RegexOption.IGNORE_CASE).containsMatchIn(limpio)
                if (tocaTablas && !filtra && !metodo.endsWith("IncludingDeleted")) "${file.name}: $metodo" else null
            }.toList()
        }.toList()
        assertTrue("La vigilancia no examinó ninguna consulta ($examinadas)", examinadas > 15)
        assertTrue(
            "Consultas que leen filas marcadas sin `deletedAt IS NULL` ni llamarse ...IncludingDeleted: $infractores",
            infractores.isEmpty(),
        )
    }
}
