package dev.privateassistant.casambi

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Casambi's cloud, where a network's keys and layout come from; the app's privacy page names it. */
object CasambiCloud {
    const val HOST = "api.casambi.com"
}

/** A session key of an Evolution network (`keyStore.keys[]` of the cloud profile). */
internal class NetworkKey(val id: Int, val type: Int, val role: Int, val name: String, val key: ByteArray)

internal class CloudSession(val session: String, val network: String, val manager: Boolean, val keyId: Int, val expires: Long) {
    fun expired(now: Long) = now > expires
}

/** Everything the BLE side needs to know about a network, parsed from the (cached) cloud profile. */
internal class LoadedNetwork(
    val info: CasambiNetworkInfo,
    val units: List<CasambiUnit>,
    val keys: List<NetworkKey>,
    val hasKeyStore: Boolean,
    val classicVisitorKey: ByteArray?,
    val classicManagerKey: ByteArray?,
    val cloudSessionIsManager: Boolean,
    val latitude: Double?,
    val longitude: Double?,
) {
    /** The key with the highest role (first one wins on ties), as `KeyStore.getKey()`. */
    fun bestKey(): NetworkKey? {
        var best: NetworkKey? = null
        for (k in keys) if (best == null || best.role < k.role) best = k
        return best
    }

    /** RGB controls are raw R/G/B instead of hue/saturation on Classic grade-0 networks. */
    val rawRgb: Boolean get() = info.protocolVersion < 10 && info.grade == 0
}

/**
 * Port of the reference's `Network`: cloud lookup, login, profile download and all caching.
 * Nothing here touches Bluetooth.
 */
internal class NetworkRepository(
    private val http: CasambiHttp,
    private val store: CasambiStore,
    private val config: CasambiConfig,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun key(uuid: String, name: String) = "casambi/$uuid/$name"
    private fun typeKey(id: Int) = "casambi/types/$id"

    fun invalidate(uuid: String) {
        store.remove(key(uuid, KEY_NETWORK_ID))
        store.remove(key(uuid, KEY_SESSION))
        store.remove(key(uuid, KEY_NETWORK))
    }

    fun isCached(uuid: String): Boolean =
        store.get(key(uuid, KEY_NETWORK_ID)) != null && store.get(key(uuid, KEY_NETWORK)) != null

    /** Purely offline load. `null` if the network was never set up. */
    suspend fun loadCached(uuid: String): LoadedNetwork? {
        val id = store.get(key(uuid, KEY_NETWORK_ID)) ?: return null
        val cached = store.get(key(uuid, KEY_NETWORK))?.let(::parseObject) ?: return null
        return parseNetwork(uuid, id, cached, offline = true)
    }

    /** Online-first load, see [CasambiClient.setup] for the exact behaviour. */
    suspend fun setup(uuid: String, password: String, forceOffline: Boolean): LoadedNetwork {
        var offline = forceOffline
        var unreachable: IOException? = null

        // --- network id ---
        var id = store.get(key(uuid, KEY_NETWORK_ID))
        if (offline) {
            if (id == null) throw NetworkNotCachedException("Network isn't cached.")
        } else {
            try {
                val res = http.execute(CasambiHttpRequest("GET", "$API/network/uuid/$uuid"))
                if (res.status == 404) {
                    throw NetworkNotFoundException("API failed to find network. Is your network configured correctly?")
                }
                if (res.status != 200) {
                    throw NetworkNotFoundException("Getting network id returned unexpected status ${res.status}")
                }
                val newId = parseObject(res.body)?.string("id")
                    ?: throw NetworkNotFoundException("Network id missing in API response.")
                if (newId != id) {
                    store.put(key(uuid, KEY_NETWORK_ID), newId)
                    id = newId
                }
            } catch (e: IOException) {
                if (id == null) throw CloudUnreachableException("Could not reach the Casambi cloud and the network isn't cached.", e)
                unreachable = e
                offline = true
            }
        }
        // Every way through the block above without an id has thrown.
        val networkId = checkNotNull(id)

        // --- session ---
        var session = loadSession(uuid)
        if (!offline && (session == null || session.expired(nowMs()))) {
            try {
                val body = buildJsonObject {
                    put("token", TOKEN)
                    put("password", password)
                    put("deviceName", config.deviceName)
                }.toString()
                val res = http.execute(CasambiHttpRequest("POST", "$API/network/$networkId/session", jsonBody = body))
                if (res.status == 200) {
                    val o = parseObject(res.body) ?: throw CloudAuthenticationException(200, "Login returned no session.")
                    session = CloudSession(
                        session = o.string("session") ?: throw CloudAuthenticationException(200, "Login returned no session."),
                        network = o.string("network") ?: networkId,
                        manager = o.boolean("manager") ?: false,
                        keyId = o.int("keyID") ?: 0,
                        expires = o.long("expires") ?: 0L,
                    )
                    saveSession(uuid, session)
                } else if (res.status == 401 || res.status == 403) {
                    throw WrongPasswordException(res.status, "Login failed: ${res.status}\n${res.body.take(300)}")
                } else {
                    throw CloudAuthenticationException(res.status, "Login failed: ${res.status}\n${res.body.take(300)}")
                }
            } catch (e: IOException) {
                unreachable = e
                offline = true
            }
        }

        // --- network profile ---
        var network: JsonObject? = store.get(key(uuid, KEY_NETWORK))?.let(::parseObject)
        var revision = network?.obj("network")?.int("revision") ?: 0
        if (network == null && offline) {
            if (unreachable != null) {
                throw CloudUnreachableException("Could not reach the Casambi cloud and the network isn't cached.", unreachable)
            }
            throw NetworkNotCachedException("Network isn't cached.")
        }

        if (!offline) {
            val s = session ?: throw CloudAuthenticationException(0, "Not authenticated!")
            try {
                val url = "$API/network/$networkId/"
                val headers = mapOf("X-Casambi-Session" to s.session)
                val payload = buildJsonObject {
                    put("formatVersion", 1)
                    put("deviceName", config.deviceName)
                    put("revision", revision)
                }
                var res = http.execute(CasambiHttpRequest("PUT", url, headers, payload.toString()))
                if (res.status == 410) {
                    // Reported when the password changed: drop everything cached for this network.
                    invalidate(uuid)
                }
                if (res.status == 400) {
                    // Some backends reject the minimal payload; retry once with app-like fields.
                    val payload2 = JsonObject(payload + mapOf("token" to JsonPrimitive(TOKEN), "clientInfo" to JsonPrimitive(CLIENT_INFO)))
                    res = http.execute(CasambiHttpRequest("PUT", url, headers, payload2.toString()))
                }
                if (res.status != 200) {
                    if (network == null || revision <= 0) {
                        throw NetworkUpdateException("Could not update network! (HTTP ${res.status})")
                    }
                    // Otherwise continue with what is cached.
                } else {
                    val update = parseObject(res.body) ?: throw NetworkUpdateException("Malformed network update.")
                    if (update.string("status") != "UPTODATE") {
                        revision = update.obj("network")?.int("revision")
                            ?: throw NetworkUpdateException("Network update without revision.")
                        store.put(key(uuid, KEY_NETWORK), res.body)
                        network = update
                    }
                }
            } catch (e: IOException) {
                if (network == null || revision == 0) {
                    throw CloudUnreachableException("Could not reach the Casambi cloud and the network isn't cached.", e)
                }
                offline = true
            }
        }

        return parseNetwork(uuid, networkId, network ?: throw NetworkUpdateException("Network configuration missing."), offline)
    }

    private suspend fun parseNetwork(uuid: String, id: String, root: JsonObject, offline: Boolean): LoadedNetwork {
        val net = root.obj("network") ?: throw NetworkUpdateException("Malformed network configuration.")
        val protocolVersion = net.int("protocolVersion") ?: -1
        val grade = net.int("grade")

        val keys = ArrayList<NetworkKey>()
        var visitor: ByteArray? = null
        var manager: ByteArray? = null
        val keyStore = net.obj("keyStore")
        if (keyStore != null) {
            for (k in keyStore.array("keys")) {
                val o = k as? JsonObject ?: continue
                val kid = o.int("id") ?: continue
                val type = o.int("type") ?: continue
                val role = o.int("role") ?: continue
                val bytes = o.string("key")?.hexToBytesOrNull() ?: continue
                if (kid < 0 || type !in 0..0xFF || role !in 0..3) continue
                if (keys.any { it.id == kid }) continue
                keys.add(NetworkKey(kid, type, role, o.string("name") ?: "", bytes))
            }
        } else {
            // Classic network: visitorKey / managerKey (hex strings) instead of a key store.
            visitor = net.string("visitorKey")?.hexToBytesOrNull()
            manager = net.string("managerKey")?.hexToBytesOrNull()
        }

        val units = ArrayList<CasambiUnit>()
        for (u in net.array("units")) {
            val o = u as? JsonObject ?: continue
            val typeId = o.int("type") ?: continue
            val deviceId = o.int("deviceID") ?: continue
            val type = fetchUnitType(typeId, offline) ?: continue
            units.add(
                CasambiUnit(
                    id = deviceId,
                    uuid = o.string("uuid") ?: "",
                    address = o.string("address") ?: "",
                    name = o.string("name") ?: "",
                    firmwareVersion = o.string("firmware") ?: "",
                    type = type,
                ),
            )
        }

        val groups = ArrayList<CasambiGroup>()
        for (c in net.obj("grid")?.array("cells") ?: JsonArray(emptyList())) {
            val o = c as? JsonObject ?: continue
            if (o.int("type") != 2) continue // only groups at the top level
            val members = ArrayList<Int>()
            for (sub in o.array("cells")) {
                val so = sub as? JsonObject ?: continue
                if (so.int("type") != 1) continue
                val unitId = so.int("unit") ?: continue
                if (units.count { it.id == unitId } != 1) continue
                members.add(unitId)
            }
            groups.add(CasambiGroup(o.int("groupID") ?: continue, o.string("name") ?: "", members))
        }

        val scenes = ArrayList<CasambiScene>()
        for (s in net.array("scenes")) {
            val o = s as? JsonObject ?: continue
            scenes.add(CasambiScene(o.int("sceneID") ?: continue, o.string("name") ?: ""))
        }

        val info = CasambiNetworkInfo(
            uuid = uuid,
            id = id,
            name = net.string("name") ?: "",
            revision = net.int("revision") ?: 0,
            protocolVersion = protocolVersion,
            grade = grade,
            groups = groups,
            scenes = scenes,
        )
        return LoadedNetwork(
            info = info,
            units = units,
            keys = keys,
            hasKeyStore = keyStore != null,
            classicVisitorKey = visitor,
            classicManagerKey = manager,
            cloudSessionIsManager = loadSession(uuid)?.manager ?: false,
            latitude = net.double("latitude"),
            longitude = net.double("longitude"),
        )
    }

    /** Fixture descriptions are cached for 28 days (failed lookups for 7 days). Offline, stale entries are used as they are. */
    private suspend fun fetchUnitType(id: Int, offline: Boolean): UnitType? {
        val cached = store.get(typeKey(id))?.let(::parseObject)
        if (cached != null) {
            val expired = (cached.long("expires") ?: 0L) < nowMs()
            if (offline || !expired) return cached.obj("fixture")?.let(::parseUnitType)
        }
        if (offline) return null

        val res = try {
            http.execute(CasambiHttpRequest("GET", "$API/fixture/$id"))
        } catch (e: IOException) {
            // Keep working with a stale description rather than dropping the unit.
            return cached?.obj("fixture")?.let(::parseUnitType)
        }
        val fixture = if (res.status == 200) parseObject(res.body) else null
        val type = fixture?.let(::parseUnitType)
        val ttl = if (type != null) 28 * DAY_MS else 7 * DAY_MS
        store.put(
            typeKey(id),
            JsonObject(mapOf("expires" to JsonPrimitive(nowMs() + ttl), "fixture" to (if (type != null) fixture else JsonNull))).toString(),
        )
        return type
    }

    private fun parseUnitType(o: JsonObject): UnitType? {
        val controls = ArrayList<UnitControl>()
        for (c in o.array("controls")) {
            val co = c as? JsonObject ?: continue
            val typeStr = (co.string("type") ?: "").uppercase()
            val type = UnitControlType.entries.firstOrNull { it != UnitControlType.UNKNOWN && it.name == typeStr } ?: UnitControlType.UNKNOWN
            controls.add(
                UnitControl(
                    type = type,
                    offset = co.int("offset") ?: return null,
                    length = co.int("length") ?: return null,
                    default = co.int("default") ?: 0,
                    readonly = co.boolean("readonly") ?: false,
                    min = co.int("min"),
                    max = co.int("max"),
                ),
            )
        }
        return UnitType(
            id = o.int("id") ?: return null,
            model = o.string("model") ?: "",
            manufacturer = o.string("vendor") ?: "",
            mode = o.string("mode") ?: "",
            stateLength = o.int("stateLength") ?: return null,
            controls = controls,
        )
    }

    private fun loadSession(uuid: String): CloudSession? {
        val o = store.get(key(uuid, KEY_SESSION))?.let(::parseObject) ?: return null
        return CloudSession(
            session = o.string("session") ?: return null,
            network = o.string("network") ?: "",
            manager = o.boolean("manager") ?: false,
            keyId = o.int("keyID") ?: 0,
            expires = o.long("expires") ?: 0L,
        )
    }

    private fun saveSession(uuid: String, s: CloudSession) {
        store.put(
            key(uuid, KEY_SESSION),
            buildJsonObject {
                put("session", s.session)
                put("network", s.network)
                put("manager", s.manager)
                put("keyID", s.keyId)
                put("expires", s.expires)
            }.toString(),
        )
    }

    private fun parseObject(text: String): JsonObject? =
        try { json.parseToJsonElement(text) as? JsonObject } catch (e: Exception) { null }

    private fun JsonObject.prim(name: String): JsonPrimitive? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }
    private fun JsonObject.string(name: String): String? = prim(name)?.content
    private fun JsonObject.int(name: String): Int? = prim(name)?.content?.let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() }
    private fun JsonObject.long(name: String): Long? = prim(name)?.content?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }
    private fun JsonObject.double(name: String): Double? = prim(name)?.content?.toDoubleOrNull()
    private fun JsonObject.boolean(name: String): Boolean? = prim(name)?.content?.toBooleanStrictOrNull()
    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
    private fun JsonObject.array(name: String): List<JsonElement> = (this[name] as? JsonArray) ?: emptyList()

    companion object {
        const val API = "https://${CasambiCloud.HOST}"
        const val KEY_NETWORK_ID = "networkid"
        const val KEY_SESSION = "session"
        const val KEY_NETWORK = "network"
        const val DAY_MS = 24L * 60 * 60 * 1000

        /** The app sends its push token here; we have none. */
        const val TOKEN = ""
        const val CLIENT_INFO = "Casambi/3.19.0 Google_Pixel 8/14"
    }
}
