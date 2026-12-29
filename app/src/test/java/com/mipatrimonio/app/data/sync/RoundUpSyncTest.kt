package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.ui.accounts.AccountsViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** El redondeo de la tarjeta se elige igual en el móvil y en la web; lo pendiente lo calcula solo el móvil. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class RoundUpSyncTest : PortfolioSyncTest() {
    private val settled = 5L
    private val editedAt = 1_798_000_000_000L

    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun resetMain() = Dispatchers.resetMain()

    private fun case(encrypt: Boolean, action: suspend () -> Unit) = runBlocking {
        if (encrypt) encrypted()
        profile()
        action()
    }

    private suspend fun stored(multiplier: Int, currency: String = "EUR") = db.accountDao().upsert(
        AccountEntity(account, "Tarjeta", "CORRIENTE", currency, 0, false, 0, 0, roundUpMultiplier = multiplier,
            roundUpSettledAt = settled.takeIf { multiplier > 0 }),
    )

    /** Lo cambia como la pantalla de cuentas, sin publicar nada a mano. */
    private suspend fun edit(multiplier: Int) {
        val ledger = LedgerRepository(db) { editedAt }
        val current = ledger.accounts.first().single { it.id == account }
        val done = CompletableDeferred<Unit>()
        AccountsViewModel(ledger, settings.repository, sync).save(current, current.name, AccountType.CORRIENTE, current.currency,
            "0", "", "", 1, true, true, multiplier, "100") { done.complete(Unit) }
        withTimeout(30_000) { done.await() }
    }

    private suspend fun row() = requireNotNull(db.accountDao().getById(account))
    private suspend fun state() = row().roundUpMultiplier to row().roundUpSettledAt
    private fun cloud() = read("cuentas_app", account).getInt("multiplicador_redondeo")

    private fun web(multiplier: Any?, name: String = "Tarjeta", currency: String = "EUR") {
        seed("cuentas_app", """{"id":"$account","perfil_id":"p","nombre":"$name","tipo":"corriente","moneda":"$currency",
            "liquidez":true,"uso_app":true,"archivada":false,"multiplicador_redondeo":$multiplier}""")
    }

    private suspend fun oldZeroKeepsPhoneValue() {
        web(0)
        stored(2)
        connect()
        assertEquals(2 to settled, state())
        assertEquals(2, cloud())
        // Desde ahí manda lo último que se cambie, también para apagarlo.
        web(0)
        sync.synchronize()
        assertEquals(0 to settled, state())
    }

    @Test fun elCeroQueYaGuardabaLaNubeNoApagaElDelMovil() = case(false, ::oldZeroKeepsPhoneValue)
    @Test fun elCeroQueYaGuardabaLaNubeNoApagaElDelMovilCifrado() = case(true, ::oldZeroKeepsPhoneValue)

    private suspend fun interruptedFirstSync() {
        web(0)
        stored(2)
        transport = SyncTransport { request ->
            if (request.method == "GET" && "/saldos_cuenta?" in request.pathAndQuery) throw SyncConnectionException("Sin red")
            server.handle(request)
        }
        assertTrue(runCatching { connect() }.exceptionOrNull() is SyncConnectionException)
        transport = SyncTransport { server.handle(it) }
        sync.synchronize()
        assertEquals(2 to settled, state())
        assertEquals(2, cloud())
    }

    @Test fun unCorteEnLaPrimeraSincronizacionNoLoApaga() = case(false, ::interruptedFirstSync)
    @Test fun unCorteEnLaPrimeraSincronizacionNoLoApagaCifrado() = case(true, ::interruptedFirstSync)

    private suspend fun editingOnThePhone() {
        stored(0)
        connect()
        sync.synchronize()
        edit(2)
        sync.synchronize()
        assertEquals(2 to editedAt, state())
        assertEquals(2, cloud())
        edit(0)
        web(2, "Renombrada en la web")
        sync.synchronize()
        assertEquals(0 to editedAt, state())
        assertEquals(0, cloud())
    }

    @Test fun loCambiadoEnElMovilNoSeDeshaceAlSincronizar() = case(false, ::editingOnThePhone)
    @Test fun loCambiadoEnElMovilNoSeDeshaceAlSincronizarCifrado() = case(true, ::editingOnThePhone)

    @Test fun activarloEnLaWebNoSumaPagosAnteriores() = case(true) {
        stored(0)
        connect()
        web(2)
        sync.synchronize()
        val activated = requireNotNull(row().roundUpSettledAt)
        assertTrue(activated > settled)
        web(5)
        sync.synchronize()
        assertEquals(5 to activated, state())
    }

    @Test fun unMovilNuevoRecibeElDeLaCuenta() = case(true) {
        web(3)
        connect()
        assertEquals(3, row().roundUpMultiplier)
        assertNotNull(row().roundUpSettledAt)
    }

    @Test fun unValorNoValidoSeIgnora() = case(false) {
        stored(2)
        connect()
        for (value in listOf(4, -1, null)) {
            web(value, "Con $value")
            sync.synchronize()
            assertEquals("Con $value", row().name)
            assertEquals(2 to settled, state())
        }
    }

    @Test fun enOtraDivisaSeCompartePeroNoGeneraPendiente() = case(false) {
        stored(2, "USD")
        connect()
        assertEquals(2, cloud())
        assertEquals(0.0, read("cuentas_app", account).getDouble("redondeo_pendiente"), 0.0)
    }

    @Test fun alVolverAEntrarValeElActivadoEnLaCuenta() = case(false) {
        stored(2)
        connect()
        sync.signOut()
        assertFalse(settings.repository.settings.first().syncRoundUpShared)
        web(5)
        connect()
        assertEquals(5 to settled, state())
    }
}
