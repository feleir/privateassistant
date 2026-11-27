package dev.privateassistant.app

import android.app.Application

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // Whatever started the process (an update, a reboot, an alarm, Android restarting it), the wake word should
        // come back without anyone opening the app.
        graph.voiceRestart.afterProcessStart()
    }
}
