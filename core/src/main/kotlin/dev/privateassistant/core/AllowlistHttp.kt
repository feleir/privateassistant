package dev.privateassistant.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

fun interface HttpFetcher {
    /** @throws IOException on any failure, including a host that is not allowed; [HttpStatusException] for an answer other than 200. */
    suspend fun get(url: String): String
}

/**
 * A GET with request headers, through the same allowlist: for a service that takes its key in a header
 * (`X-API-Key`, Watchmode), so the key is never part of a URL that could be logged.
 */
fun interface HeaderHttp {
    /** As [HttpFetcher.get]; [headers] are added to the request and never logged. */
    suspend fun get(url: String, headers: Map<String, String>): String
}

/** A server answered [status] instead of 200, for example 429 when it asks the client to slow down. */
class HttpStatusException(val status: Int, host: String) : IOException("HTTP $status from $host")

/**
 * The only door to the internet for information lookups. Requests to hosts outside
 * [allowedHosts] are refused before any connection is made.
 *
 * [userAgent] names the app, never a person; [timeoutMillis] bounds the connect and each read. A caller that is
 * cancelled (a lookup's overall time limit) closes the connection at once instead of waiting for those timeouts.
 */
class AllowlistHttp(
    private val allowedHosts: () -> Set<String>,
    private val userAgent: String = "privateassistant",
    private val timeoutMillis: Int = 8000,
) : HttpFetcher, HeaderHttp {
    override suspend fun get(url: String): String = get(url, emptyMap())

    override suspend fun get(url: String, headers: Map<String, String>): String {
        val uri = URI(url)
        val host = uri.host?.lowercase() ?: throw IOException("Bad URL")
        if (uri.scheme != "https") throw IOException("Only https is allowed")
        if (host !in allowedHosts()) throw IOException("$host is not on the allowlist")
        // Opening the connection object does not connect yet.
        val conn = uri.toURL().openConnection() as HttpURLConnection
        return coroutineScope {
            // A blocking read does not notice cancellation; closing the connection from here ends it.
            val stopper = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    conn.disconnect()
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    conn.connectTimeout = timeoutMillis
                    conn.readTimeout = timeoutMillis
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("User-Agent", userAgent)
                    for ((name, value) in headers) conn.setRequestProperty(name, value)
                    if (conn.responseCode != 200) throw HttpStatusException(conn.responseCode, host)
                    conn.inputStream.bufferedReader().use { it.readText() }
                }
            } finally {
                stopper.cancel()
            }
        }
    }

    companion object {
        val WEATHER_HOSTS = setOf("api.open-meteo.com", "geocoding-api.open-meteo.com")
        fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()
    }
}
