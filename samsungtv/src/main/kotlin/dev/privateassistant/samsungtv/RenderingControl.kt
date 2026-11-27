package dev.privateassistant.samsungtv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The TV's UPnP RenderingControl service (port 9197): volume and mute, read and set, with no pairing. Samsung TVs
 * use a 0..100 scale. Whether it reports the TV's own speaker or a soundbar on ARC depends on the TV
 * ([SamsungSound] learns which, docs/TV.md).
 */
class RenderingControl(
    val host: String,
    private val config: SamsungTvConfig = SamsungTvConfig(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val path: String = "/upnp/control/RenderingControl1",
) {
    /** @throws SamsungUnreachableException or [SamsungProtocolException]. */
    suspend fun volume(): Int =
        value(call("GetVolume", "<Channel>Master</Channel>"), "CurrentVolume").toIntOrNull()
            ?: throw SamsungProtocolException("GetVolume answered no number")

    suspend fun muted(): Boolean = when (value(call("GetMute", "<Channel>Master</Channel>"), "CurrentMute")) {
        "1", "true" -> true
        "0", "false" -> false
        else -> throw SamsungProtocolException("GetMute answered neither 0 nor 1")
    }

    suspend fun setVolume(level: Int) {
        call("SetVolume", "<Channel>Master</Channel><DesiredVolume>${level.coerceIn(0, MAX_VOLUME)}</DesiredVolume>")
    }

    private suspend fun call(action: String, arguments: String): String {
        val body = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><u:$action xmlns:u="$SERVICE"><InstanceID>0</InstanceID>$arguments</u:$action></s:Body></s:Envelope>"""
        val response = MiniHttp.request(
            host, config.upnpPort, "POST", path, config.upnpTimeoutMillis, io,
            headers = listOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"$SERVICE#$action\""),
            body = body,
        )
        if (response.status != 200) {
            val code = Regex("<errorCode>(\\d+)</errorCode>").find(response.body)?.groupValues?.get(1)
            throw SamsungProtocolException("$action failed: HTTP ${response.status}" + (code?.let { ", UPnP error $it" } ?: ""))
        }
        return response.body
    }

    private fun value(xml: String, tag: String): String =
        Regex("<(?:\\w+:)?$tag>\\s*([^<]*?)\\s*</(?:\\w+:)?$tag>").find(xml)?.groupValues?.get(1)
            ?: throw SamsungProtocolException("No $tag in the answer")

    companion object {
        const val SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"
        /** Samsung TVs' volume scale. */
        const val MAX_VOLUME = 100
    }
}

/**
 * What `GET http://<tv>:8001/api/v2/` says about the TV, without pairing.
 *
 * @param id the TV's own uuid (`device.duid`, else `device.id`, else `id`): it stays when the address changes.
 * @param ids every uuid it gives (`duid`, `id`, and the UPnP `udn`), as [normaliseId] makes them, for [isTv].
 */
data class SamsungTvInfo(
    val name: String,
    val model: String?,
    val tokenAuth: Boolean,
    val powerState: String?,
    val id: String? = null,
    val ids: Set<String> = setOfNotNull(id?.let(::normaliseId)),
) {
    /** "Samsung Q60AA 85" for the TV's "[TV] Samsung Q60AA 85". */
    val displayName: String get() = name.removePrefix("[TV]").trim().ifEmpty { "Samsung TV" }

    /** Whether this is the TV whose id was kept at pairing (any of its uuids, with or without `uuid:`, any case). */
    fun isTv(id: String?): Boolean = id?.let(::normaliseId)?.takeIf { it.isNotEmpty() }?.let { it in ids } == true

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** @throws SamsungProtocolException when it is not a Samsung TV's answer. */
        fun parse(text: String): SamsungTvInfo {
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw SamsungProtocolException("Not a Samsung TV's answer")
            val device = root["device"] as? JsonObject ?: throw SamsungProtocolException("Not a Samsung TV's answer")
            fun JsonObject.str(key: String) = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            if (device.str("type")?.contains("Samsung", ignoreCase = true) != true && root.str("type")?.contains("Samsung", ignoreCase = true) != true) {
                throw SamsungProtocolException("Not a Samsung TV's answer")
            }
            val uuids = listOfNotNull(device.str("duid"), device.str("id"), root.str("id"), device.str("udn")).filter { it.isNotBlank() }
            return SamsungTvInfo(
                name = root.str("name") ?: device.str("name") ?: "Samsung TV",
                model = device.str("modelName"),
                tokenAuth = device.str("TokenAuthSupport") == "true",
                powerState = device.str("PowerState"),
                id = uuids.firstOrNull(),
                ids = uuids.map(::normaliseId).filter { it.isNotEmpty() }.toSet(),
            )
        }

        suspend fun fetch(host: String, config: SamsungTvConfig = SamsungTvConfig(), io: CoroutineDispatcher = Dispatchers.IO): SamsungTvInfo {
            val response = MiniHttp.request(host, config.infoPort, "GET", "/api/v2/", config.connectTimeoutMillis, io)
            if (response.status != 200) throw SamsungProtocolException("HTTP ${response.status} from /api/v2/")
            return parse(response.body)
        }
    }
}

/** "00000000-…" for "uuid:00000000-…" or "UUID:00000000-…": the form ids are compared in. */
fun normaliseId(id: String): String = id.trim().lowercase().removePrefix("uuid:").trim()

/** Where the token the TV handed out is kept. Null: never paired; empty: paired with a TV that hands out none. */
interface TokenStore {
    fun load(): String?
    fun save(token: String?)
}

class InMemoryTokenStore(@Volatile private var token: String? = null) : TokenStore {
    override fun load() = token
    override fun save(token: String?) {
        this.token = token
    }
}

/**
 * The token in one file, written like the Android TV box's client certificate (`FileCertificateStore`): flushed to
 * the disk, then renamed over the old one, so a power cut leaves the old or the new token.
 */
class FileTokenStore(private val file: java.io.File) : TokenStore {
    @Synchronized
    override fun load(): String? = if (file.isFile) file.readText(Charsets.UTF_8).trim() else null

    @Synchronized
    override fun save(token: String?) {
        if (token == null) {
            file.delete()
            return
        }
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = java.io.File(file.absoluteFile.parentFile, file.name + ".tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(token.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.writeText(token, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

internal fun JsonObject.event(): String? = (this["event"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

internal fun JsonObject.token(): String? = (this["data"] as? JsonObject)?.get("token")?.jsonPrimitive?.contentOrNull
