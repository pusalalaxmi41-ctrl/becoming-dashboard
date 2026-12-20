package com.becoming.dashboard

import android.app.Application
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.becoming.dashboard.platform.AppRuntimeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ShieldTypingEventTest {
    @Test fun chromeTypingStartsOnePanicOnlyForRecognizedRestrictedSearch() {
        val lifecycle = Robolectric.buildService(GuardianAccessibilityService::class.java).create()
        val service = lifecycle.get()
        // The test runner can reuse Kotlin singleton state across Android sandboxes.
        AppRuntimeGraph::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
        service.getSharedPreferences("shield_local", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val store = AppRuntimeGraph.get(service).shield
        assertEquals("fresh Shield fixture", 0L, store.rules.value.panicUntil)
        store.update {
            it.copy(autoPanic = true, chromeEnabled = true, laptopSyncEnabled = false,
                phrases = setOf("test restricted phrase"))
        }
        fun type(resource: String, value: String) {
            val field = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.widget.EditText"
                viewIdResourceName = "com.android.chrome:id/$resource"
                isEditable = true
                text = value
            }
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED).apply {
                packageName = field.packageName
                className = field.className
                text.add(value)
            }
            shadowOf(event).setSourceNode(field)
            service.onAccessibilityEvent(event)
        }
        try {
            type("url_bar", "train times")
            type("message_composer", "test restricted phrase")
            assertEquals(0L, store.rules.value.panicUntil)
            type("url_bar", "test restricted phrase")
            val deadline = store.rules.value.panicUntil
            assertTrue(deadline > System.currentTimeMillis())
            type("url_bar", "test restricted phrase")
            assertEquals(deadline, store.rules.value.panicUntil)
            assertEquals(1, store.rules.value.autoStrikeCount)
        } finally {
            lifecycle.destroy()
        }
    }
}
