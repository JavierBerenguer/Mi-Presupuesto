package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BudgetRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: LedgerRepository

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repository = LedgerRepository(db) { 10L }
    }
    @After fun tearDown() = db.close()

    @Test fun `guardar reemplaza cabecera y reglas atomica y rechaza categoria archivada`() = runTest {
        repository.saveCategory(category("food"))
        repository.saveCategory(category("leisure"))
        repository.saveBudget(budget(listOf(BudgetCategoryRule("food", true))))
        repository.saveBudget(budget(listOf(BudgetCategoryRule("leisure", false))).copy(name = "Actualizado"))
        val saved = repository.budgets.first().single()
        assertEquals("Actualizado", saved.name)
        assertEquals(listOf(BudgetCategoryRule("leisure", false)), saved.categoryRules)

        repository.saveCategory(category("archived", archived = true))
        val failure = runCatching {
            repository.saveBudget(budget(listOf(BudgetCategoryRule("archived", true))).copy(name = "Inválido"))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        val unchanged = repository.budgets.first().single()
        assertEquals("Actualizado", unchanged.name)
        assertEquals(listOf(BudgetCategoryRule("leisure", false)), unchanged.categoryRules)
    }

    @Test fun `editar un presupuesto existente no falla si su categoria vinculada se archivo despues`() = runTest {
        repository.saveCategory(category("food"))
        repository.saveBudget(budget(listOf(BudgetCategoryRule("food", true))))

        repository.saveCategory(category("food", archived = true))
        repository.saveBudget(budget(listOf(BudgetCategoryRule("food", true))).copy(name = "Renombrado", limitMinor = 20_000))

        val saved = repository.budgets.first().single()
        assertEquals("Renombrado", saved.name)
        assertEquals(20_000L, saved.limitMinor)
        assertEquals(listOf(BudgetCategoryRule("food", true)), saved.categoryRules)
    }

    @Test fun `guarda presupuesto con categoria heredada de ingreso`() = runTest {
        db.categoryDao().upsert(CategoryEntity("income", "Ingresos", "INGRESO", null, 1, false, 0))

        repository.saveBudget(budget(listOf(BudgetCategoryRule("income", true))))

        assertEquals(listOf(BudgetCategoryRule("income", true)), repository.budgets.first().single().categoryRules)
        assertEquals("Ingresos", repository.categories.first().single().name)
    }

    @Test fun `hija archivada heredada de raiz completa se conserva al hacerla parcial`() = runTest {
        repository.saveCategory(Category("root", "Raíz", null, 1, false))
        repository.saveCategory(Category("child", "Hija", "root", 1, false))
        repository.saveBudget(budget(listOf(BudgetCategoryRule("root", true))))
        repository.saveCategory(Category("child", "Hija", "root", 1, true))
        val partial = listOf(BudgetCategoryRule("root", false), BudgetCategoryRule("child", false))
        repository.saveBudget(budget(partial))
        assertEquals(partial.toSet(), repository.budgets.first().single().categoryRules.toSet())
    }

    @Test fun `hija archivada nueva se rechaza si su raiz estaba sin subcategorias o es otra`() = runTest {
        repository.saveCategory(Category("root", "Raíz", null, 1, false))
        repository.saveCategory(Category("full", "Completa", null, 1, false))
        repository.saveCategory(Category("child", "Hija", "root", 1, true))
        val rules = listOf(BudgetCategoryRule("root", false), BudgetCategoryRule("full", true))
        repository.saveBudget(budget(rules))
        val failure = runCatching {
            repository.saveBudget(budget(rules + BudgetCategoryRule("child", false)))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(rules.toSet(), repository.budgets.first().single().categoryRules.toSet())
    }

    private fun category(id: String, archived: Boolean = false) =
        Category(id, id, null, 1, archived)
    private fun budget(rules: List<BudgetCategoryRule>) = Budget(
        "budget", "Casa", 10_000, "EUR", BudgetPeriod.MENSUAL, LocalDate.of(2026, 1, 1), null, 90, rules, false,
    )
}
