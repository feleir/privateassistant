package dev.privateassistant.app

import android.app.Application

/** Open only for the JVM tests' TestApp, which sets the test tablet's clock first and builds the graph with [graphOptions] of its own. */
open class App : Application() {
    lateinit var graph: AppGraph
        private set

    /** What the graph may do: on the tablet, start the drivers at once and reach the allowed hosts. */
    protected open val graphOptions = GraphOptions(startDrivers = true, online = { true })

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this, graphOptions)
        // Whatever started the process (an update, a reboot, an alarm, Android restarting it), the wake word should
        // come back without anyone opening the app.
        graph.voiceRestart.afterProcessStart()
    }
}
