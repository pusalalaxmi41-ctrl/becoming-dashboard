package com.becoming.dashboard.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SystemClockAndBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val graph = AppRuntimeGraph.get(context)
        graph.dayTracker.refreshToday()
        graph.sessionCoordinator.onTick()
    }
}
