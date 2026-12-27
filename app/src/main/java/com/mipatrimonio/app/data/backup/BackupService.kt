package com.mipatrimonio.app.data.backup

import com.mipatrimonio.app.data.sync.CloudBackupDamagedException
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BackupService(
    private val repository: BackupRepository,
    private val crypto: BackupCrypto = BackupCrypto(),
    private val json: BackupJson = BackupJson(),
    private val afterRestore: suspend () -> Unit = {},
) {
    internal suspend fun createCloud(key: ByteArray): Pair<ByteArray, BackupSummary> {
        val data = repository.export()
        val bytes = withContext(Dispatchers.Default) {
            val clear = json.encode(data)
            try {
                CloudBackupContainer.encrypt(clear, key)
            } finally {
                clear.fill(0)
            }
        }
        return bytes to BackupSummary(data.createdAt, data.visibleCounts(), data.counts())
    }

    internal suspend fun inspectCloud(bytes: ByteArray, key: ByteArray): BackupData = withContext(Dispatchers.Default) {
        val clear = CloudBackupContainer.decrypt(bytes, key)
        try {
            json.decode(clear).also { BackupValidator.validate(it) }
        } finally {
            clear.fill(0)
        }
    }

    suspend fun create(password: CharArray): Pair<ByteArray, BackupSummary> {
        val data = repository.export()
        val bytes = withContext(Dispatchers.Default) {
            val encoded = json.encode(data)
            try {
                crypto.encrypt(encoded, password)
            } finally {
                encoded.fill(0)
                password.fill('\u0000')
            }
        }
        return bytes to BackupSummary(data.createdAt, data.visibleCounts(), data.counts())
    }

    suspend fun inspect(bytes: ByteArray, password: CharArray): BackupData = withContext(Dispatchers.Default) {
        val data = try {
            val clear = crypto.decrypt(bytes, password)
            try {
                json.decode(clear)
            } finally {
                clear.fill(0)
            }
        } finally {
            password.fill('\u0000')
        }
        BackupValidator.validate(data)
        data
    }

    suspend fun verify(bytes: ByteArray, password: CharArray, expected: BackupSummary): BackupSummary {
        val data = inspect(bytes, password)
        val actual = BackupSummary(data.createdAt, data.visibleCounts(), data.counts())
        if (actual != expected) throw BackupException.InvalidData("La copia escrita no coincide con los datos exportados")
        return actual
    }

    suspend fun restore(data: BackupData) {
        repository.restore(data)
        afterRestore()
    }
}

internal object CloudBackupContainer {
    private val header = "mipatrimonio|v1|copia".toByteArray()
    private const val IV_SIZE = 12

    fun matches(bytes: ByteArray): Boolean =
        bytes.size >= header.size && bytes.copyOfRange(0, header.size).contentEquals(header)

    fun usesPassword(bytes: ByteArray): Boolean = BackupCrypto.MAGIC.let { magic ->
        bytes.size >= magic.size && bytes.copyOfRange(0, magic.size).contentEquals(magic)
    }

    fun encrypt(clear: ByteArray, key: ByteArray): ByteArray {
        require(key.size == 32)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        check(cipher.iv.size == IV_SIZE)
        cipher.updateAAD(header)
        val compressed = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { it.write(clear) }
            out.toByteArray()
        }
        return try {
            header + cipher.iv + cipher.doFinal(compressed)
        } finally {
            compressed.fill(0)
        }
    }

    fun decrypt(bytes: ByteArray, key: ByteArray): ByteArray {
        val start = header.size + IV_SIZE
        if (key.size != 32 || !matches(bytes) || bytes.size < start + 16) throw CloudBackupDamagedException()
        val compressed = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, header.size, IV_SIZE))
            cipher.updateAAD(header)
            cipher.doFinal(bytes, start, bytes.size - start)
        } catch (_: GeneralSecurityException) {
            throw CloudBackupDamagedException()
        }
        return try {
            GZIPInputStream(compressed.inputStream()).use { it.readBytes() }
        } catch (_: java.io.IOException) {
            throw CloudBackupDamagedException()
        } finally {
            compressed.fill(0)
        }
    }
}
