package com.becoming.dashboard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.becoming.dashboard.domain.WindowStructureObservation
import com.becoming.dashboard.platform.AppRuntimeGraph

/**
 * Scrubbed platform observation adapter for Feed Allowance reminders.
 * - Active ONLY when the user has started a Focus Session with feedRemindersEnabled == true.
 * - Extracts strictly structural view IDs and selected tab labels for Instagram Reels & YouTube Shorts.
 * - NEVER reads or stores DMs, private messages, search queries, or typed inputs.
 */
class GuardianAccessibilityService : AccessibilityService() {

    private var lastObservationTimeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val graph = AppRuntimeGraph.get(this)
        if (wm != null) {
            graph.overlayController.attachWindowManager(wm)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val graph = AppRuntimeGraph.get(this)
        val activeSession = graph.sessionCoordinator.session.value

        // Fast exit (<0.05ms): Do zero node traversal when no session is active or preset has feedRemindersEnabled == false!
        if (activeSession == null || !activeSession.isActiveOnDevice || !activeSession.feedRemindersEnabled) {
            graph.overlayController.clearAll()
            return
        }

        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && now - lastObservationTimeMs < 250L) {
            return
        }
        lastObservationTimeMs = now

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == "com.becoming.dashboard") return

        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val isLocked = km?.isKeyguardLocked == true
        val isInCall = am?.mode == AudioManager.MODE_IN_CALL || am?.mode == AudioManager.MODE_IN_COMMUNICATION

        var isSplitScreen = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val appWindows = runCatching {
                windows?.count { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: 1
            }.getOrDefault(1)
            if (appWindows > 1) isSplitScreen = true
        }

        val viewIds = linkedSetOf<String>()
        val selectedTabs = linkedSetOf<String>()
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (root != null && (pkg == "com.instagram.android" || pkg == "com.google.android.youtube")) {
            val visited = intArrayOf(0)
            collectStructuralCuesOnly(root, viewIds, selectedTabs, 0, visited)
        }

        val obs = WindowStructureObservation(
            packageName = pkg,
            windowClassName = event.className?.toString(),
            viewIdTokens = viewIds,
            selectedTabLabels = selectedTabs,
            isDeviceLocked = isLocked,
            isInCall = isInCall,
            isSplitScreen = isSplitScreen
        )

        val updated = graph.sessionCoordinator.onWindowObservation(obs)
        graph.overlayController.render(updated)
    }

    private fun collectStructuralCuesOnly(
        node: AccessibilityNodeInfo?,
        viewIds: MutableSet<String>,
        selectedTabs: MutableSet<String>,
        depth: Int,
        visited: IntArray
    ) {
        if (node == null || depth > 7 || visited[0] > 60) return
        visited[0]++

        node.viewIdResourceName?.let { id ->
            if (id.isNotBlank()) viewIds.add(id)
        }
        if (node.isSelected) {
            val desc = node.contentDescription?.toString()?.trim()?.lowercase()
            if (desc == "reels" || desc == "shorts") {
                selectedTabs.add(desc)
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (visited[0] > 60) break
            collectStructuralCuesOnly(node.getChild(i), viewIds, selectedTabs, depth + 1, visited)
        }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        val graph = AppRuntimeGraph.get(this)
        graph.overlayController.clearAll()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {
        AppRuntimeGraph.get(this).overlayController.clearAll()
    }
}
