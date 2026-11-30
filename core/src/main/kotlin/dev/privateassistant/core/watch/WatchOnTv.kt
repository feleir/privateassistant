package dev.privateassistant.core.watch

import dev.privateassistant.core.Capability
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.Home
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvKey
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Play on TV" (docs/TV.md, "What to watch"): sends a title's link to the TV box as an app link over the remote
 * protocol, the way "open Netflix" and YouTube's search are sent (`Command.LaunchApp` with the URI). Nothing else: no
 * developer tool on the box, no extras. Plain JVM, so a future assistant tool can call it as the screen does.
 *
 * Sent once and trusted, like YouTube's search link: the reply does not wait for the box to report the app in front.
 * With [pressOk] (Settings → What to watch, off by default) the OK key follows [PROFILE_OK_DELAY_MILLIS] later, for a
 * "Who's watching?" screen that would otherwise stop at the profile. The reply does not wait for it either.
 *
 * "Try on TV" ([WatchOption.canTry]: an app the catalog knows that the box has not reported) is sent the same way; then
 * [arrival] watches, read only, whether the box reports the app in front within [ARRIVAL_MILLIS], so the screen can say
 * whether it is installed.
 *
 * @param scope where that later OK is pressed; it outlives the screen that asked.
 */
class WatchOnTv(private val home: Home, private val scope: CoroutineScope) {
    /** Opens [option] for [title] on the TV: its link when it has one, else its app. */
    suspend fun play(option: WatchOption, title: String, pressOk: Boolean): ToolResult {
        val tv = EntityResolver(home.config.value).resolveTv(null, home.devices.value)
            ?: return ToolResult(false, Say.Tv.none(), notApplicable = true)
        if (tv.state.on == false) return ToolResult(false, Say.Watch.tvOff())
        if (!tv.can(Capability.APP_LAUNCH)) return ToolResult(false, Say.Driver.tvCant())
        val app = option.appName ?: option.name
        val target = option.tvLink ?: option.packageName ?: return ToolResult(false, Say.Driver.tvCant())
        try {
            home.execute(tv.id, Command.LaunchApp(target))
        } catch (e: CommandException) {
            return ToolResult(false, e.message ?: Say.Driver.tvNoResponse())
        }
        if (option.canTry) return ToolResult(true, Say.Watch.trying(title, app))
        if (option.tvLink == null) return ToolResult(true, Say.Watch.openedApp(app, title))
        if (pressOk) {
            scope.launch {
                delay(PROFILE_OK_DELAY_MILLIS)
                // A profile screen is the app's own; if the TV went away meanwhile there is nothing to press.
                runCatching { home.execute(tv.id, Command.PressKey(TvKey.OK)) }
            }
        }
        // Whether the link was tried on the household's box (WatchService.verified) is data only: the reply is the same.
        return ToolResult(true, Say.Watch.opening(title, app))
    }

    companion object {
        /** How long after "Try on TV" the box has to report the app in front before the screen says it may not be installed. */
        const val ARRIVAL_MILLIS = 10_000L

        /**
         * After "Try on TV": the package of [option]'s app once [inFront] (the package the box reports in front, read only)
         * shows it, or null when it has not within [within]. Sends nothing.
         */
        suspend fun arrival(option: WatchOption, inFront: Flow<String?>, within: Long = ARRIVAL_MILLIS): String? =
            withTimeoutOrNull(within) { inFront.first { WatchChoices.isApp(option, it) } }

        /** What the screen says once [arrival] has answered for [app]: now one of the TV apps, or perhaps not installed. */
        fun arrived(app: String, came: Boolean): String = if (came) Say.Watch.triedOpened(app) else Say.Watch.triedMissing(app)

        /**
         * How long after the link the OK key is pressed, when asked to: a cold Netflix start reaches its profile screen
         * in about 3 s on the household's box. A guess until measured there (docs/STATUS.md).
         */
        const val PROFILE_OK_DELAY_MILLIS = 4_000L
    }
}

/** [this] problem's fixed sentence, in the household's language. */
fun WatchProblem.said(): String = when (this) {
    WatchProblem.OFF -> Say.Watch.off()
    WatchProblem.NO_KEY -> Say.Watch.noKey()
    WatchProblem.KEY_UNREADABLE -> Say.Watch.keyUnreadable()
    WatchProblem.OFFLINE -> Say.Watch.offline()
    WatchProblem.BAD_KEY -> Say.Watch.badKey()
    WatchProblem.QUOTA -> Say.Watch.quota()
    WatchProblem.NOT_ALLOWED -> Say.Watch.notAllowed()
    WatchProblem.UNREACHABLE -> Say.Watch.unreachable()
}
