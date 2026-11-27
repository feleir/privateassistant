package dev.privateassistant.app.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import dev.privateassistant.app.App

/**
 * The app as the tablet's digital assistant (docs/SPEECH.md, "The tablet's assistant"). Android binds this service
 * while the app holds ROLE_ASSISTANT, for the user that is in front, and keeps it bound: after a boot once the user is
 * unlocked, after an update of the app, and when the role is given.
 *
 * It never opens the microphone. [VoiceService][dev.privateassistant.app.voice.VoiceService] stays its only owner (one
 * AudioRecord); the binding only lets that service start from the background ([dev.privateassistant.app.voice.VoiceRestart.assistantReady]).
 * Android's own hotword detection for assistants (HotwordDetectionService, AlwaysOnHotwordDetector) needs the privileged
 * MANAGE_HOTWORD_DETECTION and is not used.
 */
class AssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // Never receive the screen's text or a screenshot of the app in front when the gesture is used.
        runCatching { setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT) }
        bound = true
        Log.i(TAG, "Bound as the tablet's assistant")
        (application as? App)?.graph?.voiceRestart?.assistantReady()
    }

    override fun onShutdown() {
        bound = false
        Log.i(TAG, "No longer bound as the tablet's assistant")
        super.onShutdown()
    }

    /** The lock screen's assist button: the dashboard shows over the lock screen, listening. */
    override fun onLaunchVoiceAssistFromKeyguard() {
        AssistEntry.open(this)
    }

    companion object {
        private const val TAG = "Assistant"

        /** True while Android keeps this service bound, i.e. while the app is the active assistant. */
        @Volatile
        var bound = false
            private set
    }
}

/** Hosts the session Android shows for the assist gesture (long-press Home, or the corner swipe). */
class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

/**
 * The assist gesture. The app has its own full-screen listening UI on the dashboard, so the session draws nothing: it
 * brings the dashboard forward listening ([AssistEntry]) and goes.
 */
class AssistSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        AssistEntry.open(context)
        hide()
    }
}

/**
 * Named in the assistant's metadata because Android requires a recognition service there (AssistantRoleBehavior). From
 * Android 12 the system ignores it, so it is not exported, has no intent filter and is never offered to other apps as a
 * recogniser; if anything does reach it, it declines.
 */
class AssistRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit
}
