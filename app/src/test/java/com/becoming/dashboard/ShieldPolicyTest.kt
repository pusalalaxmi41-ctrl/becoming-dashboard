package com.becoming.dashboard

import com.becoming.dashboard.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class ShieldPolicyTest {
    private val schedule = QuietHours(LocalTime.of(22, 30), LocalTime.of(7, 0), setOf(5), ZoneId.of("Asia/Kolkata"))
    private val fridayStart = Instant.parse("2026-12-18T17:00:00Z")
    private val rules = ShieldRules(bedtimeEnabled = true)

    @Test fun fridayNightEndsOnSaturdayEvenIfSaturdayIsOff() {
        assertNull(schedule.activeNight(fridayStart.minusSeconds(1)))
        assertEquals("2026-12-18", schedule.activeNight(fridayStart).toString())
        assertEquals("2026-12-18", schedule.activeNight(fridayStart.plusSeconds(30599)).toString())
        assertNull(schedule.activeNight(fridayStart.plusSeconds(30600)))
        assertNull(schedule.activeNight(fridayStart.plusSeconds(86400)))
        assertEquals(fridayStart.minusSeconds(900), schedule.nextReminder(fridayStart.minusSeconds(901), 15, null))
        assertEquals(fridayStart.plusSeconds(604800 - 900), schedule.nextReminder(fridayStart, 15, null))
    }

    @Test fun overlappingRulesReleaseOnlyWhenAllRestrictionsEnd() {
        val active = rules.copy(panicUntil = fridayStart.toEpochMilli() + 60_000)
        assertEquals(BlockReason.PANIC, active.appBlock(SocialApp.YOUTUBE, fridayStart, schedule))
        assertEquals(BlockReason.BEDTIME, active.appBlock(SocialApp.YOUTUBE, fridayStart.plusSeconds(60), schedule))
        assertNull(active.appBlock(null, fridayStart, schedule))
        assertNull(active.appBlock(SocialApp.FACEBOOK, fridayStart, schedule))
        val skipped = rules.copy(skippedNight = "2026-12-18", alwaysBlocked = setOf(SocialApp.X))
        assertNull(skipped.appBlock(SocialApp.YOUTUBE, fridayStart, schedule))
        assertEquals(BlockReason.ALWAYS, skipped.appBlock(SocialApp.X, fridayStart, schedule))
        assertEquals(BlockReason.BEDTIME, skipped.appBlock(SocialApp.INSTAGRAM, fridayStart.plusSeconds(604800), schedule))
    }

    @Test fun committedAddressesUseHostBoundariesAndOptIn() {
        val block = ShieldRules(chromeEnabled = true, domains = setOf("example.org"), phrases = setOf("red apple"))
        assertTrue(DestinationRules.evaluate("https://news.example.org/", block)!!.restricted)
        assertFalse(DestinationRules.evaluate("example.org.other.com", block)!!.restricted)
        assertFalse(DestinationRules.evaluate("notexample.org", block)!!.restricted)
        assertTrue(DestinationRules.evaluate("google.co.in/search?q=RED+apple", block)!!.restricted)
        assertTrue(DestinationRules.evaluate("safe.test/red-apple", block)!!.restricted)
        assertFalse(DestinationRules.evaluate("safe.test/red-apples", block)!!.restricted)
        assertFalse(DestinationRules.evaluate("safe.test/?message=red+apple", block)!!.restricted)
        assertNull(DestinationRules.evaluate("https://example.org", block.copy(chromeEnabled = false)))
        assertNull(DestinationRules.evaluate("https://user@example.org", block))
        assertNull(DestinationRules.evaluate("just typing", block))
        assertEquals(SocialApp.YOUTUBE, DestinationRules.evaluate("m.youtube.com/watch", block)!!.socialApp)
    }

    @Test fun feedBudgetSurvivesSwitchesRelaunchAndOneExtension() {
        val classifier = FeedSurfaceClassifier()
        val reels = WindowStructureObservation("com.instagram.android", selectedTabLabels = setOf("reels"))
        val shorts = WindowStructureObservation("com.google.android.youtube", selectedTabLabels = setOf("shorts"))
        val away = WindowStructureObservation("com.whatsapp")
        fun EverydayVisit.see(obs: WindowStructureObservation, at: Long) =
            observe(classifier.classify(obs), obs.packageName, at, at + 10000)
        val visit = EverydayVisit()
        assertTrue(visit.see(reels, 0).shouldShowPill)
        assertEquals(50_000L, visit.see(away, 70_000).remainingAllowanceMs)
        assertEquals(50_000L, visit.see(shorts, 100_000).remainingAllowanceMs)
        assertTrue(visit.see(shorts, 150_000).shouldShowCover)
        visit.extend(150_000, 160_000)
        val restored = EverydayVisit(visit.checkpoint())
        assertTrue(restored.see(reels, 151_000).extensionUsed)
        assertTrue(restored.see(reels, 271_000).shouldShowCover)
        restored.extend(271_000, 281_000)
        assertTrue(restored.see(reels, 272_000).shouldShowCover)
        restored.see(away, 273_000)
        val newVisit = restored.see(shorts, 273_000 + EverydayVisit.RESET_AFTER)
        assertFalse(newVisit.extensionUsed)
        assertEquals(120_000L, newVisit.remainingAllowanceMs)
    }

    @Test fun aTabShortcutIsNotAFeedAndMessagesAndLessonsStayAvailable() {
        val classifier = FeedSurfaceClassifier()
        fun checkSafe(app: SocialApp, ids: Set<String>, selected: String = "") {
            val obs = WindowStructureObservation(app.packageId, viewIdTokens = ids, selectedTabLabels = setOf(selected))
            assertTrue(classifier.classify(obs) is SurfaceClassification.NotFeed)
        }
        checkSafe(SocialApp.INSTAGRAM, setOf("com.instagram.android:id/clips_tab"))
        checkSafe(SocialApp.INSTAGRAM, setOf("message_composer", "clips_viewer"), "reels")
        checkSafe(SocialApp.YOUTUBE, setOf("watch_next_feed", "shorts_tab"), "shorts")
        checkSafe(SocialApp.YOUTUBE, setOf("search_edit_text", "reel_recycler"))
    }

    @Test fun afterMidnightStartCanRemindThePreviousEvening() {
        val midnight = schedule.copy(start = LocalTime.of(0, 5))
        val before = Instant.parse("2026-12-17T18:19:00Z")
        assertEquals(before.plusSeconds(60), midnight.nextReminder(before, 15, null))
        assertEquals(before.plusSeconds(604860), midnight.nextReminder(before, 15, "2026-12-18"))
        assertNull(midnight.activeNight(before))
        assertEquals("2026-12-18", midnight.activeNight(before.plusSeconds(960)).toString())
    }

    @Test fun panicRepeatsNeverExtendAndRulesAreIndependent() {
        val time = fridayStart.toEpochMilli()
        for (minutes in listOf(5, 15, 30)) {
            val started = ShieldRules().startPanic(time, minutes)
            assertEquals(time + minutes * 60_000L, started.panicUntil)
            assertEquals(started, started.startPanic(time + 1, 30))
            assertNull(started.appBlock(SocialApp.INSTAGRAM, Instant.ofEpochMilli(started.panicUntil), null))
        }
        assertEquals(0L, ShieldRules(selected = emptySet()).startPanic(time).panicUntil)
        val chrome = rules.copy(chromeEnabled = true, autoPanic = true)
        val page = SiteDecision(null, true)
        fun ShieldRules.see(previous: Boolean = false) = decide(null, page, fridayStart, null, previous)
        assertTrue(chrome.see().startPanic)
        assertFalse(chrome.see(true).startPanic)
        assertFalse(chrome.startPanic(time).see().startPanic)
        assertNull(chrome.copy(chromeEnabled = false).see().block)
        val coverOnly = chrome.copy(autoPanic = false).see()
        assertFalse(coverOnly.startPanic)
        assertEquals(BlockReason.CONTENT, coverOnly.block)
        assertEquals(BlockReason.BEDTIME, chrome.decide(null, SiteDecision(SocialApp.YOUTUBE, false),
            fridayStart, schedule, false).block)
    }

    @Test fun leavingFeedResumesOnceAndManualBreakStaysPaused() {
        val clock = MutableFakeClock(fridayStart.toEpochMilli(), 10000L)
        val coordinator = SessionCoordinator(clock, "phone")
        val preset = FocusPreset.builtInDefaults().first { it.presetId == FocusPreset.ID_STUDY }
        coordinator.startFocusSession(preset = preset, taskUuid = null, taskTitle = "Prepare")
        val feed = WindowStructureObservation(SocialApp.INSTAGRAM.packageId, selectedTabLabels = setOf("reels"))
        val away = WindowStructureObservation("")
        repeat(20) {
            clock.advanceMillis(500L)
            coordinator.onTick()
        }
        repeat(40) {
            coordinator.onWindowObservation(feed)
            clock.advanceMillis(250L)
        }
        coordinator.onWindowObservation(away)
        coordinator.onWindowObservation(away)
        clock.advanceMillis(1000L)
        val resumed = coordinator.onTick()!!
        assertEquals(SessionLifecycleState.RUNNING, resumed.state)
        assertEquals(11000L, resumed.focusedElapsedMs)
        assertEquals(110000L, resumed.feedAllowance!!.remainingAllowanceMs)
        assertEquals(listOf(IntervalKind.FOCUSED, IntervalKind.RESTRICTED_FEED, IntervalKind.FOCUSED),
            resumed.intervals.map { it.kind })
        coordinator.onWindowObservation(feed)
        coordinator.takeABreakFromFeedCover()
        coordinator.onWindowObservation(away)
        clock.advanceMillis(1000L)
        val paused = coordinator.onTick()!!
        assertEquals(PauseReason.MANUAL_USER, paused.pauseReason)
        assertEquals(11000L, paused.focusedElapsedMs)
    }

    @Test fun protectionAppliesOnlyWhileOptedInAndPanicIsActive() {
        val now = fridayStart.toEpochMilli()
        val plain = ShieldRules().startPanic(now)
        assertFalse(plain.changesPaused(now))
        assertTrue(plain.mayEndPanic(now, 0, null))
        val active = plain.copy(protectPanic = true)
        assertTrue(active.changesPaused(now))
        assertFalse(active.mayEndPanic(now, 50_000L, null))
        assertFalse(active.changesPaused(active.panicUntil))
        assertTrue(active.mayEndPanic(active.panicUntil, 0, null))
    }

    @Test fun earlyExitNeedsThirtyElapsedSecondsAndBelongsToOnePanic() {
        val now = fridayStart.toEpochMilli()
        val active = ShieldRules(protectPanic = true).startPanic(now)
        val request = PanicExitRequest(active.panicUntil, 1000L)
        assertEquals(30L, request.secondsLeft(1000L))
        assertEquals(1L, request.secondsLeft(30_999L))
        assertFalse(active.mayEndPanic(now + 60_000L, 30_999L, request))
        assertTrue(active.mayEndPanic(now + 30_000L, 31_000L, request))
        assertFalse(active.mayEndPanic(now, 500L, request))
        val next = active.startPanic(active.panicUntil)
        assertFalse(next.mayEndPanic(active.panicUntil, 99_000L, request))
    }

    @Test fun autoPanicSimulatorCatchesSearchQueriesWithSpacesAndBuiltInTriggers() {
        val prod = ShieldRules.productionPhoneDefaults()
        assertTrue(prod.autoPanic)
        assertTrue(prod.protectPanic)
        assertTrue(prod.builtInKeywordsEnabled)
        assertTrue(prod.searchAppsAutoPanicEnabled)
        assertTrue(prod.everyday)

        // Direct search queries with spaces (Chrome omnibox, Pinterest, YouTube, Google Search)
        assertTrue(DestinationRules.evaluateAddressOrSearchQuery("girl full body", prod)!!.restricted)
        assertTrue(DestinationRules.evaluateAddressOrSearchQuery("bikini haul", prod)!!.restricted)
        assertTrue(DestinationRules.evaluateAddressOrSearchQuery("pornhub.com", prod)!!.restricted)
        assertFalse(DestinationRules.evaluateAddressOrSearchQuery("kotlin coroutines room migration", prod)!!.restricted)

        // Pinterest viewport triggers on 1 match; general browser viewport requires 2 matches; Instagram feed viewport never triggers
        assertTrue(AutoPanicKeywords.matchesViewportContent("cute girl outfit", "com.pinterest", prod))
        assertFalse(AutoPanicKeywords.matchesViewportContent("one girl walking", "com.android.chrome", prod))
        assertTrue(AutoPanicKeywords.matchesViewportContent("bikini lingerie model", "com.android.chrome", prod))
        assertFalse(AutoPanicKeywords.matchesViewportContent("bikini lingerie model", "com.instagram.android", prod))

        // Essential & own packages are strictly excluded from self-blocking
        assertTrue(AutoPanicKeywords.isExcludedSafePackage("com.becoming.dashboard"))
        assertTrue(AutoPanicKeywords.isExcludedSafePackage("com.whatsapp"))
        assertTrue(AutoPanicKeywords.isExcludedSafePackage("com.android.settings"))
        assertTrue(AutoPanicKeywords.isSupportedSearchOrBrowserPackage("com.pinterest"))
        assertTrue(AutoPanicKeywords.isSupportedSearchOrBrowserPackage("com.android.chrome"))
    }

    @Test fun progressiveStrikeEscalation15mTo30mAnd12hReset() {
        val t0 = fridayStart.toEpochMilli()
        val prod = ShieldRules.productionPhoneDefaults()

        val strike1 = prod.triggerAutoPanicStrike(t0, "Search Bar Shield (Pinterest)", "22:00:00")
        assertEquals(1, strike1.autoStrikeCount)
        assertEquals(t0 + 15 * 60_000L, strike1.panicUntil)
        assertFalse(strike1.lastTriggerSummary.contains("bikini"))

        // After 1st lock expires (within 12h), 2nd trigger escalates to 30m
        val t1 = t0 + 20 * 60_000L
        val unlocked1 = strike1.copy(panicUntil = 0L)
        val strike2 = unlocked1.triggerAutoPanicStrike(t1, "Search Bar Shield (Chrome)", "22:20:00")
        assertEquals(2, strike2.autoStrikeCount)
        assertEquals(t1 + 30 * 60_000L, strike2.panicUntil)

        // After > 12h clean window, resets back to Strike #1 (15m)
        val tAfter13h = t1 + 13L * 3600_000L
        val unlocked2 = strike2.copy(panicUntil = 0L)
        val strikeReset = unlocked2.triggerAutoPanicStrike(tAfter13h, "Search Bar Shield (YouTube)", "11:20:00")
        assertEquals(1, strikeReset.autoStrikeCount)
        assertEquals(tAfter13h + 15 * 60_000L, strikeReset.panicUntil)
    }

    @Test fun privateComposersAndGenericEditableNodesAreNeverSearchSignals() {
        for (id in listOf("dm_message_search", "direct_thread", "search_reply", "comment", "password", "body")) {
            assertFalse(id, isSearchSignal(id, "android.widget.edittext"))
        }
        for (id in listOf("url_bar", "search_box", "omnibox_suggestion_text", "address_bar")) {
            assertTrue(id, isSearchSignal(id, "android.widget.edittext"))
        }
    }

    @Test fun aBrowserMentionOfPinterestDoesNotLowerTheViewportThreshold() {
        val config = rules.copy(phrases = setOf("trigger one", "trigger two"))
        val page = "Pinterest trigger one"
        assertFalse(AutoPanicKeywords.matchesViewportContent(page, "com.android.chrome", config))
        assertTrue(AutoPanicKeywords.matchesViewportContent(page, "com.pinterest", config))
        assertTrue(AutoPanicKeywords.matchesViewportContent("$page trigger two", "com.android.chrome", config))
    }

    @Test fun browserAndSearchSwitchesControlOnlyTheirOwnSurfaces() {
        val browsers = rules.copy(chromeEnabled = true, searchAppsAutoPanicEnabled = false)
        val searches = rules.copy(chromeEnabled = false, searchAppsAutoPanicEnabled = true)
        for (pkg in listOf("com.google.android.googlequicksearchbox", "com.google.android.youtube", "com.instagram.android")) {
            assertTrue(pkg, AutoPanicKeywords.detectionEnabledFor(pkg, searches))
            assertFalse(pkg, AutoPanicKeywords.detectionEnabledFor(pkg, browsers))
        }
        assertFalse(AutoPanicKeywords.detectionEnabledFor("com.android.chrome", searches))
        assertTrue(AutoPanicKeywords.detectionEnabledFor("com.android.chrome", browsers))
        assertFalse(AutoPanicKeywords.detectionEnabledFor("com.whatsapp", searches))
    }

    @Test fun googleSearchPackageNameDoesNotTurnResultsIntoSearchFields() {
        val prefix = "com.google.android.googlequicksearchbox:id/"
        assertFalse(isSearchSignal(prefix + "search_result_title", "android.widget.textview"))
        assertFalse(isSearchSignal(prefix + "description", "android.widget.textview"))
        assertTrue(isSearchSignal(prefix + "search_box", "android.widget.edittext"))
        assertTrue(isSearchSignal("org.mozilla.firefox:id/mozac_browser_toolbar_url_view", "android.widget.edittext"))
    }

    @Test fun emergencyScreenRequiresPhonePackageAndEmergencyClass() {
        assertTrue(isEmergencyScreen("com.android.phone", "com.android.phone.EmergencyDialer"))
        assertFalse(isEmergencyScreen("com.android.dialer", "DialtactsActivity"))
        assertFalse(isEmergencyScreen("com.example.app", "EmergencyDialer"))
    }

    @Test fun subFiftyMillisecondDetectionLatencyAndBurstDeduplication() {
        val prod = ShieldRules.productionPhoneDefaults().copy(
            domains = setOf("blocked.example.org"),
            phrases = setOf("custom relapse phrase")
        )
        // Warm up once, then measure 50 evaluations across URLs, space-separated searches, and viewports
        DestinationRules.evaluateAddressOrSearchQuery("warmup safe query", prod)
        val startNanos = System.nanoTime()
        repeat(50) {
            assertTrue(DestinationRules.evaluateAddressOrSearchQuery("https://sub.blocked.example.org/page", prod)!!.restricted)
            assertTrue(DestinationRules.evaluateAddressOrSearchQuery("girl full body pose", prod)!!.restricted)
            assertFalse(DestinationRules.evaluateAddressOrSearchQuery("jetpack compose stateflow tutorial", prod)!!.restricted)
            assertTrue(AutoPanicKeywords.matchesViewportContent("bikini swimsuit haul", "com.android.chrome", prod))
        }
        val avgMs = (System.nanoTime() - startNanos) / 1_000_000.0 / 50.0
        assertTrue("Expected <50ms per evaluation batch, actual=${avgMs}ms", avgMs < 50.0)

        // Burst events while Panic is already active must NOT increment strike count
        val t0 = fridayStart.toEpochMilli()
        val locked = prod.triggerAutoPanicStrike(t0, "Search Bar Shield (Chrome)", "23:00:00")
        assertEquals(1, locked.autoStrikeCount)
        val burst = locked.triggerAutoPanicStrike(t0 + 200L, "Search Bar Shield (Chrome)", "23:00:00")
        assertEquals(1, burst.autoStrikeCount)
        assertEquals(locked.panicUntil, burst.panicUntil)
    }
}
