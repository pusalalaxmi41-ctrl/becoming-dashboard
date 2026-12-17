package com.becoming.dashboard

import android.app.Application
import com.becoming.dashboard.platform.AppRuntimeGraph

class GuardianApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppRuntimeGraph.get(this)
    }
}
