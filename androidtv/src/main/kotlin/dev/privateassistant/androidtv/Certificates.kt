package dev.privateassistant.androidtv

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringReader
import java.io.StringWriter
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date

/**
 * The client identity the TV pairs with: a self-signed X.509 certificate and its RSA private
 * key, both PEM encoded. The TV remembers the certificate, so it has to be persisted; when it
 * is lost or replaced the TV must be paired again.
 */
data class ClientCertificate(val certificatePem: String, val privateKeyPem: String) {
    override fun toString() = "ClientCertificate(${certificatePem.length} chars, key hidden)"
}

/**
 * Persistence of the client certificate. Both functions are called on the IO dispatcher of
 * [AndroidTvRemote] and may block.
 */
interface CertificateStore {
    /** Returns the stored certificate, or null when there is none yet. */
    fun load(): ClientCertificate?

    fun save(certificate: ClientCertificate)
}

/** Keeps the certificate in memory only. For tests, or when the app persists it itself. */
class InMemoryCertificateStore(@Volatile private var certificate: ClientCertificate? = null) : CertificateStore {
    override fun load(): ClientCertificate? = certificate
    override fun save(certificate: ClientCertificate) { this.certificate = certificate }
}

/**
 * Stores the certificate and key as two PEM files, like the reference does. Put them in
 * app-private storage (e.g. a directory under `Context.filesDir`): the key is not encrypted.
 */
class FileCertificateStore(private val certFile: File, private val keyFile: File) : CertificateStore {
    /** Uses `cert.pem` and `key.pem` in [directory]. */
    constructor(directory: File) : this(File(directory, "cert.pem"), File(directory, "key.pem"))

    override fun load(): ClientCertificate? {
        if (!certFile.isFile || !keyFile.isFile) return null
        return ClientCertificate(certFile.readText(Charsets.UTF_8), keyFile.readText(Charsets.UTF_8))
    }

    override fun save(certificate: ClientCertificate) {
        certFile.absoluteFile.parentFile?.mkdirs()
        keyFile.absoluteFile.parentFile?.mkdirs()
        writeAtomically(keyFile, certificate.privateKeyPem)
        writeAtomically(certFile, certificate.certificatePem)
    }

    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.absoluteFile.parentFile, target.name + ".tmp")
        // Flushed to the disk before the rename, so a power cut leaves the old or the new file, never an empty one.
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

object CertificateGenerator {
    /**
     * Generates a self-signed certificate like the reference's `generate_selfsigned_cert`:
     * RSA 2048 with exponent 65537, subject = issuer = `CN=<name>`, serial number 1000, valid
     * for 10 years, SHA-256 with RSA, non-critical BasicConstraints(CA, pathlen 0) and a DNS
     * subject alternative name. The key is written as a traditional `RSA PRIVATE KEY` PEM.
     */
    fun generate(name: String, keySize: Int = 2048): ClientCertificate =
        generate(X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, name).build(), name, keySize)

    internal fun generate(subject: X500Name, name: String, keySize: Int = 2048): ClientCertificate {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(keySize) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(1000),
            Date(now),
            Date(now + 10L * 365 * 24 * 3600 * 1000),
            subject,
            keyPair.public,
        )
        builder.addExtension(Extension.basicConstraints, false, BasicConstraints(0))
        builder.addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.dNSName, name)))
        // No explicit provider: the platform's default providers are used (on Android the
        // bundled "BC" provider name refers to a cut-down platform copy).
        val holder = builder.build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private))
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        return ClientCertificate(toPem(cert), toPem(keyPair.private))
    }

    private fun toPem(obj: Any): String {
        val sw = StringWriter()
        JcaPEMWriter(sw).use { it.writeObject(obj) }
        return sw.toString()
    }
}

internal object Pem {
    fun parseCertificate(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII))) as X509Certificate

    /** Accepts `RSA PRIVATE KEY` (PKCS#1, what the reference writes) and `PRIVATE KEY` (PKCS#8). */
    fun parsePrivateKey(pem: String): PrivateKey {
        val obj = PEMParser(StringReader(pem)).use { it.readObject() }
        val converter = JcaPEMKeyConverter()
        return when (obj) {
            is PEMKeyPair -> converter.getPrivateKey(obj.privateKeyInfo)
            is PrivateKeyInfo -> converter.getPrivateKey(obj)
            else -> throw IllegalArgumentException("Unsupported private key PEM")
        }
    }
}

/**
 * Extracts the name and MAC address from the subject of an Android TV certificate.
 *
 * NVIDIA SHIELD example: `CN=atvremote/darcy/darcy/SHIELD Android TV/XX:XX:XX:XX:XX:XX`.
 * Nexus Player example: `dnQualifier=fugu/fugu/Nexus Player/CN=atvremote/XX:XX:XX:XX:XX:XX`.
 */
fun parseNameAndMac(serverCertificate: X509Certificate): TvIdentity {
    val subject = X500Name.getInstance(serverCertificate.subjectX500Principal.encoded)
    fun first(oid: org.bouncycastle.asn1.ASN1ObjectIdentifier): String =
        subject.getRDNs(oid).firstOrNull()?.first?.value?.let { IETFUtils.valueToString(it) } ?: ""
    val commonName = first(BCStyle.CN)
    val dnQualifier = first(BCStyle.DN_QUALIFIER)
    val cnParts = commonName.split("/")
    val name = when {
        dnQualifier.isNotEmpty() -> dnQualifier.split("/").last()
        cnParts.size > 1 -> cnParts[cnParts.size - 2]
        else -> commonName
    }
    return TvIdentity(name, cnParts.last())
}
