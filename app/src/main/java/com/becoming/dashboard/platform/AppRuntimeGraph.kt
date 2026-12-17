package com.becoming.dashboard.platform

import android.content.Context
import com.becoming.dashboard.data.local.GuardianDatabase
import com.becoming.dashboard.data.local.GuardianPrivateDatabase
import com.becoming.dashboard.data.local.PlannerRepository
import com.becoming.dashboard.data.sync.SupabaseSyncClient
import com.becoming.dashboard.domain.DayCalendarEngine
import com.becoming.dashboard.domain.FeedSurfaceClassifier
import com.becoming.dashboard.domain.ObservableDayTracker
import com.becoming.dashboard.domain.SessionCoordinator
import com.becoming.dashboard.domain.SupportedFeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

class AppRuntimeGraph private constructor(appContext: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val clock = SystemMonotonicClock
    val database = GuardianDatabase.getInstance(appContext)
    val privateDatabase = GuardianPrivateDatabase.getInstance(appContext)
    val repository = PlannerRepository(database, privateDatabase, clock)
    val syncClient = SupabaseSyncClient(appContext, repository)

    val dayTracker = ObservableDayTracker(clock, DayCalendarEngine.DEFAULT_ZONE)
    val classifier = FeedSurfaceClassifier()
    val sessionCoordinator = SessionCoordinator(
        clock = clock,
        localDeviceId = syncClient.getLocalDeviceId(),
        classifier = classifier
    )

    val overlayController = FeedOverlayController(
        context = appContext,
        onReturnToTask = {
            // Leaving feed & returning to app naturally resumes a feed-paused session
        },
        onTakeABreak = {
            val res = sessionCoordinator.takeABreakFromFeedCover()
            if (res is com.becoming.dashboard.domain.SessionTransitionResult.Success) {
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
            if (res is com.becoming.dashboard.domain.SessionTransitionResult.Success) {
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
            val prefs = repository.ensureInitialized()
            dayTracker.updateZoneProspectively(DayCalendarEngine.parseZoneOrDefault(prefs.timeZoneId))
            overlayController.isFeedCoverFeatureFlagEnabled = prefs.feedCoverFeatureFlagEnabled
            refreshClassifierFromPrefs(prefs.enabledFeedsCsv, prefs.explicitAppWidePackagesJson)

            // Recover any active Study/Work/Wind-down session persisted prior to process death or restart
            val recoverable = repository.loadRecoverableSessionPair()
            if (recoverable != null) {
                val restored = sessionCoordinator.restorePersistedSession(recoverable.first, recoverable.second)
                if (restored.isActiveOnDevice && restored.state == com.becoming.dashboard.domain.SessionLifecycleState.RUNNING) {
                    com.becoming.dashboard.GuardianMonitorService.startIfSessionActive(appContext)
                }
            }

            // Run read-only legacy snapshot inspection & idempotent import on startup before user writes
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
