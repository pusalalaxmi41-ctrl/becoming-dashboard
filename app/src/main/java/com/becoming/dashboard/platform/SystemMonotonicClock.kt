package com.becoming.dashboard.platform

import android.os.SystemClock
import com.becoming.dashboard.domain.MonotonicClock

object SystemMonotonicClock : MonotonicClock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}
