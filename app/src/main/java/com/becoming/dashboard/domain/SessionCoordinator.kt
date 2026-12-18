package com.becoming.dashboard.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class FocusMode {
    STUDY,
    WORK,
    FITNESS,
    PERSONAL,
    BEDTIME,
    CUSTOM;

    companion object {
        fun fromPreset(preset: FocusPreset): FocusMode = when {
            preset.isWindDown || preset.presetId == FocusPreset.ID_WIND_DOWN -> BEDTIME
            preset.presetId == FocusPreset.ID_STUDY -> STUDY
            preset.presetId == FocusPreset.ID_WORK -> WORK
            preset.presetId == FocusPreset.ID_FITNESS -> FITNESS
            preset.presetId == FocusPreset.ID_PERSONAL -> PERSONAL
            else -> CUSTOM
        }
    }
}

enum class SessionLifecycleState {
    IDLE,
    RUNNING,
    PAUSED,
    COMPLETED,
    ENDED
}

enum class PauseReason {
    NONE,
    MANUAL_USER,
    FEED_ACTIVE,
    RECOVERABLE_DISCONTINUITY
}

enum class IntervalKind {
    FOCUSED,
    PAUSED,
    RESTRICTED_FEED
}

data class RecordedSessionInterval(
    val intervalUuid: String = UUID.randomUUID().toString(),
    val sessionUuid: String,
    val deviceId: String,
    val kind: IntervalKind,
    val reason: String,
    val startEpochMs: Long,
    val endEpochMs: Long
)

data class ActiveSessionSnapshot(
    val sessionUuid: String,
    val parentSessionUuid: String? = null,
    val presetId: String = FocusPreset.ID_STUDY,
    val presetName: String = "Study",
    val mode: FocusMode = FocusMode.STUDY,
    val isWindDown: Boolean = false,
    val feedRemindersEnabled: Boolean = true,
    val allowedAppsPackages: Set<String> = FocusPreset.DEFAULT_ALLOWED_PACKAGES,
    val state: SessionLifecycleState,
    val pauseReason: PauseReason = PauseReason.NONE,
    val taskUuid: String? = null,
    val taskTitle: String? = null,
    val minimumStep: String? = null,
    val resumeNote: String = "",
    val resourceUri: String? = null,
    val resourceLabel: String? = null,
    val originDeviceId: String,
    val isInitiator: Boolean = true,
    val hasLeftLocally: Boolean = false,
    val plannedDurationMs: Long,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null,
    val nightKey: String? = null,
    val loggedBedtimeEpochMs: Long? = null,
    val focusedElapsedMs: Long = 0L,
    val pausedElapsedMs: Long = 0L,
    val resetsLoggedCount: Int = 0,
    val quickCapturesCount: Int = 0,
    val intervals: List<RecordedSessionInterval> = emptyList(),
    val feedAllowance: FeedAllowanceSnapshot? = null
) {
    val remainingFocusMs: Long
        get() = (plannedDurationMs - focusedElapsedMs).coerceAtLeast(0L)

    val isActiveOnDevice: Boolean
        get() = !hasLeftLocally && (state == SessionLifecycleState.RUNNING || state == SessionLifecycleState.PAUSED)

    val returnActionLabel: String
        get() = when {
            isWindDown || mode == FocusMode.BEDTIME -> "Continue wind-down"
            mode == FocusMode.STUDY -> "Return to study"
            else -> "Return to my task"
        }
}

sealed class SessionTransitionResult {
    data class Success(val snapshot: ActiveSessionSnapshot) : SessionTransitionResult()
    data class ConflictActiveSession(val existing: ActiveSessionSnapshot) : SessionTransitionResult()
    data object IgnoredDuplicateTap : SessionTransitionResult()
    data object ExpiredOrAlreadyLeft : SessionTransitionResult()
    data class InvalidTransition(val message: String) : SessionTransitionResult()
}

/**
 * Shared personal Focus Session engine used across Study, Work, Fitness, Personal,
 * Wind-down, and user-created presets.
 */
class SessionCoordinator(
    private val clock: MonotonicClock,
    private val localDeviceId: String,
    private val classifier: FeedSurfaceClassifier = FeedSurfaceClassifier()
) {
    companion object {
        const val STUDY_DEFAULT_MINUTES = 25
        private const val START_DEBOUNCE_MS = 750L
        private const val CLOCK_DRIFT_TOLERANCE_MS = 120_000L
    }

    private val lock = Any()
    private var lastStartElapsedMs: Long = -10_000L
    private var currentIntervalKind: IntervalKind? = null
    private var currentIntervalReason: String = ""
    private var currentIntervalStartEpochMs: Long = 0L
    private var lastTickEpochMs: Long = 0L
    private var lastTickElapsedMs: Long = 0L

    private var feedEngine: FeedBudgetEngine? = null
    private val leftRemoteSessionIds = linkedSetOf<String>()

    private val _session = MutableStateFlow<ActiveSessionSnapshot?>(null)
    val session: StateFlow<ActiveSessionSnapshot?> = _session.asStateFlow()

    /**
     * Primary entry point for starting any Focus Session (Study, Work, Fitness, Personal, Wind-down, or Custom).
     */
    fun startFocusSession(
        preset: FocusPreset,
        taskUuid: String? = null,
        taskTitle: String,
        durationMinutes: Int = preset.defaultDurationMinutes,
        minimumStep: String? = null,
        resumeNote: String = "",
        resourceUri: String? = null,
        resourceLabel: String? = null,
        nightKey: String? = null,
        replaceExisting: Boolean = false,
        parentSessionUuid: String? = null,
        shadowFeedMode: Boolean = false
    ): SessionTransitionResult = synchronized(lock) {
        val nowElapsed = clock.elapsedRealtimeMs()
        if (nowElapsed - lastStartElapsedMs in 0 until START_DEBOUNCE_MS && parentSessionUuid == null) {
            return SessionTransitionResult.IgnoredDuplicateTap
        }

        val existing = _session.value
        if (existing != null && existing.isActiveOnDevice && !replaceExisting) {
            return SessionTransitionResult.ConflictActiveSession(existing)
        }
        if (existing != null && existing.isActiveOnDevice && replaceExisting) {
            endSessionInternal("Replaced by ${preset.name} session")
        }

        lastStartElapsedMs = nowElapsed
        val nowEpoch = clock.nowEpochMs()
        val uuid = UUID.randomUUID().toString()
        val resolvedMode = FocusMode.fromPreset(preset)

        // Only allocate feed budget engine when feedRemindersEnabled == true on the preset!
        val engine = if (preset.feedRemindersEnabled) {
            FeedBudgetEngine(sessionUuid = uuid, shadowModeOnly = shadowFeedMode)
        } else {
            null
        }
        feedEngine = engine

        currentIntervalKind = IntervalKind.FOCUSED
        currentIntervalReason = "session_start:${preset.presetId}"
        currentIntervalStartEpochMs = nowEpoch
        lastTickEpochMs = nowEpoch
        lastTickElapsedMs = nowElapsed

        val resolvedTitle = taskTitle.trim().ifEmpty {
            if (preset.isWindDown) "Evening Wind-down" else preset.name
        }

        val created = ActiveSessionSnapshot(
            sessionUuid = uuid,
            parentSessionUuid = parentSessionUuid,
            presetId = preset.presetId,
            presetName = preset.name,
            mode = resolvedMode,
            isWindDown = preset.isWindDown || resolvedMode == FocusMode.BEDTIME,
            feedRemindersEnabled = preset.feedRemindersEnabled,
            allowedAppsPackages = preset.allowedAppsPackages,
            state = SessionLifecycleState.RUNNING,
            pauseReason = PauseReason.NONE,
            taskUuid = taskUuid,
            taskTitle = resolvedTitle,
            minimumStep = minimumStep?.trim()?.takeIf { it.isNotEmpty() },
            resumeNote = resumeNote.trim(),
            resourceUri = resourceUri?.trim()?.takeIf { it.isNotEmpty() },
            resourceLabel = resourceLabel?.trim()?.takeIf { it.isNotEmpty() },
            originDeviceId = localDeviceId,
            isInitiator = true,
            plannedDurationMs = durationMinutes.coerceIn(1, 480) * 60_000L,
            startedAtEpochMs = nowEpoch,
            nightKey = nightKey,
            feedAllowance = engine?.snapshot()
        )
        _session.value = created
        return SessionTransitionResult.Success(created)
    }

    fun startStudy(
        taskUuid: String?,
        taskTitle: String,
        durationMinutes: Int = STUDY_DEFAULT_MINUTES,
        minimumStep: String? = null,
        resumeNote: String = "",
        resourceUri: String? = null,
        resourceLabel: String? = null,
        replaceExisting: Boolean = false,
        parentSessionUuid: String? = null,
        shadowFeedMode: Boolean = false
    ): SessionTransitionResult {
        val studyPreset = FocusPreset.builtInDefaults().first { it.presetId == FocusPreset.ID_STUDY }
        return startFocusSession(
            preset = studyPreset,
            taskUuid = taskUuid,
            taskTitle = taskTitle,
            durationMinutes = durationMinutes,
            minimumStep = minimumStep,
            resumeNote = resumeNote,
            resourceUri = resourceUri,
            resourceLabel = resourceLabel,
            replaceExisting = replaceExisting,
            parentSessionUuid = parentSessionUuid,
            shadowFeedMode = shadowFeedMode
        )
    }

    fun startBedtimeWindDown(
        nightKey: String,
        plannedDurationMinutes: Int = 45,
        replaceExisting: Boolean = false,
        shadowFeedMode: Boolean = false
    ): SessionTransitionResult {
        val windDownPreset = FocusPreset.builtInDefaults().first { it.presetId == FocusPreset.ID_WIND_DOWN }
        return startFocusSession(
            preset = windDownPreset,
            taskTitle = "Evening Wind-down",
            durationMinutes = plannedDurationMinutes,
            nightKey = nightKey,
            replaceExisting = replaceExisting,
            shadowFeedMode = shadowFeedMode
        )
    }

    fun pauseManual(reasonTag: String = "manual_pause"): SessionTransitionResult = synchronized(lock) {
        val cur = _session.value ?: return SessionTransitionResult.InvalidTransition("No active session")
        if (!cur.isActiveOnDevice) return SessionTransitionResult.InvalidTransition("Session already ended")
        flushCurrentSegmentInternal()
        if (cur.state == SessionLifecycleState.PAUSED && cur.pauseReason == PauseReason.MANUAL_USER) {
            return SessionTransitionResult.Success(_session.value!!)
        }

        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()
        currentIntervalKind = IntervalKind.PAUSED
        currentIntervalReason = reasonTag
        currentIntervalStartEpochMs = nowEpoch
        lastTickEpochMs = nowEpoch
        lastTickElapsedMs = nowElapsed

        val updated = _session.value!!.copy(
            state = SessionLifecycleState.PAUSED,
            pauseReason = PauseReason.MANUAL_USER,
            feedAllowance = feedEngine?.onPermissionRevokedOrScreenOff(nowElapsed)
        )
        _session.value = updated
        return SessionTransitionResult.Success(updated)
    }

    /**
     * Triggered when user selects "Take a break" on the expired Feed Cover.
     * Clears the cover immediately and switches the session to a user-controlled break (manual pause).
     */
    fun takeABreakFromFeedCover(): SessionTransitionResult = pauseManual("take_a_break_from_feed")

    fun resumeManual(): SessionTransitionResult = synchronized(lock) {
        val cur = _session.value ?: return SessionTransitionResult.InvalidTransition("No active session")
        if (!cur.isActiveOnDevice) return SessionTransitionResult.InvalidTransition("Session already ended")
        flushCurrentSegmentInternal()
        if (cur.state == SessionLifecycleState.RUNNING) {
            return SessionTransitionResult.Success(_session.value!!)
        }

        val nowEpoch = clock.nowEpochMs()
        currentIntervalKind = IntervalKind.FOCUSED
        currentIntervalReason = "manual_resume"
        currentIntervalStartEpochMs = nowEpoch
        lastTickEpochMs = nowEpoch
        lastTickElapsedMs = clock.elapsedRealtimeMs()

        val updated = _session.value!!.copy(
            state = SessionLifecycleState.RUNNING,
            pauseReason = PauseReason.NONE
        )
        _session.value = updated
        return SessionTransitionResult.Success(updated)
    }

    fun updateResumeNote(note: String): ActiveSessionSnapshot? = synchronized(lock) {
        val cur = _session.value ?: return null
        val updated = cur.copy(resumeNote = note)
        _session.value = updated
        return updated
    }

    /**
     * Records a Quick Capture saved during an active session WITHOUT pausing or interrupting the timer!
     */
    fun recordQuickCaptureKeepRunning(): ActiveSessionSnapshot? = synchronized(lock) {
        val cur = _session.value ?: return null
        flushCurrentSegmentInternal()
        val refreshed = _session.value!!
        val updated = refreshed.copy(quickCapturesCount = refreshed.quickCapturesCount + 1)
        _session.value = updated
        return updated
    }

    fun recordDeliberateResetReturn(): ActiveSessionSnapshot? = synchronized(lock) {
        val cur = _session.value ?: return null
        val updated = cur.copy(resetsLoggedCount = cur.resetsLoggedCount + 1)
        _session.value = updated
        return updated
    }

    fun logGoingToBed(explicitBedtimeEpochMs: Long = clock.nowEpochMs()): SessionTransitionResult = synchronized(lock) {
        val cur = _session.value ?: return SessionTransitionResult.InvalidTransition("No active Wind-down session")
        if (!cur.isWindDown && cur.mode != FocusMode.BEDTIME) {
            return SessionTransitionResult.InvalidTransition("Going to bed applies to Wind-down mode")
        }
        flushCurrentSegmentInternal()
        currentIntervalKind = null
        val ended = _session.value!!.copy(
            state = SessionLifecycleState.COMPLETED,
            pauseReason = PauseReason.NONE,
            loggedBedtimeEpochMs = explicitBedtimeEpochMs,
            endedAtEpochMs = clock.nowEpochMs(),
            feedAllowance = feedEngine?.onPermissionRevokedOrScreenOff(clock.elapsedRealtimeMs())
        )
        _session.value = ended
        return SessionTransitionResult.Success(ended)
    }

    fun finishSession(): SessionTransitionResult = synchronized(lock) {
        val cur = _session.value ?: return SessionTransitionResult.InvalidTransition("No active session")
        if (!cur.isActiveOnDevice) return SessionTransitionResult.Success(cur)
        flushCurrentSegmentInternal()
        currentIntervalKind = null
        val completed = _session.value!!.copy(
            state = SessionLifecycleState.COMPLETED,
            pauseReason = PauseReason.NONE,
            endedAtEpochMs = clock.nowEpochMs(),
            feedAllowance = feedEngine?.onPermissionRevokedOrScreenOff(clock.elapsedRealtimeMs())
        )
        _session.value = completed
        return SessionTransitionResult.Success(completed)
    }

    fun endSessionEarly(reason: String = "Ended by owner"): SessionTransitionResult = synchronized(lock) {
        val cur = _session.value ?: return SessionTransitionResult.InvalidTransition("No active session")
        if (!cur.isActiveOnDevice) return SessionTransitionResult.Success(cur)
        return SessionTransitionResult.Success(endSessionInternal(reason))
    }

    fun clearFinishedSession() = synchronized(lock) {
        val cur = _session.value ?: return
        if (!cur.isActiveOnDevice) {
            _session.value = null
            feedEngine = null
        }
    }

    /**
     * Recovers an active session persisted before app restart or process death.
     * Short restarts (<5 min) continue seamlessly; longer uncertain gaps recover in PAUSED(RECOVERABLE_DISCONTINUITY).
     */
    fun restorePersistedSession(
        persisted: ActiveSessionSnapshot,
        lastCheckpointedAtEpochMs: Long
    ): ActiveSessionSnapshot = synchronized(lock) {
        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()
        val gapMs = (nowEpoch - lastCheckpointedAtEpochMs).coerceAtLeast(0L)

        val engine = if (persisted.feedRemindersEnabled) {
            FeedBudgetEngine(
                sessionUuid = persisted.sessionUuid,
                initialAllowanceMs = persisted.feedAllowance?.remainingAllowanceMs ?: FeedBudgetEngine.DEFAULT_ALLOWANCE_MS,
                initialExtensionUsed = persisted.feedAllowance?.extensionUsed == true
            )
        } else {
            null
        }
        feedEngine = engine

        val recovered = when {
            persisted.state == SessionLifecycleState.PAUSED -> {
                currentIntervalKind = IntervalKind.PAUSED
                currentIntervalReason = "recovered_paused"
                currentIntervalStartEpochMs = nowEpoch
                lastTickEpochMs = nowEpoch
                lastTickElapsedMs = nowElapsed
                persisted.copy(feedAllowance = engine?.snapshot())
            }
            gapMs > 5 * 60_000L -> {
                currentIntervalKind = IntervalKind.PAUSED
                currentIntervalReason = "recovered_after_long_restart"
                currentIntervalStartEpochMs = nowEpoch
                lastTickEpochMs = nowEpoch
                lastTickElapsedMs = nowElapsed
                persisted.copy(
                    state = SessionLifecycleState.PAUSED,
                    pauseReason = PauseReason.RECOVERABLE_DISCONTINUITY,
                    feedAllowance = engine?.snapshot()
                )
            }
            else -> {
                val newFocused = persisted.focusedElapsedMs + gapMs
                val recoveryInterval = if (gapMs > 0L) {
                    listOf(
                        RecordedSessionInterval(
                            sessionUuid = persisted.sessionUuid,
                            deviceId = localDeviceId,
                            kind = IntervalKind.FOCUSED,
                            reason = "recovered_across_restart",
                            startEpochMs = lastCheckpointedAtEpochMs,
                            endEpochMs = nowEpoch
                        )
                    )
                } else emptyList()

                if (!persisted.isWindDown && newFocused >= persisted.plannedDurationMs) {
                    currentIntervalKind = null
                    lastTickEpochMs = nowEpoch
                    lastTickElapsedMs = nowElapsed
                    persisted.copy(
                        state = SessionLifecycleState.COMPLETED,
                        pauseReason = PauseReason.NONE,
                        focusedElapsedMs = persisted.plannedDurationMs,
                        endedAtEpochMs = nowEpoch,
                        intervals = persisted.intervals + recoveryInterval,
                        feedAllowance = engine?.onPermissionRevokedOrScreenOff(nowElapsed)
                    )
                } else {
                    currentIntervalKind = IntervalKind.FOCUSED
                    currentIntervalReason = "recovered_running"
                    currentIntervalStartEpochMs = nowEpoch
                    lastTickEpochMs = nowEpoch
                    lastTickElapsedMs = nowElapsed
                    persisted.copy(
                        state = SessionLifecycleState.RUNNING,
                        pauseReason = PauseReason.NONE,
                        focusedElapsedMs = newFocused,
                        intervals = persisted.intervals + recoveryInterval,
                        feedAllowance = engine?.snapshot()
                    )
                }
            }
        }
        _session.value = recovered
        return recovered
    }

    fun joinSharedSession(
        remoteSessionUuid: String,
        presetName: String = "Focus",
        mode: FocusMode,
        feedRemindersEnabled: Boolean = true,
        taskTitle: String,
        originDeviceId: String,
        startedAtEpochMs: Long,
        plannedDurationMs: Long
    ): SessionTransitionResult = synchronized(lock) {
        val nowEpoch = clock.nowEpochMs()
        if (leftRemoteSessionIds.contains(remoteSessionUuid)) {
            return SessionTransitionResult.ExpiredOrAlreadyLeft
        }
        if (nowEpoch >= startedAtEpochMs + plannedDurationMs) {
            return SessionTransitionResult.ExpiredOrAlreadyLeft
        }
        val cur = _session.value
        if (cur != null && cur.isActiveOnDevice && cur.sessionUuid != remoteSessionUuid) {
            return SessionTransitionResult.ConflictActiveSession(cur)
        }

        val engine = if (feedRemindersEnabled) FeedBudgetEngine(sessionUuid = remoteSessionUuid) else null
        feedEngine = engine
        val nowElapsed = clock.elapsedRealtimeMs()
        currentIntervalKind = IntervalKind.FOCUSED
        currentIntervalReason = "joined_shared_session"
        currentIntervalStartEpochMs = nowEpoch
        lastTickEpochMs = nowEpoch
        lastTickElapsedMs = nowElapsed

        val joined = ActiveSessionSnapshot(
            sessionUuid = remoteSessionUuid,
            presetName = presetName,
            mode = mode,
            isWindDown = mode == FocusMode.BEDTIME,
            feedRemindersEnabled = feedRemindersEnabled,
            state = SessionLifecycleState.RUNNING,
            taskTitle = taskTitle,
            originDeviceId = originDeviceId,
            isInitiator = false,
            plannedDurationMs = plannedDurationMs,
            startedAtEpochMs = startedAtEpochMs,
            focusedElapsedMs = (nowEpoch - startedAtEpochMs).coerceAtLeast(0L),
            feedAllowance = engine?.snapshot()
        )
        _session.value = joined
        return SessionTransitionResult.Success(joined)
    }

    fun leaveSharedSessionLocally(): SessionTransitionResult = synchronized(lock) {
        val cur = _session.value ?: return SessionTransitionResult.InvalidTransition("No active session")
        leftRemoteSessionIds.add(cur.sessionUuid)
        val ended = endSessionInternal("Left shared session on this device").copy(hasLeftLocally = true)
        _session.value = ended
        return SessionTransitionResult.Success(ended)
    }

    /**
     * Processes scrubbed foreground surface observations.
     * If feedRemindersEnabled == false on the active preset, NEVER counts feed budget,
     * NEVER pauses the session, and NEVER shows the feed pill or cover!
     */
    fun onWindowObservation(obs: WindowStructureObservation): ActiveSessionSnapshot? = synchronized(lock) {
        val cur = _session.value ?: return null
        if (!cur.isActiveOnDevice) return cur

        // Preset has feed reminders turned OFF -> keep session running untouched, zero feed overlay!
        if (!cur.feedRemindersEnabled) {
            return cur
        }
        val engine = feedEngine ?: return cur

        flushCurrentSegmentInternal()
        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()

        if (cur.state == SessionLifecycleState.PAUSED && cur.pauseReason == PauseReason.MANUAL_USER) {
            val feedSnap = engine.onPermissionRevokedOrScreenOff(nowElapsed)
            val updated = _session.value!!.copy(feedAllowance = feedSnap)
            _session.value = updated
            return updated
        }

        val classification = classifier.classify(obs, engine.suppressedSet())
        val feedSnap = engine.onObservation(classification, obs.packageName, nowElapsed)

        val updated = when (classification) {
            is SurfaceClassification.FeedActive -> {
                currentIntervalKind = IntervalKind.RESTRICTED_FEED
                currentIntervalReason = "feed_active:${classification.reason.name}"
                currentIntervalStartEpochMs = nowEpoch
                lastTickEpochMs = nowEpoch
                lastTickElapsedMs = nowElapsed
                _session.value!!.copy(
                    state = SessionLifecycleState.PAUSED,
                    pauseReason = PauseReason.FEED_ACTIVE,
                    feedAllowance = feedSnap
                )
            }
            is SurfaceClassification.NotFeed -> {
                val curNow = _session.value!!
                if (curNow.state == SessionLifecycleState.PAUSED && curNow.pauseReason == PauseReason.FEED_ACTIVE) {
                    currentIntervalKind = IntervalKind.FOCUSED
                    currentIntervalReason = "resumed_after_feed"
                    currentIntervalStartEpochMs = nowEpoch
                    lastTickEpochMs = nowEpoch
                    lastTickElapsedMs = nowElapsed
                    curNow.copy(
                        state = SessionLifecycleState.RUNNING,
                        pauseReason = PauseReason.NONE,
                        feedAllowance = feedSnap
                    )
                } else {
                    curNow.copy(feedAllowance = feedSnap)
                }
            }
        }
        _session.value = updated
        return updated
    }

    fun grantFeedExtension(): ExtensionGrantResult = synchronized(lock) {
        val cur = _session.value ?: return ExtensionGrantResult.NoActiveSession
        if (!cur.isActiveOnDevice || !cur.feedRemindersEnabled) return ExtensionGrantResult.NoActiveSession
        val engine = feedEngine ?: return ExtensionGrantResult.NoActiveSession
        val res = engine.grantSingleExtension(clock.elapsedRealtimeMs())
        _session.value = cur.copy(feedAllowance = engine.snapshot())
        return res
    }

    fun dismissIncorrectFeedMatch(): ActiveSessionSnapshot? = synchronized(lock) {
        val cur = _session.value ?: return null
        val engine = feedEngine ?: return cur
        flushCurrentSegmentInternal()
        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()
        val feedSnap = engine.dismissIncorrectMatch(nowElapsed)

        val next = if (cur.state == SessionLifecycleState.PAUSED && cur.pauseReason == PauseReason.FEED_ACTIVE) {
            currentIntervalKind = IntervalKind.FOCUSED
            currentIntervalReason = "dismissed_incorrect_match"
            currentIntervalStartEpochMs = nowEpoch
            lastTickEpochMs = nowEpoch
            lastTickElapsedMs = nowElapsed
            cur.copy(
                state = SessionLifecycleState.RUNNING,
                pauseReason = PauseReason.NONE,
                feedAllowance = feedSnap
            )
        } else {
            cur.copy(feedAllowance = feedSnap)
        }
        _session.value = next
        return next
    }

    fun onTick(): ActiveSessionSnapshot? = synchronized(lock) {
        val cur = _session.value ?: return null
        if (!cur.isActiveOnDevice) return cur

        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()

        val monotonicDelta = nowElapsed - lastTickElapsedMs
        val wallDelta = nowEpoch - lastTickEpochMs
        if (monotonicDelta < 0L || kotlin.math.abs(wallDelta - monotonicDelta) > CLOCK_DRIFT_TOLERANCE_MS) {
            currentIntervalKind = IntervalKind.PAUSED
            currentIntervalReason = "recoverable_discontinuity"
            currentIntervalStartEpochMs = nowEpoch
            lastTickEpochMs = nowEpoch
            lastTickElapsedMs = nowElapsed
            val paused = cur.copy(
                state = SessionLifecycleState.PAUSED,
                pauseReason = PauseReason.RECOVERABLE_DISCONTINUITY,
                feedAllowance = feedEngine?.onPermissionRevokedOrScreenOff(nowElapsed)
            )
            _session.value = paused
            return paused
        }

        flushCurrentSegmentInternal()
        val refreshed = _session.value!!
        val feedSnap = if (refreshed.feedRemindersEnabled) {
            feedEngine?.onMonotonicTick(nowElapsed)
        } else {
            null
        }

        if (!refreshed.isWindDown &&
            refreshed.state == SessionLifecycleState.RUNNING &&
            refreshed.focusedElapsedMs >= refreshed.plannedDurationMs
        ) {
            currentIntervalKind = null
            val done = refreshed.copy(
                state = SessionLifecycleState.COMPLETED,
                pauseReason = PauseReason.NONE,
                endedAtEpochMs = nowEpoch,
                feedAllowance = feedEngine?.onPermissionRevokedOrScreenOff(nowElapsed)
            )
            _session.value = done
            return done
        }

        val withFeed = refreshed.copy(feedAllowance = feedSnap)
        _session.value = withFeed
        return withFeed
    }

    private fun endSessionInternal(reason: String): ActiveSessionSnapshot {
        flushCurrentSegmentInternal()
        currentIntervalKind = null
        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()
        val ended = _session.value!!.copy(
            state = SessionLifecycleState.ENDED,
            pauseReason = PauseReason.NONE,
            endedAtEpochMs = nowEpoch,
            feedAllowance = feedEngine?.onPermissionRevokedOrScreenOff(nowElapsed)
        )
        _session.value = ended
        return ended
    }

    private fun flushCurrentSegmentInternal() {
        val cur = _session.value ?: return
        val kind = currentIntervalKind ?: return
        val nowEpoch = clock.nowEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()

        val monotonicDelta = (nowElapsed - lastTickElapsedMs).coerceAtLeast(0L)
        if (monotonicDelta <= 0L) return

        val segEndEpoch = maxOf(currentIntervalStartEpochMs + 1L, lastTickEpochMs + monotonicDelta)
        val last = cur.intervals.lastOrNull()
        val segments = if (last != null && last.deviceId == localDeviceId &&
            last.sessionUuid == cur.sessionUuid && last.kind == kind &&
            last.reason == currentIntervalReason && last.endEpochMs == currentIntervalStartEpochMs
        ) {
            cur.intervals.dropLast(1) + last.copy(endEpochMs = segEndEpoch)
        } else {
            cur.intervals + RecordedSessionInterval(
                sessionUuid = cur.sessionUuid,
                deviceId = localDeviceId,
                kind = kind,
                reason = currentIntervalReason,
                startEpochMs = currentIntervalStartEpochMs,
                endEpochMs = segEndEpoch
            )
        }

        val addedFocus = if (kind == IntervalKind.FOCUSED) monotonicDelta else 0L
        val addedPause = if (kind == IntervalKind.PAUSED) monotonicDelta else 0L

        currentIntervalStartEpochMs = segEndEpoch
        lastTickEpochMs = nowEpoch
        lastTickElapsedMs = nowElapsed

        _session.value = cur.copy(
            focusedElapsedMs = cur.focusedElapsedMs + addedFocus,
            pausedElapsedMs = cur.pausedElapsedMs + addedPause,
            intervals = segments
        )
    }
}
