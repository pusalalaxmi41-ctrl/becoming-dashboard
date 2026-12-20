package com.becoming.dashboard

import android.content.Context
import com.becoming.dashboard.platform.ShieldStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaptopUnlockTest {
    private val base = "http://192.0.2.1:7788"

    @Test fun unlockChecksActiveSessionEndpointAndTokenFreshness() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("shield_local", Context.MODE_PRIVATE)
        val started = System.currentTimeMillis() - 10_000
        val until = started + 300_000
        prefs.edit().clear().putBoolean("initialized_v12", true)
            .putString("laptopBaseUrl", base).putLong("panicUntil", until)
            .putLong("panicStartedEpochMs", started)
            .putLong("lastRemoteUnlockToken", started + 100).apply()
        val disabled = ShieldStore(context)
        disabled.applyLaptopSyncUnlockIfNew(started + 200, base)
        assertEquals(until, disabled.rules.value.panicUntil)
        prefs.edit().putBoolean("laptopSync", true).apply()
        val enabled = ShieldStore(context)
        enabled.applyLaptopSyncUnlockIfNew(started + 200, "http://192.0.2.2:7788")
        for (token in listOf(started - 1, started + 50, started + 100, Long.MAX_VALUE)) {
            enabled.applyLaptopSyncUnlockIfNew(token, base)
        }
        assertEquals(until, enabled.rules.value.panicUntil)
        enabled.applyLaptopSyncUnlockIfNew(started + 200, base)
        assertEquals(0L, enabled.rules.value.panicUntil)
        assertTrue(enabled.isInPostUnlockGracePeriod())
    }
}
