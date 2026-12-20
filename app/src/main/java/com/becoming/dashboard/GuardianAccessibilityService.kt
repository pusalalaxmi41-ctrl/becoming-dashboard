package com.becoming.dashboard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.becoming.dashboard.domain.AutoPanicKeywords
import com.becoming.dashboard.domain.BlockReason
import com.becoming.dashboard.domain.ClassifierReason
import com.becoming.dashboard.domain.DestinationRules
import com.becoming.dashboard.domain.EverydayVisit
import com.becoming.dashboard.domain.SessionTransitionResult
import com.becoming.dashboard.domain.SocialApp
import com.becoming.dashboard.domain.SurfaceClassification
import com.becoming.dashboard.domain.WindowStructureObservation
import com.becoming.dashboard.platform.AppRuntimeGraph
import com.becoming.dashboard.platform.FeedOverlayController
import com.becoming.dashboard.platform.hours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.Locale

class GuardianAccessibilityService : AccessibilityService() {

    private companion object {
        val socialByPackage = SocialApp.values().associateBy { it.packageId }
    }

    private val graph by lazy { AppRuntimeGraph.get(this) }
    private val shield get() = graph.shield
    private val coordinator get() = graph.sessionCoordinator

    private var visit = EverydayVisit()
    private val handler = Handler(Looper.getMainLooper())
    private val deferredScan = Runnable { inspectActiveWindow() }
    private val periodicTick = Runnable { inspectActiveWindow() }

    private var lastTreeScanElapsed = 0L
    private var lastVisitSaveElapsed = 0L
    private var lastObservedPackage = ""
    private var dismissedFeedPackage: String? = null
    private var showingContentBlock = false
    private var usingFocusFeed = false
    private var feedVisible = false
    private var panicObserver: Job? = null
    private var emergencyScreen = false
    private var panicVisible = false

    private val overlay: FeedOverlayController by lazy {
        FeedOverlayController(
            context = this,
            onReturnToTask = { leaveForDashboard(if (usingFocusFeed) "focus" else "shield") },
            onTakeABreak = {
                if (usingFocusFeed) coordinator.takeABreakFromFeedCover()
                leaveForDashboard("focus")
            },
            onAllowTwoMoreMinutes = {
                if (usingFocusFeed) {
                    coordinator.grantFeedExtension()
                } else {
                    visit.extend(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                    visit.checkpoint()?.let(shield::saveVisit)
                }
                inspectActiveWindow()
            },
            onIncorrectMatch = {
                if (showingContentBlock) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    clearSurface()
                } else {
                    if (usingFocusFeed) coordinator.dismissIncorrectFeedMatch()
                    else dismissedFeedPackage = lastObservedPackage
                    clearSurface()
                }
            },
            onEndSession = { endFocusSession() }
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        visit = EverydayVisit(shield.loadVisit())
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            overlay.attachWindowManager(wm)
            graph.overlayController.attachWindowManager(wm)
        }
        shield.onServiceBoundChanged(true)
        panicObserver?.cancel()
        panicObserver = graph.appScope.launch(Dispatchers.Main.immediate) {
            shield.rules.map { it.panicUntil }.distinctUntilChanged().collect { inspectActiveWindow() }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        shield.onServiceBoundChanged(true)

        val rawEventPkg = event.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            rawEventPkg != packageName && !AutoPanicKeywords.isKeyboardPackage(rawEventPkg)
        ) {
            emergencyScreen = isEmergencyScreen(rawEventPkg, event.className?.toString().orEmpty())
        }
        if (shield.rules.value.panicUntil > System.currentTimeMillis()) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || !panicVisible
            ) inspectActiveWindow()
            return
        }
        val effectivePkg = if (AutoPanicKeywords.isKeyboardPackage(rawEventPkg)) {
            resolveForegroundAppRoot().second
        } else {
            rawEventPkg
        }

        // Never inspect our own app, Android Settings, Phone/Calls, WhatsApp, Calculator, ChatGPT, or Claude
        if (effectivePkg == packageName.lowercase(Locale.ROOT)) {
            clearSurface()
            return
        }

        val rules = shield.rules.value
        val nowEpoch = System.currentTimeMillis()

        // Inspect typing and suggestion events before scheduling a tree traversal.
        val eventType = event.eventType
        val isDirectTextOrClick =
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED

        // IMEs and some Chrome versions omit the text event's source. Read only
        // the focused, recognized search field in the foreground app in that case.
        if (isDirectTextOrClick &&
            nowEpoch >= rules.panicUntil &&
            !shield.isInPostUnlockGracePeriod(nowEpoch) &&
            AutoPanicKeywords.detectionEnabledFor(effectivePkg, rules)
        ) {
            val source = event.source
            val direct = isSafeSearchSource(source, effectivePkg)
            val field = when {
                direct -> source
                source == null || AutoPanicKeywords.isKeyboardPackage(rawEventPkg) -> {
                    val root = resolveForegroundAppRoot().first
                    root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { isSafeSearchSource(it, effectivePkg) }
                }
                else -> null
            }
            if (field != null) {
                val values = if (direct) {
                    event.text.orEmpty() + listOfNotNull(field.text, event.contentDescription.takeIf {
                        eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
                    })
                } else listOfNotNull(field.text)
                if (values.any { DestinationRules.evaluateAddressOrSearchQuery(it.toString(), rules)?.restricted == true }) {
                    handleMatchedTriggerContent(effectivePkg, "Search / Click Shield")
                    clearMatchedField(field, effectivePkg)
                    return
                }
            }
        }

        val isWindowSwitch = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!isWindowSwitch && nowElapsed - lastTreeScanElapsed < 16L) {
            handler.removeCallbacks(deferredScan)
            handler.postAtTime(deferredScan, SystemClock.uptimeMillis() + 16L - (nowElapsed - lastTreeScanElapsed))
            return
        }
        inspectActiveWindow()
    }

    private fun isSafeSearchSource(src: AccessibilityNodeInfo?, effectivePkg: String): Boolean {
        if (src == null) return false
        if (src.packageName?.toString() != effectivePkg || !isSearchField(src)) return false
        var ancestor = src.parent
        var depth = 0
        while (ancestor != null && depth++ < 16) {
            if (privateContainer(ancestor.viewIdResourceName.orEmpty().lowercase(Locale.ROOT))) return false
            ancestor = ancestor.parent
        }
        return ancestor == null
    }

    private fun isSearchField(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return false
        val id = node.viewIdResourceName.orEmpty().lowercase(Locale.ROOT)
        if (privateContainer(id)) return false
        val cls = node.className?.toString().orEmpty().lowercase(Locale.ROOT)
        if (isSearchSignal(id, cls)) return true
        if (node.isEditable) {
            val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty().lowercase(Locale.ROOT) else ""
            val desc = node.contentDescription?.toString().orEmpty().lowercase(Locale.ROOT)
            val meta = "$hint $desc"
            if (!privateContainer(meta) && listOf("search", "url", "website", "address").any(meta::contains)) {
                return true
            }
        }
        return false
    }

    private fun inspectActiveWindow() {
        handler.removeCallbacks(deferredScan)
        handler.removeCallbacks(periodicTick)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowInstant = Instant.now()
        val nowEpoch = nowInstant.toEpochMilli()
        lastTreeScanElapsed = nowElapsed

        // 1. Always keep lock screen, screen-off, and active phone/VoIP calls completely clear
        val audioMode = getSystemService(AudioManager::class.java)?.mode
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive == true
        val keyguardLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val rules = shield.rules.value
        val panicActive = nowEpoch < rules.panicUntil
        if (!interactive || keyguardLocked || audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_RINGTONE || audioMode == AudioManager.MODE_IN_COMMUNICATION || emergencyScreen
        ) {
            clearSurface()
            if (panicActive) handler.postDelayed(periodicTick, 1000L)
            return
        }
        if (panicActive) {
            if (!panicVisible) leaveFeed()
            panicVisible = true
            showingContentBlock = false
            overlay.showPanicBlackout(
                reasonLabel = "Panic Shield active",
                remainingMs = rules.panicUntil - nowEpoch,
                breathStep = ((nowElapsed / 1000L) % 16).toInt(),
                onExtendFiveMinutes = { shield.extendActivePanic(5) },
                onOpenShield = { leaveForDashboard("shield") }
            )
            handler.postDelayed(periodicTick, 1000L)
            return
        }
        if (panicVisible) clearSurface()
        val (root, resolvedPkg) = resolveForegroundAppRoot()
        val pkg = resolvedPkg.lowercase(Locale.ROOT)
        if (pkg.isEmpty() || AutoPanicKeywords.isExcludedSafePackage(pkg)) {
            clearSurface()
            return
        }
        if (pkg != lastObservedPackage) {
            dismissedFeedPackage = null
            showingContentBlock = false
            lastObservedPackage = pkg
        }
        val session = coordinator.session.value
        val inFocus = session?.isActiveOnDevice == true && session.feedRemindersEnabled
        val social = socialByPackage[pkg]

        // 3. Automatic Panic Simulator: Browser URL Bar, Search Bars & Viewport Keyword Check
        val shouldScanTriggers = !shield.isInPostUnlockGracePeriod(nowEpoch) &&
            AutoPanicKeywords.detectionEnabledFor(pkg, rules)

        if (root != null && shouldScanTriggers) {
            val searchFields = mutableListOf<AccessibilityNodeInfo>()
            val searchValues = mutableListOf<String>()
            val viewportSb = StringBuilder(1024)
            val visited = intArrayOf(0)
            collectWindowSearchAndViewportSignals(root, pkg, searchFields, searchValues, viewportSb, 0, visited)

            val searchMatched = searchValues.any { DestinationRules.evaluateAddressOrSearchQuery(it, rules)?.restricted == true }

            val viewportStr = viewportSb.toString().trim()
            val viewportMatched = !searchMatched &&
                viewportStr.isNotEmpty() &&
                AutoPanicKeywords.matchesViewportContent(viewportStr, pkg, rules)

            if (searchMatched || viewportMatched) {
                handleMatchedTriggerContent(
                    effectivePkg = pkg,
                    reasonCategory = if (searchMatched) "Search Bar Shield" else "Restricted Content Shield"
                )
                if (searchMatched) searchFields.forEach { clearMatchedField(it, pkg) }
                return
            }
        }

        // 4. Always-Blocked & Scheduled Bedtime Social App Check
        val hours = if (rules.bedtimeEnabled) shield.plan.value?.hours(rules.releaseTime) else null
        val appBlockReason = rules.appBlock(social, nowInstant, hours)
        if (appBlockReason != null) {
            leaveFeed()
            showingContentBlock = true
            val title = when (appBlockReason) {
                BlockReason.BEDTIME -> "Time to wind down"
                BlockReason.ALWAYS -> "App paused"
                BlockReason.PANIC -> "Panic is active"
                BlockReason.CONTENT -> "This destination matches a rule"
            }
            val detail = when (appBlockReason) {
                BlockReason.BEDTIME -> "${social?.label ?: "This app"} is paused until ${rules.releaseTime}."
                BlockReason.ALWAYS -> "${social?.label ?: "This app"} is on your Always Pause list."
                BlockReason.PANIC -> "${social?.label ?: "This app"} is paused during Panic."
                BlockReason.CONTENT -> "A private Shield rule matched on this phone."
            }
            overlay.showBlock(
                title = title,
                detail = detail,
                dark = appBlockReason == BlockReason.BEDTIME,
                chrome = AutoPanicKeywords.isBrowserPackage(pkg),
                onOpenShield = { leaveForDashboard("shield") },
                onChromeBack = { performGlobalAction(GLOBAL_ACTION_BACK) }
            )
            handler.postDelayed(periodicTick, 1000L)
            return
        }
        showingContentBlock = false

        // 5. Independent Everyday & Focus Reels / Shorts 2-Minute Shared Allowance
        val watchFeed = (inFocus || rules.everyday) &&
            (social == SocialApp.INSTAGRAM || social == SocialApp.YOUTUBE)
        if (root == null || !watchFeed || dismissedFeedPackage == pkg) {
            clearSurface()
            return
        }

        if (!inFocus && !feedVisible && visit.checkpoint() != null && !shield.hasVisit()) {
            visit = EverydayVisit()
        }

        val viewIds = linkedSetOf<String>()
        val selectedTabs = linkedSetOf<String>()
        collectStructuralCuesOnly(root, viewIds, selectedTabs, 0, intArrayOf(0))
        val observation = WindowStructureObservation(
            packageName = pkg,
            windowClassName = root.className?.toString(),
            viewIdTokens = viewIds,
            selectedTabLabels = selectedTabs
        )

        if (usingFocusFeed != inFocus) leaveFeed()
        usingFocusFeed = inFocus
        overlay.isFeedCoverFeatureFlagEnabled = graph.coverEnabled

        if (inFocus) {
            val current = coordinator.onWindowObservation(observation)
            val feed = current?.feedAllowance
            feedVisible = feed?.activeFeedLabel != null
            if (current == null || graph.shadowMode) {
                overlay.clearAll()
            } else {
                overlay.render(current)
            }
        } else {
            val classification = graph.classifier.classify(observation)
            val snapshot = visit.observe(classification, pkg, nowElapsed, nowEpoch)
            val wasVisible = feedVisible
            feedVisible = classification is SurfaceClassification.FeedActive
            if (wasVisible != feedVisible || (feedVisible && nowElapsed - lastVisitSaveElapsed >= 5000L)) {
                visit.checkpoint()?.let(shield::saveVisit)
                lastVisitSaveElapsed = nowElapsed
            }
            if (graph.shadowMode) {
                overlay.clearAll()
            } else {
                overlay.renderEverydayFeed(snapshot, graph.coverEnabled)
            }
        }

        if (feedVisible) {
            handler.postDelayed(periodicTick, 1000L)
        }
    }

    /**
     * Multi-window safe foreground resolver for real phones (Vivo, Samsung, Xiaomi, Pixel).
     * Never uses `.singleOrNull` so edge panels, launchers, overlays, and Gboard IME never break detection.
     */
    private fun resolveForegroundAppRoot(): Pair<AccessibilityNodeInfo?, String> {
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        val activePkg = activeRoot?.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (activeRoot != null &&
            activePkg.isNotEmpty() &&
            !AutoPanicKeywords.isKeyboardPackage(activePkg) &&
            !activePkg.contains("systemui") && !isSidebarPackage(activePkg)
        ) {
            return activeRoot to activePkg
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val allWindows = runCatching { windows }.getOrNull().orEmpty()
            val appWindows = allWindows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val ordered = appWindows.sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer }
            )
            for (win in ordered) {
                val wRoot = runCatching { win.root }.getOrNull() ?: continue
                val wPkg = wRoot.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
                if (wPkg.isNotEmpty() &&
                    !AutoPanicKeywords.isKeyboardPackage(wPkg) &&
                    !wPkg.contains("systemui") &&
                    !isSidebarPackage(wPkg)
                ) {
                    return wRoot to wPkg
                }
            }
        }

        return activeRoot to activePkg
    }

    private fun collectWindowSearchAndViewportSignals(
        node: AccessibilityNodeInfo?,
        pkgName: String,
        searchFields: MutableList<AccessibilityNodeInfo>,
        searchValues: MutableList<String>,
        viewportSb: StringBuilder,
        depth: Int,
        visitedCount: IntArray
    ) {
        if (node == null || depth > 8 || visitedCount[0] > 75 || !node.isVisibleToUser) return
        val nodePkg = node.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (nodePkg != pkgName) return
        visitedCount[0]++

        val viewId = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
        if (privateContainer(viewId)) return

        val isSearchNode = isSearchField(node)
        val viewportAllowed = AutoPanicKeywords.isBrowserPackage(pkgName) ||
            pkgName.contains("youtube") || pkgName.contains("pinterest")
        if (!node.isPassword && (isSearchNode || viewportAllowed && !node.isEditable)) {
            if (isSearchNode && node.isEditable) searchFields.add(node)
            val textCs = node.text
            val descCs = node.contentDescription
            if (textCs != null) {
                if (isSearchNode) searchValues.add(textCs.take(4096).toString())
                if (viewportSb.length < 1800) viewportSb.append(textCs).append(' ')
            }
            if (descCs != null) {
                if (isSearchNode) searchValues.add(descCs.take(4096).toString())
                if (viewportSb.length < 1800) viewportSb.append(descCs).append(' ')
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (visitedCount[0] > 75) break
            collectWindowSearchAndViewportSignals(
                node.getChild(i),
                pkgName,
                searchFields,
                searchValues,
                viewportSb,
                depth + 1,
                visitedCount
            )
        }
    }

    private fun clearMatchedField(node: AccessibilityNodeInfo?, pkg: String) {
        if (node == null || !node.isEditable || node.packageName?.toString() != pkg || !isSearchField(node)) return
        if (DestinationRules.evaluateAddressOrSearchQuery(node.text?.toString().orEmpty(), shield.rules.value)?.restricted != true) return
        runCatching {
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    private fun handleMatchedTriggerContent(effectivePkg: String, reasonCategory: String) {
        leaveFeed()
        vibrateBrief()
        val surface = scrubbedSurfaceLabel(effectivePkg)
        val startedPanic = shield.triggerAutoPanicIncident("$reasonCategory ($surface)")

        val updatedRules = shield.rules.value
        val now = System.currentTimeMillis()
        if (startedPanic || now < updatedRules.panicUntil) {
            inspectActiveWindow()
        } else {
            showingContentBlock = true
            overlay.showBlock(
                title = "Restricted search or site blocked",
                detail = "A private Shield rule matched in $surface.",
                dark = true,
                chrome = true,
                onOpenShield = { leaveForDashboard("shield") },
                onChromeBack = {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    clearSurface()
                }
            )
        }
    }

    private fun scrubbedSurfaceLabel(pkg: String): String = when {
        pkg.contains("chrome") -> "Chrome"
        pkg.contains("pinterest") -> "Pinterest"
        pkg.contains("youtube") -> "YouTube"
        pkg.contains("instagram") -> "Instagram"
        pkg.contains("twitter") -> "X"
        pkg.contains("googlequicksearchbox") -> "Google Search"
        pkg.contains("facebook") -> "Facebook"
        pkg.contains("snapchat") -> "Snapchat"
        pkg.contains("browser") || pkg.contains("brave") || pkg.contains("firefox") -> "Browser"
        else -> "Protected App"
    }

    private fun vibrateBrief() {
        runCatching {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(200L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(200L)
            }
        }
    }

    private fun collectStructuralCuesOnly(
        node: AccessibilityNodeInfo?,
        viewIds: MutableSet<String>,
        selectedTabs: MutableSet<String>,
        depth: Int,
        visited: IntArray
    ) {
        if (node == null || depth > 7 || visited[0] > 60 || !node.isVisibleToUser) return
        visited[0]++

        node.viewIdResourceName?.let { id ->
            if (id.isNotBlank()) viewIds.add(id)
        }
        if (node.isSelected) {
            val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT)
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

    private fun leaveFeed() {
        if (!feedVisible) return
        val outside = WindowStructureObservation("")
        if (usingFocusFeed) {
            coordinator.onWindowObservation(outside)
        } else {
            visit.observe(
                SurfaceClassification.NotFeed(ClassifierReason.PACKAGE_NOT_SELECTED),
                "",
                SystemClock.elapsedRealtime(),
                System.currentTimeMillis()
            )
            visit.checkpoint()?.let(shield::saveVisit)
        }
        feedVisible = false
    }

    private fun clearSurface() {
        panicVisible = false
        handler.removeCallbacks(deferredScan)
        handler.removeCallbacks(periodicTick)
        leaveFeed()
        showingContentBlock = false
        overlay.clearAll()
    }

    private fun leaveForDashboard(destination: String) {
        clearSurface()
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                if (destination == "focus") {
                    action = MainActivity.RETURN_TO_FOCUS
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("destination", destination)
            })
        }
    }

    private fun endFocusSession() {
        val result = coordinator.endSessionEarly("Ended from feed cover")
        if (result is SessionTransitionResult.Success) {
            graph.appScope.launch(Dispatchers.IO) {
                graph.repository.commitFinishedFocusSession(result.snapshot, graph.dayTracker.todayKey.value)
                if (coordinator.session.value?.sessionUuid == result.snapshot.sessionUuid) {
                    coordinator.clearFinishedSession()
                }
            }
        }
        leaveForDashboard("focus")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        panicObserver?.cancel()
        shield.onServiceBoundChanged(false)
        clearSurface()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {
        clearSurface()
    }

    override fun onDestroy() {
        panicObserver?.cancel()
        shield.onServiceBoundChanged(false)
        clearSurface()
        super.onDestroy()
    }
}


internal fun isEmergencyScreen(pkg: String, cls: String): Boolean {
    val systemDialer = pkg in setOf("com.android.phone", "com.android.dialer", "com.google.android.dialer",
        "com.android.emergency", "com.android.systemui", "com.samsung.android.dialer", "com.samsung.android.app.telephonyui")
    return systemDialer && cls.contains("emergency", ignoreCase = true)
}

internal fun isSearchSignal(id: String, cls: String): Boolean {
    if (privateContainer(id)) return false
    val fieldId = id.substringAfterLast('/')
    return listOf("url_bar", "urlbar", "toolbarurl", "toolbar_url", "location_bar", "address_bar", "omnibox", "search_box",
        "search_bar", "search_edit", "search_input", "search_src_text", "search_field", "query", "suggestion",
        "typeahead").any(fieldId::contains) || fieldId == "search" ||
        cls.contains("searchview")
}

private fun isSidebarPackage(pkg: String): Boolean =
    pkg.contains("sidebar") || pkg.contains("edgepanel") || pkg.contains("cocktailbar")

private val privateFieldTokens = listOf("message", "chat", "thread", "direct", "comment", "reply", "password")
private fun privateContainer(id: String): Boolean = privateFieldTokens.any(id::contains)
