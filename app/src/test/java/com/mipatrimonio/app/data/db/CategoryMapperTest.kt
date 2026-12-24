package com.mipatrimonio.app.data.db

import com.mipatrimonio.app.domain.model.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CategoryMapperTest {
    @Test
    fun `lee cualquier tipo heredado sin exponerlo en dominio`() {
        val expense = CategoryEntity("expense", "Gasto antiguo", "GASTO", null, 1, false, 0)
        val income = CategoryEntity("income", "Ingreso antiguo", "INGRESO", "expense", 2, false, 1)

        assertEquals(Category("expense", "Gasto antiguo", null, 1, false), expense.toDomain())
        assertEquals(Category("income", "Ingreso antiguo", "expense", 2, false, sortOrder = 1), income.toDomain())
    }

    @Test
    fun `escribe siempre el valor heredado gasto`() {
        val category = Category("category", "Genérica", null, 3, false, "other", sortOrder = 7)
        val entity = category.toEntity(updatedAt = 1)

        assertEquals("GASTO", entity.kind)
        assertEquals(7, entity.sortOrder)
        assertEquals(category, entity.toDomain())
    }

    @Test fun `marca desconocida se lee como null`() {
        val entity = CategoryEntity("future", "Futura", "GASTO", null, 1, false, 0, null, "NUEVO")

        assertNull(entity.toDomain().investmentKind)
    }
}
