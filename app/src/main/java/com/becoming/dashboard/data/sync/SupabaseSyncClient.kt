package com.becoming.dashboard.data.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.becoming.dashboard.BuildConfig
import com.becoming.dashboard.data.local.PlannerRepository
import com.becoming.dashboard.data.local.SyncConflictEntity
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
 * Keystore-protected credential store + versioned Supabase RPC client.
 * Syncs ONLY owner-approved tasks, habits, schedules, check-ins, focus sessions, and bedtime entries.
 * Journals, voice files, recovery snapshots, and accessibility observations NEVER enter sync!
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

    fun configureCloudEndpoint(supabaseUrl: String, anonKey: String) {
        prefs.edit()
            .putString("supabase_url", supabaseUrl.trim().trimEnd('/'))
            .putString("supabase_anon_key", anonKey.trim())
            .apply()
    }

    fun saveDeviceSecret(secretToken: String) {
        val encrypted = encryptWithKeystore(secretToken)
        prefs.edit().putString("enc_device_secret", encrypted).apply()
    }

    fun getDeviceSecret(): String? {
        val enc = prefs.getString("enc_device_secret", null) ?: return null
        return runCatching { decryptWithKeystore(enc) }.getOrNull()
    }

    fun clearPairedCredentials() {
        prefs.edit()
            .remove("enc_device_secret")
            .remove("user_jwt")
            .remove("sync_cursor")
            .apply()
    }

    suspend fun beginPairing(deviceName: String): Result<PairingChallengeInfo> = withContext(Dispatchers.IO) {
        if (!isCloudConfigured()) {
            // Generate local offline rehearsal pairing code with 5-minute expiry so UI shows real state
            val exp = System.currentTimeMillis() + 5 * 60_000L
            val code = (100000..999999).random().toString()
            prefs.edit()
                .putString("pending_pair_code", code)
                .putLong("pending_pair_exp", exp)
                .apply()
            return@withContext Result.success(
                PairingChallengeInfo(
                    challengeCode = code,
                    expiresAtEpochMs = exp,
                    deviceName = deviceName
                )
            )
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
        if (!isCloudConfigured()) {
            val expected = prefs.getString("pending_pair_code", null)
            val exp = prefs.getLong("pending_pair_exp", 0L)
            if (expected == null || System.currentTimeMillis() > exp) {
                return@withContext Result.failure(IllegalStateException("Pairing challenge expired. Start a new code."))
            }
            if (expected != cleanCode) {
                return@withContext Result.failure(IllegalArgumentException("Pairing code did not match."))
            }
            prefs.edit().remove("pending_pair_code").apply()
            val p = repository.ensureInitialized()
            repository.dao.upsertPreferences(
                p.copy(pairedDeviceName = companionName, pairedDeviceId = "paired-$cleanCode")
            )
            return@withContext Result.success(companionName)
        }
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
                p.copy(pairedDeviceName = pairedName, pairedDeviceId = res.optString("paired_device_id", "paired"))
            )
            pairedName
        }
    }

    suspend fun revokePairedDevice(): Result<Unit> = withContext(Dispatchers.IO) {
        val p = repository.ensureInitialized()
        val targetDeviceId = p.pairedDeviceId
        if (isCloudConfigured() && !targetDeviceId.isNullOrBlank()) {
            runCatching {
                callRpc("device_revoke", JSONObject().put("p_target_device_id", targetDeviceId))
            }
        }
        clearPairedCredentials()
        repository.dao.upsertPreferences(p.copy(pairedDeviceName = null, pairedDeviceId = null))
        Result.success(Unit)
    }

    suspend fun syncNow(): SyncRunResult = withContext(Dispatchers.IO) {
        if (!isCloudConfigured()) {
            return@withContext SyncRunResult.UnconfiguredOrOffline(
                "Offline mode active (Supabase endpoint not configured yet). Local changes are saved safely."
            )
        }
        val deviceSecret = getDeviceSecret()
            ?: return@withContext SyncRunResult.UnconfiguredOrOffline("Device is not paired for cloud sync.")

        try {
            val pending = repository.dao.getPendingOutbox()
            var pushedCount = 0
            if (pending.isNotEmpty()) {
                val opsArr = JSONArray()
                for (op in pending.take(50)) {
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
                    val status = r.getString("status") // APPLIED, DUPLICATE, CONFLICT, REJECTED
                    val matching = pending.find { it.opUuid == opUuid } ?: continue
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

            val cursor = prefs.getLong("sync_cursor", 0L)
            val pullRes = callRpc(
                "sync_pull",
                JSONObject()
                    .put("p_device_id", getLocalDeviceId())
                    .put("p_device_credential", deviceSecret)
                    .put("p_since_cursor", cursor)
                    .put("p_limit", 100)
            )
            val nextCursor = pullRes.optLong("next_cursor", cursor)
            val changes = pullRes.optJSONArray("changes") ?: JSONArray()
            prefs.edit().putLong("sync_cursor", nextCursor).apply()

            val curPrefs = repository.ensureInitialized()
            repository.dao.upsertPreferences(curPrefs.copy(lastSyncEpochMs = System.currentTimeMillis()))
            SyncRunResult.Success(pushedCount = pushedCount, pulledCount = changes.length())
        } catch (se: SecurityException) {
            SyncRunResult.AuthOrRevokedError(se.message ?: "Device revoked or unauthorized")
        } catch (e: Exception) {
            SyncRunResult.UnconfiguredOrOffline(e.message ?: "Network unavailable; changes remain queued")
        }
    }

    private fun callRpc(fnName: String, body: JSONObject): JSONObject {
        val endpoint = "${getSupabaseUrl()}/rest/v1/rpc/$fnName"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 5000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("apikey", getSupabaseAnonKey())
            val jwt = prefs.getString("user_jwt", null) ?: getSupabaseAnonKey()
            setRequestProperty("Authorization", "Bearer $jwt")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        val code = conn.responseCode
        if (code == 401 || code == 403) {
            conn.disconnect()
            throw SecurityException("Device authorization failed or revoked ($code)")
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        return if (text.trim().startsWith("{")) JSONObject(text) else JSONObject().put("raw", text)
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "guardian_device_cred_key_v1"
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
