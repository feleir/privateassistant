package dev.privateassistant.casambi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class NetworkRepositoryTest {
    private val cloud = FakeCloud()
    private val store = InMemoryCasambiStore()
    private var now = System.currentTimeMillis()
    private val repo = NetworkRepository(cloud, store, CasambiConfig(deviceName = "Test"), nowMs = { now })

    @Test
    fun firstSetupDownloadsEverythingAndCachesIt() = runBlocking {
        val net = repo.setup(TEST_UUID, TEST_PASSWORD, forceOffline = false)

        assertEquals(TEST_NETWORK_ID, net.info.id)
        assertEquals("Home", net.info.name)
        assertEquals(3, net.info.revision)
        assertEquals(10, net.info.protocolVersion)
        assertEquals(1, net.info.grade)
        assertEquals(listOf(CasambiGroup(10, "Downstairs", listOf(5, 6))), net.info.groups)
        assertEquals(listOf(CasambiScene(12, "Evening")), net.info.scenes)

        // the unit whose fixture is unknown to the cloud is skipped
        assertEquals(listOf(5, 6), net.units.map { it.id })
        val kitchen = net.units[0]
        assertEquals("Kitchen", kitchen.name)
        assertEquals("aabbccddee05", kitchen.address)
        assertEquals("26.24", kitchen.firmwareVersion)
        assertEquals("26.24", net.units[1].firmwareVersion) // numeric in JSON
        assertEquals("TW Driver", kitchen.type.model)
        assertEquals("ACME", kitchen.type.manufacturer)
        assertEquals(2, kitchen.type.stateLength)
        assertEquals(listOf(UnitControlType.DIMMER, UnitControlType.TEMPERATURE, UnitControlType.UNKNOWN), kitchen.type.controls.map { it.type })
        assertEquals(2700, kitchen.minColorTemperature)
        assertEquals(6000, kitchen.maxColorTemperature)
        assertFalse(kitchen.online)

        // the key with the highest role is the session key
        assertTrue(net.hasKeyStore)
        assertEquals(7, net.bestKey()!!.id)
        assertEquals(TEST_SESSION_KEY.toHex(), net.bestKey()!!.key.toHex())
        assertNull(net.classicVisitorKey)

        // exactly the documented cloud calls
        assertEquals(1, cloud.count("GET", "/network/uuid/"))
        assertEquals(1, cloud.count("POST", "/session"))
        assertEquals(1, cloud.count("PUT", "/network/$TEST_NETWORK_ID/"))
        assertEquals(1, cloud.count("GET", "/fixture/100"))
        assertEquals(1, cloud.count("GET", "/fixture/200"))
        val login = cloud.requests.first { it.method == "POST" }.jsonBody!!
        assertTrue("\"deviceName\":\"Test\"" in login && "\"token\":\"\"" in login)
        val update = cloud.requests.first { it.method == "PUT" }.jsonBody!!
        assertTrue("\"revision\":0" in update && "\"formatVersion\":1" in update)

        assertTrue(repo.isCached(TEST_UUID))
    }

    @Test
    fun cachedNetworkLoadsWithoutAnyRequest() = runBlocking {
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        cloud.requests.clear()
        cloud.reachable = false

        val net = assertNotNull(repo.loadCached(TEST_UUID))
        assertEquals(listOf(5, 6), net.units.map { it.id })
        assertEquals(7, net.bestKey()!!.id)
        assertEquals(0, cloud.requests.size)
        // forceOffline behaves the same
        assertEquals("Home", repo.setup(TEST_UUID, "ignored", forceOffline = true).info.name)
        assertNull(repo.loadCached("ffffffffffff"))
        assertFailsWith<NetworkNotCachedException> { repo.setup("ffffffffffff", "x", forceOffline = true) }
        Unit
    }

    @Test
    fun secondSetupReusesSessionAndFixturesAndSendsRevision() = runBlocking {
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        cloud.requests.clear()

        val net = repo.setup(TEST_UUID, "password is not needed while the session is valid", false)
        assertEquals(3, net.info.revision)
        assertEquals(1, cloud.count("GET", "/network/uuid/"))
        assertEquals(0, cloud.count("POST", "/session"))
        assertEquals(0, cloud.count("GET", "/fixture/"))
        assertTrue("\"revision\":3" in cloud.requests.first { it.method == "PUT" }.jsonBody!!) // answered UPTODATE

        // a new revision in the cloud replaces the cache
        cloud.revision = 4
        assertEquals(4, repo.setup(TEST_UUID, TEST_PASSWORD, false).info.revision)
        assertEquals(4, repo.loadCached(TEST_UUID)!!.info.revision)
    }

    @Test
    fun expiredSessionLogsInAgain() = runBlocking {
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        now = cloud.sessionExpires + 1
        cloud.sessionExpires = now + 3_600_000
        cloud.requests.clear()
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        assertEquals(1, cloud.count("POST", "/session"))
    }

    @Test
    fun fixtureCacheExpires() = runBlocking {
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        cloud.sessionExpires = Long.MAX_VALUE / 2
        // failed lookups are retried after 7 days, successful ones after 28
        now += 8 * NetworkRepository.DAY_MS
        cloud.requests.clear()
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        assertEquals(0, cloud.count("GET", "/fixture/100"))
        assertEquals(1, cloud.count("GET", "/fixture/200"))
        now += 21 * NetworkRepository.DAY_MS
        cloud.requests.clear()
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        assertEquals(1, cloud.count("GET", "/fixture/100"))
        // offline, even expired fixture descriptions keep working
        now += 100 * NetworkRepository.DAY_MS
        assertEquals(listOf(5, 6), repo.loadCached(TEST_UUID)!!.units.map { it.id })
    }

    @Test
    fun wrongPassword() = runBlocking {
        val e = assertFailsWith<WrongPasswordException> { repo.setup(TEST_UUID, "nope", false) }
        assertEquals(401, e.status)
        assertFalse(repo.isCached(TEST_UUID))
        cloud.loginStatus = 500
        val other = assertFailsWith<CloudAuthenticationException> { repo.setup(TEST_UUID, TEST_PASSWORD, false) }
        assertFalse(other is WrongPasswordException)
        assertEquals(500, other.status)
    }

    @Test
    fun unknownNetwork() = runBlocking {
        cloud.known = false
        assertFailsWith<NetworkNotFoundException> { repo.setup(TEST_UUID, TEST_PASSWORD, false) }
        Unit
    }

    @Test
    fun unreachableCloudWithoutCache() = runBlocking {
        cloud.reachable = false
        assertFailsWith<CloudUnreachableException> { repo.setup(TEST_UUID, TEST_PASSWORD, false) }
        Unit
    }

    @Test
    fun unreachableCloudFallsBackToCache() = runBlocking {
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        cloud.reachable = false
        assertEquals("Home", repo.setup(TEST_UUID, TEST_PASSWORD, false).info.name)
        // ... also when the session expired in the meantime
        now = cloud.sessionExpires + 1
        assertEquals(listOf(5, 6), repo.setup(TEST_UUID, TEST_PASSWORD, false).units.map { it.id })
    }

    @Test
    fun failedUpdateUsesCacheOrFails() = runBlocking {
        cloud.updateStatus = 503
        assertFailsWith<NetworkUpdateException> { repo.setup(TEST_UUID, TEST_PASSWORD, false) }
        cloud.updateStatus = 200
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        cloud.updateStatus = 503
        assertEquals("Home", repo.setup(TEST_UUID, TEST_PASSWORD, false).info.name)

        // 400: one retry with app-like fields
        cloud.updateStatus = 400
        cloud.requests.clear()
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        val puts = cloud.requests.filter { it.method == "PUT" }
        assertEquals(2, puts.size)
        assertTrue("clientInfo" in puts[1].jsonBody!! && "clientInfo" !in puts[0].jsonBody!!)

        // 410 (password changed): the cache is dropped
        cloud.updateStatus = 410
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        assertFalse(repo.isCached(TEST_UUID))
    }

    @Test
    fun classicNetworkHasVisitorKeyInsteadOfKeyStore() = runBlocking {
        cloud.evolution = false
        val net = repo.setup(TEST_UUID, TEST_PASSWORD, false)
        assertFalse(net.hasKeyStore)
        assertNull(net.bestKey())
        assertEquals(TEST_VISITOR_KEY.toHex(), net.classicVisitorKey!!.toHex())
        assertNull(net.classicManagerKey)
        assertEquals(5, net.info.protocolVersion)
        assertEquals(24.9384, net.longitude)
        assertFalse(net.rawRgb) // grade 1
    }

    @Test
    fun invalidateRemovesTheNetwork() = runBlocking {
        repo.setup(TEST_UUID, TEST_PASSWORD, false)
        repo.invalidate(TEST_UUID)
        assertFalse(repo.isCached(TEST_UUID))
        assertNull(repo.loadCached(TEST_UUID))
    }
}
