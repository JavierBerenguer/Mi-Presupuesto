package com.mipatrimonio.app.data.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.spec.MGF1ParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

internal fun digestText(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

internal interface DeviceVault {
    val record: TextStore
    val retry: TextStore
    fun seen(owner: String): Boolean
    fun mark(owner: String)
    fun unmark(owner: String)
    fun generate(): ByteArray
    fun unwrap(envelope: String): String
    fun clear()
}

internal class AndroidDeviceVault(private val directory: File) : DeviceVault {
    override val record = EncryptedFile(directory.resolve("cloud_device.bin"))
    override val retry = EncryptedFile(directory.resolve("cloud_retry.bin"))
    private val alias = "mi_patrimonio_cloud_device"
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    // La marca sobrevive al cierre de sesión y a la pérdida de la clave del almacén.
    private fun marker(owner: String) = directory.resolve("encrypted_${digestText(owner)}")
    override fun seen(owner: String) = marker(owner).exists()
    override fun mark(owner: String) { marker(owner).createNewFile() }
    override fun unmark(owner: String) { marker(owner).delete() }

    override fun generate(): ByteArray {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
        generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(3072)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .build())
        return generator.generateKeyPair().public.encoded
    }

    override fun unwrap(envelope: String): String {
        require(envelope.startsWith("v1."))
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        cipher.init(Cipher.DECRYPT_MODE, keys().getKey(alias, null),
            OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
        return cipher.doFinal(Base64.getDecoder().decode(envelope.substring(3))).toString(Charsets.US_ASCII)
    }

    override fun clear() {
        record.clear()
        retry.clear()
        keys().deleteEntry(alias)
    }
}
