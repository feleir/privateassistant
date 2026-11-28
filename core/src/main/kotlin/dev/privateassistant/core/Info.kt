package dev.privateassistant.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

fun interface HttpFetcher {
    /** @throws IOException on any failure, including a host that is not allowed; [HttpStatusException] for an answer other than 200. */
    suspend fun get(url: String): String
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
) : HttpFetcher {
    override suspend fun get(url: String): String {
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

data class WeatherNow(val temperature: Double, val feelsLike: Double, val code: Int, val windKmh: Double)
data class WeatherDay(
    val date: LocalDate,
    val min: Double,
    val max: Double,
    val code: Int,
    val rainChance: Int?,
    val sunrise: LocalDateTime? = null,
    val sunset: LocalDateTime? = null,
)
data class WeatherReport(val place: String, val unit: String, val now: WeatherNow, val days: List<WeatherDay>)
data class Place(val name: String, val latitude: Double, val longitude: Double)

/** Weather from Open-Meteo, which needs no account or key. */
class WeatherProvider(private val http: HttpFetcher) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun geocode(name: String): Place? {
        val q = URLEncoder.encode(name, "UTF-8")
        val body = http.get("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=en&format=json")
        val first = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        return Place(
            first.getValue("name").jsonPrimitive.content,
            first.getValue("latitude").jsonPrimitive.double,
            first.getValue("longitude").jsonPrimitive.double,
        )
    }

    suspend fun forecast(place: Place, fahrenheit: Boolean): WeatherReport {
        val unit = if (fahrenheit) "&temperature_unit=fahrenheit" else ""
        val body = http.get(
            "https://api.open-meteo.com/v1/forecast?latitude=${place.latitude}&longitude=${place.longitude}" +
                "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset" +
                "&timezone=auto&forecast_days=4$unit",
        )
        return parse(body, place.name, fahrenheit)
    }

    fun parse(body: String, placeName: String, fahrenheit: Boolean): WeatherReport {
        val root = json.parseToJsonElement(body).jsonObject
        val cur = root.getValue("current").jsonObject
        val daily = root.getValue("daily").jsonObject
        fun arr(key: String) = daily.getValue(key).jsonArray
        val dates = arr("time")
        val days = dates.indices.map { i ->
            WeatherDay(
                LocalDate.parse(dates[i].jsonPrimitive.content),
                arr("temperature_2m_min")[i].jsonPrimitive.double,
                arr("temperature_2m_max")[i].jsonPrimitive.double,
                arr("weather_code")[i].jsonPrimitive.int,
                daily["precipitation_probability_max"]?.jsonArray?.get(i)?.jsonPrimitive?.content?.toDoubleOrNull()?.toInt(),
                sunrise = time(daily, "sunrise", i),
                sunset = time(daily, "sunset", i),
            )
        }
        return WeatherReport(
            placeName,
            if (fahrenheit) "°F" else "°C",
            WeatherNow(
                cur.getValue("temperature_2m").jsonPrimitive.double,
                cur.getValue("apparent_temperature").jsonPrimitive.double,
                cur.getValue("weather_code").jsonPrimitive.int,
                cur.getValue("wind_speed_10m").jsonPrimitive.double,
            ),
            days,
        )
    }

    private fun time(daily: JsonObject, key: String, index: Int): LocalDateTime? =
        runCatching { LocalDateTime.parse(daily.getValue(key).jsonArray[index].jsonPrimitive.content) }.getOrNull()

    companion object {
        /** WMO weather interpretation codes, as used by Open-Meteo. */
        fun describe(code: Int): String = when (code) {
            0 -> "clear"
            1 -> "mostly clear"
            2 -> "partly cloudy"
            3 -> "overcast"
            45, 48 -> "foggy"
            51, 53, 55 -> "drizzle"
            56, 57 -> "freezing drizzle"
            61 -> "light rain"
            63 -> "rain"
            65 -> "heavy rain"
            66, 67 -> "freezing rain"
            71 -> "light snow"
            73 -> "snow"
            75 -> "heavy snow"
            77 -> "snow grains"
            80, 81 -> "rain showers"
            82 -> "violent rain showers"
            85, 86 -> "snow showers"
            95 -> "thunderstorms"
            96, 99 -> "thunderstorms with hail"
            else -> "unsettled"
        }

        fun isWet(code: Int): Boolean = code in 51..67 || code in 80..82 || code >= 95
    }
}

data class Headline(val title: String, val summary: String?)

/** Headlines from RSS or Atom feeds the user has chosen. */
class NewsProvider(private val http: HttpFetcher) {
    suspend fun headlines(feeds: List<String>, limit: Int = 5): List<Headline> {
        val out = ArrayList<Headline>()
        for (feed in feeds) {
            val xml = runCatching { http.get(feed) }.getOrNull() ?: continue
            out += parse(xml)
            if (out.size >= limit) break
        }
        return out.distinctBy { it.title }.take(limit)
    }

    fun parse(xml: String): List<Headline> {
        val factory = DocumentBuilderFactory.newInstance()
        // Feeds are untrusted input: no DTDs, no external entities.
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.isExpandEntityReferences = false }
        val doc = try {
            factory.newDocumentBuilder().parse(xml.byteInputStream())
        } catch (e: Exception) {
            return emptyList()
        }
        val items = doc.getElementsByTagName("item").takeIf { it.length > 0 } ?: doc.getElementsByTagName("entry")
        return (0 until items.length).mapNotNull { i ->
            val children = items.item(i).childNodes
            var title: String? = null
            var summary: String? = null
            for (j in 0 until children.length) {
                val node = children.item(j)
                when (node.nodeName) {
                    "title" -> title = node.textContent
                    "description", "summary" -> summary = node.textContent
                }
            }
            title?.trim()?.takeIf { it.isNotEmpty() }?.let { Headline(it, summary?.replace(Regex("<[^>]+>"), "")?.trim()) }
        }
    }
}

class WeatherTool(private val home: Home, private val weather: WeatherProvider) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Get the weather forecast.",
        schema {
            string("day", "Which day.", enum = listOf("today", "tomorrow"))
            string("location", "City name. Omit for home.")
        },
        untrustedOutput = true,
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val cfg = home.config.value
        val place = try {
            args.str("location")?.let { weather.geocode(it) ?: return ToolResult(false, "I couldn't find $it.") }
                ?: run {
                    val lat = cfg.latitude
                    val lon = cfg.longitude
                    if (lat == null || lon == null) return ToolResult(false, "Set your location in settings first.")
                    Place(cfg.locationName ?: "home", lat, lon)
                }
        } catch (e: IOException) {
            return ToolResult(false, "I can't reach the weather service.")
        }
        val report = try {
            weather.forecast(place, fahrenheit = cfg.measurement == MeasurementSystem.US)
        } catch (e: IOException) {
            return ToolResult(false, "I can't reach the weather service.")
        }
        return ToolResult(true, speak(report, tomorrow = args.str("day")?.lowercase() == "tomorrow"))
    }

    companion object {
        const val NAME = "get_weather"

        fun speak(r: WeatherReport, tomorrow: Boolean): String {
            fun n(d: Double) = Math.round(d).toString()
            val where = if (r.place == "home") "" else " in ${r.place}"
            if (tomorrow) {
                val d = r.days.getOrNull(1) ?: return "I don't have tomorrow's forecast."
                val rain = d.rainChance?.takeIf { it >= 20 }?.let { " with a $it percent chance of rain" } ?: ""
                return "Tomorrow$where: ${WeatherProvider.describe(d.code)}, ${n(d.min)} to ${n(d.max)} degrees$rain."
            }
            val today = r.days.firstOrNull()
            val range = today?.let { " Today's high is ${n(it.max)}, low ${n(it.min)}." } ?: ""
            val rain = today?.rainChance?.takeIf { it >= 20 }?.let { " $it percent chance of rain." } ?: ""
            return "It's ${n(r.now.temperature)} degrees and ${WeatherProvider.describe(r.now.code)}$where.$range$rain"
        }
    }
}

class NewsTool(private val home: Home, private val news: NewsProvider) : Tool {
    override val spec = ToolSpec(NAME, "Read the latest news headlines.", schema { integer("count", "How many headlines, default 4.") }, untrustedOutput = true)

    override suspend fun invoke(args: JsonObject): ToolResult {
        val count = (args.int("count") ?: 4).coerceIn(1, 8)
        val items = news.headlines(home.config.value.newsFeeds, count)
        if (items.isEmpty()) return ToolResult(false, "I can't reach the news right now.")
        return ToolResult(true, "Here are the headlines. " + items.joinToString(" ") { it.title.trimEnd('.', ' ') + "." })
    }

    companion object {
        const val NAME = "get_news"
    }
}

/** The time and date. The time is written by [format] (Settings → Your home → Units and clock), read at each call. */
class TimeTool(
    private val format: () -> ClockFormat = { ClockFormat.current },
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Get the current time or date. Only when the user asks for the time or date.",
        schema { string("what", "\"date\" for the day or date, \"time\" for the time.", enum = listOf("time", "date")) },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val t = now()
        return if (args.str("what")?.lowercase() == "date") {
            val day = t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            ToolResult(true, "It's $day, ${t.format(DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH))}.")
        } else {
            ToolResult(true, "It's ${format().time(t)}.")
        }
    }

    companion object {
        const val NAME = "get_time"
    }
}
