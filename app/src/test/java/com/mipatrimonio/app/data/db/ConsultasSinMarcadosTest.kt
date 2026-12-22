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
        val infractores = carpeta.listFiles { f -> f.extension == "kt" }.orEmpty().sortedBy { it.name }.flatMap { file ->
            val texto = file.readText()
            Regex("""@Query\(""").findAll(texto).mapNotNull { inicio ->
                val resto = texto.substring(inicio.range.last + 1)
                val metodo = Regex("""\bfun\s+(\w+)""").find(resto)?.groupValues?.get(1) ?: return@mapNotNull null
                val sql = resto.substring(0, resto.indexOf("fun $metodo"))
                val tocaTablas = sql.trimStart().trimStart('"').trimStart().startsWith("SELECT", ignoreCase = true) &&
                    tablas.containsMatchIn(sql)
                if (tocaTablas) examinadas++
                if (tocaTablas && "deletedAt" !in sql && !metodo.endsWith("IncludingDeleted")) "${file.name}: $metodo" else null
            }.toList()
        }
        assertTrue("La vigilancia no examinó ninguna consulta ($examinadas)", examinadas > 15)
        assertTrue(
            "Consultas que leen filas marcadas sin filtrar deletedAt ni llamarse ...IncludingDeleted: $infractores",
            infractores.isEmpty(),
        )
    }
}
