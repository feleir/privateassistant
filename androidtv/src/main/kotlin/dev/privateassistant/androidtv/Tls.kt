package dev.privateassistant.androidtv

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * Always offers the one client certificate, whatever issuers the TV lists in its certificate
 * request (the default key manager would send no certificate when our self-signed issuer isn't
 * listed; OpenSSL, used by the reference, always sends the configured one).
 */
private class SingleCertKeyManager(
    private val certificate: X509Certificate,
    private val key: PrivateKey,
) : X509ExtendedKeyManager() {
    private val alias = "client"

    /** Set on the handshaking thread when the server asked for a client certificate and got ours. */
    val offered = ThreadLocal<Boolean>()

    private fun choose(keyTypes: Array<out String>?): String? =
        if (keyTypes == null || keyTypes.any { it.equals(key.algorithm, ignoreCase = true) }) {
            offered.set(true)
            alias
        } else {
            null
        }

    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = choose(keyType)
    override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = choose(keyType)
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        if (keyType == null || keyType.equals(key.algorithm, ignoreCase = true)) arrayOf(alias) else null
    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == this.alias) arrayOf(certificate) else null
    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) key else null
}

/**
 * The TV uses a self-signed certificate, so there is nothing to verify it against; like the
 * reference (`CERT_NONE`) every server certificate is accepted. The pairing secret binds the
 * TV's public key at pairing time, and the TV authenticates us by our client certificate.
 */
private object TrustAllManager : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * The server tore the connection down in the middle of the TLS handshake, after it asked for
 * our client certificate and we offered it. A server that rejects the certificate sends a TLS
 * alert and closes; depending on timing the client can hit the closed socket (broken pipe,
 * connection reset, end of stream) while still writing the rest of its handshake flight, before it gets to
 * read that alert. This is treated as a certificate rejection as well.
 */
internal class ClientCertificateRejectedException(cause: Throwable) :
    SSLException("Connection closed by the peer during the TLS handshake after the client certificate was offered", cause)

internal class TlsIdentity(val certificate: X509Certificate, key: PrivateKey) {
    private val keyManager = SingleCertKeyManager(certificate, key)

    val sslContext: SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(keyManager), arrayOf(TrustAllManager), SecureRandom())
    }

    /** Runs the handshake on the calling thread and classifies its failure. */
    fun handshake(ssl: SSLSocket) {
        keyManager.offered.set(false)
        try {
            ssl.startHandshake()
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (e: java.io.IOException) {
            val offered = keyManager.offered.get() == true
            if (offered && !hasCause<SocketTimeoutException>(e) && (hasCause<SocketException>(e) || hasCause<EOFException>(e))) {
                throw ClientCertificateRejectedException(e)
            }
            throw e
        } finally {
            keyManager.offered.remove()
        }
    }

    companion object {
        fun from(cert: ClientCertificate) =
            TlsIdentity(Pem.parseCertificate(cert.certificatePem), Pem.parsePrivateKey(cert.privateKeyPem))
    }
}

/** A TLS connection over a plain socket that can be torn down from any thread. */
internal class TlsConnection(private val plain: Socket, private val ssl: SSLSocket) {
    val input: InputStream = ssl.inputStream
    val output: OutputStream = ssl.outputStream

    val peerCertificate: X509Certificate
        get() = ssl.session.peerCertificates[0] as X509Certificate

    fun setReadTimeout(millis: Int) { ssl.soTimeout = millis }

    /**
     * Closes the underlying socket first: that reliably unblocks a thread blocked in read,
     * and never blocks itself (closing the SSLSocket can wait on its locks).
     */
    fun close() {
        runCatching { plain.close() }
        runCatching { ssl.close() }
    }

    companion object {
        /** Blocking. [plain] must be a fresh unconnected socket; close it to abort. */
        fun open(plain: Socket, identity: TlsIdentity, host: String, port: Int, timeoutMillis: Int): TlsConnection {
            try {
                plain.connect(InetSocketAddress(host, port), timeoutMillis)
                plain.tcpNoDelay = true
                plain.soTimeout = timeoutMillis
                val ssl = identity.sslContext.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                ssl.useClientMode = true
                identity.handshake(ssl)
                return TlsConnection(plain, ssl)
            } catch (e: Throwable) {
                runCatching { plain.close() }
                throw e
            }
        }
    }
}

/**
 * Whether an error looks like the TV refusing our client certificate. The reference treats
 * every `ssl.SSLError` that way; here TLS errors that merely wrap a socket level failure
 * (reset, timeout, end of stream) are excluded.
 */
internal fun isCertificateRejection(error: Throwable?): Boolean {
    if (error is ClientCertificateRejectedException) return true
    if (error !is SSLException) return false
    var cause: Throwable? = error.cause
    while (cause != null) {
        if (cause is SocketException || cause is SocketTimeoutException || cause is EOFException) return false
        cause = cause.cause
    }
    return true
}

private inline fun <reified T : Throwable> hasCause(error: Throwable): Boolean {
    var cause: Throwable? = error
    while (cause != null) {
        if (cause is T) return true
        cause = cause.cause
    }
    return false
}
