package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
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
        /** WMO weather interpretation codes, as used by Open-Meteo, in words ([Say.Weather.sky]). */
        fun describe(code: Int): String = Say.Weather.sky(skyOf(code))

        /** The [Say.Weather.sky] entry for a WMO code. */
        fun skyOf(code: Int): String = when (code) {
            0 -> "clear"
            1 -> "mostly_clear"
            2 -> "partly_cloudy"
            3 -> "overcast"
            45, 48 -> "foggy"
            51, 53, 55 -> "drizzle"
            56, 57 -> "freezing_drizzle"
            61 -> "light_rain"
            63 -> "rain"
            65 -> "heavy_rain"
            66, 67 -> "freezing_rain"
            71 -> "light_snow"
            73 -> "snow"
            75 -> "heavy_snow"
            77 -> "snow_grains"
            80, 81 -> "rain_showers"
            82 -> "violent_rain_showers"
            85, 86 -> "snow_showers"
            95 -> "thunderstorms"
            96, 99 -> "thunderstorms_with_hail"
            else -> "unsettled"
        }

        fun isWet(code: Int): Boolean = code in 51..67 || code in 80..82 || code >= 95
    }
}

/** A headline and the address of the [feed] it came from (null from [NewsProvider.parse] alone). */
data class Headline(val title: String, val summary: String?, val feed: String? = null)

/** Headlines from RSS or Atom feeds the user has chosen. */
class NewsProvider(private val http: HttpFetcher) {
    suspend fun headlines(feeds: List<String>, limit: Int = 5): List<Headline> {
        val out = ArrayList<Headline>()
        for (feed in feeds) {
            val xml = runCatching { http.get(feed) }.getOrNull() ?: continue
            out += parse(xml).map { it.copy(feed = feed) }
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
            args.str("location")?.let { weather.geocode(it) ?: return ToolResult(false, Say.Weather.notFound(it)) }
                ?: run {
                    val lat = cfg.latitude
                    val lon = cfg.longitude
                    if (lat == null || lon == null) return ToolResult(false, Say.Weather.noLocation())
                    Place(cfg.locationName ?: UNNAMED_PLACE, lat, lon)
                }
        } catch (e: IOException) {
            return ToolResult(false, Say.Weather.unreachable())
        }
        val report = try {
            weather.forecast(place, fahrenheit = cfg.measurement == MeasurementSystem.US)
        } catch (e: IOException) {
            return ToolResult(false, Say.Weather.unreachable())
        }
        return ToolResult(true, speak(report, tomorrow = args.str("day")?.lowercase() == "tomorrow"))
    }

    companion object {
        const val NAME = "get_weather"

        /**
         * The place of the household's own location when it has no name (here and in the app's own forecast): the
         * forecast is said without one. A marker, never said or shown, so not a string to translate.
         */
        const val UNNAMED_PLACE = "home"

        fun speak(r: WeatherReport, tomorrow: Boolean): String {
            fun n(d: Double) = Math.round(d)
            val place = r.place.takeIf { it != UNNAMED_PLACE }
            if (tomorrow) {
                val d = r.days.getOrNull(1) ?: return Say.Weather.noTomorrow()
                val sky = WeatherProvider.describe(d.code)
                val rain = d.rainChance?.takeIf { it >= 20 }
                return when {
                    place == null && rain == null -> Say.Weather.tomorrow(sky, n(d.min), n(d.max))
                    place == null -> Say.Weather.tomorrowRain(sky, n(d.min), n(d.max), rain!!)
                    rain == null -> Say.Weather.tomorrowIn(place, sky, n(d.min), n(d.max))
                    else -> Say.Weather.tomorrowInRain(place, sky, n(d.min), n(d.max), rain)
                }
            }
            val today = r.days.firstOrNull()
            val sky = WeatherProvider.describe(r.now.code)
            return listOfNotNull(
                if (place == null) Say.Weather.now(n(r.now.temperature), sky) else Say.Weather.nowIn(n(r.now.temperature), sky, place),
                today?.let { Say.Weather.range(n(it.max), n(it.min)) },
                today?.rainChance?.takeIf { it >= 20 }?.let { Say.Weather.rain(it) },
            ).joinToString(" ")
        }
    }
}

class NewsTool(private val home: Home, private val news: NewsProvider) : Tool {
    override val spec = ToolSpec(NAME, "Read the latest news headlines.", schema { integer("count", "How many headlines, default 4.") }, untrustedOutput = true)

    override suspend fun invoke(args: JsonObject): ToolResult {
        val count = (args.int("count") ?: 4).coerceIn(1, 8)
        val items = news.headlines(home.config.value.newsFeeds, count)
        if (items.isEmpty()) return ToolResult(false, Say.News.unreachable())
        return ToolResult(true, attributed(items))
    }

    /**
     * The headlines said with their publisher, "From BBC News: …", as publishers ask of feed readers
     * (docs/LICENSING.md §3.3). The name comes from [NewsFeeds], by the feed's address; a custom feed has no listed
     * name, so its headlines are said without one. Headlines of several feeds are said feed by feed.
     */
    private fun attributed(items: List<Headline>): String {
        val byFeed = LinkedHashMap<String?, MutableList<Headline>>()
        for (h in items) byFeed.getOrPut(h.feed) { ArrayList() } += h
        return byFeed.entries.joinToString(" ") { (feed, headlines) ->
            val text = headlines.joinToString(" ") { it.title.trimEnd('.', ' ') + "." }
            NewsFeeds.byUrl(feed)?.let { Say.News.headlinesFrom(it.name, text) } ?: Say.News.headlines(text)
        }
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
            val format = format()
            ToolResult(true, Say.Time.date(format.weekday(t.dayOfWeek), format.monthDay(t)))
        } else {
            ToolResult(true, Say.Time.now(format().time(t)))
        }
    }

    companion object {
        const val NAME = "get_time"
    }
}
