package com.mipatrimonio.app.data.prices

import java.io.IOException
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun interface MarketHttp {
    suspend fun get(url: String): String

    /** Con la clave del proveedor, que solo puede viajar a su dominio. */
    suspend fun get(url: String, provider: DataProvider, secret: ProviderSecret?): String = get(url)
}

class MarketHttpException(val status: Int) : IOException("La fuente respondió $status")

class RestrictedMarketHttp(
    private val openConnection: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) : MarketHttp {
    override suspend fun get(url: String): String = fetch(URI(url), emptyMap())

    override suspend fun get(url: String, provider: DataProvider, secret: ProviderSecret?): String {
        val uri = URI(url)
        require(uri.host == provider.host) { "Destino de precios no permitido" }
        if (secret == null) return fetch(uri, emptyMap())
        require(provider.key != ProviderKey.NONE) { "El proveedor no usa clave" }
        try {
            if (provider == DataProvider.COINGECKO) return fetch(uri, mapOf(provider.keyField to secret.value))
            val value = URLEncoder.encode(secret.value, "UTF-8")
            return fetch(URI("$url&${provider.keyField}=$value"), emptyMap())
        } catch (error: MarketHttpException) {
            throw error
        } catch (_: IOException) {
            // Los mensajes de la conexión pueden llevar la dirección completa, con la clave.
            throw IOException("La fuente no ha respondido")
        }
    }

    private suspend fun fetch(uri: URI, headers: Map<String, String>): String = withContext(Dispatchers.IO) {
        require(uri.scheme == "https" && uri.host in HOSTS && uri.userInfo == null && uri.port == -1) {
            "Destino de precios no permitido"
        }
        val connection = openConnection(uri)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { runCatching { connection.disconnect() } }
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                headers.forEach(connection::setRequestProperty)
                val status = connection.responseCode
                if (status !in 200..299) throw MarketHttpException(status)
                val body = connection.inputStream.use { stream ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > MAX_BYTES) throw IOException("Respuesta de precios demasiado grande")
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
                continuation.resume(body)
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWithException(error)
            } finally {
                connection.disconnect()
            }
        }
    }

    companion object {
        private val HOSTS = DataProvider.entries.mapTo(mutableSetOf()) { it.host }
        private const val MAX_BYTES = 2_000_000
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    }
}
