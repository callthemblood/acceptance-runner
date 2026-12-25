package dev.runner.env

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

fun interface ReadinessProbe {
    /** The HTTP status, 0 when something answers but not with HTTP, null when nothing answers. */
    suspend fun status(url: String): Int?
}

class HttpProbe : ReadinessProbe {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NORMAL).build()

    override suspend fun status(url: String): Int? = withContext(Dispatchers.IO) {
        val uri = URI(url)
        // Some servers listen on ::1 only, and the client tries just one address of localhost.
        ask(uri) ?: if (uri.host == "localhost") ask(URI(url.replaceFirst("//localhost", "//[::1]"))) else null
    }

    private fun ask(uri: URI): Int? = try {
        client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.discarding()).statusCode()
    } catch (_: ConnectException) {
        null
    } catch (_: HttpConnectTimeoutException) {
        null
    } catch (_: IOException) {
        0
    }
}
