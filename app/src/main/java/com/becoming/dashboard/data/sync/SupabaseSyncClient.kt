package com.becoming.dashboard.data.sync

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.becoming.dashboard.domain.DayCalendarEngine
import com.becoming.dashboard.data.local.BedtimeEntryEntity
import com.becoming.dashboard.data.local.FocusSessionEntity
import com.becoming.dashboard.data.local.FocusPresetEntity
import com.becoming.dashboard.BuildConfig
import com.becoming.dashboard.data.local.HabitDayCheckInEntity
import com.becoming.dashboard.data.local.HabitEntity
import com.becoming.dashboard.data.local.HabitScheduleEntity
import com.becoming.dashboard.data.local.PlannerRepository
import com.becoming.dashboard.data.local.SyncConflictEntity
import com.becoming.dashboard.data.local.TaskDayEntryEntity
import com.becoming.dashboard.data.local.TaskEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed class SyncRunResult {
    data class Success(val pushedCount: Int, val pulledCount: Int) : SyncRunResult()
    data class UnconfiguredOrOffline(val reason: String) : SyncRunResult()
    data class AuthOrRevokedError(val reason: String) : SyncRunResult()
}

data class PairingChallengeInfo(
    val challengeCode: String,
    val expiresAtEpochMs: Long,
    val deviceName: String
)

/**
 * Keystore-protected credential store + Supabase Auth & RPC sync client.
 * Syncs ONLY owner-approved tasks, habits, schedules, check-ins, focus sessions, and bedtime entries.
 * Private journals, voice files, and accessibility observations stay 100% local on the device.
 */
class SupabaseSyncClient(
    private val context: Context,
    private val repository: PlannerRepository
) {
    private val prefs = context.getSharedPreferences("guardian_credentials", Context.MODE_PRIVATE)

    fun getLocalDeviceId(): String {
        val existing = prefs.getString("local_device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "android-${UUID.randomUUID()}"
        prefs.edit().putString("local_device_id", created).apply()
        return created
    }

    fun isCloudConfigured(): Boolean {
        val url = getSupabaseUrl()
        val key = getSupabaseAnonKey()
        return url.startsWith("https://") && key.isNotBlank()
    }

    fun getSupabaseUrl(): String =
        (prefs.getString("supabase_url", null) ?: BuildConfig.SUPABASE_URL).trim().trimEnd('/')

    fun getSupabaseAnonKey(): String =
        (prefs.getString("supabase_anon_key", null) ?: BuildConfig.SUPABASE_ANON_KEY).trim()

    fun isSignedIn(): Boolean = !getUserJwt().isNullOrBlank()

    fun getSignedInEmail(): String? = prefs.getString("user_email", null)?.takeIf { it.isNotBlank() }

    private fun saveAuthTokens(accessToken: String, refreshToken: String?, email: String) {
        val encAccess = runCatching { encryptWithKeystore(accessToken) }.getOrDefault(accessToken)
        val editor = prefs.edit()
            .putString("enc_user_jwt", encAccess)
            .putString("user_email", email.trim())
        if (!refreshToken.isNullOrBlank()) {
            val encRefresh = runCatching { encryptWithKeystore(refreshToken) }.getOrDefault(refreshToken)
            editor.putString("enc_refresh_token", encRefresh)
        }
        editor.apply()
    }

    private fun getUserJwt(): String? {
        val enc = prefs.getString("enc_user_jwt", null) ?: prefs.getString("user_jwt", null) ?: return null
        return if (enc.contains(":")) runCatching { decryptWithKeystore(enc) }.getOrNull() else enc
    }

    private fun getRefreshToken(): String? {
        val enc = prefs.getString("enc_refresh_token", null) ?: return null
        return if (enc.contains(":")) runCatching { decryptWithKeystore(enc) }.getOrNull() else enc
    }

    fun saveDeviceSecret(secretToken: String) {
        val encrypted = runCatching { encryptWithKeystore(secretToken) }.getOrDefault(secretToken)
        prefs.edit().putString("enc_device_secret", encrypted).apply()
    }

    fun getDeviceSecret(): String? {
        val enc = prefs.getString("enc_device_secret", null) ?: return null
        return if (enc.contains(":")) runCatching { decryptWithKeystore(enc) }.getOrNull() else enc
    }

    fun clearPairedCredentials() {
        prefs.edit()
            .remove("enc_device_secret")
            .remove("enc_user_jwt")
            .remove("enc_refresh_token")
            .remove("user_jwt")
            .remove("user_email")
            .remove("sync_cursor")
            .apply()
    }

    suspend fun signUpWithEmail(email: String, password: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanEmail = email.trim()
            require(cleanEmail.contains("@")) { "Enter a valid email address." }
            require(password.length >= 6) { "Password must be at least 6 characters." }

            val body = JSONObject().put("email", cleanEmail).put("password", password)
            val res = callAuthEndpoint("/auth/v1/signup", body)
            val accessToken = res.optString("access_token", "")
            val refreshToken = res.optString("refresh_token", "")
            if (accessToken.isNotBlank()) {
                saveAuthTokens(accessToken, refreshToken, cleanEmail)
                autoRegisterCurrentDeviceIfNeeded()
                "Signed up & connected as $cleanEmail"
            } else {
                "Account created! Check $cleanEmail to confirm your email, then tap Sign In."
            }
        }
    }

    suspend fun signInWithEmail(email: String, password: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanEmail = email.trim()
            require(cleanEmail.contains("@")) { "Enter a valid email address." }
            require(password.isNotEmpty()) { "Enter your password." }

            val body = JSONObject().put("email", cleanEmail).put("password", password)
            val res = callAuthEndpoint("/auth/v1/token?grant_type=password", body)
            val accessToken = res.optString("access_token", "")
            val refreshToken = res.optString("refresh_token", "")
            if (accessToken.isBlank()) {
                throw IllegalStateException(res.optString("msg", res.optString("error_description", "Sign-in failed.")))
            }
            saveAuthTokens(accessToken, refreshToken, cleanEmail)
            autoRegisterCurrentDeviceIfNeeded()
            cleanEmail
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        clearPairedCredentials()
        val p = repository.ensureInitialized()
        repository.dao.upsertPreferences(p.copy(pairedDeviceName = null, pairedDeviceId = null))
    }

    private suspend fun autoRegisterCurrentDeviceIfNeeded() {
        if (!getDeviceSecret().isNullOrBlank()) return
        val modelName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android Phone"
        val beginRes = beginPairing(modelName).getOrNull() ?: return
        confirmPairing(beginRes.challengeCode, modelName)
    }

    suspend fun beginPairing(deviceName: String): Result<PairingChallengeInfo> = withContext(Dispatchers.IO) {
        if (!isCloudConfigured()) {
            return@withContext Result.failure(IllegalStateException("Cloud endpoint not configured."))
        }
        runCatching {
            val body = JSONObject()
                .put("p_device_id", getLocalDeviceId())
                .put("p_device_name", deviceName)
                .put("p_platform", "android")
            val res = callRpc("pair_begin", body)
            PairingChallengeInfo(
                challengeCode = res.getString("challenge_code"),
                expiresAtEpochMs = res.getLong("expires_at_epoch_ms"),
                deviceName = deviceName
            )
        }
    }

    suspend fun confirmPairing(challengeCode: String, companionName: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanCode = challengeCode.trim()
        runCatching {
            val body = JSONObject()
                .put("p_challenge_code", cleanCode)
                .put("p_confirming_device_id", getLocalDeviceId())
            val res = callRpc("pair_confirm", body)
            val issuedSecret = res.optString("device_credential", "")
            if (issuedSecret.isNotEmpty()) saveDeviceSecret(issuedSecret)
            val pairedName = res.optString("paired_device_name", companionName)
            val p = repository.ensureInitialized()
            repository.dao.upsertPreferences(
                p.copy(pairedDeviceName = pairedName, pairedDeviceId = res.optString("paired_device_id", getLocalDeviceId()))
            )
            pairedName
        }
    }

    suspend fun revokePairedDevice(): Result<Unit> = withContext(Dispatchers.IO) {
        val p = repository.ensureInitialized()
        val targetDeviceId = p.pairedDeviceId
        if (isCloudConfigured() && isSignedIn() && !targetDeviceId.isNullOrBlank()) {
            runCatching {
                callRpc("device_revoke", JSONObject().put("p_target_device_id", targetDeviceId))
            }
        }
        prefs.edit().remove("enc_device_secret").remove("sync_cursor").apply()
        repository.dao.upsertPreferences(p.copy(pairedDeviceName = null, pairedDeviceId = null))
        Result.success(Unit)
    }

    private val syncMutex = Mutex()

    suspend fun syncNow(): SyncRunResult = syncMutex.withLock { performSync() }

    private suspend fun performSync(): SyncRunResult = withContext(Dispatchers.IO) {
        if (!isCloudConfigured()) {
            return@withContext SyncRunResult.UnconfiguredOrOffline("Cloud sync not configured.")
        }
        if (!isSignedIn()) {
            return@withContext SyncRunResult.UnconfiguredOrOffline("Sign in with your email first to sync.")
        }
        if (getDeviceSecret().isNullOrBlank()) {
            runCatching { autoRegisterCurrentDeviceIfNeeded() }
        }
        val deviceSecret = getDeviceSecret()
            ?: return@withContext SyncRunResult.UnconfiguredOrOffline("Device registration incomplete. Tap Pair a device.")

        try {
            val pending = repository.dao.getPendingOutbox()
            var pushedCount = 0
            for (batch in pending.chunked(50)) {
                val opsArr = JSONArray()
                for (op in batch) {
                    opsArr.put(
                        JSONObject()
                            .put("op_uuid", op.opUuid)
                            .put("entity_type", op.entityType)
                            .put("entity_id", op.entityId)
                            .put("expected_revision", op.expectedRevision)
                            .put("op_type", op.opType)
                            .put("payload", JSONObject(op.payloadJson))
                    )
                }
                val pushBody = JSONObject()
                    .put("p_device_id", getLocalDeviceId())
                    .put("p_device_credential", deviceSecret)
                    .put("p_operations", opsArr)
                val pushRes = callRpc("sync_push", pushBody)
                val results = pushRes.optJSONArray("results") ?: JSONArray()
                for (i in 0 until results.length()) {
                    val r = results.getJSONObject(i)
                    val opUuid = r.getString("op_uuid")
                    val status = r.getString("status")
                    val matching = batch.find { it.opUuid == opUuid } ?: continue
                    if (status == "APPLIED" || status == "DUPLICATE") {
                        repository.dao.upsertOutbox(matching.copy(status = "APPLIED"))
                        pushedCount++
                    } else if (status == "CONFLICT") {
                        repository.dao.upsertOutbox(matching.copy(status = "CONFLICT"))
                        repository.dao.upsertConflict(
                            SyncConflictEntity(
                                conflictUuid = UUID.randomUUID().toString(),
                                entityType = matching.entityType,
                                entityId = matching.entityId,
                                localPayloadJson = matching.payloadJson,
                                serverPayloadJson = r.optJSONObject("server_record")?.toString() ?: "{}",
                                localUpdatedAtEpochMs = matching.createdAtEpochMs,
                                serverUpdatedAtEpochMs = System.currentTimeMillis()
                            )
                        )
                    } else {
                        repository.dao.upsertOutbox(
                            matching.copy(status = "REJECTED", lastError = r.optString("reason", "Rejected"))
                        )
                    }
                }
            }

            var cursor = prefs.getLong("sync_cursor", 0L)
            var appliedCount = 0
            do {
                val pullRes = callRpc("sync_pull", JSONObject()
                    .put("p_device_id", getLocalDeviceId())
                    .put("p_device_credential", deviceSecret)
                    .put("p_since_cursor", cursor)
                    .put("p_limit", 100))
                val changes = pullRes.getJSONArray("changes")
                if (changes.length() == 0) break
                val nextCursor = pullRes.getLong("next_cursor")
                check(nextCursor > cursor) { "Sync cursor did not advance" }
                appliedCount += applyPulledChanges(changes)
                cursor = nextCursor
                prefs.edit().putLong("sync_cursor", cursor).apply()
            } while (changes.length() == 100)

            val curPrefs = repository.ensureInitialized()
            repository.dao.upsertPreferences(curPrefs.copy(lastSyncEpochMs = System.currentTimeMillis()))
            SyncRunResult.Success(pushedCount = pushedCount, pulledCount = appliedCount)
        } catch (se: SecurityException) {
            SyncRunResult.AuthOrRevokedError(se.message ?: "Session expired or device revoked")
        } catch (e: Exception) {
            SyncRunResult.UnconfiguredOrOffline(e.message ?: "Network unavailable; changes remain queued")
        }
    }

    internal suspend fun applyPulledChanges(changes: JSONArray): Int {
        var applied = 0
        val localId = getLocalDeviceId()
        val now = System.currentTimeMillis()
        for (i in 0 until changes.length()) {
            val ch = changes.optJSONObject(i) ?: continue
            if (ch.optString("origin_device_id") == localId) continue
            val entityType = ch.optString("entity_type")
            val payload = ch.optJSONObject("payload") ?: continue
            val rev = ch.optLong("revision", 1L)

            val operation = ch.optString("op_type")
            when (entityType) {
                "task" -> {
                    val uuid = payload.optString("taskUuid")
                    val existing = repository.dao.getTask(uuid)
                    val title = payload.optString("title", existing?.title.orEmpty())
                    if (uuid.isNotBlank() && title.isNotBlank()) {
                        if (payload.optBoolean("isPriority")) repository.dao.clearAllTaskPriorities()
                        repository.dao.upsertTask(
                            (existing ?: TaskEntity(uuid, title, createdDayKey = payload.optString("createdDayKey",
                                DayCalendarEngine.dayKeyAt(now, DayCalendarEngine.DEFAULT_ZONE)), createdAtEpochMs = payload.optLong("createdAtEpochMs", now),
                                updatedAtEpochMs = now)).copy(
                                taskUuid = uuid,
                                title = title,
                                minimumStep = payload.optionalText("minimumStep", existing?.minimumStep),
                                preferredPresetId = payload.optString("preferredPresetId", existing?.preferredPresetId ?: "preset-work"),
                                resumeNote = payload.optString("resumeNote", existing?.resumeNote ?: ""),
                                isPriority = operation != "ARCHIVE" && payload.optBoolean("isPriority", existing?.isPriority ?: false),
                                updatedAtEpochMs = now,
                                archivedAtEpochMs = if (payload.has("archivedAtEpochMs")) payload.optLong("archivedAtEpochMs") else existing?.archivedAtEpochMs,
                                revision = rev
                            )
                        )
                        applied++
                    }
                }
                "task_day_entry" -> {
                    val tId = payload.optString("taskUuid")
                    val day = payload.optString("dayKey")
                    val st = payload.optString("status")
                    if (tId.isNotBlank() && day.isNotBlank() && st.isNotBlank()) {
                        val task = repository.dao.getTask(tId)
                        repository.dao.upsertTaskDayEntry(
                            TaskDayEntryEntity(
                                taskUuid = tId,
                                dayKey = day,
                                taskTitleSnapshot = task?.title ?: "Task",
                                status = st,
                                updatedAtEpochMs = now,
                                revision = rev
                            )
                        )
                        applied++
                    }
                }
                "habit" -> {
                    val hId = payload.optString("habitUuid")
                    val existing = repository.dao.getHabit(hId)
                    val title = payload.optString("title", existing?.title.orEmpty())
                    val effDay = payload.optString("effectiveFromDayKey", existing?.createdDayKey ?: DayCalendarEngine.dayKeyAt(now, DayCalendarEngine.DEFAULT_ZONE))
                    val daysCsv = payload.optString("daysOfWeekCsv", existing?.defaultDaysCsv ?: "0,1,2,3,4,5,6")
                    if (hId.isNotBlank() && title.isNotBlank()) {
                        repository.dao.upsertHabit(
                            (existing ?: HabitEntity(habitUuid = hId, title = title, createdDayKey = payload.optString("createdDayKey", effDay), updatedAtEpochMs = now)).copy(
                                habitUuid = hId,
                                title = title,
                                category = payload.optString("category", existing?.category ?: "Personal"),
                                unit = payload.optionalText("unit", existing?.unit),
                                targetValue = if (payload.has("targetValue")) payload.optDouble("targetValue").takeIf { it.isFinite() } else existing?.targetValue,
                                durationMinutes = if (payload.has("durationMinutes")) payload.optInt("durationMinutes").takeIf { it > 0 } else existing?.durationMinutes,
                                minimumStep = payload.optionalText("minimumStep", existing?.minimumStep),
                                defaultDaysCsv = daysCsv,
                                archivedDayKey = payload.optString("archivedDayKey", "").takeIf { it.isNotBlank() } ?: existing?.archivedDayKey,
                                updatedAtEpochMs = now,
                                revision = rev
                            )
                        )
                        if (operation != "ARCHIVE") repository.dao.upsertHabitSchedule(HabitScheduleEntity(hId, effDay, daysCsv, now))
                        applied++
                    }
                }
                "bedtime_entry" -> {
                    val logged = payload.getLong("loggedBedtimeEpochMs")
                    val zone = DayCalendarEngine.parseZoneOrDefault(payload.optionalText("timeZoneId", null))
                    repository.dao.upsertBedtimeEntry(BedtimeEntryEntity(
                        nightKey = payload.getString("nightKey"),
                        plannedLocalTimeHm = payload.getString("plannedLocalTimeHm"),
                        timeZoneId = zone.id, loggedBedtimeEpochMs = logged,
                        windDownStartedEpochMs = payload.optLong("windDownStartedEpochMs").takeIf { it > 0 },
                        localOffsetMinutes = payload.optInt("localOffsetMinutes", DayCalendarEngine.localOffsetMinutesAt(logged, zone)),
                        editHistoryJson = payload.optString("editHistoryJson", "[]"), updatedAtEpochMs = now, revision = rev
                    ))
                    applied++
                }
                "focus_session" -> {
                    val focused = payload.getLong("focusedDurationMs")
                    repository.dao.upsertFocusSession(FocusSessionEntity(
                        sessionUuid = payload.getString("sessionUuid"), presetId = payload.getString("presetId"),
                        presetNameSnapshot = payload.getString("presetName"), mode = payload.getString("mode"),
                        taskTitleSnapshot = payload.getString("taskTitle"), primaryDayKey = payload.getString("primaryDayKey"),
                        taskUuid = payload.optionalText("taskUuid", null), parentSessionUuid = payload.optionalText("parentSessionUuid", null),
                        originDeviceId = payload.optString("originDeviceId", ch.optString("origin_device_id")),
                        feedRemindersEnabled = payload.optBoolean("feedRemindersEnabled"),
                        resumeNoteSnapshot = payload.optString("resumeNote", ""),
                        plannedDurationMs = payload.optLong("plannedDurationMs", focused), focusedDurationMs = focused,
                        pausedDurationMs = payload.optLong("pausedDurationMs"), startedAtEpochMs = payload.optLong("startedAtEpochMs"),
                        endedAtEpochMs = payload.optLong("endedAtEpochMs"), endState = payload.optString("endState", "COMPLETED").takeIf { it == "ENDED" } ?: "COMPLETED",
                        resetsLoggedCount = payload.optInt("resetsLoggedCount"), extensionUsed = payload.optBoolean("extensionUsed"),
                        remainingFeedAllowanceMs = payload.optLong("remainingFeedAllowanceMs"), revision = rev
                    ))
                    applied++
                }
                "focus_preset" -> {
                    repository.dao.upsertPreset(FocusPresetEntity(
                        presetId = payload.getString("presetId"), name = payload.getString("name"),
                        defaultDurationMinutes = payload.getInt("defaultDurationMinutes").coerceIn(1, 360),
                        feedRemindersEnabled = payload.getBoolean("feedRemindersEnabled"),
                        isBuiltIn = payload.optBoolean("isBuiltIn"), isWindDown = payload.optBoolean("isWindDown"),
                        allowedAppsCsv = payload.optString("allowedAppsCsv", ""), sortOrder = payload.optInt("sortOrder")
                    ))
                    applied++
                }
                "account_scope" -> if (operation == "DELETE_SYNCED_SCOPE") {
                    repository.dao.upsertConflict(SyncConflictEntity(
                        conflictUuid = "scope-reset-${ch.getLong("cursor_seq")}", entityType = entityType,
                        entityId = ch.getString("entity_id"), localPayloadJson = "{}", serverPayloadJson = payload.toString(),
                        localUpdatedAtEpochMs = now, serverUpdatedAtEpochMs = payload.optLong("requestedAtEpochMs", now)
                    ))
                }
                "habit_checkin" -> {
                    val hId = payload.optString("habitUuid")
                    val day = payload.optString("dayKey")
                    val level = payload.optString("level", "FULL")
                    if (hId.isNotBlank() && day.isNotBlank()) {
                        val num = if (payload.has("numericValue") && !payload.isNull("numericValue")) payload.optDouble("numericValue") else null
                        repository.dao.upsertHabitCheckIn(
                            HabitDayCheckInEntity(
                                habitUuid = hId,
                                dayKey = day,
                                level = level,
                                numericValue = num?.takeIf { !it.isNaN() },
                                updatedAtEpochMs = now,
                                revision = rev
                            )
                        )
                        applied++
                    }
                }
            }
        }
        return applied
    }

    private fun JSONObject.optionalText(key: String, fallback: String?): String? =
        if (!has(key)) fallback else if (isNull(key)) null else getString(key)

    private fun callAuthEndpoint(subPath: String, body: JSONObject): JSONObject {
        val endpoint = "${getSupabaseUrl()}$subPath"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 7000
            readTimeout = 7000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("apikey", getSupabaseAnonKey())
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        val parsed = if (text.trim().startsWith("{")) JSONObject(text) else JSONObject().put("raw", text)
        if (code !in 200..299) {
            val errMsg = parsed.optString("msg")
                .ifBlank { parsed.optString("error_description") }
                .ifBlank { parsed.optString("message", "Authentication error ($code)") }
            throw IllegalStateException(errMsg)
        }
        return parsed
    }

    private fun tryRefreshJwt(): Boolean {
        val rt = getRefreshToken() ?: return false
        return runCatching {
            val res = callAuthEndpoint("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", rt))
            val newAccess = res.optString("access_token", "")
            val newRefresh = res.optString("refresh_token", rt)
            if (newAccess.isNotBlank()) {
                saveAuthTokens(newAccess, newRefresh, getSignedInEmail() ?: "")
                true
            } else false
        }.getOrDefault(false)
    }

    private fun callRpc(fnName: String, body: JSONObject, allowRetry: Boolean = true): JSONObject {
        val endpoint = "${getSupabaseUrl()}/rest/v1/rpc/$fnName"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 6000
            readTimeout = 6000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("apikey", getSupabaseAnonKey())
            val jwt = getUserJwt()
            if (!jwt.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $jwt")
            }
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        if ((code == 401 || code == 403) && allowRetry && tryRefreshJwt()) {
            conn.disconnect()
            return callRpc(fnName, body, allowRetry = false)
        }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        if (code == 401 || code == 403) {
            val parsedErr = runCatching { JSONObject(text).optString("message") }.getOrNull()
            throw SecurityException(parsedErr?.takeIf { it.isNotBlank() } ?: "Please sign in to sync ($code)")
        }
        if (code !in 200..299) {
            val parsedErr = runCatching { JSONObject(text).optString("message") }.getOrNull()
            throw IllegalStateException(parsedErr?.takeIf { it.isNotBlank() } ?: "Server error ($code)")
        }
        return if (text.trim().startsWith("{")) JSONObject(text) else JSONObject().put("raw", text)
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "becoming_device_cred_key_v1"
        val existing = ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        keyGen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return keyGen.generateKey()
    }

    private fun encryptWithKeystore(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeystoreKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
    }

    private fun decryptWithKeystore(encoded: String): String {
        val parts = encoded.split(":")
        require(parts.size == 2) { "Malformed encrypted blob" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKeystoreKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }
}
