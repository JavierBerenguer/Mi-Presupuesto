package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.toDomain
import com.mipatrimonio.app.data.repository.CategoryOrderChangedException
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Category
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
class CategoryOrderRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private var now = 100L

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { now }
    }

    @After fun tearDown() = db.close()

    @Test fun `editar archivar y recuperar conservan el orden guardado aunque el formulario sea anterior`() = runTest {
        val original = row("category", order = 8)
        db.categoryDao().upsert(original)
        val stale = original.toDomain().copy(sortOrder = 0)

        ledger.saveCategory(stale.copy(name = "Renombrada"))
        assertEquals(original.copy(name = "Renombrada", updatedAt = now), db.categoryDao().getById(original.id))

        val renamed = checkNotNull(db.categoryDao().getById(original.id)).toDomain()
        ledger.saveCategory(renamed.copy(archived = true))
        assertEquals(original.copy(name = "Renombrada", archived = true, updatedAt = now), db.categoryDao().getById(original.id))

        ledger.saveCategory(renamed.copy(archived = false))
        assertEquals(original.copy(name = "Renombrada", updatedAt = now), db.categoryDao().getById(original.id))
    }

    @Test fun `altas y cambios de padre se colocan tras el mayor orden vivo de sus nuevas hermanas`() = runTest {
        val parent = row("parent", order = 6)
        val other = row("other", order = 9)
        val moving = row("moving", parent = parent.id, order = 1)
        db.categoryDao().upsertAll(listOf(
            parent, other, moving, row("archived", other.id, 12, archived = true),
            row("deleted", other.id, 30, deletedAt = 10L), row("sibling", parent.id, 20),
        ))

        ledger.saveCategory(Category("new-root", "Nueva principal", null, 1, false))
        ledger.saveCategory(Category("new-child", "Nueva hija", other.id, 1, false))
        ledger.saveCategory(moving.toDomain().copy(parentId = other.id))

        assertEquals(10, db.categoryDao().getById("new-root")?.sortOrder)
        assertEquals(13, db.categoryDao().getById("new-child")?.sortOrder)
        assertEquals(moving.copy(parentId = other.id, sortOrder = 14, updatedAt = now), db.categoryDao().getById("moving"))
    }

    @Test fun `ordenar siempre deja una hora posterior a la que ya tenia la fila`() = runTest {
        db.categoryDao().upsertAll(listOf(row("a", order = 1).copy(updatedAt = 500), row("b", order = 2)))

        ledger.saveCategoryOrder(null, listOf("b", "a"))

        assertEquals(501L, db.categoryDao().getById("a")?.updatedAt)
        assertEquals(now, db.categoryDao().getById("b")?.updatedAt)
    }

    @Test fun `marcar una comision recien sembrada no gana a la nube`() = runTest {
        ledger.seedDefaultCategoriesIfEmpty()
        ledger.ensureInvestmentCategories()

        val fee = db.categoryDao().getAllLive().single { it.investmentKind == "COMISION" }
        assertEquals(0L, fee.updatedAt)
    }

    @Test fun `cada grupo se ordena por separado y solo se escriben los cambios`() = runTest {
        val parent = row("parent", order = 0)
        val other = row("other", order = 1)
        val child = row("child", parent.id, order = 2)
        val sibling = row("sibling", parent.id, order = 0)
        val unrelated = row("unrelated", other.id, order = 0)
        val archived = row("archived", order = 1, archived = true)
        val deleted = row("deleted", order = 5, deletedAt = 10L)
        db.categoryDao().upsertAll(listOf(parent, other, child, sibling, unrelated, archived, deleted))

        ledger.saveCategoryOrder(null, listOf(other.id, parent.id))
        val reorderedParent = parent.copy(sortOrder = 2, updatedAt = now)
        assertEquals(
            listOf(reorderedParent, other, child, sibling, unrelated, archived, deleted).associateBy { it.id },
            db.categoryDao().getAllIncludingDeleted().associateBy { it.id },
        )

        now = 200
        ledger.saveCategoryOrder(parent.id, listOf(sibling.id, child.id))
        val reorderedSibling = sibling.copy(sortOrder = 1, updatedAt = now)
        val expected = listOf(reorderedParent, other, child, reorderedSibling, unrelated, archived, deleted)
            .associateBy { it.id }
        assertEquals(expected, db.categoryDao().getAllIncludingDeleted().associateBy { it.id })

        now = 300
        ledger.saveCategoryOrder(parent.id, listOf(sibling.id, child.id))
        assertEquals(expected, db.categoryDao().getAllIncludingDeleted().associateBy { it.id })
    }

    @Test fun `una lista incompleta duplicada o con intrusas no escribe ninguna fila`() = runTest {
        db.categoryDao().upsertAll(listOf(
            row("a"), row("b"), row("child", "a"),
            row("archived", archived = true), row("deleted", deletedAt = 10L),
        ))
        val before = db.categoryDao().getAllIncludingDeleted()

        val invalidOrders = listOf(
            listOf("a"), listOf("a", "a"), listOf("a", "child"), listOf("a", "archived"),
            listOf("a", "deleted"), listOf("a", "b", "missing"),
        )
        for (ids in invalidOrders) {
            val error = runCatching { ledger.saveCategoryOrder(null, ids) }.exceptionOrNull()
            assertTrue(error is CategoryOrderChangedException)
            assertEquals("Las categorías han cambiado. Vuelve a abrir esta pantalla.", error?.message)
            assertEquals(before, db.categoryDao().getAllIncludingDeleted())
        }
    }

    private fun row(
        id: String,
        parent: String? = null,
        order: Int = 0,
        archived: Boolean = false,
        deletedAt: Long? = null,
    ) = CategoryEntity(
        id, id, "GASTO", parent, 1L, archived, order, icon = "other", deletedAt = deletedAt, updatedAt = 10L,
    )
}
