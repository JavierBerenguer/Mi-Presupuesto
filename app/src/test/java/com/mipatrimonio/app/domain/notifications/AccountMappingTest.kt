package com.mipatrimonio.app.domain.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountMappingTest {
    @Test fun `encuentra titular normalizando mayusculas acentos y espacios`() {
        val mapping = mapping("Javier & Juán", "javier & juan")

        assertEquals(
            mapping,
            pickAccountMapping("JAVIER  &  JUAN • Gastaste 23,23 € en Lidl.", listOf(mapping)),
        )
    }

    @Test fun `notificacion antigua sin titular no coincide`() {
        assertNull(
            pickAccountMapping(
                "Gastaste 149,99 € en Lidl",
                listOf(mapping("Javier & Juan", "javier & juan")),
            ),
        )
    }

    @Test fun `gana clave mas larga y desempata por antiguedad e id`() {
        val short = mapping("Javier", "javier", createdAt = 1, id = "a")
        val longNew = mapping("Javier & Juan", "javier & juan", createdAt = 3, id = "c")
        val longOldB = mapping("Javier & Juan", "javier & juan", createdAt = 2, id = "b")
        val longOldA = mapping("Javier & Juan", "javier & juan", createdAt = 2, id = "a")

        assertEquals(
            longOldA,
            pickAccountMapping(
                "Javier & Juan • Gastaste 23,23 € en Lidl.",
                listOf(short, longNew, longOldB, longOldA),
            ),
        )
    }

    private fun mapping(
        keyText: String,
        keyNormalized: String,
        createdAt: Long = 1,
        id: String = "mapping",
    ) = NotificationAccountMapping(id, "app.bank", keyText, keyNormalized, "account", createdAt)
}
