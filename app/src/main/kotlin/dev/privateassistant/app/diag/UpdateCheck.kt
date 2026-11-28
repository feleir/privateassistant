package dev.privateassistant.app.diag

import androidx.annotation.StringRes
import dev.privateassistant.app.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URI

/**
 * "Check for updates", run only when the button is pressed. It asks api.github.com, and nothing
 * else, for the latest release of one repository. It never downloads or installs anything: a newer
 * release is offered as a link to its page on github.com.
 */
object UpdateCheck {
    const val HOST = "api.github.com"
    const val DEFAULT_REPOSITORY = "feleir/privateassistant"

    sealed interface Result {
        data class Newer(val version: String, val pageUrl: String) : Result
        data class UpToDate(val latest: String) : Result
        /** 404: GitHub answers the same for a private repository, a misspelt one, and one with no releases. */
        data object NotFound : Result
        /** [reason] is a string resource, written with [args]. */
        data class Failed(@StringRes val reason: Int, val args: List<Any> = emptyList()) : Result
    }

    data class Release(val tag: String, val pageUrl: String, val versionCode: Long?)

    private val repoPattern = Regex("""[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}""")

    /** Only "owner/name": anything else could steer the request away from api.github.com. */
    fun isValidRepository(repo: String): Boolean = repoPattern.matches(repo) && ".." !in repo

    fun apiUrl(repo: String): String {
        require(isValidRepository(repo)) { "Not a repository name: $repo" }
        return "https://$HOST/repos/$repo/releases/latest"
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Reads GitHub's release JSON. The release workflow writes "versionCode: N" into the notes; older notes fall back to the tag. */
    fun parseRelease(body: String): Release? = runCatching {
        val o: JsonObject = json.parseToJsonElement(body).jsonObject
        val tag = o["tag_name"]?.jsonPrimitive?.contentOrNull ?: return null
        val page = o["html_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://github.com/") } ?: return null
        val notes = o["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val code = Regex("""versionCode:?\s*(\d+)""").find(notes)?.groupValues?.get(1)?.toLongOrNull()
        Release(tag, page, code)
    }.getOrNull()

    /** Compares dotted version numbers ("v0.2.10" > "0.2.9"); non-numeric parts are ignored. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.removePrefix("v").split('.', '-', '+').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun isNewer(release: Release, installedName: String, installedCode: Long): Boolean =
        if (release.versionCode != null) release.versionCode > installedCode else compareVersions(release.tag, installedName) > 0

    fun evaluate(release: Release, installedName: String, installedCode: Long): Result =
        if (isNewer(release, installedName, installedCode)) Result.Newer(release.tag.removePrefix("v"), release.pageUrl)
        else Result.UpToDate(release.tag.removePrefix("v"))

    /** Blocking network call: run on an IO thread. */
    fun check(repo: String, installedName: String, installedCode: Long): Result {
        if (!isValidRepository(repo)) return Result.Failed(R.string.updatecheck_bad_name, listOf(repo))
        return try {
            val connection = URI(apiUrl(repo)).toURL().openConnection() as HttpURLConnection
            // Never follow a redirect: the request must not go anywhere except api.github.com.
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "privateassistant-update-check")
            try {
                when (val code = connection.responseCode) {
                    200 -> {
                        val release = parseRelease(connection.inputStream.bufferedReader().use { it.readText() })
                            ?: return Result.Failed(R.string.updatecheck_unreadable)
                        evaluate(release, installedName, installedCode)
                    }
                    404 -> Result.NotFound
                    403, 429 -> Result.Failed(R.string.updatecheck_rate_limited)
                    in 300..399 -> Result.Failed(R.string.updatecheck_moved)
                    else -> Result.Failed(R.string.updatecheck_error, listOf(code))
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            Result.Failed(R.string.updatecheck_unreachable)
        }
    }
}
