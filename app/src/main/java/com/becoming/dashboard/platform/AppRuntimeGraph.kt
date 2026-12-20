package com.becoming.dashboard.platform

import android.content.Context
import com.becoming.dashboard.GuardianMonitorService
import com.becoming.dashboard.data.local.GuardianDatabase
import com.becoming.dashboard.data.local.GuardianPrivateDatabase
import com.becoming.dashboard.data.local.PlannerRepository
import com.becoming.dashboard.data.sync.SupabaseSyncClient
import com.becoming.dashboard.domain.DayCalendarEngine
import com.becoming.dashboard.domain.FeedSurfaceClassifier
import com.becoming.dashboard.domain.ObservableDayTracker
import com.becoming.dashboard.domain.SessionCoordinator
import com.becoming.dashboard.domain.SessionLifecycleState
import com.becoming.dashboard.domain.SessionTransitionResult
import com.becoming.dashboard.domain.SupportedFeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

class AppRuntimeGraph private constructor(appContext: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val clock = SystemMonotonicClock
    val database = GuardianDatabase.getInstance(appContext)
    val privateDatabase = GuardianPrivateDatabase.getInstance(appContext)
    val shield = ShieldStore(appContext)
    val repository = PlannerRepository(database, privateDatabase, clock) {
        shield.rules.value.changesPaused(clock.nowEpochMs())
    }
    val syncClient = SupabaseSyncClient(appContext, repository)

    val dayTracker = ObservableDayTracker(clock, DayCalendarEngine.DEFAULT_ZONE)
    val classifier = FeedSurfaceClassifier()
    val sessionCoordinator = SessionCoordinator(
        clock = clock,
        localDeviceId = syncClient.getLocalDeviceId(),
        classifier = classifier
    )

    val reminder = BedtimeReminder(appContext)

    @Volatile
    var coverEnabled: Boolean = true

    @Volatile
    var shadowMode: Boolean = false

    val overlayController = FeedOverlayController(
        context = appContext,
        onReturnToTask = {},
        onTakeABreak = {
            val res = sessionCoordinator.takeABreakFromFeedCover()
            if (res is SessionTransitionResult.Success) {
                renderOverlay(res.snapshot)
            }
        },
        onAllowTwoMoreMinutes = {
            sessionCoordinator.grantFeedExtension()
            renderOverlay(sessionCoordinator.session.value)
        },
        onIncorrectMatch = {
            val next = sessionCoordinator.dismissIncorrectFeedMatch()
            renderOverlay(next)
        },
        onEndSession = {
            val cur = sessionCoordinator.session.value
            val res = sessionCoordinator.endSessionEarly("Ended from feed cover")
            if (res is SessionTransitionResult.Success) {
                renderOverlay(res.snapshot)
                if (cur != null) {
                    appScope.launch(Dispatchers.IO) {
                        repository.commitFinishedFocusSession(
                            snapshot = res.snapshot,
                            primaryDayKey = dayTracker.todayKey.value
                        )
                        sessionCoordinator.clearFinishedSession()
                    }
                }
            }
        }
    )

    init {
        appScope.launch(Dispatchers.IO) {
            val schedule = shield.rules.map { it.releaseTime to it.skippedNight }.distinctUntilChanged()
            combine(repository.dao.observeBedtimePlan(), schedule) { plan, _ -> plan }.collect { plan ->
                shield.plan.value = plan
                reminder.refresh(plan, shield.rules.value)
            }
        }
        appScope.launch(Dispatchers.IO) {
            val prefs = repository.ensureInitialized()
            dayTracker.updateZoneProspectively(DayCalendarEngine.parseZoneOrDefault(prefs.timeZoneId))
            coverEnabled = prefs.feedCoverFeatureFlagEnabled
            shadowMode = prefs.shadowFeedMode
            overlayController.isFeedCoverFeatureFlagEnabled = prefs.feedCoverFeatureFlagEnabled
            refreshClassifierFromPrefs(prefs.enabledFeedsCsv, prefs.explicitAppWidePackagesJson)
            shield.refreshSystemStatuses()

            if (shield.rules.value.panicUntil > System.currentTimeMillis()) {
                GuardianMonitorService.startIfSessionActive(appContext)
            }

            val recoverable = repository.loadRecoverableSessionPair()
            if (recoverable != null) {
                val restored = sessionCoordinator.restorePersistedSession(recoverable.first, recoverable.second)
                if (restored.isActiveOnDevice && restored.state == SessionLifecycleState.RUNNING) {
                    GuardianMonitorService.startIfSessionActive(appContext)
                }
            }

            val rawLegacy = LegacySnapshotCollector.collectNativeLegacySnapshots(appContext)
            if (rawLegacy.isNotEmpty()) {
                repository.importLegacySnapshotsIdempotent(
                    snapshots = rawLegacy,
                    fallbackTodayKey = dayTracker.todayKey.value
                )
            }
        }
    }

    fun refreshClassifierFromPrefs(enabledCsv: String, appWideJson: String) {
        val feeds = enabledCsv.split(",")
            .mapNotNull { token ->
                runCatching { SupportedFeed.valueOf(token.trim()) }.getOrNull()
            }
            .toSet()
        classifier.enabledFeeds = feeds
        val appWideMap = mutableMapOf<String, String>()
        runCatching {
            val obj = JSONObject(appWideJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                appWideMap[k.lowercase()] = obj.optString(k, k)
            }
        }
        classifier.explicitAppWidePackages = appWideMap
    }

    private fun renderOverlay(snapshot: com.becoming.dashboard.domain.ActiveSessionSnapshot?) {
        overlayController.render(snapshot)
    }

    companion object {
        @Volatile
        private var INSTANCE: AppRuntimeGraph? = null

        fun get(context: Context): AppRuntimeGraph {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppRuntimeGraph(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
