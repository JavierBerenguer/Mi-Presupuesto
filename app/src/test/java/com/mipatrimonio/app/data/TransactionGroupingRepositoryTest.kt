package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransactionGroupingRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: LedgerRepository

    @Before fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repository = LedgerRepository(db) { 100 }
        repository.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        repository.saveAccount(Account("usd", "Dólares", AccountType.CORRIENTE, "USD", 0, false, 1))
        repository.saveTransaction(tx("p", TransactionType.GASTO, 6000))
        repository.saveTransaction(tx("c1", TransactionType.INGRESO, 2000))
        repository.saveTransaction(tx("c2", TransactionType.INGRESO, 2000))
    }
    @After fun tearDown() = db.close()

    @Test fun `agrupa anade desagrupa y quita hijo`() = runTest {
        repository.groupTransactions("p", listOf("c1"))
        repository.groupTransactions("p", listOf("c1", "c2"))
        assertEquals(setOf("c1", "c2"), db.transactionDao().getChildren("p").mapTo(hashSetOf()) { it.id })
        repository.removeFromGroup("c1")
        assertNull(db.transactionDao().getById("c1")?.groupParentId)
        repository.ungroup("p")
        assertNull(db.transactionDao().getById("c2")?.groupParentId)
    }

    @Test fun `agrupa ingresos entre si y gastos entre si`() = runTest {
        repository.saveTransaction(tx("income-parent", TransactionType.INGRESO, 5000))
        repository.saveTransaction(tx("income-child", TransactionType.INGRESO, 2000))
        repository.saveTransaction(tx("expense-parent", TransactionType.GASTO, 4000))
        repository.saveTransaction(tx("expense-child", TransactionType.GASTO, 1500))

        repository.groupTransactions("income-parent", listOf("income-child"))
        repository.groupTransactions("expense-parent", listOf("expense-child"))

        assertEquals("income-parent", db.transactionDao().getById("income-child")?.groupParentId)
        assertEquals("expense-parent", db.transactionDao().getById("expense-child")?.groupParentId)
    }

    @Test fun `rechazos son atomicos`() = runTest {
        repository.saveTransaction(tx("foreign", TransactionType.INGRESO, 100, currency = "USD", accountId = "usd"))
        repository.saveTransaction(tx("other-parent", TransactionType.GASTO, 100))
        repository.saveTransaction(tx("other-child", TransactionType.INGRESO, 10))
        repository.groupTransactions("other-parent", listOf("other-child"))

        val invalidCalls = listOf<suspend () -> Unit>(
            { repository.groupTransactions("p", emptyList()) },
            { repository.groupTransactions("p", listOf("foreign")) },
            { repository.groupTransactions("p", listOf("other-child")) },
            { repository.groupTransactions("p", listOf("other-parent")) },
            { repository.groupTransactions("p", listOf("p")) },
        )
        invalidCalls.forEach { call ->
            assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { call() } }
            assertEquals(emptyList<String>(), db.transactionDao().getChildren("p").map { it.id })
        }
    }

    @Test fun `edita titulo y tipo de principal e hijo en todas las combinaciones`() = runTest {
        val combinations = listOf(
            TransactionType.GASTO to TransactionType.INGRESO,
            TransactionType.GASTO to TransactionType.GASTO,
            TransactionType.INGRESO to TransactionType.GASTO,
            TransactionType.INGRESO to TransactionType.INGRESO,
        )
        combinations.forEachIndexed { index, (parentType, childType) ->
            val parentId = "parent-$index"
            val childId = "child-$index"
            repository.saveTransaction(tx(parentId, parentType, 6000))
            repository.saveTransaction(tx(childId, childType, 2000))
            repository.groupTransactions(parentId, listOf(childId))

            val parent = repository.transactions.first().single { it.id == parentId }
            val child = repository.transactions.first().single { it.id == childId }
            repository.saveTransaction(parent.copy(description = "Principal editado", type = opposite(parent.type)))
            repository.saveTransaction(child.copy(description = "Agrupado editado", type = opposite(child.type)))

            val saved = repository.transactions.first()
            assertEquals("Principal editado", saved.single { it.id == parentId }.description)
            assertEquals("Agrupado editado", saved.single { it.id == childId }.description)
            assertEquals(parentId, saved.single { it.id == childId }.groupParentId)
        }
    }

    @Test fun `rechaza cambiar la divisa dentro del grupo y borrar principal libera hijos`() = runTest {
        repository.groupTransactions("p", listOf("c1"))
        val parent = repository.transactions.first().single { it.id == "p" }
        val child = repository.transactions.first().single { it.id == "c1" }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.saveTransaction(child.copy(accountId = "usd", currency = "USD"))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.saveTransaction(parent.copy(accountId = "usd", currency = "USD"))
            }
        }
        repository.deleteTransaction("p")
        assertNull(db.transactionDao().getById("c1")?.groupParentId)
    }

    private fun tx(
        id: String,
        type: TransactionType,
        amount: Long,
        currency: String = "EUR",
        accountId: String = "a",
    ) = Transaction(
        id, type, amount, currency, LocalDate.of(2026, 10, 1), accountId, null, id, "", "",
        TransactionSource.MANUAL, 1, 1,
    )

    private fun opposite(type: TransactionType): TransactionType = when (type) {
        TransactionType.GASTO -> TransactionType.INGRESO
        TransactionType.INGRESO -> TransactionType.GASTO
    }
}
