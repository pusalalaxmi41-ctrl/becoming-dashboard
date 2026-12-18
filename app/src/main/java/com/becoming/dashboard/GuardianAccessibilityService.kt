package com.becoming.dashboard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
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
import com.becoming.dashboard.domain.ShieldRules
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
    private val periodicTick = Runnable { inspectActiveWindow() }

    private var lastTreeScanElapsed = 0L
    private var lastVisitSaveElapsed = 0L
    private var lastActiveAppPackage = ""
    private var lastObservedPackage = ""
    private var dismissedFeedPackage: String? = null
    private var showingContentBlock = false
    private var usingFocusFeed = false
    private var feedVisible = false
    private var breathStep = 0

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
        inspectActiveWindow()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        shield.onServiceBoundChanged(true)

        val rawEventPkg = event.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (rawEventPkg.isNotEmpty() &&
            !AutoPanicKeywords.isKeyboardPackage(rawEventPkg) &&
            !rawEventPkg.contains("systemui") &&
            rawEventPkg != packageName.lowercase(Locale.ROOT)
        ) {
            lastActiveAppPackage = rawEventPkg
        }

        val effectivePkg = if (AutoPanicKeywords.isKeyboardPackage(rawEventPkg)) {
            lastActiveAppPackage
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

        // =========================================================================
        // STEP 1 (<0.2ms ZERO-IPC FAST PATH): Direct Typing / Click / Search Inspection
        // Catches trigger searches in Chrome, Google Search, Pinterest, YouTube, X, & Browsers
        // even while Gboard soft keyboard is open on top!
        // =========================================================================
        val eventType = event.eventType
        val isDirectTextOrClick =
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED

        if (isDirectTextOrClick &&
            nowEpoch >= rules.panicUntil &&
            !shield.isInPostUnlockGracePeriod(nowEpoch) &&
            (rules.chromeEnabled || rules.searchAppsAutoPanicEnabled) &&
            AutoPanicKeywords.isSupportedSearchOrBrowserPackage(effectivePkg) &&
            isSafeToCheckEventAsSearch(event, effectivePkg)
        ) {
            val fastBuf = StringBuilder(128)
            event.text?.forEach { t ->
                if (t != null) fastBuf.append(t).append(' ')
            }
            if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && event.contentDescription != null) {
                fastBuf.append(event.contentDescription).append(' ')
            }
            val fastStr = fastBuf.toString().trim()
            if (fastStr.length >= 3 && AutoPanicKeywords.matchesSearchQuery(fastStr, rules)) {
                val activeRoot = resolveForegroundAppRoot().first
                clearEditableSearchFields(activeRoot)
                handleMatchedTriggerContent(rules, effectivePkg, "Search / Click Shield")
                return
            }
        }

        val isWindowSwitch = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!isWindowSwitch && nowElapsed - lastTreeScanElapsed < 180L) {
            return
        }
        inspectActiveWindow()
    }

    private fun isSafeToCheckEventAsSearch(event: AccessibilityEvent, effectivePkg: String): Boolean {
        val isSocialWithChats = effectivePkg.contains("instagram") ||
            effectivePkg.contains("twitter") ||
            effectivePkg.contains("facebook") ||
            effectivePkg.contains("snapchat")
        if (!isSocialWithChats) return true

        val src = runCatching { event.source }.getOrNull() ?: return false
        val vid = src.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
        val cls = src.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        val isChatComposer = vid.contains("message") ||
            vid.contains("chat") ||
            vid.contains("thread") ||
            vid.contains("direct") ||
            vid.contains("comment") ||
            vid.contains("reply")
        if (isChatComposer) return false
        return vid.contains("search") ||
            vid.contains("query") ||
            vid.contains("explore") ||
            (src.isEditable && cls.contains("search"))
    }

    private fun inspectActiveWindow() {
        handler.removeCallbacks(periodicTick)
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowInstant = Instant.now()
        val nowEpoch = nowInstant.toEpochMilli()
        lastTreeScanElapsed = nowElapsed

        // 1. Always keep lock screen, screen-off, and active phone/VoIP calls completely clear
        val audioMode = getSystemService(AudioManager::class.java)?.mode
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive == true
        val keyguardLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (!interactive || keyguardLocked ||
            audioMode == AudioManager.MODE_IN_CALL ||
            audioMode == AudioManager.MODE_IN_COMMUNICATION
        ) {
            clearSurface()
            return
        }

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

        val rules = shield.rules.value
        val session = coordinator.session.value
        val inFocus = session?.isActiveOnDevice == true && session.feedRemindersEnabled
        val social = socialByPackage[pkg]

        // 2. Active Panic Check (blocks selected social apps + browsers when fullScreenPanicLock is enabled)
        if (nowEpoch < rules.panicUntil) {
            val blockedByPanic = (social != null && social in rules.selected) ||
                (rules.fullScreenPanicLock && AutoPanicKeywords.isSupportedSearchOrBrowserPackage(pkg))
            if (blockedByPanic) {
                leaveFeed()
                showingContentBlock = false
                breathStep = (breathStep + 1) % 16
                overlay.showPanicBlackout(
                    reasonLabel = "PANIC SHIELD ACTIVE · ${scrubbedSurfaceLabel(pkg)}",
                    remainingMs = rules.panicUntil - nowEpoch,
                    breathStep = breathStep,
                    onExtendFiveMinutes = {
                        shield.extendActivePanic(5)
                        inspectActiveWindow()
                    },
                    onOpenShield = { leaveForDashboard("shield") }
                )
                handler.postDelayed(periodicTick, 1000L)
                return
            }
        }

        // 3. Automatic Panic Simulator: Browser URL Bar, Search Bars & Viewport Keyword Check
        val shouldScanTriggers = !shield.isInPostUnlockGracePeriod(nowEpoch) &&
            (rules.chromeEnabled || rules.searchAppsAutoPanicEnabled) &&
            AutoPanicKeywords.isSupportedSearchOrBrowserPackage(pkg)

        if (root != null && shouldScanTriggers) {
            val screenHeight = resources.displayMetrics.heightPixels.takeIf { it > 0 } ?: 2400
            val searchSb = StringBuilder(256)
            val viewportSb = StringBuilder(1024)
            val visited = intArrayOf(0)
            collectWindowSearchAndViewportSignals(root, pkg, screenHeight, searchSb, viewportSb, 0, visited)

            val searchStr = searchSb.toString().trim()
            val searchMatched = searchStr.isNotEmpty() &&
                (DestinationRules.evaluateAddressOrSearchQuery(searchStr, rules)?.restricted == true)

            val viewportStr = viewportSb.toString().trim()
            val viewportMatched = !searchMatched &&
                viewportStr.isNotEmpty() &&
                AutoPanicKeywords.matchesViewportContent(viewportStr, pkg, rules)

            if (searchMatched || viewportMatched) {
                clearEditableSearchFields(root)
                handleMatchedTriggerContent(
                    rules = rules,
                    effectivePkg = pkg,
                    reasonCategory = if (searchMatched) "Search Bar Shield" else "Restricted Content Shield"
                )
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
            !activePkg.contains("systemui") &&
            activePkg != packageName.lowercase(Locale.ROOT)
        ) {
            lastActiveAppPackage = activePkg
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
                    !wPkg.contains("launcher") &&
                    wPkg != packageName.lowercase(Locale.ROOT)
                ) {
                    lastActiveAppPackage = wPkg
                    return wRoot to wPkg
                }
            }
        }

        return activeRoot to lastActiveAppPackage
    }

    private fun collectWindowSearchAndViewportSignals(
        node: AccessibilityNodeInfo?,
        pkgName: String,
        screenHeight: Int,
        searchBarSb: StringBuilder,
        viewportSb: StringBuilder,
        depth: Int,
        visitedCount: IntArray
    ) {
        if (node == null || depth > 8 || visitedCount[0] > 75 || !node.isVisibleToUser) return
        val nodePkg = node.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (nodePkg == packageName.lowercase(Locale.ROOT)) return
        visitedCount[0]++

        val viewId = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()
        val isChatNode = viewId.contains("message") ||
            viewId.contains("chat") ||
            viewId.contains("thread") ||
            viewId.contains("direct")
        if (isChatNode) return

        val textCs = node.text
        val descCs = node.contentDescription
        if (!node.isPassword && (textCs != null || descCs != null)) {
            val cls = node.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
            var isSearchNode = node.isEditable ||
                cls.contains("edittext") ||
                cls.contains("autocomplete") ||
                cls.contains("search") ||
                viewId.contains("url_bar") ||
                viewId.contains("omnibox") ||
                viewId.contains("search") ||
                viewId.contains("query") ||
                viewId.contains("url") ||
                viewId.contains("suggestion") ||
                viewId.contains("typeahead")

            if (!isSearchNode && (pkgName.contains("pinterest") || pkgName.contains("chrome") || pkgName.contains("googlequicksearchbox"))) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (bounds.top >= 0 && bounds.bottom in 1..(screenHeight * 0.18f).toInt()) {
                    isSearchNode = true
                }
            }

            if (textCs != null) {
                if (isSearchNode && searchBarSb.length < 400) searchBarSb.append(textCs).append(' ')
                if (viewportSb.length < 1800) viewportSb.append(textCs).append(' ')
            }
            if (descCs != null) {
                if (isSearchNode && searchBarSb.length < 400) searchBarSb.append(descCs).append(' ')
                if (viewportSb.length < 1800) viewportSb.append(descCs).append(' ')
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (visitedCount[0] > 75) break
            collectWindowSearchAndViewportSignals(
                node.getChild(i),
                pkgName,
                screenHeight,
                searchBarSb,
                viewportSb,
                depth + 1,
                visitedCount
            )
        }
    }

    private fun clearEditableSearchFields(node: AccessibilityNodeInfo?, depth: Int = 0) {
        if (node == null || depth > 7) return
        runCatching {
            if (node.isEditable && !node.isPassword) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
            val count = node.childCount
            for (i in 0 until count) {
                clearEditableSearchFields(node.getChild(i), depth + 1)
            }
        }
    }

    private fun handleMatchedTriggerContent(rules: ShieldRules, effectivePkg: String, reasonCategory: String) {
        leaveFeed()
        vibrateBrief()
        val surface = scrubbedSurfaceLabel(effectivePkg)
        val startedPanic = shield.triggerAutoPanicIncident("$reasonCategory ($surface)")
        performGlobalAction(GLOBAL_ACTION_BACK)

        val updatedRules = shield.rules.value
        val now = System.currentTimeMillis()
        if (startedPanic || now < updatedRules.panicUntil) {
            showingContentBlock = false
            overlay.showPanicBlackout(
                reasonLabel = "$reasonCategory · $surface",
                remainingMs = (updatedRules.panicUntil - now).coerceAtLeast(60_000L),
                breathStep = breathStep,
                onExtendFiveMinutes = {
                    shield.extendActivePanic(5)
                    inspectActiveWindow()
                },
                onOpenShield = { leaveForDashboard("shield") }
            )
            handler.postDelayed(periodicTick, 1000L)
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
        shield.onServiceBoundChanged(false)
        clearSurface()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {
        clearSurface()
    }

    override fun onDestroy() {
        shield.onServiceBoundChanged(false)
        clearSurface()
        super.onDestroy()
    }
}
