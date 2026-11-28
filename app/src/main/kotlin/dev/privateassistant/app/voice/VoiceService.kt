package dev.privateassistant.app.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import dev.privateassistant.app.App
import dev.privateassistant.app.MainActivity
import dev.privateassistant.app.R

/**
 * Keeps the voice loop alive while the screen is off or another app is in
 * front. Android requires a visible notification for this; it also keeps the
 * microphone use honest.
 *
 * Android 14 and later refuse a microphone foreground service started while the app is in the background (after a
 * boot, an update or a restart by the system): [VoiceRestart] then brings the dashboard forward or shows a notice.
 */
class VoiceService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.voiceservice_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.voiceservice_listening_title))
            .setContentText(getString(R.string.voiceservice_listening_text))
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        val graph = (application as App).graph
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Android refuses microphone services started from the background (and a sticky restart is one).
            Log.w("VoiceService", "Could not start in foreground: ${e.javaClass.name}")
            stopSelf()
            graph.voiceRestart.refused()
            return START_NOT_STICKY
        }
        running = true
        graph.voiceRestart.started()
        graph.voice.start()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        (application as App).graph.voice.stop()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "voice"

        /** True while the service is in the foreground with the microphone. */
        @Volatile
        var running = false
            private set

        /** False when Android refused at once (a background start it does not allow at all). */
        fun start(context: Context): Boolean =
            runCatching { context.startForegroundService(Intent(context, VoiceService::class.java)) }
                .onFailure { Log.w("VoiceService", "Could not start: ${it.javaClass.name}") }
                .isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, VoiceService::class.java))
        }
    }
}
