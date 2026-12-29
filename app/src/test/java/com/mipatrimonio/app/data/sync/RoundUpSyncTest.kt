package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** El redondeo de la tarjeta se elige igual en el móvil y en la web; lo pendiente lo calcula solo el móvil. */
internal class RoundUpSyncTest : PortfolioSyncTest() {
    private val settled = 5L
    private val now = 1767355200000L

    private suspend fun local(multiplier: Int, id: String = account, currency: String = "EUR") {
        LedgerRepository(db) { settled }.saveAccount(
            Account(id, "Tarjeta", AccountType.CORRIENTE, currency, 0, false, 1, roundUpMultiplier = multiplier),
        )
    }

    private suspend fun row() = requireNotNull(db.accountDao().getById(account))
    private fun cloud() = read("cuentas_app", account).getInt("multiplicador_redondeo")

    /** Lo que hace la web: cambia la cuenta sin tocar lo que no conoce. */
    private fun web(multiplier: Any?, name: String = "Tarjeta") {
        seed("cuentas_app", """{"id":"$account","perfil_id":"p","nombre":"$name","tipo":"corriente","moneda":"EUR",
            "liquidez":true,"uso_app":true,"archivada":false,"multiplicador_redondeo":$multiplier}""")
    }

    private fun both(action: suspend () -> Unit) {
        runBlocking { action() }
        db.close()
        db = database()
        server = FakeSupabase().apply { checkPortfolioKeys = true }
        runBlocking { settings.edit { clear() } }
        encrypted()
        runBlocking { action() }
    }

    @Test fun elCeroQueYaGuardabaLaNubeNoApagaElDelMovil() = both {
        profile()
        web(0)
        local(2)
        connect()
        assertEquals(2, row().roundUpMultiplier)
        assertEquals(settled, row().roundUpSettledAt)
        assertEquals(2, cloud())
        // Desde ahí manda lo último que se cambie, también para apagarlo.
        web(0)
        sync.synchronize()
        assertEquals(0, row().roundUpMultiplier)
        assertEquals(settled, row().roundUpSettledAt)
    }

    @Test fun alActualizarRecibeElDeUnaCuentaQueYaTenia() = both {
        profile()
        web(3)
        connect()
        sync.synchronize()
        // Como la dejaba la versión anterior: la cuenta recibida y sin leer su redondeo.
        db.accountDao().upsert(row().copy(name = "Cambiada aquí", roundUpMultiplier = 0, roundUpSettledAt = null))
        settings.repository.setSyncRoundUpShared(false)
        sync.synchronize()
        assertEquals(3, row().roundUpMultiplier)
        assertEquals("Cambiada aquí", row().name)
        assertEquals(3, cloud())
    }

    @Test fun activarloEnLaWebNoSumaPagosAnteriores() = both {
        profile()
        local(0)
        connect()
        web(2)
        sync.synchronize()
        assertEquals(listOf<Any?>(2, now), listOf(row().roundUpMultiplier, row().roundUpSettledAt))
        web(5)
        db.accountDao().upsert(row().copy(roundUpSettledAt = settled))
        sync.synchronize()
        assertEquals(listOf<Any?>(5, settled), listOf(row().roundUpMultiplier, row().roundUpSettledAt))
    }

    @Test fun unCambioSinEnviarDelMovilManda() = both {
        profile()
        local(1)
        connect()
        local(10)
        sync.publishAccounts()
        web(2)
        sync.synchronize()
        assertEquals(10, row().roundUpMultiplier)
        assertEquals(10, cloud())
    }

    @Test fun unValorNoValidoSeIgnora() = both {
        profile()
        local(2)
        connect()
        for (value in listOf(4, -1, null)) {
            web(value, "Con $value")
            sync.synchronize()
            assertEquals("Con $value", row().name)
            assertEquals(2, row().roundUpMultiplier)
        }
    }

    @Test fun alVolverAEntrarSigueElDeLaCuenta() = both {
        profile()
        local(2)
        connect()
        sync.signOut()
        assertFalse(settings.repository.settings.first().syncRoundUpShared)
        web(5)
        // Cerrar sesión retira la autorización de este móvil.
        vault = device()
        sync = repository(db, settings, vault)
        connect()
        assertEquals(5, row().roundUpMultiplier)
        assertEquals(settled, row().roundUpSettledAt)
    }
}
