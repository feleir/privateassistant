package dev.privateassistant.androidtv

import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import java.io.File
import java.nio.file.Files
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Certificates are slow to generate; share them between tests. */
object TestCerts {
    val client: ClientCertificate by lazy { CertificateGenerator.generate("unit test client") }
    val server: ClientCertificate by lazy { CertificateGenerator.generate("atvremote/dev/prod/Fake TV/AA:BB:CC:DD:EE:FF") }
}

class CertificateAndKeysTest {
    @Test
    fun generatedCertificateMatchesTheReference() {
        val pem = TestCerts.client
        assertTrue(pem.certificatePem.startsWith("-----BEGIN CERTIFICATE-----"))
        assertTrue(pem.privateKeyPem.startsWith("-----BEGIN RSA PRIVATE KEY-----"), "traditional OpenSSL key format")
        val cert = Pem.parseCertificate(pem.certificatePem)
        val key = Pem.parsePrivateKey(pem.privateKeyPem)
        assertEquals("CN=unit test client", cert.subjectX500Principal.name)
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertEquals(1000, cert.serialNumber.toInt())
        val pub = cert.publicKey as RSAPublicKey
        assertEquals(2048, pub.modulus.bitLength())
        assertEquals(65537, pub.publicExponent.toInt())
        assertEquals("SHA256withRSA", cert.sigAlgName.replace("WITH", "with"))
        assertEquals(0, cert.basicConstraints, "CA with path length 0")
        assertEquals(listOf(listOf(2, "unit test client")), cert.subjectAlternativeNames.map { it.toList() })
        assertTrue(cert.criticalExtensionOIDs.isNullOrEmpty())
        cert.checkValidity()
        val days = (cert.notAfter.time - cert.notBefore.time) / 86_400_000
        assertEquals(3650, days)
        cert.verify(cert.publicKey) // self-signed
        // The private key belongs to the certificate.
        val data = "hello".toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(data) }.sign()
        assertTrue(Signature.getInstance("SHA256withRSA").apply { initVerify(cert); update(data) }.verify(sig))
    }

    @Test
    fun pkcs8KeysAreAcceptedToo() {
        val key = Pem.parsePrivateKey(TestCerts.client.privateKeyPem)
        val b64 = java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(key.encoded)
        val pkcs8 = "-----BEGIN PRIVATE KEY-----\n$b64\n-----END PRIVATE KEY-----\n"
        assertEquals(key, Pem.parsePrivateKey(pkcs8))
    }

    @Test
    fun inMemoryStore() {
        val store = InMemoryCertificateStore()
        assertNull(store.load())
        store.save(TestCerts.client)
        assertEquals(TestCerts.client, store.load())
    }

    @Test
    fun fileStoreRoundTrip() {
        val dir = Files.createTempDirectory("atv-certs").toFile()
        try {
            val store = FileCertificateStore(File(dir, "nested/dir"))
            assertNull(store.load())
            store.save(TestCerts.client)
            assertEquals(TestCerts.client, FileCertificateStore(File(dir, "nested/dir")).load())
            assertEquals(TestCerts.client.certificatePem, File(dir, "nested/dir/cert.pem").readText())
            assertEquals(setOf("cert.pem", "key.pem"), File(dir, "nested/dir").list()!!.toSet())
            store.save(TestCerts.server) // overwrite
            assertEquals(TestCerts.server, store.load())
            File(dir, "nested/dir/key.pem").delete()
            assertNull(store.load(), "both files are needed")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parseNameAndMacFromCertificateSubjects() {
        // NVIDIA SHIELD style: everything in the common name.
        assertEquals(TvIdentity("Fake TV", "AA:BB:CC:DD:EE:FF"), parseNameAndMac(Pem.parseCertificate(TestCerts.server.certificatePem)))
        // Nexus Player style: name in dnQualifier.
        val nexus = CertificateGenerator.generate(
            X500NameBuilder(BCStyle.INSTANCE)
                .addRDN(BCStyle.DN_QUALIFIER, "fugu/fugu/Nexus Player")
                .addRDN(BCStyle.CN, "atvremote/11:22:33:44:55:66")
                .build(),
            "nexus", keySize = 1024,
        )
        assertEquals(TvIdentity("Nexus Player", "11:22:33:44:55:66"), parseNameAndMac(Pem.parseCertificate(nexus.certificatePem)))
        // Unexpected subject without separators.
        assertEquals(
            TvIdentity("unit test client", "unit test client"),
            parseNameAndMac(Pem.parseCertificate(TestCerts.client.certificatePem)),
        )
    }

    @Test
    fun keyCodesHaveTheProtoValues() {
        val expected = mapOf(
            KeyCode.HOME to 3, KeyCode.BACK to 4, KeyCode.DIGIT_0 to 7, KeyCode.DIGIT_9 to 16,
            KeyCode.DPAD_UP to 19, KeyCode.DPAD_DOWN to 20, KeyCode.DPAD_LEFT to 21, KeyCode.DPAD_RIGHT to 22,
            KeyCode.DPAD_CENTER to 23, KeyCode.VOLUME_UP to 24, KeyCode.VOLUME_DOWN to 25, KeyCode.POWER to 26,
            KeyCode.ENTER to 66, KeyCode.DEL to 67, KeyCode.MENU to 82, KeyCode.SEARCH to 84,
            KeyCode.MEDIA_PLAY_PAUSE to 85, KeyCode.MEDIA_STOP to 86, KeyCode.MEDIA_NEXT to 87,
            KeyCode.MEDIA_PREVIOUS to 88, KeyCode.MEDIA_REWIND to 89, KeyCode.MEDIA_FAST_FORWARD to 90,
            KeyCode.MUTE to 91, KeyCode.MEDIA_PLAY to 126, KeyCode.MEDIA_PAUSE to 127, KeyCode.VOLUME_MUTE to 164,
            KeyCode.INFO to 165, KeyCode.CHANNEL_UP to 166, KeyCode.CHANNEL_DOWN to 167, KeyCode.GUIDE to 172,
            KeyCode.SETTINGS to 176, KeyCode.TV_POWER to 177, KeyCode.TV_INPUT to 178, KeyCode.MODE_3D to 206,
            KeyCode.ASSIST to 219, KeyCode.SLEEP to 223, KeyCode.WAKEUP to 224, KeyCode.DIGIT_11 to 227,
            KeyCode.SOFT_SLEEP to 276, KeyCode.DEMO_APP_4 to 304,
        )
        for ((key, code) in expected) assertEquals(code, key.code, key.name)
        // The enum mirrors the proto: 305 consecutive values 0..304.
        assertEquals(305, KeyCode.entries.size)
        assertEquals((0..304).toList(), KeyCode.entries.map { it.code })
        assertEquals(KeyDirection.entries.map { it.code }, listOf(1, 2, 3))
    }

    @Test
    fun keyCodeLookups() {
        assertEquals(KeyCode.POWER, KeyCode.fromName("KEYCODE_POWER"))
        assertEquals(KeyCode.POWER, KeyCode.fromName("power"))
        assertEquals(KeyCode.DPAD_UP, KeyCode.fromName("dpad_up"))
        assertEquals(KeyCode.DIGIT_5, KeyCode.fromName("5"))
        assertEquals(KeyCode.DIGIT_5, KeyCode.fromName("DIGIT_5"))
        assertEquals(KeyCode.MODE_3D, KeyCode.fromName("KEYCODE_3D_MODE"))
        assertNull(KeyCode.fromName("NOT_A_KEY"))
        assertEquals("KEYCODE_0", KeyCode.DIGIT_0.protoName)
        assertEquals("KEYCODE_3D_MODE", KeyCode.MODE_3D.protoName)
        assertEquals("KEYCODE_DPAD_CENTER", KeyCode.DPAD_CENTER.protoName)
        assertEquals(KeyCode.DIGIT_7, KeyCode.digit(7))
        assertEquals(KeyCode.WAKEUP, KeyCode.fromCode(224))
        assertNull(KeyCode.fromCode(9999))
        assertEquals(KeyCode.entries.size, KeyCode.entries.map { it.protoName }.toSet().size)
    }

    @Test
    fun appLinksAreNormalizedLikeTheReference() {
        // test_send_launch_app_command_prefixes_only_app_ids
        assertEquals("market://launch?id=com.netflix.ninja", AppLinks.normalize("com.netflix.ninja"))
        assertEquals("https://www.netflix.com/title", AppLinks.normalize("https://www.netflix.com/title"))
        assertEquals("market://launch?id=com.x", AppLinks.normalize("market://launch?id=com.x"))
        assertEquals("plex://", AppLinks.normalize("plex://"))
        assertEquals(AppLinks.DISNEY_PLUS, AppLinks.byName("disney+"))
        assertEquals(AppLinks.PRIME_VIDEO, AppLinks.byName("Prime video"))
        assertEquals(AppLinks.YOUTUBE, AppLinks.byPackage("com.google.android.youtube.tv"))
        assertNull(AppLinks.byName("teletext"))
        assertEquals(7, AppLinks.all.size)
        for (app in AppLinks.all) {
            assertEquals(app.link, AppLinks.normalize(app.link), "${app.name} link must have a scheme")
            assertFalse(app.packageName.contains(":"))
            assertNotEquals("", app.name)
        }
        assertEquals("market://launch?id=org.xbmc.kodi", AppLinks.KODI.marketLink)
    }
}
