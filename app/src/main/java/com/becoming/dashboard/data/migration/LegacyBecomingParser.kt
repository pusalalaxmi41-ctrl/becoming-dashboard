package com.becoming.dashboard.data.migration

import com.becoming.dashboard.data.local.GoalEntity
import com.becoming.dashboard.data.local.GoalMilestoneEntity
import com.becoming.dashboard.data.local.HabitDayCheckInEntity
import com.becoming.dashboard.data.local.HabitEntity
import com.becoming.dashboard.data.local.HabitScheduleEntity
import com.becoming.dashboard.data.local.LegacyExtraEntity
import com.becoming.dashboard.data.local.PrivateJournalEntity
import com.becoming.dashboard.data.local.RecoverySnapshotEntity
import com.becoming.dashboard.data.local.VoiceReflectionEntity
import com.becoming.dashboard.data.local.WeeklyTargetEntity
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

data class RawLegacySnapshot(
    val sourceOrigin: String, // e.g. "shared_prefs:@becoming/journey/v1", "webview:127.0.0.1:28931"
    val rawJson: String
)

data class LegacyImportPreview(
    val primaryOrigin: String,
    val fingerprintSha256: String,
    val schemaVersion: Int,
    val userName: String?,
    val userCreatedAtDay: String?,
    val isPrototypeSeed: Boolean,
    val habitsCount: Int,
    val completionsCount: Int,
    val journalsCount: Int,
    val goalsCount: Int,
    val milestonesCount: Int,
    val weeklyTargetsCount: Int,
    val affirmationsCount: Int,
    val momentsCount: Int,
    val voiceReflectionsCount: Int,
    val missingVoiceFilesCount: Int,
    val conflictingOriginsCount: Int
)

data class ParsedLegacyBundle(
    val preview: LegacyImportPreview,
    val habits: List<HabitEntity>,
    val schedules: List<HabitScheduleEntity>,
    val checkIns: List<HabitDayCheckInEntity>,
    val goals: List<GoalEntity>,
    val milestones: List<GoalMilestoneEntity>,
    val weeklyTargets: List<WeeklyTargetEntity>,
    val journals: List<PrivateJournalEntity>,
    val voiceReflections: List<VoiceReflectionEntity>,
    val extras: List<LegacyExtraEntity>,
    val recoverySnapshots: List<RecoverySnapshotEntity>
)

sealed class LegacyParseResult {
    data object NoLegacyData : LegacyParseResult()
    data class Valid(val bundle: ParsedLegacyBundle) : LegacyParseResult()
    data class CorruptedPreserved(
        val errorMessage: String,
        val recoverySnapshots: List<RecoverySnapshotEntity>
    ) : LegacyParseResult()
}

object LegacyBecomingParser {
    private val DATE_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Reconciles multiple raw snapshots (e.g. SharedPreferences primary, SharedPreferences backup,
     * WebView port 28931, WebView port 28932), prioritizes real user progress over the v39
     * `user-champion` prototype seed, and preserves all distinct snapshots as recovery copies.
     */
    fun parseAndReconcile(
        snapshots: List<RawLegacySnapshot>,
        nowEpochMs: Long,
        fallbackTodayKey: String,
        fileExistsPredicate: (String) -> Boolean = { uri -> uri.startsWith("data:") }
    ): LegacyParseResult {
        val nonBlank = snapshots.filter { it.rawJson.trim().length > 10 }
        if (nonBlank.isEmpty()) return LegacyParseResult.NoLegacyData

        val distinctByHash = linkedMapOf<String, RawLegacySnapshot>()
        for (snap in nonBlank) {
            val hash = sha256Hex(snap.rawJson.trim())
            if (!distinctByHash.containsKey(hash)) {
                distinctByHash[hash] = snap
            }
        }

        val allRecoveryCopies = distinctByHash.entries.map { (fp, snap) ->
            RecoverySnapshotEntity(
                snapshotUuid = UUID.nameUUIDFromBytes("${snap.sourceOrigin}|$fp".toByteArray()).toString(),
                sourceOrigin = snap.sourceOrigin,
                fingerprintSha256 = fp,
                rawPayloadJson = snap.rawJson,
                note = "Pre-migration raw snapshot from ${snap.sourceOrigin}",
                createdAtEpochMs = nowEpochMs
            )
        }

        data class Candidate(
            val snap: RawLegacySnapshot,
            val fingerprint: String,
            val root: JSONObject,
            val isSeed: Boolean,
            val score: Int
        )

        val validCandidates = mutableListOf<Candidate>()
        var lastError: String? = null

        for ((fp, snap) in distinctByHash) {
            try {
                val root = JSONObject(snap.rawJson)
                val ver = root.optInt("version", 1)
                if (ver != 1 && ver != 2) {
                    lastError = "Unsupported Becoming schema version: $ver"
                    continue
                }
                if (root.optBoolean("demo", false)) {
                    continue
                }
                val isSeed = detectPrototypeSeed(root)
                val completionsLen = root.optJSONArray("completions")?.length() ?: 0
                val journalsLen = root.optJSONArray("journal")?.length() ?: 0
                val habitsLen = root.optJSONArray("habits")?.length() ?: 0
                val score = (if (isSeed) 0 else 10_000) + (completionsLen * 20) + (journalsLen * 25) + habitsLen
                validCandidates.add(Candidate(snap, fp, root, isSeed, score))
            } catch (e: Exception) {
                lastError = e.message ?: "Invalid JSON in ${snap.sourceOrigin}"
            }
        }

        if (validCandidates.isEmpty()) {
            return LegacyParseResult.CorruptedPreserved(
                errorMessage = lastError ?: "Legacy journey could not be parsed; raw snapshot preserved.",
                recoverySnapshots = allRecoveryCopies
            )
        }

        val chosen = validCandidates.maxBy { it.score }
        val conflictingCount = (validCandidates.count { !it.isSeed } - 1).coerceAtLeast(0)
        val root = chosen.root
        val schemaVersion = root.optInt("version", 1)

        val userObj = root.optJSONObject("user")
        val userName = userObj?.optString("name", "")?.trim()?.takeIf { it.isNotEmpty() }
        val userCreatedDay = sanitizeDayKey(userObj?.optString("createdAt"), fallbackTodayKey)

        val habits = mutableListOf<HabitEntity>()
        val schedules = mutableListOf<HabitScheduleEntity>()
        val habitsArr = root.optJSONArray("habits") ?: JSONArray()
        for (i in 0 until habitsArr.length()) {
            val h = habitsArr.optJSONObject(i) ?: continue
            val id = h.optString("id").trim()
            val name = h.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) continue

            val createdDay = sanitizeDayKey(h.optString("createdAt"), userCreatedDay)
            val archivedRaw = h.optString("archivedAt", "").trim().takeIf { it.isNotEmpty() }
            val archivedDay = archivedRaw?.take(10)?.takeIf { DATE_REGEX.matches(it) }
            val freqCsv = jsonIntArrayToCsv(h.optJSONArray("frequency"))
            val unit = h.optString("unit", "").trim().takeIf { it.isNotEmpty() }
            val target = if (h.has("target") && !h.isNull("target")) h.optDouble("target") else null
            val durMins = if (h.has("durationMinutes") && !h.isNull("durationMinutes")) h.optInt("durationMinutes") else null
            val fallbackTitle = h.optString("fallbackTitle", "").trim().takeIf { it.isNotEmpty() }

            habits.add(
                HabitEntity(
                    habitUuid = id,
                    title = name,
                    category = h.optString("category", "Personal"),
                    icon = h.optString("icon", "checkmark-circle-outline"),
                    unit = unit,
                    targetValue = target?.takeIf { !it.isNaN() },
                    durationMinutes = durMins,
                    minimumStep = fallbackTitle,
                    defaultDaysCsv = freqCsv,
                    reminderTimeHm = h.optString("reminder", "").trim().takeIf { it.isNotEmpty() },
                    createdDayKey = createdDay,
                    archivedDayKey = archivedDay,
                    updatedAtEpochMs = nowEpochMs
                )
            )

            val schedArr = h.optJSONArray("schedules")
            if (schedArr != null && schedArr.length() > 0) {
                for (sIdx in 0 until schedArr.length()) {
                    val sObj = schedArr.optJSONObject(sIdx) ?: continue
                    val effDay = sanitizeDayKey(sObj.optString("effectiveFrom"), createdDay)
                    val sFreq = jsonIntArrayToCsv(sObj.optJSONArray("frequency"))
                    schedules.add(
                        HabitScheduleEntity(
                            habitUuid = id,
                            effectiveFromDayKey = effDay,
                            daysOfWeekCsv = sFreq,
                            updatedAtEpochMs = nowEpochMs
                        )
                    )
                }
            } else {
                schedules.add(
                    HabitScheduleEntity(
                        habitUuid = id,
                        effectiveFromDayKey = createdDay,
                        daysOfWeekCsv = freqCsv,
                        updatedAtEpochMs = nowEpochMs
                    )
                )
            }
        }

        val checkIns = mutableListOf<HabitDayCheckInEntity>()
        val compArr = root.optJSONArray("completions") ?: JSONArray()
        for (i in 0 until compArr.length()) {
            val c = compArr.optJSONObject(i) ?: continue
            val habitId = c.optString("habitId").trim()
            val dateStr = c.optString("date").trim().take(10)
            if (habitId.isEmpty() || !DATE_REGEX.matches(dateStr)) continue
            val completed = c.optBoolean("completed", false)
            val numVal = if (c.has("value") && !c.isNull("value")) c.optDouble("value").takeIf { !it.isNaN() } else null
            checkIns.add(
                HabitDayCheckInEntity(
                    habitUuid = habitId,
                    dayKey = dateStr,
                    level = if (completed) "FULL" else "NONE",
                    numericValue = if (completed) numVal else null,
                    isLegacyImported = true,
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }

        val goals = mutableListOf<GoalEntity>()
        val goalsArr = root.optJSONArray("goals") ?: JSONArray()
        for (i in 0 until goalsArr.length()) {
            val g = goalsArr.optJSONObject(i) ?: continue
            val id = g.optString("id").trim()
            val title = g.optString("title").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            goals.add(
                GoalEntity(
                    goalUuid = id,
                    title = title,
                    description = g.optString("description", ""),
                    category = g.optString("category", "Personal"),
                    startDayKey = sanitizeDayKey(g.optString("startDate"), userCreatedDay),
                    targetDayKey = sanitizeDayKey(g.optString("targetDate"), fallbackTodayKey),
                    targetDays = g.optInt("target", 30).coerceAtLeast(1),
                    linkedHabitUuidsCsv = jsonStringArrayToCsv(g.optJSONArray("linkedHabitIds")),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }

        val milestones = mutableListOf<GoalMilestoneEntity>()
        val msArr = root.optJSONArray("milestones") ?: JSONArray()
        for (i in 0 until msArr.length()) {
            val m = msArr.optJSONObject(i) ?: continue
            val id = m.optString("id").trim()
            val goalId = m.optString("goalId").trim()
            val title = m.optString("title").trim()
            if (id.isEmpty() || goalId.isEmpty() || title.isEmpty()) continue
            milestones.add(
                GoalMilestoneEntity(
                    milestoneUuid = id,
                    goalUuid = goalId,
                    title = title,
                    targetDayKey = m.optString("targetDate", "").take(10).takeIf { DATE_REGEX.matches(it) },
                    sortOrder = m.optInt("order", i),
                    completed = m.optBoolean("completed", false),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }

        val weeklyTargets = mutableListOf<WeeklyTargetEntity>()
        val wtArr = root.optJSONArray("weeklyTargets") ?: JSONArray()
        for (i in 0 until wtArr.length()) {
            val wt = wtArr.optJSONObject(i) ?: continue
            val id = wt.optString("id").trim()
            val goalId = wt.optString("goalId").trim()
            val title = wt.optString("title").trim()
            if (id.isEmpty() || goalId.isEmpty() || title.isEmpty()) continue
            weeklyTargets.add(
                WeeklyTargetEntity(
                    targetUuid = id,
                    goalUuid = goalId,
                    milestoneUuid = wt.optString("milestoneId", "").trim().takeIf { it.isNotEmpty() },
                    title = title,
                    weekStartDayKey = sanitizeDayKey(wt.optString("weekStart"), fallbackTodayKey),
                    targetCount = wt.optInt("target", 1).coerceAtLeast(1),
                    linkedHabitUuidsCsv = jsonStringArrayToCsv(wt.optJSONArray("linkedHabitIds"))
                )
            )
        }

        val journals = mutableListOf<PrivateJournalEntity>()
        val jArr = root.optJSONArray("journal") ?: JSONArray()
        for (i in 0 until jArr.length()) {
            val j = jArr.optJSONObject(i) ?: continue
            val dateStr = j.optString("date").trim().take(10)
            if (!DATE_REGEX.matches(dateStr)) continue
            journals.add(
                PrivateJournalEntity(
                    dayKey = dateStr,
                    journalUuid = j.optString("id").ifBlank { dateStr },
                    daySummary = j.optString("daySummary", ""),
                    wentWell = j.optString("wentWell", ""),
                    difficulty = j.optString("difficulty", ""),
                    gratitude = j.optString("gratitude", ""),
                    tomorrowImprovement = j.optString("tomorrowImprovement", ""),
                    mood = j.optInt("mood", 3).coerceIn(1, 5),
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }

        val voices = mutableListOf<VoiceReflectionEntity>()
        var missingVoices = 0
        val vArr = root.optJSONArray("voiceReflections") ?: JSONArray()
        for (i in 0 until vArr.length()) {
            val v = vArr.optJSONObject(i) ?: continue
            val id = v.optString("id").trim()
            val uri = v.optString("uri").trim()
            if (id.isEmpty() || uri.isEmpty()) continue
            val available = try {
                fileExistsPredicate(uri)
            } catch (_: Exception) {
                false
            }
            if (!available) missingVoices++
            voices.add(
                VoiceReflectionEntity(
                    voiceUuid = id,
                    habitUuid = v.optString("habitId", ""),
                    dayKey = sanitizeDayKey(v.optString("date"), fallbackTodayKey),
                    localUri = uri,
                    durationMs = v.optLong("durationMs", 0L),
                    note = v.optString("note", ""),
                    isFileAvailable = available,
                    createdAtEpochMs = nowEpochMs
                )
            )
        }

        val extras = mutableListOf<LegacyExtraEntity>()
        val affArr = root.optJSONArray("affirmations") ?: JSONArray()
        for (i in 0 until affArr.length()) {
            val a = affArr.optJSONObject(i) ?: continue
            val id = a.optString("id").ifBlank { "aff-$i" }
            extras.add(LegacyExtraEntity("affirmation:$id", "AFFIRMATION", a.toString(), nowEpochMs))
        }
        val momArr = root.optJSONArray("moments") ?: JSONArray()
        for (i in 0 until momArr.length()) {
            val m = momArr.optJSONObject(i) ?: continue
            val id = m.optString("id").ifBlank { "moment-$i" }
            extras.add(LegacyExtraEntity("moment:$id", "MOMENT", m.toString(), nowEpochMs))
        }
        val growthObj = root.optJSONObject("growth")
        if (growthObj != null) {
            val keys = growthObj.keys()
            while (keys.hasNext()) {
                val monthKey = keys.next()
                val pct = growthObj.optInt(monthKey, 0)
                val payload = JSONObject().put("monthKey", monthKey).put("percent", pct).toString()
                extras.add(LegacyExtraEntity("growth:$monthKey", "GROWTH", payload, nowEpochMs))
            }
        }

        val preview = LegacyImportPreview(
            primaryOrigin = chosen.snap.sourceOrigin,
            fingerprintSha256 = chosen.fingerprint,
            schemaVersion = schemaVersion,
            userName = userName,
            userCreatedAtDay = userCreatedDay,
            isPrototypeSeed = chosen.isSeed,
            habitsCount = habits.size,
            completionsCount = checkIns.count { it.level != "NONE" },
            journalsCount = journals.size,
            goalsCount = goals.size,
            milestonesCount = milestones.size,
            weeklyTargetsCount = weeklyTargets.size,
            affirmationsCount = affArr.length(),
            momentsCount = momArr.length(),
            voiceReflectionsCount = voices.size,
            missingVoiceFilesCount = missingVoices,
            conflictingOriginsCount = conflictingCount
        )

        return LegacyParseResult.Valid(
            ParsedLegacyBundle(
                preview = preview,
                habits = habits,
                schedules = schedules,
                checkIns = checkIns,
                goals = goals,
                milestones = milestones,
                weeklyTargets = weeklyTargets,
                journals = journals,
                voiceReflections = voices,
                extras = extras,
                recoverySnapshots = allRecoveryCopies
            )
        )
    }

    /**
     * Identifies the auto-generated `user-champion` v36-v39 prototype seed when no user completions,
     * journals, moments, or custom edits were ever recorded.
     */
    private fun detectPrototypeSeed(root: JSONObject): Boolean {
        val userId = root.optJSONObject("user")?.optString("id", "") ?: ""
        if (userId != "user-champion") return false
        val completionsEmpty = (root.optJSONArray("completions")?.length() ?: 0) == 0
        val journalEmpty = (root.optJSONArray("journal")?.length() ?: 0) == 0
        val momentsEmpty = (root.optJSONArray("moments")?.length() ?: 0) == 0
        val voicesEmpty = (root.optJSONArray("voiceReflections")?.length() ?: 0) == 0
        val habitsCount = root.optJSONArray("habits")?.length() ?: 0
        return completionsEmpty && journalEmpty && momentsEmpty && voicesEmpty && habitsCount == 4
    }

    private fun sanitizeDayKey(raw: String?, fallback: String): String {
        val candidate = raw?.trim()?.take(10).orEmpty()
        return if (DATE_REGEX.matches(candidate)) candidate else fallback
    }

    private fun jsonIntArrayToCsv(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return "0,1,2,3,4,5,6"
        val nums = mutableListOf<Int>()
        for (i in 0 until arr.length()) {
            val v = arr.optInt(i, -1)
            if (v in 0..6 && !nums.contains(v)) nums.add(v)
        }
        return if (nums.isEmpty()) "0,1,2,3,4,5,6" else nums.sorted().joinToString(",")
    }

    private fun jsonStringArrayToCsv(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        val items = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) items.add(s)
        }
        return items.joinToString(",")
    }
}
