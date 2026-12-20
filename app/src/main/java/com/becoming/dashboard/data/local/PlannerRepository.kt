package com.becoming.dashboard.data.local

import androidx.room.withTransaction
import com.becoming.dashboard.data.migration.LegacyBecomingParser
import com.becoming.dashboard.data.migration.LegacyImportPreview
import com.becoming.dashboard.data.migration.LegacyParseResult
import com.becoming.dashboard.data.migration.RawLegacySnapshot
import com.becoming.dashboard.domain.ActiveSessionSnapshot
import com.becoming.dashboard.domain.CheckInLevel
import com.becoming.dashboard.domain.DayCalendarEngine
import com.becoming.dashboard.domain.FocusPreset
import com.becoming.dashboard.domain.HabitCheckInRecord
import com.becoming.dashboard.domain.HabitDefinition
import com.becoming.dashboard.domain.HabitScheduleVersion
import com.becoming.dashboard.domain.MonotonicClock
import com.becoming.dashboard.domain.SavedSessionSummaryRecord
import com.becoming.dashboard.domain.SavedTaskDayRecord
import com.becoming.dashboard.domain.TaskDayStatus
import com.becoming.dashboard.domain.WeeklyReviewCalculator
import com.becoming.dashboard.domain.WeeklyReviewSummary
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class PlannerRepository(
    private val db: GuardianDatabase,
    private val privateDb: GuardianPrivateDatabase,
    private val clock: MonotonicClock,
    private val changesPaused: () -> Boolean
) {
    val dao: PlannerDao get() = db.plannerDao()
    val privateDao: PrivateDataDao get() = privateDb.privateDao()

    suspend fun ensureInitialized(defaultTimeZoneId: String = "Asia/Kolkata"): ProfilePreferencesEntity {
        val zone = DayCalendarEngine.parseZoneOrDefault(defaultTimeZoneId)
        val today = DayCalendarEngine.dayKeyAt(clock.nowEpochMs(), zone)

        return db.withTransaction {
            val existingPresets = dao.getActivePresets()
            if (existingPresets.isEmpty()) {
                val defaults = FocusPreset.builtInDefaults().map { p ->
                    FocusPresetEntity(
                        presetId = p.presetId,
                        name = p.name,
                        defaultDurationMinutes = p.defaultDurationMinutes,
                        feedRemindersEnabled = p.feedRemindersEnabled,
                        isWindDown = p.isWindDown,
                        isBuiltIn = p.isBuiltIn,
                        allowedAppsCsv = p.allowedAppsPackages.joinToString(","),
                        sortOrder = p.sortOrder
                    )
                }
                dao.upsertPresets(defaults)
            }

            val prefs = dao.getPreferences()
            if (prefs != null) {
                prefs
            } else {
                val created = ProfilePreferencesEntity(
                    id = 1,
                    profileUuid = UUID.randomUUID().toString(),
                    displayName = "You",
                    journeyStartDayKey = today,
                    timeZoneId = zone.id
                )
                dao.upsertPreferences(created)
                dao.upsertBedtimePlan(
                    BedtimePlanEntity(
                        id = 1,
                        plannedLocalTimeHm = "22:30",
                        daysOfWeekCsv = "0,1,2,3,4,5,6",
                        timeZoneId = zone.id,
                        reminderEnabled = false,
                        updatedAtEpochMs = clock.nowEpochMs()
                    )
                )
                created
            }
        }
    }

    // =========================================================================
    // Presets (Built-in renamable + user-created custom presets)
    // =========================================================================

    fun mapEntityToPreset(e: FocusPresetEntity): FocusPreset = FocusPreset(
        presetId = e.presetId,
        name = e.name,
        defaultDurationMinutes = e.defaultDurationMinutes,
        feedRemindersEnabled = e.feedRemindersEnabled,
        isWindDown = e.isWindDown,
        isBuiltIn = e.isBuiltIn,
        allowedAppsPackages = e.allowedAppsCsv.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
            .ifEmpty { FocusPreset.DEFAULT_ALLOWED_PACKAGES },
        sortOrder = e.sortOrder
    )

    suspend fun savePreset(
        presetId: String?,
        name: String,
        defaultDurationMinutes: Int,
        feedRemindersEnabled: Boolean,
        isWindDown: Boolean = false,
        allowedAppsPackages: Set<String> = FocusPreset.DEFAULT_ALLOWED_PACKAGES
    ): FocusPreset {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Preset name cannot be blank." }
        val existingList = dao.getActivePresets()
        val existing = presetId?.let { id -> existingList.find { it.presetId == id } }
        val entity = FocusPresetEntity(
            presetId = existing?.presetId ?: "preset-custom-${UUID.randomUUID()}",
            name = cleanName,
            defaultDurationMinutes = defaultDurationMinutes.coerceIn(1, 360),
            feedRemindersEnabled = feedRemindersEnabled,
            isWindDown = existing?.isWindDown ?: isWindDown,
            isBuiltIn = existing?.isBuiltIn ?: false,
            allowedAppsCsv = allowedAppsPackages.joinToString(","),
            sortOrder = existing?.sortOrder ?: (existingList.size + 1)
        )
        db.withTransaction {
            dao.upsertPreset(entity)
            enqueueOutbox("focus_preset", entity.presetId, 0L, "UPSERT", JSONObject()
                .put("presetId", entity.presetId).put("name", entity.name)
                .put("defaultDurationMinutes", entity.defaultDurationMinutes)
                .put("feedRemindersEnabled", entity.feedRemindersEnabled)
                .put("isWindDown", entity.isWindDown).put("isBuiltIn", entity.isBuiltIn)
                .put("allowedAppsCsv", entity.allowedAppsCsv).put("sortOrder", entity.sortOrder))
        }
        return mapEntityToPreset(entity)
    }

    // =========================================================================
    // Tasks & Daily Status (Priority, Minimum, Done, Postpone, Undo)
    // =========================================================================

    suspend fun saveTask(
        taskUuid: String? = null,
        title: String,
        minimumStep: String? = null,
        resumeNote: String = "",
        resourceUri: String? = null,
        resourceLabel: String? = null,
        preferredPresetId: String = FocusPreset.ID_WORK,
        makePriority: Boolean = false,
        dayKey: String
    ): TaskEntity {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "Task title cannot be blank." }
        val now = clock.nowEpochMs()

        return db.withTransaction {
            if (makePriority) {
                dao.clearAllTaskPriorities()
            }
            val existing = taskUuid?.let { dao.getTask(it) }
            val nextRev = (existing?.revision ?: 0L) + 1L
            val saved = TaskEntity(
                taskUuid = existing?.taskUuid ?: UUID.randomUUID().toString(),
                title = cleanTitle,
                minimumStep = minimumStep?.trim()?.takeIf { it.isNotEmpty() },
                resumeNote = resumeNote.trim(),
                resourceUri = resourceUri?.trim()?.takeIf { it.isNotEmpty() },
                resourceLabel = resourceLabel?.trim()?.takeIf { it.isNotEmpty() },
                preferredPresetId = preferredPresetId,
                isPriority = if (makePriority) true else (existing?.isPriority ?: false),
                createdDayKey = existing?.createdDayKey ?: dayKey,
                createdAtEpochMs = existing?.createdAtEpochMs ?: now,
                updatedAtEpochMs = now,
                archivedAtEpochMs = existing?.archivedAtEpochMs,
                revision = nextRev
            )
            dao.upsertTask(saved)
            enqueueOutbox(
                entityType = "task",
                entityId = saved.taskUuid,
                expectedRevision = nextRev - 1L,
                opType = "UPSERT",
                payload = JSONObject()
                    .put("taskUuid", saved.taskUuid)
                    .put("title", saved.title)
                    .put("createdDayKey", saved.createdDayKey)
                    .put("createdAtEpochMs", saved.createdAtEpochMs)
                    .put("preferredPresetId", saved.preferredPresetId)
                    .put("minimumStep", saved.minimumStep ?: JSONObject.NULL)
                    .put("resumeNote", saved.resumeNote)
                    .put("isPriority", saved.isPriority)
            )
            saved
        }
    }

    suspend fun setPriorityTask(taskUuid: String) {
        val now = clock.nowEpochMs()
        db.withTransaction {
            val target = dao.getTask(taskUuid) ?: return@withTransaction
            dao.clearAllTaskPriorities()
            val updated = target.copy(isPriority = true, updatedAtEpochMs = now, revision = target.revision + 1L)
            dao.upsertTask(updated)
            enqueueOutbox(
                entityType = "task",
                entityId = updated.taskUuid,
                expectedRevision = target.revision,
                opType = "SET_PRIORITY",
                payload = JSONObject().put("taskUuid", updated.taskUuid).put("isPriority", true)
            )
        }
    }

    suspend fun archiveTask(taskUuid: String) {
        val now = clock.nowEpochMs()
        db.withTransaction {
            val existing = dao.getTask(taskUuid) ?: return@withTransaction
            val archived = existing.copy(
                isPriority = false,
                archivedAtEpochMs = now,
                updatedAtEpochMs = now,
                revision = existing.revision + 1L
            )
            dao.upsertTask(archived)
            enqueueOutbox(
                entityType = "task",
                entityId = archived.taskUuid,
                expectedRevision = existing.revision,
                opType = "ARCHIVE",
                payload = JSONObject().put("taskUuid", archived.taskUuid).put("archivedAtEpochMs", now)
            )
        }
    }

    suspend fun updateTaskStatusForDay(
        taskUuid: String,
        dayKey: String,
        status: TaskDayStatus
    ): TaskDayEntryEntity? {
        val now = clock.nowEpochMs()
        return db.withTransaction {
            val task = dao.getTask(taskUuid) ?: return@withTransaction null
            val prev = dao.getTaskDayEntry(taskUuid, dayKey)
            val nextRev = (prev?.revision ?: 0L) + 1L
            val entry = TaskDayEntryEntity(
                taskUuid = taskUuid,
                dayKey = dayKey,
                taskTitleSnapshot = task.title,
                status = status.name,
                previousStatus = prev?.status ?: TaskDayStatus.PENDING.name,
                updatedAtEpochMs = now,
                revision = nextRev
            )
            dao.upsertTaskDayEntry(entry)
            enqueueOutbox(
                entityType = "task_day_entry",
                entityId = "$taskUuid|$dayKey",
                expectedRevision = nextRev - 1L,
                opType = "UPSERT",
                payload = JSONObject()
                    .put("taskUuid", taskUuid)
                    .put("dayKey", dayKey)
                    .put("status", status.name)
            )
            entry
        }
    }

    suspend fun undoTaskStatusForDay(taskUuid: String, dayKey: String): TaskDayEntryEntity? {
        val now = clock.nowEpochMs()
        return db.withTransaction {
            val existing = dao.getTaskDayEntry(taskUuid, dayKey) ?: return@withTransaction null
            val restoredStatus = existing.previousStatus ?: TaskDayStatus.PENDING.name
            val nextRev = existing.revision + 1L
            val reversed = existing.copy(
                status = restoredStatus,
                previousStatus = existing.status,
                updatedAtEpochMs = now,
                revision = nextRev
            )
            dao.upsertTaskDayEntry(reversed)
            enqueueOutbox(
                entityType = "task_day_entry",
                entityId = "$taskUuid|$dayKey",
                expectedRevision = existing.revision,
                opType = "UNDO",
                payload = JSONObject()
                    .put("taskUuid", taskUuid)
                    .put("dayKey", dayKey)
                    .put("status", restoredStatus)
            )
            reversed
        }
    }

    // =========================================================================
    // Routines / Habits (Checkmark, Numeric + Unit, Minimum Step, Dated Schedules)
    // =========================================================================

    suspend fun saveHabit(
        habitUuid: String? = null,
        title: String,
        category: String = "Personal",
        unit: String? = null,
        targetValue: Double? = null,
        durationMinutes: Int? = null,
        minimumStep: String? = null,
        daysOfWeekZeroSun: Set<Int> = setOf(0, 1, 2, 3, 4, 5, 6),
        effectiveFromDayKey: String
    ): HabitEntity {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "Routine title cannot be blank." }
        val now = clock.nowEpochMs()
        val daysCsv = daysOfWeekZeroSun.filter { it in 0..6 }.sorted().ifEmpty { listOf(0, 1, 2, 3, 4, 5, 6) }.joinToString(",")

        return db.withTransaction {
            val existing = habitUuid?.let { dao.getHabit(it) }
            val nextRev = (existing?.revision ?: 0L) + 1L
            val uuid = existing?.habitUuid ?: UUID.randomUUID().toString()
            val saved = HabitEntity(
                habitUuid = uuid,
                title = cleanTitle,
                category = category.trim().ifEmpty { "Personal" },
                unit = unit?.trim()?.takeIf { it.isNotEmpty() },
                targetValue = targetValue?.takeIf { it > 0.0 },
                durationMinutes = durationMinutes?.takeIf { it > 0 },
                minimumStep = minimumStep?.trim()?.takeIf { it.isNotEmpty() },
                defaultDaysCsv = daysCsv,
                createdDayKey = existing?.createdDayKey ?: effectiveFromDayKey,
                archivedDayKey = existing?.archivedDayKey,
                updatedAtEpochMs = now,
                revision = nextRev
            )
            dao.upsertHabit(saved)
            dao.upsertHabitSchedule(
                HabitScheduleEntity(
                    habitUuid = uuid,
                    effectiveFromDayKey = effectiveFromDayKey,
                    daysOfWeekCsv = daysCsv,
                    updatedAtEpochMs = now
                )
            )
            enqueueOutbox(
                entityType = "habit",
                entityId = uuid,
                expectedRevision = nextRev - 1L,
                opType = "UPSERT",
                payload = JSONObject()
                    .put("habitUuid", uuid)
                    .put("title", saved.title)
                    .put("category", saved.category)
                    .put("unit", saved.unit ?: JSONObject.NULL)
                    .put("targetValue", saved.targetValue ?: JSONObject.NULL)
                    .put("minimumStep", saved.minimumStep ?: JSONObject.NULL)
                    .put("durationMinutes", saved.durationMinutes ?: JSONObject.NULL)
                    .put("createdDayKey", saved.createdDayKey)
                    .put("effectiveFromDayKey", effectiveFromDayKey)
                    .put("daysOfWeekCsv", daysCsv)
            )
            saved
        }
    }

    suspend fun archiveHabit(habitUuid: String, currentTodayKey: String) {
        val now = clock.nowEpochMs()
        val effectiveArchiveDay = DayCalendarEngine.addDays(currentTodayKey, 1)
        db.withTransaction {
            val existing = dao.getHabit(habitUuid) ?: return@withTransaction
            val archived = existing.copy(
                archivedDayKey = effectiveArchiveDay,
                reminderTimeHm = null,
                updatedAtEpochMs = now,
                revision = existing.revision + 1L
            )
            dao.upsertHabit(archived)
            enqueueOutbox(
                entityType = "habit",
                entityId = habitUuid,
                expectedRevision = existing.revision,
                opType = "ARCHIVE",
                payload = JSONObject().put("habitUuid", habitUuid).put("archivedDayKey", effectiveArchiveDay)
            )
        }
    }

    /**
     * Logs a routine directly on Today or History without requiring a timer.
     * Supports binary checkmarks, numeric entries with a unit (e.g., 3 gym sets), and minimum steps.
     */
    suspend fun logHabitCheckIn(
        habitUuid: String,
        dayKey: String,
        level: CheckInLevel,
        numericValue: Double? = null
    ): HabitDayCheckInEntity {
        if (numericValue != null) {
            require(numericValue >= 0.0) { "Numeric routine value cannot be negative." }
        }
        val now = clock.nowEpochMs()
        return db.withTransaction {
            val prev = dao.getHabitCheckIn(habitUuid, dayKey)
            val nextRev = (prev?.revision ?: 0L) + 1L
            val saved = HabitDayCheckInEntity(
                habitUuid = habitUuid,
                dayKey = dayKey,
                level = level.name,
                numericValue = if (level == CheckInLevel.NONE) null else numericValue,
                previousLevel = prev?.level ?: CheckInLevel.NONE.name,
                previousNumericValue = prev?.numericValue,
                isLegacyImported = false,
                updatedAtEpochMs = now,
                revision = nextRev
            )
            dao.upsertHabitCheckIn(saved)
            enqueueOutbox(
                entityType = "habit_checkin",
                entityId = "$habitUuid|$dayKey",
                expectedRevision = nextRev - 1L,
                opType = "UPSERT",
                payload = JSONObject()
                    .put("habitUuid", habitUuid)
                    .put("dayKey", dayKey)
                    .put("level", level.name)
                    .put("numericValue", saved.numericValue ?: JSONObject.NULL)
            )
            saved
        }
    }

    suspend fun undoHabitCheckIn(habitUuid: String, dayKey: String): HabitDayCheckInEntity? {
        val now = clock.nowEpochMs()
        return db.withTransaction {
            val cur = dao.getHabitCheckIn(habitUuid, dayKey) ?: return@withTransaction null
            val restoredLevel = cur.previousLevel ?: CheckInLevel.NONE.name
            val restoredVal = if (restoredLevel == CheckInLevel.NONE.name) null else cur.previousNumericValue
            val nextRev = cur.revision + 1L
            val reversed = cur.copy(
                level = restoredLevel,
                numericValue = restoredVal,
                previousLevel = cur.level,
                previousNumericValue = cur.numericValue,
                updatedAtEpochMs = now,
                revision = nextRev
            )
            dao.upsertHabitCheckIn(reversed)
            enqueueOutbox(
                entityType = "habit_checkin",
                entityId = "$habitUuid|$dayKey",
                expectedRevision = cur.revision,
                opType = "UNDO",
                payload = JSONObject()
                    .put("habitUuid", habitUuid)
                    .put("dayKey", dayKey)
                    .put("level", restoredLevel)
                    .put("numericValue", restoredVal ?: JSONObject.NULL)
            )
            reversed
        }
    }

    // =========================================================================
    // Quick Capture & Inbox (1-tap offline capture on Today & during Focus Session)
    // =========================================================================

    suspend fun saveQuickCapture(
        text: String,
        dayKey: String,
        activeSessionUuid: String? = null,
        activeSessionTaskTitle: String? = null
    ): QuickCaptureEntity {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Enter a short note to capture." }
        val now = clock.nowEpochMs()
        val entity = QuickCaptureEntity(
            captureUuid = UUID.randomUUID().toString(),
            text = clean,
            capturedDayKey = dayKey,
            sessionUuid = activeSessionUuid,
            sessionTaskTitle = activeSessionTaskTitle?.takeIf { it.isNotBlank() },
            status = "OPEN",
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
        dao.upsertQuickCapture(entity)
        return entity
    }

    suspend fun convertQuickCaptureToTask(
        capture: QuickCaptureEntity,
        dayKey: String,
        preferredPresetId: String = FocusPreset.ID_PERSONAL
    ): TaskEntity {
        val now = clock.nowEpochMs()
        return db.withTransaction {
            val task = saveTask(
                title = capture.text,
                preferredPresetId = preferredPresetId,
                dayKey = dayKey
            )
            dao.upsertQuickCapture(
                capture.copy(
                    status = "CONVERTED_TO_TASK",
                    convertedTaskUuid = task.taskUuid,
                    updatedAtEpochMs = now
                )
            )
            task
        }
    }

    suspend fun markQuickCaptureHandled(capture: QuickCaptureEntity) {
        dao.upsertQuickCapture(
            capture.copy(status = "HANDLED", updatedAtEpochMs = clock.nowEpochMs())
        )
    }

    suspend fun deleteQuickCapture(captureUuid: String) {
        dao.deleteQuickCapture(captureUuid)
    }

    // =========================================================================
    // Focus Sessions, Checkpoints (Process-Death Recovery), & Bedtime Entries
    // =========================================================================

    suspend fun checkpointActiveFocusSession(
        snapshot: ActiveSessionSnapshot,
        primaryDayKey: String
    ) {
        val now = clock.nowEpochMs()
        db.withTransaction {
            val entity = FocusSessionEntity(
                sessionUuid = snapshot.sessionUuid,
                parentSessionUuid = snapshot.parentSessionUuid,
                presetId = snapshot.presetId,
                presetNameSnapshot = snapshot.presetName,
                mode = snapshot.mode.name,
                feedRemindersEnabled = snapshot.feedRemindersEnabled,
                taskUuid = snapshot.taskUuid,
                taskTitleSnapshot = snapshot.taskTitle ?: snapshot.presetName,
                resumeNoteSnapshot = snapshot.resumeNote,
                resourceUriSnapshot = snapshot.resourceUri,
                resourceLabelSnapshot = snapshot.resourceLabel,
                originDeviceId = snapshot.originDeviceId,
                plannedDurationMs = snapshot.plannedDurationMs,
                focusedDurationMs = snapshot.focusedElapsedMs,
                pausedDurationMs = snapshot.pausedElapsedMs,
                remainingFeedAllowanceMs = snapshot.feedAllowance?.remainingAllowanceMs ?: 120_000L,
                resetsLoggedCount = snapshot.resetsLoggedCount,
                extensionUsed = snapshot.feedAllowance?.extensionUsed == true,
                primaryDayKey = primaryDayKey,
                startedAtEpochMs = snapshot.startedAtEpochMs,
                endedAtEpochMs = now, // Stores last checkpoint timestamp while RUNNING/PAUSED
                endState = snapshot.state.name
            )
            dao.upsertFocusSession(entity)
            if (snapshot.intervals.isNotEmpty()) {
                dao.upsertFocusIntervals(
                    snapshot.intervals.map { iv ->
                        FocusIntervalEntity(
                            intervalUuid = iv.intervalUuid,
                            sessionUuid = iv.sessionUuid,
                            deviceId = iv.deviceId,
                            kind = iv.kind.name,
                            reason = iv.reason,
                            startEpochMs = iv.startEpochMs,
                            endEpochMs = iv.endEpochMs
                        )
                    }
                )
            }
        }
    }

    suspend fun loadRecoverableSessionPair(): Pair<ActiveSessionSnapshot, Long>? {
        val entity = dao.getRecoverableActiveSession() ?: return null
        val intervals = dao.getIntervalsForSession(entity.sessionUuid).map { iv ->
            com.becoming.dashboard.domain.RecordedSessionInterval(
                intervalUuid = iv.intervalUuid,
                sessionUuid = iv.sessionUuid,
                deviceId = iv.deviceId,
                kind = runCatching { com.becoming.dashboard.domain.IntervalKind.valueOf(iv.kind) }
                    .getOrDefault(com.becoming.dashboard.domain.IntervalKind.FOCUSED),
                reason = iv.reason,
                startEpochMs = iv.startEpochMs,
                endEpochMs = iv.endEpochMs
            )
        }
        val mode = runCatching { com.becoming.dashboard.domain.FocusMode.valueOf(entity.mode) }
            .getOrDefault(com.becoming.dashboard.domain.FocusMode.STUDY)
        val state = runCatching { com.becoming.dashboard.domain.SessionLifecycleState.valueOf(entity.endState) }
            .getOrDefault(com.becoming.dashboard.domain.SessionLifecycleState.PAUSED)

        val feedSnap = if (entity.feedRemindersEnabled) {
            com.becoming.dashboard.domain.FeedAllowanceSnapshot(
                sessionUuid = entity.sessionUuid,
                uiState = com.becoming.dashboard.domain.FeedUiState.OUTSIDE_FEED,
                activeFeedLabel = null,
                activeSurfaceSignature = null,
                remainingAllowanceMs = entity.remainingFeedAllowanceMs,
                extensionUsed = entity.extensionUsed,
                suppressedSignatures = emptySet()
            )
        } else null

        val snap = ActiveSessionSnapshot(
            sessionUuid = entity.sessionUuid,
            parentSessionUuid = entity.parentSessionUuid,
            presetId = entity.presetId,
            presetName = entity.presetNameSnapshot,
            mode = mode,
            isWindDown = mode == com.becoming.dashboard.domain.FocusMode.BEDTIME,
            feedRemindersEnabled = entity.feedRemindersEnabled,
            state = state,
            pauseReason = if (state == com.becoming.dashboard.domain.SessionLifecycleState.PAUSED) {
                com.becoming.dashboard.domain.PauseReason.MANUAL_USER
            } else {
                com.becoming.dashboard.domain.PauseReason.NONE
            },
            taskUuid = entity.taskUuid,
            taskTitle = entity.taskTitleSnapshot,
            resumeNote = entity.resumeNoteSnapshot,
            resourceUri = entity.resourceUriSnapshot,
            resourceLabel = entity.resourceLabelSnapshot,
            originDeviceId = entity.originDeviceId,
            plannedDurationMs = entity.plannedDurationMs,
            startedAtEpochMs = entity.startedAtEpochMs,
            focusedElapsedMs = entity.focusedDurationMs,
            pausedElapsedMs = entity.pausedDurationMs,
            resetsLoggedCount = entity.resetsLoggedCount,
            intervals = intervals,
            feedAllowance = feedSnap
        )
        return snap to entity.endedAtEpochMs
    }

    suspend fun commitFinishedFocusSession(
        snapshot: ActiveSessionSnapshot,
        primaryDayKey: String,
        markLinkedTaskDone: Boolean = false,
        saveWhereILeftOffNote: String? = null
    ): FocusSessionEntity {
        val now = clock.nowEpochMs()
        val endEpoch = snapshot.endedAtEpochMs ?: now

        return db.withTransaction {
            val sessionEntity = FocusSessionEntity(
                sessionUuid = snapshot.sessionUuid,
                parentSessionUuid = snapshot.parentSessionUuid,
                presetId = snapshot.presetId,
                presetNameSnapshot = snapshot.presetName,
                mode = snapshot.mode.name,
                feedRemindersEnabled = snapshot.feedRemindersEnabled,
                taskUuid = snapshot.taskUuid,
                taskTitleSnapshot = snapshot.taskTitle ?: snapshot.presetName,
                resumeNoteSnapshot = saveWhereILeftOffNote?.trim() ?: snapshot.resumeNote,
                resourceUriSnapshot = snapshot.resourceUri,
                resourceLabelSnapshot = snapshot.resourceLabel,
                originDeviceId = snapshot.originDeviceId,
                plannedDurationMs = snapshot.plannedDurationMs,
                focusedDurationMs = snapshot.focusedElapsedMs,
                pausedDurationMs = snapshot.pausedElapsedMs,
                remainingFeedAllowanceMs = snapshot.feedAllowance?.remainingAllowanceMs ?: 0L,
                resetsLoggedCount = snapshot.resetsLoggedCount,
                extensionUsed = snapshot.feedAllowance?.extensionUsed == true,
                primaryDayKey = primaryDayKey,
                startedAtEpochMs = snapshot.startedAtEpochMs,
                endedAtEpochMs = endEpoch,
                endState = snapshot.state.name
            )
            dao.upsertFocusSession(sessionEntity)

            val intervalEntities = snapshot.intervals.map { iv ->
                FocusIntervalEntity(
                    intervalUuid = iv.intervalUuid,
                    sessionUuid = iv.sessionUuid,
                    deviceId = iv.deviceId,
                    kind = iv.kind.name,
                    reason = iv.reason,
                    startEpochMs = iv.startEpochMs,
                    endEpochMs = iv.endEpochMs
                )
            }
            if (intervalEntities.isNotEmpty()) {
                dao.upsertFocusIntervals(intervalEntities)
            }

            if (snapshot.taskUuid != null) {
                val existingTask = dao.getTask(snapshot.taskUuid)
                if (existingTask != null) {
                    val updatedNote = saveWhereILeftOffNote?.trim() ?: snapshot.resumeNote
                    if (updatedNote != existingTask.resumeNote) {
                        dao.upsertTask(
                            existingTask.copy(
                                resumeNote = updatedNote,
                                updatedAtEpochMs = now,
                                revision = existingTask.revision + 1L
                            )
                        )
                    }
                    if (markLinkedTaskDone) {
                        updateTaskStatusForDay(snapshot.taskUuid, primaryDayKey, TaskDayStatus.COMPLETED)
                    }
                }
            }

            if (snapshot.nightKey != null && snapshot.loggedBedtimeEpochMs != null) {
                logExplicitBedtime(
                    nightKey = snapshot.nightKey,
                    loggedEpochMs = snapshot.loggedBedtimeEpochMs,
                    windDownStartedEpochMs = snapshot.startedAtEpochMs
                )
            }

            enqueueOutbox(
                entityType = "focus_session",
                entityId = sessionEntity.sessionUuid,
                expectedRevision = 0L,
                opType = "UPSERT",
                payload = JSONObject()
                    .put("sessionUuid", sessionEntity.sessionUuid)
                    .put("presetId", sessionEntity.presetId)
                    .put("presetName", sessionEntity.presetNameSnapshot)
                    .put("mode", sessionEntity.mode)
                    .put("taskTitle", sessionEntity.taskTitleSnapshot)
                    .put("focusedDurationMs", sessionEntity.focusedDurationMs)
                    .put("primaryDayKey", sessionEntity.primaryDayKey)
                    .put("startedAtEpochMs", sessionEntity.startedAtEpochMs)
                    .put("endedAtEpochMs", sessionEntity.endedAtEpochMs)
                    .put("endState", sessionEntity.endState)
                    .put("originDeviceId", sessionEntity.originDeviceId)
                    .put("plannedDurationMs", sessionEntity.plannedDurationMs)
                    .put("pausedDurationMs", sessionEntity.pausedDurationMs)
                    .put("feedRemindersEnabled", sessionEntity.feedRemindersEnabled)
                    .put("resetsLoggedCount", sessionEntity.resetsLoggedCount)
                    .put("extensionUsed", sessionEntity.extensionUsed)
                    .put("remainingFeedAllowanceMs", sessionEntity.remainingFeedAllowanceMs)
                    .put("taskUuid", sessionEntity.taskUuid)
                    .put("parentSessionUuid", sessionEntity.parentSessionUuid)
                    .put("resumeNote", sessionEntity.resumeNoteSnapshot)
            )
            sessionEntity
        }
    }

    suspend fun saveBedtimePlan(
        plannedLocalTimeHm: String,
        daysOfWeekZeroSun: Set<Int>,
        timeZoneId: String,
        reminderEnabled: Boolean,
        reminderStatus: String
    ): BedtimePlanEntity {
        val entity = BedtimePlanEntity(
            id = 1,
            plannedLocalTimeHm = plannedLocalTimeHm,
            daysOfWeekCsv = daysOfWeekZeroSun.sorted().joinToString(","),
            timeZoneId = timeZoneId,
            reminderEnabled = reminderEnabled,
            lastReminderStatus = reminderStatus,
            updatedAtEpochMs = clock.nowEpochMs()
        )
        dao.upsertBedtimePlan(entity)
        return entity
    }

    suspend fun logExplicitBedtime(
        nightKey: String,
        loggedEpochMs: Long,
        windDownStartedEpochMs: Long? = null,
        correctionReason: String? = null
    ): BedtimeEntryEntity {
        val now = clock.nowEpochMs()
        return db.withTransaction {
            val plan = dao.getBedtimePlan()
            val zoneIdStr = plan?.timeZoneId ?: "Asia/Kolkata"
            val zone = DayCalendarEngine.parseZoneOrDefault(zoneIdStr)
            val prev = dao.getBedtimeEntry(nightKey)
            val historyArr = try {
                JSONArray(prev?.editHistoryJson ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            if (prev?.loggedBedtimeEpochMs != null && prev.loggedBedtimeEpochMs != loggedEpochMs) {
                historyArr.put(
                    JSONObject()
                        .put("previousEpochMs", prev.loggedBedtimeEpochMs)
                        .put("updatedAtEpochMs", now)
                        .put("reason", correctionReason ?: "Morning correction")
                )
            }
            val nextRev = (prev?.revision ?: 0L) + 1L
            val saved = BedtimeEntryEntity(
                nightKey = nightKey,
                plannedLocalTimeHm = prev?.plannedLocalTimeHm ?: plan?.plannedLocalTimeHm ?: "22:30",
                timeZoneId = zone.id,
                windDownStartedEpochMs = windDownStartedEpochMs ?: prev?.windDownStartedEpochMs,
                loggedBedtimeEpochMs = loggedEpochMs,
                localOffsetMinutes = DayCalendarEngine.localOffsetMinutesAt(loggedEpochMs, zone),
                editHistoryJson = historyArr.toString(),
                updatedAtEpochMs = now,
                revision = nextRev
            )
            dao.upsertBedtimeEntry(saved)
            enqueueOutbox(
                entityType = "bedtime_entry",
                entityId = nightKey,
                expectedRevision = nextRev - 1L,
                opType = "UPSERT",
                payload = JSONObject()
                    .put("nightKey", nightKey)
                    .put("loggedBedtimeEpochMs", loggedEpochMs)
                    .put("plannedLocalTimeHm", saved.plannedLocalTimeHm)
                    .put("timeZoneId", saved.timeZoneId)
                    .put("localOffsetMinutes", saved.localOffsetMinutes)
                    .put("windDownStartedEpochMs", saved.windDownStartedEpochMs)
                    .put("editHistoryJson", saved.editHistoryJson)
            )
            saved
        }
    }

    // =========================================================================
    // Weekly Review (Computed strictly from real saved rows + private local notes)
    // =========================================================================

    suspend fun computeWeeklyReview(weekStartDayKey: String): WeeklyReviewSummary {
        val prefs = ensureInitialized()
        val weekEndDayKey = DayCalendarEngine.addDays(weekStartDayKey, 6)
        val habits = loadDomainHabits()
        val checkIns = loadDomainCheckIns()
        val taskEntries = dao.getTaskDayEntriesInRange(weekStartDayKey, weekEndDayKey).map { e ->
            SavedTaskDayRecord(
                taskUuid = e.taskUuid,
                taskTitle = e.taskTitleSnapshot,
                dayKey = e.dayKey,
                status = runCatching { TaskDayStatus.valueOf(e.status) }.getOrDefault(TaskDayStatus.PENDING)
            )
        }
        val sessions = dao.getAllFocusSessions().map { s ->
            SavedSessionSummaryRecord(
                sessionUuid = s.sessionUuid,
                presetId = s.presetId,
                presetName = s.presetNameSnapshot,
                legacyMode = s.mode,
                taskUuid = s.taskUuid,
                taskTitle = s.taskTitleSnapshot,
                dayKey = s.primaryDayKey,
                focusedMillis = s.focusedDurationMs
            )
        }
        val adjustment = dao.getWeeklyAdjustment(weekStartDayKey)?.adjustmentText
        return WeeklyReviewCalculator.compute(
            weekStartDayKey = weekStartDayKey,
            habits = habits,
            checkIns = checkIns,
            taskDayRecords = taskEntries,
            sessionRecords = sessions,
            savedNextWeekAdjustment = adjustment,
            countMinimumInNewRecords = prefs.countMinimumInStreaks
        )
    }

    suspend fun saveNextWeekAdjustment(weekStartDayKey: String, adjustmentText: String) {
        dao.upsertWeeklyAdjustment(
            WeeklyAdjustmentEntity(
                weekStartDayKey = weekStartDayKey,
                adjustmentText = adjustmentText.trim(),
                updatedAtEpochMs = clock.nowEpochMs()
            )
        )
    }

    // =========================================================================
    // Legacy v39 Becoming Import & Idempotent Reconciliation
    // =========================================================================

    suspend fun importLegacySnapshotsIdempotent(
        snapshots: List<RawLegacySnapshot>,
        fallbackTodayKey: String,
        fileExistsPredicate: (String) -> Boolean = { uri ->
            uri.startsWith("data:") || runCatching { File(uri.removePrefix("file://")).exists() }.getOrDefault(false)
        }
    ): LegacyImportPreview? {
        val now = clock.nowEpochMs()
        val parsed = LegacyBecomingParser.parseAndReconcile(
            snapshots = snapshots,
            nowEpochMs = now,
            fallbackTodayKey = fallbackTodayKey,
            fileExistsPredicate = fileExistsPredicate
        )
        when (parsed) {
            is LegacyParseResult.NoLegacyData -> return null
            is LegacyParseResult.CorruptedPreserved -> {
                for (snap in parsed.recoverySnapshots) {
                    privateDao.upsertRecoverySnapshot(snap)
                }
                return null
            }
            is LegacyParseResult.Valid -> {
                val bundle = parsed.bundle
                val preview = bundle.preview
                for (snap in bundle.recoverySnapshots) {
                    privateDao.upsertRecoverySnapshot(snap)
                }

                // Idempotency check by SHA-256 fingerprint
                val existingAttempt = dao.getMigrationAttempt(preview.fingerprintSha256)
                if (existingAttempt != null && existingAttempt.status == "IMPORTED") {
                    return preview
                }

                // Do NOT overwrite user's clean native state with an empty v39 prototype seed (`user-champion` with 0 completions)
                if (preview.isPrototypeSeed && dao.getAllHabits().isNotEmpty()) {
                    dao.upsertMigrationAttempt(
                        MigrationAttemptEntity(
                            fingerprintSha256 = preview.fingerprintSha256,
                            sourceOrigin = preview.primaryOrigin,
                            isPrototypeSeed = true,
                            habitsCount = preview.habitsCount,
                            completionsCount = 0,
                            journalsCount = 0,
                            missingVoiceCount = 0,
                            status = "SKIPPED_PROTOTYPE_SEED",
                            importedAtEpochMs = now
                        )
                    )
                    return preview
                }

                db.withTransaction {
                    val curPrefs = ensureInitialized()
                    if (!preview.isPrototypeSeed && !preview.userName.isNullOrBlank()) {
                        dao.upsertPreferences(
                            curPrefs.copy(
                                displayName = preview.userName,
                                journeyStartDayKey = preview.userCreatedAtDay ?: curPrefs.journeyStartDayKey,
                                legacyDataReviewed = true
                            )
                        )
                    }
                    if (!preview.isPrototypeSeed || dao.getAllHabits().isEmpty()) {
                        dao.upsertHabits(bundle.habits)
                        dao.upsertHabitSchedules(bundle.schedules)
                        dao.upsertHabitCheckIns(bundle.checkIns)
                        dao.upsertGoals(bundle.goals)
                        dao.upsertMilestones(bundle.milestones)
                        dao.upsertWeeklyTargets(bundle.weeklyTargets)
                    }
                    dao.upsertMigrationAttempt(
                        MigrationAttemptEntity(
                            fingerprintSha256 = preview.fingerprintSha256,
                            sourceOrigin = preview.primaryOrigin,
                            isPrototypeSeed = preview.isPrototypeSeed,
                            habitsCount = preview.habitsCount,
                            completionsCount = preview.completionsCount,
                            journalsCount = preview.journalsCount,
                            missingVoiceCount = preview.missingVoiceFilesCount,
                            status = "IMPORTED",
                            importedAtEpochMs = now
                        )
                    )
                }

                privateDb.withTransaction {
                    if (bundle.journals.isNotEmpty()) privateDao.upsertJournals(bundle.journals)
                    if (bundle.voiceReflections.isNotEmpty()) privateDao.upsertVoiceReflections(bundle.voiceReflections)
                    if (bundle.extras.isNotEmpty()) privateDao.upsertLegacyExtras(bundle.extras)
                }
                return preview
            }
        }
    }

    // =========================================================================
    // Backup Export / Import & Scoped Deletion
    // =========================================================================

    suspend fun exportBackupJson(): String {
        val root = JSONObject()
        root.put("exportFormatVersion", 1)
        root.put("exportedAtEpochMs", clock.nowEpochMs())
        val prefs = ensureInitialized()
        root.put("timeZoneId", prefs.timeZoneId)
        root.put("displayName", prefs.displayName)

        val tasksArr = JSONArray()
        for (t in dao.getActiveTasks()) {
            tasksArr.put(
                JSONObject()
                    .put("taskUuid", t.taskUuid)
                    .put("title", t.title)
                    .put("minimumStep", t.minimumStep ?: "")
                    .put("resumeNote", t.resumeNote)
                    .put("preferredPresetId", t.preferredPresetId)
                    .put("isPriority", t.isPriority)
                    .put("createdDayKey", t.createdDayKey)
            )
        }
        root.put("tasks", tasksArr)

        val habitsArr = JSONArray()
        for (h in dao.getAllHabits()) {
            habitsArr.put(
                JSONObject()
                    .put("habitUuid", h.habitUuid)
                    .put("title", h.title)
                    .put("category", h.category)
                    .put("unit", h.unit ?: "")
                    .put("targetValue", h.targetValue ?: JSONObject.NULL)
                    .put("minimumStep", h.minimumStep ?: "")
                    .put("defaultDaysCsv", h.defaultDaysCsv)
                    .put("createdDayKey", h.createdDayKey)
            )
        }
        root.put("habits", habitsArr)

        val checkInsArr = JSONArray()
        for (c in dao.getAllHabitCheckIns()) {
            checkInsArr.put(
                JSONObject()
                    .put("habitUuid", c.habitUuid)
                    .put("dayKey", c.dayKey)
                    .put("level", c.level)
                    .put("numericValue", c.numericValue ?: JSONObject.NULL)
            )
        }
        root.put("habitCheckIns", checkInsArr)

        val capturesArr = JSONArray()
        for (q in dao.getAllQuickCaptures()) {
            capturesArr.put(
                JSONObject()
                    .put("captureUuid", q.captureUuid)
                    .put("text", q.text)
                    .put("capturedDayKey", q.capturedDayKey)
                    .put("status", q.status)
            )
        }
        root.put("quickCaptures", capturesArr)
        return root.toString(2)
    }

    suspend fun importBackupJson(rawJson: String, fallbackTodayKey: String): Int {
        requireDataChangesAllowed()
        val trimmed = rawJson.trim()
        // Support both native v40 backup format AND legacy Becoming v1/v2 JSON exports!
        val root = JSONObject(trimmed)
        if (root.has("habits") && root.has("completions")) {
            val preview = importLegacySnapshotsIdempotent(
                listOf(RawLegacySnapshot("manual_file_import", trimmed)),
                fallbackTodayKey = fallbackTodayKey
            )
            return (preview?.habitsCount ?: 0) + (preview?.completionsCount ?: 0)
        }

        var importedCount = 0
        val now = clock.nowEpochMs()
        db.withTransaction {
            requireDataChangesAllowed()
            val tasksArr = root.optJSONArray("tasks") ?: JSONArray()
            for (i in 0 until tasksArr.length()) {
                val t = tasksArr.optJSONObject(i) ?: continue
                val title = t.optString("title").trim()
                if (title.isEmpty()) continue
                dao.upsertTask(
                    TaskEntity(
                        taskUuid = t.optString("taskUuid").ifBlank { UUID.randomUUID().toString() },
                        title = title,
                        minimumStep = t.optString("minimumStep").takeIf { it.isNotBlank() },
                        resumeNote = t.optString("resumeNote", ""),
                        preferredPresetId = t.optString("preferredPresetId", FocusPreset.ID_WORK),
                        isPriority = t.optBoolean("isPriority", false),
                        createdDayKey = t.optString("createdDayKey", fallbackTodayKey),
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now
                    )
                )
                importedCount++
            }
            val habitsArr = root.optJSONArray("habits") ?: JSONArray()
            for (i in 0 until habitsArr.length()) {
                val h = habitsArr.optJSONObject(i) ?: continue
                val title = h.optString("title").trim()
                if (title.isEmpty()) continue
                val uuid = h.optString("habitUuid").ifBlank { UUID.randomUUID().toString() }
                val daysCsv = h.optString("defaultDaysCsv", "0,1,2,3,4,5,6")
                val createdDay = h.optString("createdDayKey", fallbackTodayKey)
                dao.upsertHabit(
                    HabitEntity(
                        habitUuid = uuid,
                        title = title,
                        category = h.optString("category", "Personal"),
                        unit = h.optString("unit").takeIf { it.isNotBlank() },
                        targetValue = if (h.has("targetValue") && !h.isNull("targetValue")) h.optDouble("targetValue") else null,
                        minimumStep = h.optString("minimumStep").takeIf { it.isNotBlank() },
                        defaultDaysCsv = daysCsv,
                        createdDayKey = createdDay,
                        updatedAtEpochMs = now
                    )
                )
                dao.upsertHabitSchedule(HabitScheduleEntity(uuid, createdDay, daysCsv, now))
                importedCount++
            }
            val checkInsArr = root.optJSONArray("habitCheckIns") ?: JSONArray()
            for (i in 0 until checkInsArr.length()) {
                val c = checkInsArr.optJSONObject(i) ?: continue
                val hId = c.optString("habitUuid")
                val day = c.optString("dayKey")
                if (hId.isBlank() || day.isBlank()) continue
                dao.upsertHabitCheckIn(
                    HabitDayCheckInEntity(
                        habitUuid = hId,
                        dayKey = day,
                        level = c.optString("level", "FULL"),
                        numericValue = if (c.has("numericValue") && !c.isNull("numericValue")) c.optDouble("numericValue") else null,
                        updatedAtEpochMs = now
                    )
                )
                importedCount++
            }
        }
        return importedCount
    }

    private fun requireDataChangesAllowed() {
        check(!changesPaused()) { "Data changes are disabled while Protect Panic is active." }
    }

    suspend fun deleteScopedData(deleteLocal: Boolean, queueRemoteSyncedDelete: Boolean) {
        db.withTransaction {
            requireDataChangesAllowed()
            if (queueRemoteSyncedDelete) {
                enqueueOutbox(
                    entityType = "account_scope",
                    entityId = "all_synced_entities",
                    expectedRevision = 0L,
                    opType = "DELETE_SYNCED_SCOPE",
                    payload = JSONObject().put("requestedAtEpochMs", clock.nowEpochMs())
                )
            }
            if (deleteLocal) {
                dao.deleteAllTasks()
                dao.deleteAllTaskDayEntries()
                dao.deleteAllHabits()
                dao.deleteAllHabitSchedules()
                dao.deleteAllHabitCheckIns()
                dao.deleteAllQuickCaptures()
                dao.deleteAllFocusSessions()
                dao.deleteAllFocusIntervals()
                dao.deleteAllBedtimeEntries()
                dao.getBedtimePlan()?.let { plan ->
                    dao.upsertBedtimePlan(plan.copy(reminderEnabled = false, lastReminderStatus = "Off"))
                }
                if (!queueRemoteSyncedDelete) {
                    dao.clearPendingOutbox()
                }
            }
        }
        if (deleteLocal) {
            privateDb.withTransaction {
                privateDao.deleteAllJournals()
                privateDao.deleteAllVoiceReflections()
            }
        }
    }

    // =========================================================================
    // Domain Mapping Helpers
    // =========================================================================

    suspend fun loadDomainHabits(): List<HabitDefinition> {
        val entities = dao.getAllHabits()
        val schedulesByHabit = dao.getAllHabitSchedules().groupBy { it.habitUuid }
        return entities.map { h ->
            HabitDefinition(
                habitUuid = h.habitUuid,
                title = h.title,
                createdDayKey = h.createdDayKey,
                archivedDayKey = h.archivedDayKey,
                defaultDaysZeroSun = parseDaysCsv(h.defaultDaysCsv),
                schedules = schedulesByHabit[h.habitUuid].orEmpty().map { s ->
                    HabitScheduleVersion(
                        effectiveFromDayKey = s.effectiveFromDayKey,
                        daysOfWeekZeroSun = parseDaysCsv(s.daysOfWeekCsv)
                    )
                },
                unit = h.unit,
                targetValue = h.targetValue,
                minimumStep = h.minimumStep
            )
        }
    }

    suspend fun loadDomainCheckIns(): List<HabitCheckInRecord> {
        return dao.getAllHabitCheckIns().map { c ->
            HabitCheckInRecord(
                habitUuid = c.habitUuid,
                dayKey = c.dayKey,
                level = runCatching { CheckInLevel.valueOf(c.level) }.getOrDefault(CheckInLevel.NONE),
                numericValue = c.numericValue,
                isLegacyImported = c.isLegacyImported
            )
        }
    }

    private suspend fun enqueueOutbox(
        entityType: String,
        entityId: String,
        expectedRevision: Long,
        opType: String,
        payload: JSONObject
    ) {
        dao.upsertOutbox(
            SyncOutboxEntity(
                opUuid = UUID.randomUUID().toString(),
                entityType = entityType,
                entityId = entityId,
                expectedRevision = expectedRevision,
                opType = opType,
                payloadJson = payload.toString(),
                status = "PENDING",
                createdAtEpochMs = clock.nowEpochMs()
            )
        )
    }

    companion object {
        fun parseDaysCsv(csv: String): Set<Int> {
            return csv.split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it in 0..6 }
                .toSet()
                .ifEmpty { setOf(0, 1, 2, 3, 4, 5, 6) }
        }
    }
}
