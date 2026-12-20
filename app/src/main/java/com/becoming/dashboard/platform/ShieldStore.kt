package com.becoming.dashboard.platform

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.becoming.dashboard.GuardianMonitorService
import com.becoming.dashboard.data.local.BedtimePlanEntity
import com.becoming.dashboard.domain.PanicExitRequest
import com.becoming.dashboard.domain.QuietHours
import com.becoming.dashboard.domain.ShieldRules
import com.becoming.dashboard.domain.SocialApp
import com.becoming.dashboard.domain.VisitCheckpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

fun BedtimePlanEntity.hours(end: LocalTime): QuietHours? = runCatching {
    QuietHours(
        LocalTime.parse(plannedLocalTimeHm),
        end,
        daysOfWeekCsv.split(',').map { it.trim().toInt() }.toSet(),
        ZoneId.of(timeZoneId)
    )
}.getOrNull()

class ShieldStore(private val appContext: Context) {
    private val prefs = appContext.getSharedPreferences("shield_local", Context.MODE_PRIVATE)
    private val legacyPrefs = appContext.getSharedPreferences("guardian_prefs", Context.MODE_PRIVATE)
    private val packageId = appContext.packageName

    @Volatile
    private var lastAutoTriggerMs = 0L

    private fun apps(key: String, fallback: Set<SocialApp> = emptySet()): Set<SocialApp> {
        val ids = prefs.getStringSet(key, null) ?: return fallback
        return SocialApp.values().filterTo(mutableSetOf()) { it.packageId in ids }
    }

    private fun loadInitialRules(): ShieldRules {
        val defaults = ShieldRules.productionPhoneDefaults()
        if (!prefs.getBoolean("initialized_v12", false)) {
            val migratedPhrases = legacyPrefs.getString("custom_keywords", "")
                .orEmpty()
                .split(',')
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.length >= 2 }
                .toSet()
            val seeded = defaults.copy(
                phrases = defaults.phrases + migratedPhrases,
                blurShieldEnabled = legacyPrefs.getBoolean("enable_blur", true),
                laptopBaseUrl = legacyPrefs.getString("laptop_url", defaults.laptopBaseUrl) ?: defaults.laptopBaseUrl
            )
            persistToPrefs(seeded)
            prefs.edit().putBoolean("initialized_v12", true).apply()
            return seeded
        }
        return ShieldRules(
            everyday = prefs.getBoolean("everyday", defaults.everyday),
            selected = apps("selected", defaults.selected),
            alwaysBlocked = apps("always", emptySet()),
            panicUntil = prefs.getLong("panicUntil", 0L),
            panicMinutes = prefs.getInt("panicMinutes", defaults.panicMinutes),
            protectPanic = prefs.getBoolean("protectPanic", defaults.protectPanic),
            bedtimeEnabled = prefs.getBoolean("bedtime", false),
            releaseTime = LocalTime.ofSecondOfDay(prefs.getLong("endSec", 7 * 3600L)),
            skippedNight = prefs.getString("skip", null),
            chromeEnabled = prefs.getBoolean("chrome", defaults.chromeEnabled),
            domains = prefs.getStringSet("domains", null)?.toSet().orEmpty(),
            phrases = prefs.getStringSet("phrases", null)?.toSet().orEmpty(),
            autoPanic = prefs.getBoolean("auto", defaults.autoPanic),
            builtInKeywordsEnabled = prefs.getBoolean("builtInKeywords", defaults.builtInKeywordsEnabled),
            searchAppsAutoPanicEnabled = prefs.getBoolean("searchAppsAuto", defaults.searchAppsAutoPanicEnabled),
            progressiveEscalationEnabled = prefs.getBoolean("escalation", defaults.progressiveEscalationEnabled),
            firstStrikeMinutes = prefs.getInt("firstStrikeMins", defaults.firstStrikeMinutes),
            secondStrikeMinutes = prefs.getInt("secondStrikeMins", defaults.secondStrikeMinutes),
            autoStrikeCount = prefs.getInt("autoStrikeCount", 0),
            lastStrikeEpochMs = prefs.getLong("lastStrikeEpochMs", 0L),
            fullScreenPanicLock = prefs.getBoolean("fullScreenPanicLock", defaults.fullScreenPanicLock),
            floatingPetEnabled = prefs.getBoolean("floatingPet", defaults.floatingPetEnabled),
            blurShieldEnabled = prefs.getBoolean("blurShield", defaults.blurShieldEnabled),
            laptopSyncEnabled = prefs.getBoolean("laptopSync", defaults.laptopSyncEnabled),
            laptopBaseUrl = prefs.getString("laptopBaseUrl", defaults.laptopBaseUrl) ?: defaults.laptopBaseUrl,
            lastTriggerSummary = prefs.getString("lastTriggerSummary", defaults.lastTriggerSummary) ?: defaults.lastTriggerSummary
        )
    }

    private val mutableRules = MutableStateFlow(loadInitialRules())
    val rules = mutableRules.asStateFlow()

    val connected = MutableStateFlow(false)
    val batteryUnrestricted = MutableStateFlow(isBatteryOptimizationIgnored())
    val plan = MutableStateFlow<BedtimePlanEntity?>(null)

    private val devicePolicy = appContext.getSystemService(DevicePolicyManager::class.java)
    val uninstallBlocked = MutableStateFlow<Boolean?>(null)

    fun onServiceBoundChanged(bound: Boolean) {
        connected.value = bound
    }

    fun refreshSystemStatuses() {
        batteryUnrestricted.value = isBatteryOptimizationIgnored()
        refreshUninstallStatus()
    }

    fun refreshUninstallStatus() {
        uninstallBlocked.value = runCatching {
            devicePolicy?.isUninstallBlocked(null, packageId)
        }.getOrNull()
    }

    private fun isBatteryOptimizationIgnored(): Boolean = runCatching {
        val pm = appContext.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(packageId) == true
    }.getOrDefault(false)

    @Synchronized
    fun update(change: (ShieldRules) -> ShieldRules) {
        if (!mutableRules.value.changesPaused(System.currentTimeMillis())) {
            save(change(mutableRules.value))
        }
    }

    private fun persistToPrefs(next: ShieldRules) {
        prefs.edit()
            .putBoolean("everyday", next.everyday)
            .putStringSet("selected", next.selected.map { it.packageId }.toSet())
            .putStringSet("always", next.alwaysBlocked.map { it.packageId }.toSet())
            .putLong("panicUntil", next.panicUntil)
            .putInt("panicMinutes", next.panicMinutes)
            .putBoolean("protectPanic", next.protectPanic)
            .putBoolean("bedtime", next.bedtimeEnabled)
            .putLong("endSec", next.releaseTime.toSecondOfDay().toLong())
            .putString("skip", next.skippedNight)
            .putBoolean("chrome", next.chromeEnabled)
            .putStringSet("domains", next.domains)
            .putStringSet("phrases", next.phrases)
            .putBoolean("auto", next.autoPanic)
            .putBoolean("builtInKeywords", next.builtInKeywordsEnabled)
            .putBoolean("searchAppsAuto", next.searchAppsAutoPanicEnabled)
            .putBoolean("escalation", next.progressiveEscalationEnabled)
            .putInt("firstStrikeMins", next.firstStrikeMinutes)
            .putInt("secondStrikeMins", next.secondStrikeMinutes)
            .putInt("autoStrikeCount", next.autoStrikeCount)
            .putLong("lastStrikeEpochMs", next.lastStrikeEpochMs)
            .putBoolean("fullScreenPanicLock", next.fullScreenPanicLock)
            .putBoolean("floatingPet", next.floatingPetEnabled)
            .putBoolean("blurShield", next.blurShieldEnabled)
            .putBoolean("laptopSync", next.laptopSyncEnabled)
            .putString("laptopBaseUrl", next.laptopBaseUrl)
            .putString("lastTriggerSummary", next.lastTriggerSummary)
            .apply()
    }

    private fun save(next: ShieldRules) {
        if (next == mutableRules.value) return
        val now = System.currentTimeMillis()
        if (next.panicUntil > now && mutableRules.value.panicUntil <= now) {
            prefs.edit().putLong("panicStartedEpochMs", now).apply()
        }
        persistToPrefs(next)
        mutableRules.value = next
    }

    @Synchronized
    fun startPanic(minutes: Int = mutableRules.value.panicMinutes) {
        val now = System.currentTimeMillis()
        val current = mutableRules.value
        val safeMinutes = if (minutes in setOf(5, 15, 30)) minutes else 15
        val withTargets = if (current.selected.isEmpty()) {
            current.copy(selected = setOf(SocialApp.INSTAGRAM, SocialApp.YOUTUBE, SocialApp.PINTEREST, SocialApp.X))
        } else current
        val next = withTargets.startPanic(now, safeMinutes)
        if (next != current) {
            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
            save(next.copy(lastTriggerSummary = "[$timeStr] Manual ${safeMinutes}m Panic Started"))
            GuardianMonitorService.startIfSessionActive(appContext)
            notifyLaptopPanicIfEnabled(safeMinutes, "Manual ${safeMinutes}m Panic")
        }
    }

    @Synchronized
    fun extendActivePanic(extraMinutes: Int = 5) {
        val now = System.currentTimeMillis()
        val current = mutableRules.value
        if (current.panicUntil <= now) return
        val next = current.extendPanic(now, extraMinutes)
        save(next)
        GuardianMonitorService.startIfSessionActive(appContext)
        notifyLaptopPanicIfEnabled(extraMinutes, "Extended +${extraMinutes}m Panic")
    }

    @Synchronized
    fun triggerAutoPanicIncident(scrubbedSurfaceLabel: String): Boolean {
        val now = System.currentTimeMillis()
        if (isInPostUnlockGracePeriod(now)) return false
        if (now - lastAutoTriggerMs < 1_500L) return false
        lastAutoTriggerMs = now

        val current = mutableRules.value
        if (!current.autoPanic) return false
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
        val withTargets = if (current.selected.isEmpty()) {
            current.copy(selected = setOf(SocialApp.INSTAGRAM, SocialApp.YOUTUBE, SocialApp.PINTEREST, SocialApp.X))
        } else current
        val next = withTargets.triggerAutoPanicStrike(now, scrubbedSurfaceLabel, timeStr)
        if (next.panicUntil > current.panicUntil) {
            save(next)
            GuardianMonitorService.startIfSessionActive(appContext)
            val mins = ((next.panicUntil - now + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            notifyLaptopPanicIfEnabled(mins, "Auto-Panic Shield ($scrubbedSurfaceLabel)")
            return true
        }
        return false
    }

    fun isInPostUnlockGracePeriod(now: Long = System.currentTimeMillis()): Boolean {
        val lastUnlock = prefs.getLong("lastUnlockEpochMs", 0L)
        val lastEnd = maxOf(lastUnlock, mutableRules.value.panicUntil.takeIf { it <= now } ?: 0L)
        return lastEnd > 0L && now - lastEnd in 0L until 6_000L
    }

    @Synchronized
    fun endPanic(request: PanicExitRequest?) {
        val now = System.currentTimeMillis()
        val current = mutableRules.value
        if (current.mayEndPanic(now, SystemClock.elapsedRealtime(), request)) {
            prefs.edit().putLong("lastUnlockEpochMs", now).apply()
            save(current.copy(panicUntil = 0L))
        }
    }

    @Synchronized
    fun resetAutoStrikes() {
        val now = System.currentTimeMillis()
        if (mutableRules.value.changesPaused(now)) return
        save(mutableRules.value.copy(autoStrikeCount = 0, lastStrikeEpochMs = 0L))
    }

    /**
     * Allows Floating Pet visibility and Blur remote toggle to remain accessible
     * without weakening Protect Panic rule locks.
     */
    @Synchronized
    fun setFloatingPetEnabled(enabled: Boolean) {
        save(mutableRules.value.copy(floatingPetEnabled = enabled))
    }

    private val blurCommands = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Synchronized
    fun setBlurShieldEnabled(enabled: Boolean, report: (String) -> Unit = {}) {
        val current = mutableRules.value
        if (current.changesPaused(System.currentTimeMillis())) {
            report("Protect Panic is active")
            return
        }
        val state = if (enabled) "ON" else "OFF"
        if (!current.laptopSyncEnabled) {
            save(current.copy(blurShieldEnabled = enabled))
            report("Local blur setting $state")
            return
        }
        val base = current.laptopBaseUrl.trimEnd('/')
        blurCommands.execute {
            val result = runCatching {
                val action = if (enabled) "blur_on" else "blur_off"
                val conn = URL("$base/api/phone-command?action=$action").openConnection() as HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 2000
                    conn.readTimeout = 2000
                    conn.responseCode
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                synchronized(this) {
                    val latest = mutableRules.value
                    if (latest.laptopSyncEnabled && latest.laptopBaseUrl.trimEnd('/') == base) {
                        when (result) {
                            200 -> {
                                save(latest.copy(blurShieldEnabled = enabled))
                                report("Laptop blur turned $state")
                            }
                            403 -> report("Laptop declined remote blur control")
                            else -> report("Laptop blur change could not be confirmed")
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun applyLaptopSyncUnlockIfNew(token: Long, sourceBaseUrl: String) {
        val current = mutableRules.value
        val now = System.currentTimeMillis()
        if (!current.laptopSyncEnabled || current.laptopBaseUrl.trimEnd('/') != sourceBaseUrl.trimEnd('/')) return
        if (current.panicUntil <= now) return
        val started = prefs.getLong("panicStartedEpochMs", 0L)
        if (started == 0L) {
            // A lock carried over from an older version has no trustworthy start timestamp.
            prefs.edit().putLong("panicStartedEpochMs", now).apply()
            return
        }
        if (token !in started..now || token <= prefs.getLong("lastRemoteUnlockToken", 0L)) return
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
        prefs.edit()
            .putLong("lastRemoteUnlockToken", token)
            .putLong("lastUnlockEpochMs", now)
            .apply()
        save(current.copy(
            panicUntil = 0L,
            autoStrikeCount = 0,
            lastTriggerSummary = "[$timeStr] Remotely unlocked from paired laptop"
        ))
    }

    private fun notifyLaptopPanicIfEnabled(minutes: Int, scrubbedReason: String) {
        val cur = mutableRules.value
        if (!cur.laptopSyncEnabled) return
        val base = cur.laptopBaseUrl.trimEnd('/')
        Thread {
            runCatching {
                val u = "$base/api/trigger?minutes=$minutes&reason=${URLEncoder.encode(scrubbedReason, "UTF-8")}"
                val conn = URL(u).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 2000
                conn.readTimeout = 2000
                conn.responseCode
                conn.disconnect()
            }
        }.start()
    }

    @Synchronized
    fun clearLocalData() {
        if (mutableRules.value.changesPaused(System.currentTimeMillis())) return
        prefs.edit().clear().putBoolean("initialized_v12", true).apply()
        val reset = ShieldRules.productionPhoneDefaults()
        persistToPrefs(reset)
        mutableRules.value = reset
    }

    fun hasVisit() = prefs.contains("visitLast")

    fun loadVisit() = if (hasVisit()) {
        VisitCheckpoint(
            prefs.getLong("visitRemaining", 0L),
            prefs.getBoolean("extended", false),
            prefs.getLong("visitLast", 0L)
        )
    } else null

    fun saveVisit(visit: VisitCheckpoint) {
        prefs.edit()
            .putLong("visitLast", visit.lastSeen)
            .putLong("visitRemaining", visit.remaining)
            .putBoolean("extended", visit.extended)
            .apply()
    }
}
