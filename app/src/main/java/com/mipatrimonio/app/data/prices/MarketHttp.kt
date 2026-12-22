package com.mipatrimonio.app.data.prices

import java.io.IOException
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun interface MarketHttp {
    suspend fun get(url: String): String
}

class RestrictedMarketHttp(
    private val openConnection: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) : MarketHttp {
    override suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val uri = URI(url)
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
                val status = connection.responseCode
                if (status !in 200..299) throw IOException("La fuente respondió $status")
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
        private val HOSTS = setOf("query1.finance.yahoo.com", "lt.morningstar.com", "api.coingecko.com")
        private const val MAX_BYTES = 2_000_000
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    }
}
