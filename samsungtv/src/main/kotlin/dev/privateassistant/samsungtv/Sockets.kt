package dev.privateassistant.samsungtv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Runs blocking work on [socket] on [io]. Blocking reads cannot be interrupted, so when the caller is cancelled the
 * socket is closed, which makes them fail at once (as `AndroidTvRemote.blocking` does).
 */
internal suspend fun <T> blockingOn(socket: Socket, io: CoroutineDispatcher, block: () -> T): T = coroutineScope {
    val finished = AtomicBoolean(false)
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished.get()) runCatching { socket.close() }
        }
    }
    try {
        withContext(io) { block() }
    } finally {
        finished.set(true)
        watcher.cancel()
    }
}

/**
 * TLS over [plain] (already connected) to a TV with a self-signed certificate. As for the Android TV box
 * (androidtv `Tls.kt`), any certificate is accepted: the TV's is self-signed and changes with firmware, the address
 * is the household's own LAN, and what goes over it is a token and volume keys.
 */
internal fun tlsOver(plain: Socket, host: String, port: Int): Socket {
    val context = SSLContext.getInstance("TLS")
    context.init(null, arrayOf(TrustAll), SecureRandom())
    val tls = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
    tls.startHandshake()
    return tls
}

private object TrustAll : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
