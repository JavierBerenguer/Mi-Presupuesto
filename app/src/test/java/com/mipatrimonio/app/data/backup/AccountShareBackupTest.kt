package com.mipatrimonio.app.data.backup

import com.mipatrimonio.app.data.db.AccountEntity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AccountShareBackupTest {
    @Test fun `copia conserva porcentaje y copia antigua usa cien por cien`() {
        val source = BackupData(1, "test", emptyMap(), accounts = listOf(account(3_333)))
        val json = BackupJson()
        assertEquals(3_333, json.decode(json.encode(source)).accounts.single().shareBasisPoints)

        val legacyRoot = JSONObject(json.encode(source).toString(Charsets.UTF_8)).put("dbVersion", 25)
        legacyRoot.getJSONObject("tables").getJSONArray("account").getJSONObject(0).remove("shareBasisPoints")
        assertEquals(10_000, json.decode(legacyRoot.toString().toByteArray()).accounts.single().shareBasisPoints)
    }

    @Test fun `rechaza porcentaje fuera de rango`() {
        val invalid = BackupData(1, "test", emptyMap(), accounts = listOf(account(10_001)))
        assertThrows(BackupException.InvalidData::class.java) { BackupValidator.validate(invalid) }
    }

    private fun account(share: Int) = AccountEntity(
        id = "a", name = "Cuenta", type = "CORRIENTE", currency = "EUR",
        initialBalanceMinor = 100, archived = false, createdAt = 1, updatedAt = 1,
        shareBasisPoints = share,
    )
}
