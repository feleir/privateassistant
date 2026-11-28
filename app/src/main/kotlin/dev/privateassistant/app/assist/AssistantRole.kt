package dev.privateassistant.app.assist

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.privateassistant.app.MainActivity
import dev.privateassistant.app.R
import dev.privateassistant.app.ScreenWake
import dev.privateassistant.app.ui.HealthItem
import dev.privateassistant.app.ui.SettingsSection

/**
 * The tablet's digital assistant (Android's ROLE_ASSISTANT), as far as this app is concerned. What holding it gives and
 * costs is in docs/SPEECH.md, "The tablet's assistant"; in short: the assist gesture opens this app listening, and while
 * Android keeps [AssistantService] bound, voice may start from the background (after an update or a reboot) without the
 * screen coming on. It gives no priority on the microphone: Android's capture rules favour the assistant only when it
 * also holds the privileged CAPTURE_AUDIO_HOTWORD, which an installed app cannot.
 *
 * [otherHolder]: the name of another app holding the role (Alexa, say), null when none does or this app does.
 * [bound]: Android has bound [AssistantService] (only meaningful while [held]).
 * [otherHotword]: another app is capturing with the HOTWORD source right now, i.e. listening for its own wake word.
 */
data class AssistantFacts(
    val roleAvailable: Boolean,
    val held: Boolean,
    val otherHolder: String?,
    val bound: Boolean,
    val otherHotword: Boolean,
)

/** For voice coming back by itself: not the assistant, the assistant waiting for Android's binding, or bound. */
enum class AssistantLink {
    NONE, PENDING, BOUND;

    companion object {
        fun of(held: Boolean, bound: Boolean): AssistantLink = when {
            !held -> NONE
            bound -> BOUND
            else -> PENDING
        }
    }
}

/**
 * The status row for Settings and the wizard's last step; null on a build without the role (nothing to offer). Never on
 * Home ([HealthItem.showOnHome] false): the household may keep another assistant on purpose.
 */
@Composable
fun assistantHealth(facts: AssistantFacts): HealthItem? = assistantHealth(facts, LocalContext.current.resources)

/** [assistantHealth] in the words of [res]. */
fun assistantHealth(facts: AssistantFacts, res: Resources): HealthItem? {
    if (!facts.roleAvailable) return null
    val section = SettingsSection.TABLET
    fun item(state: HealthItem.State, detail: Int, action: Int, glance: String, vararg args: Any) =
        HealthItem(res.getString(R.string.assistantrole_name), state, res.getString(detail, *args), section, res.getString(action), showOnHome = false, glance = glance)
    val thisApp = res.getString(R.string.assistantrole_this_app)
    return when {
        facts.otherHolder != null -> item(
            HealthItem.State.PROBLEM,
            R.string.assistantrole_other_holder,
            R.string.assistantrole_change, facts.otherHolder, facts.otherHolder,
        )
        facts.otherHotword -> item(
            HealthItem.State.PROBLEM,
            R.string.assistantrole_other_hotword,
            R.string.assistantrole_open, res.getString(if (facts.held) R.string.assistantrole_this_app_shared else R.string.assistantrole_shared),
        )
        facts.held && facts.bound -> item(
            HealthItem.State.WORKING,
            R.string.assistantrole_held_bound,
            R.string.assistantrole_open, thisApp,
        )
        facts.held -> item(
            HealthItem.State.WAITING,
            R.string.assistantrole_held_waiting,
            R.string.assistantrole_open, thisApp,
        )
        else -> item(
            HealthItem.State.NOT_SET_UP,
            R.string.assistantrole_none,
            R.string.assistantrole_set_up, res.getString(R.string.assistantrole_glance_none),
        )
    }
}

/**
 * The ways to make this app the assistant: [ask] is Android's role request, null where the build leaves the role out
 * or it is already held. AOSP marks the assistant role not requestable, so there the request comes straight back
 * unanswered and [settings] follow in order: Android's "Digital assistant app" page (the page the role's own
 * settings open), Default apps, then Settings itself.
 */
class AssistantRoleRequests(val ask: Intent?, val settings: List<Intent>)

fun Context.assistantRoleRequests(): AssistantRoleRequests {
    val roles = runCatching { getSystemService(RoleManager::class.java) }.getOrNull()
    val ask = roles
        ?.takeIf { runCatching { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !it.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false) }
        ?.let { runCatching { it.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) }.getOrNull() }
    return AssistantRoleRequests(
        ask,
        listOf(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), Intent(Settings.ACTION_SETTINGS)),
    )
}

fun Context.holdsAssistantRole(): Boolean {
    val roles = runCatching { getSystemService(RoleManager::class.java) }.getOrNull() ?: return false
    return runCatching { roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && roles.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
}

/** Reads the facts from Android: the role, who else holds it, and whether another app is capturing for its wake word. */
fun Context.readAssistantFacts(): AssistantFacts {
    val roles = runCatching { getSystemService(RoleManager::class.java) }.getOrNull()
    val available = roles != null && runCatching { roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
    val held = available && runCatching { roles!!.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
    val other = if (held) null else currentAssistantPackage()?.takeIf { it != packageName }?.let { appLabel(it) ?: it }
    return AssistantFacts(available, held, other, AssistantService.bound, otherAppHotwordActive())
}

/**
 * The role holder's package, from the secure settings Android writes when the role changes ("assistant", then
 * "voice_interaction_service"; both readable by apps). Empty means none.
 */
private fun Context.currentAssistantPackage(): String? = listOf("assistant", "voice_interaction_service").firstNotNullOfOrNull { key ->
    runCatching { Settings.Secure.getString(contentResolver, key) }.getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?.let { ComponentName.unflattenFromString(it)?.packageName }
}

/** Assistants are visible to this app through its <queries> (VoiceInteractionService and ACTION_ASSIST). */
private fun Context.appLabel(pkg: String): String? = runCatching {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))).toString()
}.getOrNull()

/**
 * Whether another app is capturing with the HOTWORD source. Android hides whose recordings these are from an ordinary
 * app, but keeps the source; this app never records with HOTWORD (it needs a privileged permission), so any such
 * capture is another app's wake word. A wake word run on a DSP (sound trigger) shows only while it hands audio over.
 */
private fun Context.otherAppHotwordActive(): Boolean = runCatching {
    getSystemService(AudioManager::class.java)?.activeRecordingConfigurations.orEmpty()
        .any { it.clientAudioSource == AUDIO_SOURCE_HOTWORD }
}.getOrDefault(false)

/** MediaRecorder.AudioSource.HOTWORD, a system API (so not in the public SDK): 1999 in every release. */
const val AUDIO_SOURCE_HOTWORD = 1999

/** What the assist gesture, the lock screen's assist button and an ACTION_ASSIST start open: the dashboard, listening. */
object AssistEntry {
    const val ACTION_LISTEN = "dev.privateassistant.app.action.LISTEN"

    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java)
        .setAction(ACTION_LISTEN)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        .putExtra(ScreenWake.EXTRA_TURN_SCREEN_ON, true)

    fun wantsListening(intent: Intent?): Boolean = intent?.action == ACTION_LISTEN || intent?.action == Intent.ACTION_ASSIST

    /**
     * Brings the dashboard forward listening. Android lets the app start it from the background: it is the home app, and
     * the bound assistant service carries Android's background-start allowance.
     */
    fun open(context: Context) {
        runCatching { context.startActivity(intent(context)) }.onFailure { android.util.Log.w("Assistant", "Could not open the dashboard: ${it.javaClass.name}") }
    }
}
