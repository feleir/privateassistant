package dev.privateassistant.app

import android.Manifest
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.data.AppSettings
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.ui.AppRoot
import dev.privateassistant.app.ui.MicAction
import dev.privateassistant.app.ui.VoiceStage
import dev.privateassistant.app.ui.barFlags
import dev.privateassistant.app.ui.headline
import dev.privateassistant.app.ui.subline
import dev.privateassistant.app.ui.voiceViewOf
import dev.privateassistant.app.voice.VoiceNotice
import dev.privateassistant.app.voice.VoicePhase
import dev.privateassistant.app.voice.VoiceUiState
import dev.privateassistant.core.i18n.Say
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The voice state the screen draws from: what a notice is (its kind, not its words, decides how it is shown) and what
 * the assistant bar's round button says and does in each state.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-hdpi")
class VoiceUiStateTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val graph get() = ApplicationProvider.getApplicationContext<App>().graph

    private fun idleWith(notice: VoiceNotice) = VoiceUiState(phase = VoicePhase.IDLE, notice = notice, micActive = true)

    // --- Notices

    @Test
    fun theKindNotTheWordsDecidesMissedOrProblem() {
        assertEquals(VoiceStage.MISSED, voiceViewOf(idleWith(VoiceNotice(Say.Voice.mishear(), VoiceNotice.Kind.MISHEAR)))?.stage)
        assertEquals(VoiceStage.MISSED, voiceViewOf(idleWith(VoiceNotice(Say.Voice.noSpeech(), VoiceNotice.Kind.NO_SPEECH)))?.stage)
        assertEquals(VoiceStage.PROBLEM, voiceViewOf(idleWith(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE)))?.stage)
        // Words the screen has never seen (another language, a reworded reply) are still shown by their kind.
        assertEquals(VoiceStage.MISSED, voiceViewOf(idleWith(VoiceNotice("No te he entendido. Repítelo.", VoiceNotice.Kind.MISHEAR)))?.stage)
        assertEquals(VoiceStage.PROBLEM, voiceViewOf(idleWith(VoiceNotice(Say.Voice.mishear(), VoiceNotice.Kind.FAILURE)))?.stage)
    }

    /** After a mishear the microphone reopens by itself: the notice stays as the hint under "Listening…". */
    @Test
    fun aRetryKeepsTheNotice() {
        val retry = voiceViewOf(VoiceUiState(phase = VoicePhase.LISTENING, notice = VoiceNotice("Didn't catch that. Say it again.", VoiceNotice.Kind.MISHEAR), micActive = true))!!
        assertEquals(VoiceStage.LISTENING, retry.stage)
        assertEquals("Didn't catch that. Say it again.", retry.notice)
        assertEquals("Listening…", headline(context, retry))
        assertEquals("Didn't catch that. Say it again.", subline(context, retry, "hey computer"))
    }

    // --- The bar's flags and its round button

    @Test
    fun aFollowUpIsBusyButNotListening() {
        val f = barFlags(VoiceUiState(phase = VoicePhase.LISTENING, followUp = true, reply = "Ten past six.", micActive = true), AppSettings())
        assertTrue(f.followUp && f.busy && f.hasResult)
        assertFalse(f.listening)
        assertEquals(MicAction.STOP, f.micAction)
        // Without an answer on screen, a follow-up window is ordinary listening.
        val plain = barFlags(VoiceUiState(phase = VoicePhase.LISTENING, followUp = true, micActive = true), AppSettings())
        assertTrue(plain.listening && !plain.followUp)
    }

    @Test
    fun theRoundButtonDoesWhatItsNameSays() {
        fun action(voice: VoiceUiState, settings: AppSettings = AppSettings(voiceEnabled = true)) = barFlags(voice, settings).micAction
        assertEquals(MicAction.TALK, action(VoiceUiState(phase = VoicePhase.IDLE, micActive = true)))
        assertEquals(MicAction.STOP, action(VoiceUiState(phase = VoicePhase.THINKING, heard = "set a timer")))
        assertEquals(MicAction.INTERRUPT, action(VoiceUiState(phase = VoicePhase.SPEAKING, reply = "Ten past six.")))
        assertEquals(MicAction.STOP, action(VoiceUiState(phase = VoicePhase.SPEAKING, reply = "Ten past six."), AppSettings(voiceEnabled = true, interruptEnabled = false)))
        // Voice switched off in Settings: a tap turns it on. Only the microphone off (voice on): a tap tries to listen.
        assertEquals(MicAction.TURN_ON_VOICE, action(VoiceUiState(phase = VoicePhase.OFF), AppSettings(voiceEnabled = false)))
        assertEquals(MicAction.TALK, action(VoiceUiState(phase = VoicePhase.OFF)))
        // The name and the "double-tap to …" label say the same thing.
        assertEquals("Turn on voice", context.getString(MicAction.TURN_ON_VOICE.nameRes))
        assertEquals("Turn on voice", context.getString(MicAction.TURN_ON_VOICE.clickLabelRes))
    }

    /**
     * With voice switched off, a tap on the round button turns it on, and TalkBack's "double-tap to …" must say so.
     * It said "Talk" (an intended accessibility fix).
     */
    @Test
    fun withVoiceOffTheButtonsClickLabelSaysItTurnsVoiceOn() {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<App>()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        for (spec in listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT)) graph.models.showReadyForPreview(spec)
        graph.settings.update { it.copy(onboardingDone = true, lookupChoiceMade = true, homeLayout = "classic", voiceEnabled = false, theme = "midnight") }
        graph.voice.showForPreview(VoiceUiState(phase = VoicePhase.OFF))
        compose.setContent { AppRoot(graph, onVoiceSettingChanged = {}, nightOverride = false) }
        compose.waitForIdle()
        val button = compose.onNodeWithContentDescription("Turn on voice").fetchSemanticsNode()
        assertEquals("Turn on voice", button.config[SemanticsActions.OnClick].label)
    }
}
