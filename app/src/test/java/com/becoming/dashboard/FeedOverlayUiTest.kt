package com.becoming.dashboard

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import com.becoming.dashboard.domain.*
import com.becoming.dashboard.platform.FeedOverlayController
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h568dp-mdpi")
class FeedOverlayUiTest {
    @Test fun panicRefreshKeepsOneWindowAndLosingItCancelsEarlyExit() {
        val context = RuntimeEnvironment.getApplication()
        val shield = com.becoming.dashboard.platform.AppRuntimeGraph.get(context).shield
        shield.update { it.copy(protectPanic = true, laptopSyncEnabled = false) }
        shield.startPanic(5)
        var adds = 0
        var removes = 0
        lateinit var view: ViewGroup
        val window = Proxy.newProxyInstance(WindowManager::class.java.classLoader, arrayOf(WindowManager::class.java)) { _, method, args ->
            when (method.name) {
                "addView" -> {
                    adds++
                    view = args[0] as ViewGroup
                    val layout = args[1] as WindowManager.LayoutParams
                    assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, layout.type)
                    assertEquals(-1, layout.height)
                    assertEquals(-1, layout.width)
                }
                "removeViewImmediate" -> removes++
            }
            null
        } as WindowManager
        val overlay = FeedOverlayController(context, {}, {}, {}, {}, {})
        overlay.attachWindowManager(window)
        fun show() = overlay.showPanicBlackout("Manual", 300000, 0, { shield.extendActivePanic() }, {})
        fun control(label: String): TextView {
            val root = view.getChildAt(0) as ViewGroup
            return (0 until root.childCount).mapNotNull { root.getChildAt(it) as? TextView }
                .single { it.text.startsWith(label) }
        }
        show()
        control("End Panic early").performClick()
        repeat(25) { show() }
        assertEquals(1, adds)
        assertEquals(0, removes)
        assertFalse(control("Confirm in").isEnabled)
        control("Keep Panic on").performClick()
        control("End Panic early").performClick()
        overlay.clearAll()
        show()
        assertTrue(control("End Panic early").isEnabled)
        assertEquals(2, adds)
        assertEquals(1, removes)
    }

    @Test fun confirmedFeedWarningAndOptInCover() {
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        var view: View? = null
        var action = ""
        val window = Proxy.newProxyInstance(WindowManager::class.java.classLoader, arrayOf(WindowManager::class.java)) { _, method, args ->
            when (method.name) {
                "addView" -> view = args[0] as View
                "removeViewImmediate" -> view = null
            }
            null
        } as WindowManager
        val controller = FeedOverlayController(context, { action = "return" }, { action = "break" },
            { action = "extend" }, { action = "incorrect" }, { action = "end" })
        controller.attachWindowManager(window)
        fun render(seconds: Long, wind: Boolean = false, used: Boolean = false, enabled: Boolean = true) {
            val feed = FeedAllowanceSnapshot("s", if (seconds == 0L) FeedUiState.COVERED else FeedUiState.COUNTING,
                "Instagram Reels", "reels", seconds * 1000, used, emptySet())
            controller.render(ActiveSessionSnapshot(sessionUuid = "s", state = SessionLifecycleState.PAUSED,
                originDeviceId = "phone", taskTitle = "Edit a reel", plannedDurationMs = 60000,
                startedAtEpochMs = 0, feedAllowance = feed, isWindDown = wind, feedRemindersEnabled = enabled))
            shadowOf(Looper.getMainLooper()).idle()
        }
        render(102, enabled = false)
        assertNull(view)
        render(102)
        assertTrue(view!!.contentDescription.startsWith("Reels · 1:42 left"))
        fun color() = (view!!.background as GradientDrawable).color!!.defaultColor
        assertNotEquals(Color.parseColor("#FFCB72"), color())
        render(30)
        assertEquals(Color.parseColor("#FFCB72"), color())
        render(0)
        assertTrue(view!!.contentDescription.contains("0:00"))
        controller.isFeedCoverFeatureFlagEnabled = true
        render(0)
        fun children(): List<TextView> {
            val root = (view as ViewGroup).getChildAt(0) as ViewGroup
            return (0 until root.childCount).map { root.getChildAt(it) as TextView }.filter { it.visibility == View.VISIBLE }
        }
        assertTrue(children().any { it.text == "Edit a reel" })
        assertTrue(children().any { it.text == "Return to my task" })
        mapOf("Take a break" to "break", "Two more minutes" to "extend", "Incorrect match" to "incorrect",
            "End session" to "end").forEach { (label, expected) ->
            children().single { it.text == label }.performClick()
            assertEquals(expected, action)
        }
        render(0, wind = true, used = true)
        assertFalse(children().any { it.text == "Two more minutes" })
        children().single { it.text == "Continue wind-down" }.performClick()
        assertEquals("return", action)
    }
}
