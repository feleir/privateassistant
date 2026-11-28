package dev.privateassistant.app

import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.util.Xml
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.assist.AssistEntry
import dev.privateassistant.app.assist.AssistantFacts
import dev.privateassistant.app.assist.AssistantLink
import dev.privateassistant.app.assist.assistantRoleRequests
import dev.privateassistant.app.ui.HealthItem
import dev.privateassistant.app.ui.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * The tablet's digital assistant (ROLE_ASSISTANT, docs/SPEECH.md "The tablet's assistant"): what makes the app
 * qualify, how it asks for the role, what the status says, and what the assist gesture opens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantRoleTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    /** The status row in the app's words, outside composition. */
    private fun assistantHealth(facts: AssistantFacts) = dev.privateassistant.app.assist.assistantHealth(facts, app.resources)

    // --- What the status says (pure)

    private fun facts(
        available: Boolean = true,
        held: Boolean = false,
        holder: String? = null,
        bound: Boolean = false,
        otherHotword: Boolean = false,
    ) = AssistantFacts(roleAvailable = available, held = held, otherHolder = holder, bound = bound, otherHotword = otherHotword)

    @Test
    fun aTabletWithoutTheRoleShowsNothing() {
        assertNull(assistantHealth(facts(available = false)))
    }

    @Test
    fun holdingTheRoleWithTheServiceBoundIsWorking() {
        val item = assistantHealth(facts(held = true, bound = true))!!
        assertEquals(HealthItem.State.WORKING, item.state)
        assertEquals("This app", item.glance)
        assertEquals(SettingsSection.TABLET, item.section)
    }

    @Test
    fun heldButNotBoundSaysWhatStillWorks() {
        val item = assistantHealth(facts(held = true, bound = false))!!
        assertEquals(HealthItem.State.WAITING, item.state)
        assertTrue(item.detail, "gesture" in item.detail)
    }

    @Test
    fun anotherAssistantIsAProblemNamedAndExplained() {
        val item = assistantHealth(facts(holder = "Alexa"))!!
        assertEquals(HealthItem.State.PROBLEM, item.state)
        assertEquals("Alexa", item.glance)
        assertTrue(item.detail, "Alexa" in item.detail && "microphone" in item.detail)
        // Settings only: the household may choose to keep Alexa, so Home does not nag about it.
        assertFalse(item.showOnHome)
        assertEquals("Change", item.action)
    }

    @Test
    fun noAssistantAtAllIsNotSetUp() {
        val item = assistantHealth(facts())!!
        assertEquals(HealthItem.State.NOT_SET_UP, item.state)
        assertEquals("None", item.glance)
    }

    @Test
    fun anotherAppsWakeWordIsWarnedAboutEvenWhenThisAppIsTheAssistant() {
        val item = assistantHealth(facts(held = true, bound = true, otherHotword = true))!!
        assertEquals(HealthItem.State.PROBLEM, item.state)
        assertTrue(item.detail, "wake word" in item.detail && "microphone" in item.detail)
    }

    @Test
    fun theLinkTellsWhetherToWaitForTheBinding() {
        assertEquals(AssistantLink.NONE, AssistantLink.of(held = false, bound = false))
        assertEquals(AssistantLink.PENDING, AssistantLink.of(held = true, bound = false))
        assertEquals(AssistantLink.BOUND, AssistantLink.of(held = true, bound = true))
    }

    // --- Asking for the role (Robolectric)

    @Test
    fun theRoleIsAskedForFirstThenAndroidsAssistantSettings() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        val requests = app.assistantRoleRequests()
        assertNotNull("Android's own question comes first", requests.ask)
        assertEquals(
            listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS),
            requests.settings.map { it.action },
        )
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        assertNull("nothing to ask once held", app.assistantRoleRequests().ask)
        roles.removeAvailableRole(RoleManager.ROLE_ASSISTANT)
        assertNull("builds without the role go straight to the settings", app.assistantRoleRequests().ask)
    }

    // --- What makes the app qualify (AOSP AssistantRoleBehavior, Android 16)

    @Test
    fun theVoiceInteractionServiceQualifiesForTheRole() {
        val services = app.packageManager.queryIntentServices(
            Intent(VoiceInteractionService.SERVICE_INTERFACE).setPackage(app.packageName), PackageManager.GET_META_DATA,
        )
        val info = services.single().serviceInfo
        // Only the system may bind it.
        assertEquals(android.Manifest.permission.BIND_VOICE_INTERACTION, info.permission)
        assertTrue(info.exported)
        val parser = info.loadXmlMetaData(app.packageManager, VoiceInteractionService.SERVICE_META_DATA)
        assertNotNull("android.voice_interaction meta-data", parser)
        while (parser.next() != XmlPullParser.START_TAG) Unit
        assertEquals("voice-interaction-service", parser.name)
        val attrs = Xml.asAttributeSet(parser)
        val values = (0 until attrs.attributeCount).associate { attrs.getAttributeName(it) to attrs.getAttributeValue(it) }
        // The three AssistantRoleBehavior checks: a session service, a recognition service, and supportsAssist.
        assertNotNull(values["sessionService"])
        assertNotNull(values["recognitionService"])
        assertEquals("true", values["supportsAssist"])
        // Each named service exists in this app.
        for (name in listOf(values["sessionService"]!!, values["recognitionService"]!!)) {
            assertNotNull(name, app.packageManager.getServiceInfo(android.content.ComponentName(app, name), 0))
        }
    }

    @Test
    fun theDashboardAnswersTheAssistIntent() {
        // The other way to qualify, and what the assist gesture opens where Android does not bind the service.
        val found = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_ASSIST).setPackage(app.packageName), PackageManager.MATCH_DEFAULT_ONLY)
        assertEquals(MainActivity::class.java.name, found.single().activityInfo.name)
        assertTrue(found.single().activityInfo.exported)
    }

    // --- The assist gesture

    @Test
    fun theGestureOpensTheDashboardListening() {
        val intent = AssistEntry.intent(app)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.getBooleanExtra(ScreenWake.EXTRA_TURN_SCREEN_ON, false))
        assertTrue(AssistEntry.wantsListening(intent))
        assertTrue(AssistEntry.wantsListening(Intent(Intent.ACTION_ASSIST)))
        assertFalse(AssistEntry.wantsListening(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)))
        assertFalse(AssistEntry.wantsListening(null))
    }
}
