package com.mipatrimonio.app.ui.movements

import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryPickerRulesTest {
    private val ordinary = Category("ordinary", "Comida", null, 0, false)
    private val reserved = Category(
        "reserved", "Compra", "investments", 0, false, investmentKind = InvestmentKind.COMPRA,
    )

    @Test fun `selector de apuntes excluye reservadas`() {
        assertEquals(listOf(ordinary), selectableCategories(listOf(ordinary, reserved), excludeReserved = true))
    }

    @Test fun `selectores de filtros y presupuestos conservan reservadas`() {
        assertEquals(listOf(ordinary, reserved), selectableCategories(listOf(ordinary, reserved), excludeReserved = false))
    }

    @Test fun `la lista del selector respeta el orden de cada grupo y conserva las hijas ofrecidas solas`() {
        val categories = listOf(
            ordinary.copy(sortOrder = 2),
            Category("investments", "Inversiones", null, 0, false, sortOrder = 1),
            reserved.copy(sortOrder = 2),
            Category("sale", "Venta", "investments", 0, false, sortOrder = 1),
            Category("archived", "Archivada", "investments", 0, true),
        )

        assertEquals(
            listOf("investments", "sale", "reserved", "archived", "ordinary"),
            orderedPickerCategories(categories).map { it.id },
        )
        assertEquals(listOf("sale", "reserved"), orderedPickerCategories(listOf(categories[2], categories[3])).map { it.id })
    }
}
