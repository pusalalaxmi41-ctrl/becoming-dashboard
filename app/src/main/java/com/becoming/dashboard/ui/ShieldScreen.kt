package com.becoming.dashboard.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.SelfImprovement
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.becoming.dashboard.domain.AutoPanicKeywords
import com.becoming.dashboard.domain.DestinationRules
import com.becoming.dashboard.domain.PanicExitRequest
import com.becoming.dashboard.domain.SocialApp
import com.becoming.dashboard.domain.SupportedFeed
import com.becoming.dashboard.platform.ShieldStore
import com.becoming.dashboard.platform.hours
import com.becoming.dashboard.ui.legacy.LegacyBecomingActivity
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ShieldScreen(
    model: PlannerViewModel,
    state: PlannerUiState,
    onOpenBreathingReset: () -> Unit
) {
    val store = model.shield
    val rules by store.rules.collectAsState()
    val connected by store.connected.collectAsState()
    val batteryUnrestricted by store.batteryUnrestricted.collectAsState()
    val uninstallBlocked by store.uninstallBlocked.collectAsState()
    val context = LocalContext.current

    var exitRequest by remember(rules.panicUntil) { mutableStateOf<PanicExitRequest?>(null) }
    var now by remember { mutableStateOf(Instant.now()) }
    var breathTick by remember { mutableIntStateOf(0) }
    var affIndex by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(rules.panicUntil, exitRequest) {
        while (true) {
            now = Instant.now()
            breathTick = (breathTick + 1) % 16
            val fastTick = now.toEpochMilli() < rules.panicUntil || exitRequest != null
            delay(if (fastTick) 1000L else 10_000L)
        }
    }

    val nowMs = now.toEpochMilli()
    val guarded = rules.changesPaused(nowMs)
    val leftSec = ((rules.panicUntil - nowMs + 999L) / 1000L).coerceAtLeast(0L)
    val hours = state.bedtimePlan?.hours(rules.releaseTime)
    val night = hours?.activeNight(now)
    val nextStart = hours?.nextReminder(now, 0, rules.skippedNight)?.atZone(hours.zone)
    val nextLabel = nextStart?.format(DateTimeFormatter.ofPattern("EEE, HH:mm"))
    val nightOn = rules.bedtimeEnabled && night != null && night.toString() != rules.skippedNight
    val keywordDetection = rules.autoPanic && (rules.chromeEnabled || rules.searchAppsAutoPanicEnabled) &&
        (rules.builtInKeywordsEnabled || rules.phrases.isNotEmpty() || rules.domains.isNotEmpty())
    val selectedLabels = rules.selected.joinToString { it.label }
    val prefs = state.preferences

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Guardian Shield & Auto-Panic",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            !keywordDetection -> "Automatic keyword Panic is off"
                            !connected -> "Keyword rules enabled; waiting for Accessibility"
                            else -> "Keyword detection active"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onOpenBreathingReset) {
                    Icon(Icons.Outlined.SelfImprovement, contentDescription = "Breathe and reset")
                }
            }
        }

        // 1. Activation & Permissions Banner (prominent whenever Accessibility or Battery needs setup)
        if (!connected || !batteryUnrestricted || !keywordDetection) {
            item {
                Surface(
                    color = Color(0xFF231B0E),
                    contentColor = Color(0xFFFDE68A),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Shield setup",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFBBF24)
                        )
                        Text(
                            text = "1. Accessibility Detector: ${if (connected) "✓ ACTIVE" else "⚠ OFF (Required for Auto-Panic & App Cover)"}\n" +
                                "2. Background Battery: ${if (batteryUnrestricted) "✓ UNRESTRICTED" else "⚠ Optimized (Tap below to allow)"}\n" +
                                "3. Automatic keyword Panic: ${if (keywordDetection) "ON" else "OFF"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                        if (!keywordDetection) {
                            Button(onClick = {
                                store.update { current ->
                                    current.copy(autoPanic = true, chromeEnabled = true,
                                        searchAppsAutoPanicEnabled = true, builtInKeywordsEnabled = true)
                                }
                            }, enabled = !guarded) { Text("Enable automatic keyword detection") }
                        }
                        if (!connected && Build.VERSION.SDK_INT >= 33) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("If Accessibility is greyed out: App Info → ⋮ → Allow Restricted", color = Color(0xFFFDE68A))
                            }
                        }
                        if (!connected) {
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }.onFailure {
                                        model.reportActionMessage("Open Android Settings → Accessibility → Becoming", true)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFD97706),
                                    contentColor = Color.White
                                )
                            ) {
                                Text("🟢 TAP TO ENABLE ACCESSIBILITY SHIELD ➔", fontWeight = FontWeight.Bold)
                            }
                        }
                        if (!batteryUnrestricted) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    }.onFailure {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.parse("package:${context.packageName}")
                                                )
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("🔋 Allow Unrestricted Background Battery ➔", color = Color(0xFFFBBF24))
                            }
                        }
                    }
                }
            }
        }

        item { PrivateDnsControl(guarded) }

        // 2. Hero Panic Card (Manual 5/15/30m + Active Panic Box-Breathing & Protect Panic 30s Early-Exit Guard)
        item {
            Surface(
                color = if (leftSec > 0) Color(0xFF1F1115) else Color(0xFF193C33),
                contentColor = Color.White,
                shape = RoundedCornerShape(24.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Shield, null, tint = if (leftSec > 0) Color(0xFFFCA5A5) else Color(0xFF6EE7B7))
                        Text(
                            text = when {
                                leftSec > 0 -> "PANIC SHIELD ACTIVE"
                                nightOn -> "Bedtime pause active"
                                connected -> "Shield connected & protecting"
                                else -> "Shield timer ready (turn on Accessibility above for app cover)"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (leftSec > 0) {
                        Text(
                            text = String.format(Locale.ROOT, "%02d:%02d", leftSec / 60, leftSec % 60),
                            fontSize = 52.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        val phase = (breathTick / 4) % 4
                        val phaseSec = 4 - (breathTick % 4)
                        val breathLabels = listOf(
                            "🫁 Box Breath: Inhale Slowly Through Nose... (${phaseSec}s)",
                            "🫁 Box Breath: Hold Gently... (${phaseSec}s)",
                            "🫁 Box Breath: Exhale Completely... (${phaseSec}s)",
                            "🫁 Box Breath: Stay Grounded... (${phaseSec}s)"
                        )
                        Text(breathLabels[phase], color = Color(0xFF7DD3FC), fontWeight = FontWeight.SemiBold)

                        Surface(color = Color(0xFF0F172A), shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "SPEAK OUT LOUD:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF34D399),
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    AutoPanicKeywords.AFFIRMATIONS[affIndex % AutoPanicKeywords.AFFIRMATIONS.size],
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold
                                )
                                TextButton(onClick = { affIndex = (affIndex + 1) % AutoPanicKeywords.AFFIRMATIONS.size }) {
                                    Text("✓ I Spoke This Out Loud — Next Affirmation ➔", color = Color(0xFF6EE7B7))
                                }
                            }
                        }

                        Text(
                            text = if (connected) {
                                "Blocking: ${selectedLabels.ifEmpty { "Selected apps" }}${if (rules.fullScreenPanicLock) " + Browsers/Search" else ""}"
                            } else {
                                "In-app timer active · Enable Accessibility above to cover outside apps"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE2E8F0)
                        )

                        OutlinedButton(
                            onClick = { store.extendActivePanic(5) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("+5 Minutes Extra Protection", color = Color.White)
                        }

                        val pending = exitRequest
                        if (guarded && pending != null) {
                            val wait = pending.secondsLeft(SystemClock.elapsedRealtime())
                            Text(
                                "Protect Panic: Take 30 seconds to breathe. Timer stays active unless you confirm.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFFDE68A)
                            )
                            Button(
                                onClick = { store.endPanic(pending) },
                                enabled = wait == 0L,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFDC2626),
                                    contentColor = Color.White
                                )
                            ) {
                                Text(if (wait > 0L) "Confirm in ${wait}s" else "Confirm end Panic")
                            }
                            OutlinedButton(
                                onClick = { exitRequest = null },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Keep Panic on", color = Color.White)
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (guarded) {
                                        exitRequest = PanicExitRequest(rules.panicUntil, SystemClock.elapsedRealtime())
                                    } else {
                                        store.endPanic(null)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF334155),
                                    contentColor = Color.White
                                )
                            ) {
                                Text(if (guarded) "End Panic early · 30s wait" else "End Panic")
                            }
                        }
                    } else {
                        Text(
                            text = "Instant Panic Buttons — tap 5, 15, or 30 min to lock distractions immediately:",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(5, 15, 30).forEach { minutes ->
                                val isDefault = minutes == rules.panicMinutes
                                OutlinedButton(
                                    onClick = {
                                        store.update { it.copy(panicMinutes = minutes) }
                                        store.startPanic(minutes)
                                    },
                                    modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                                    contentPadding = PaddingValues(6.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (isDefault) Color(0xFFD8EBDD) else Color(0xFF234E43),
                                        contentColor = if (isDefault) Color(0xFF15332C) else Color.White
                                    )
                                ) {
                                    Text("⚡ $minutes min", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(5, 15, 30).forEach { minutes ->
                                FilterChip(
                                    selected = minutes == rules.panicMinutes,
                                    onClick = { store.update { it.copy(panicMinutes = minutes) } },
                                    label = { Text("Default ${minutes}m") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Color(0xFFFFDAA3),
                                        selectedLabelColor = Color(0xFF382408),
                                        labelColor = Color.White
                                    )
                                )
                            }
                        }
                        Button(
                            onClick = { store.startPanic(rules.panicMinutes) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFFFDAA3),
                                contentColor = Color(0xFF382408)
                            )
                        ) {
                            Text("Start Panic · ${rules.panicMinutes} min", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 3. Protect Panic & Read-Only Android Uninstall Status Card
        item {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (guarded) {
                        Text("🔒 Protect Panic is active", fontWeight = FontWeight.Bold)
                        Text(
                            "Shield settings cannot be changed, and backup imports & in-app data deletion are disabled until Panic ends.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        RuleSwitch("Protect Panic", rules.protectPanic) { enabled ->
                            store.update { it.copy(protectPanic = enabled) }
                        }
                        Text(
                            "During Panic, lock Shield settings, disable backup imports & data deletion, and require a 30-second countdown + confirmation to end early.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider()
                    Text(
                        text = when (uninstallBlocked) {
                            true -> "Uninstall blocked by Android device policy"
                            false -> "No Android uninstall restriction detected"
                            null -> "Android uninstall status unknown"
                        },
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "Android reserves uninstall blocking in Settings for authorized DevicePolicyManager administrators; Accessibility permission alone cannot block uninstall.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Quick Floating Pet & Remote Blur Controls (allowed anytime for screen recording / blur toggle)
        item {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Quick Pet & AI Blur Controls", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    RuleSwitch("🐾 Floating Shield Pet on Screen", rules.floatingPetEnabled) { enabled ->
                        store.setFloatingPetEnabled(enabled)
                    }
                    Text(
                        "Tap the floating circular Shield Pet for 1-tap 5m/15m/30m Panic, or turn it off anytime while recording your screen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    Text(
                        text = if (rules.blurShieldEnabled) "🌫 AI Image Blur Shield: ON" else "🚫 AI Image Blur Shield: OFF",
                        fontWeight = FontWeight.Medium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                store.setBlurShieldEnabled(false) { model.reportActionMessage(it) }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Turn OFF Blur")
                        }
                        Button(
                            onClick = {
                                store.setBlurShieldEnabled(true) { model.reportActionMessage(it) }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Turn ON Blur")
                        }
                    }
                }
            }
        }

        // When Protect Panic is actively guarding an ongoing Panic timer, hide rule editors below so settings cannot be weakened!
        if (guarded) return@LazyColumn

        // 4. Automatic Panic Simulator (Chrome, Browsers, Pinterest, YouTube, Google Search & Keywords)
        item {
            val activeCount = (if (rules.builtInKeywordsEnabled) AutoPanicKeywords.BUILT_IN_KEYWORDS.size else 0) +
                rules.phrases.size + rules.domains.size
            RuleSection(
                icon = Icons.Default.Language,
                title = "Automatic Panic & Keywords",
                summary = if (keywordDetection) {
                    "ON · $activeCount active triggers · ${if (rules.progressiveEscalationEnabled) "${rules.firstStrikeMinutes}m ➔ ${rules.secondStrikeMinutes}m escalation" else "${rules.panicMinutes}m Panic"}"
                } else {
                    "Off · tap to configure"
                },
                initiallyExpanded = true
            ) {
                AutoPanicAndChromeEditor(store, model)
            }
        }

        // 5. Independent Everyday Reels & Shorts Limits
        item {
            RuleSection(
                icon = Icons.Default.HourglassTop,
                title = "Reels & Shorts Limits",
                summary = when {
                    prefs?.enabledFeedsCsv?.isBlank() == true -> "No feeds selected"
                    prefs?.shadowFeedMode == true -> "Observation only · reminders hidden"
                    rules.everyday -> "Everyday · shared 2 min per visit (15m reset)"
                    else -> "Only during Focus sessions"
                }
            ) {
                RuleSwitch("Also limit outside Focus (Everyday 2m)", rules.everyday) { enabled ->
                    store.update { it.copy(everyday = enabled) }
                }
                Text(
                    "Shares 2 foreground minutes across Reels & Shorts. DMs, search, and regular YouTube lessons stay open. Leaving both feeds for 15 minutes resets your visit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (prefs != null) {
                    val feeds = prefs.enabledFeedsCsv.split(",")
                    val reels = SupportedFeed.INSTAGRAM_REELS.name in feeds
                    val shorts = SupportedFeed.YOUTUBE_SHORTS.name in feeds
                    RuleSwitch("Instagram Reels", reels) {
                        model.updateFeedSettings(it, shorts, prefs.shadowFeedMode, prefs.feedCoverFeatureFlagEnabled)
                    }
                    RuleSwitch("YouTube Shorts", shorts) {
                        model.updateFeedSettings(reels, it, prefs.shadowFeedMode, prefs.feedCoverFeatureFlagEnabled)
                    }
                    RuleSwitch("Cover feed at zero", prefs.feedCoverFeatureFlagEnabled) {
                        model.updateFeedSettings(reels, shorts, prefs.shadowFeedMode, it)
                    }
                    RuleSwitch("Observe feeds without reminders", prefs.shadowFeedMode) {
                        model.updateFeedSettings(reels, shorts, it, prefs.feedCoverFeatureFlagEnabled)
                    }
                }
            }
        }

        // 6. Social Media Whole-App Blocking
        item {
            RuleSection(
                icon = Icons.Default.Apps,
                title = "Social Media App Blocking",
                summary = "${rules.selected.size} apps in Panic & Bedtime · ${rules.alwaysBlocked.size} always paused"
            ) {
                Text(
                    "Whole-app rules pause the entire selected app during Panic or Bedtime, or 24/7 when 'Always pause' is selected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Tip: Pull down Android Quick Settings → Edit → add 'Becoming Panic' for 1-tap Panic from any screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                RuleSwitch("Also lock Browsers & Search during Panic", rules.fullScreenPanicLock) { enabled ->
                    store.update { it.copy(fullScreenPanicLock = enabled) }
                }
                SocialApp.values().forEach { app ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(app.label, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = app in rules.selected,
                                onClick = {
                                    store.update {
                                        val targets = if (app in it.selected) it.selected - app else it.selected + app
                                        it.copy(
                                            selected = targets,
                                            panicUntil = if (targets.isEmpty()) 0L else it.panicUntil,
                                            bedtimeEnabled = it.bedtimeEnabled && targets.isNotEmpty()
                                        )
                                    }
                                },
                                label = { Text("Panic & bedtime") }
                            )
                            FilterChip(
                                selected = app in rules.alwaysBlocked,
                                onClick = {
                                    store.update {
                                        it.copy(
                                            alwaysBlocked = if (app in it.alwaysBlocked) it.alwaysBlocked - app else it.alwaysBlocked + app
                                        )
                                    }
                                },
                                label = { Text("Always pause") }
                            )
                        }
                    }
                }
            }
        }

        // 7. Bedtime Reminders & Scheduled Blocking
        item {
            val plan = state.bedtimePlan
            RuleSection(
                icon = Icons.Default.Bedtime,
                title = "Bedtime Schedule & Reminders",
                summary = when {
                    nightOn -> "Active until ${rules.releaseTime}"
                    night != null && night.toString() == rules.skippedNight -> "Skipped tonight"
                    rules.bedtimeEnabled && nextLabel != null -> "Next pause $nextLabel – ${rules.releaseTime}"
                    plan?.reminderEnabled == true -> "15-min reminder on"
                    else -> "App limits off"
                }
            ) {
                if (plan != null) BedtimeEditor(model, state)
                else Text("Loading bedtime settings…")
            }
        }

        if (hours != null && (rules.bedtimeEnabled || state.bedtimePlan?.reminderEnabled == true)) {
            item {
                val today = now.atZone(hours.zone).toLocalDate()
                val occurrence = night ?: hours.nextReminder(now, 0, null)?.atZone(hours.zone)
                    ?.toLocalDate()?.takeIf { it == today }
                if (occurrence != null) {
                    val skipped = rules.skippedNight == occurrence.toString()
                    OutlinedButton(
                        onClick = {
                            store.update { it.copy(skippedNight = if (skipped) null else occurrence.toString()) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (skipped) "Restore tonight’s bedtime schedule" else "Skip tonight’s bedtime schedule")
                    }
                }
            }
        }

        // 8. Optional Laptop Wi-Fi Sync & Classic Identity Card
        item {
            RuleSection(
                icon = Icons.Default.Laptop,
                title = "Laptop Sync & Identity",
                summary = if (rules.laptopSyncEnabled) "Laptop Wi-Fi Sync ON (${rules.laptopBaseUrl})" else "Local phone mode (optional laptop sync)"
            ) {
                var laptopUrl by rememberSaveable(rules.laptopBaseUrl) { mutableStateOf(rules.laptopBaseUrl) }
                RuleSwitch("Sync Blur, Panic & Emergency Unlock with Laptop", rules.laptopSyncEnabled) { on ->
                    store.update { it.copy(laptopSyncEnabled = on) }
                }
                if (rules.laptopSyncEnabled) {
                    OutlinedTextField(
                        value = laptopUrl,
                        onValueChange = { laptopUrl = it.take(120) },
                        singleLine = true,
                        label = { Text("Laptop URL (e.g. http://192.168.0.5:7788)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = {
                            store.update { it.copy(laptopBaseUrl = laptopUrl.trim().ifBlank { "http://192.168.0.5:7788" }) }
                            model.reportActionMessage("Saved Laptop Wi-Fi URL")
                        }
                    ) {
                        Text("Save Laptop URL")
                    }
                }
                HorizontalDivider()
                Text("👑 REMEMBER WHO YOU ARE", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(
                    "I am in full command of my mind, my energy, and my future. I do not trade my long-term purpose, self-respect, and clarity for a temporary distraction.",
                    style = MaterialTheme.typography.bodyMedium
                )
                AutoPanicKeywords.WHY_REASONS.forEach { why ->
                    Text(why, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(context, LegacyBecomingActivity::class.java))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Classic Becoming Archive View")
                }
            }
        }
    }
}

@Composable
fun FloatingShieldPetOverlay(
    store: ShieldStore,
    modifier: Modifier = Modifier
) {
    val rules by store.rules.collectAsState()
    if (!rules.floatingPetEnabled) return

    var expanded by rememberSaveable { mutableStateOf(false) }

    Box(modifier = modifier.padding(end = 16.dp, bottom = 84.dp)) {
        if (expanded) {
            Surface(
                color = Color(0xFF121214),
                contentColor = Color.White,
                shape = RoundedCornerShape(18.dp),
                tonalElevation = 8.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.width(284.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🛡 SHIELD PET", color = Color(0xFFF59E0B), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            expanded = false
                            store.setFloatingPetEnabled(false)
                        }) {
                            Text("🙈 Hide", color = Color(0xFFFCA5A5))
                        }
                        TextButton(onClick = {
                            store.setBlurShieldEnabled(!rules.blurShieldEnabled)
                        }) {
                            Text(if (rules.blurShieldEnabled) "Blur OFF" else "Blur ON", color = Color(0xFF34D399))
                        }
                        IconButton(onClick = { expanded = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Collapse pet", tint = Color.LightGray)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(5, 15, 30).forEach { mins ->
                            Button(
                                onClick = {
                                    expanded = false
                                    store.startPanic(mins)
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF991B1B),
                                    contentColor = Color.White
                                )
                            ) {
                                Text("⚡ ${mins}m", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        } else {
            Surface(
                color = Color(0xFF141416),
                shape = CircleShape,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .size(60.dp)
                    .clickable { expanded = true }
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF141416), CircleShape)
                ) {
                    Text("🛡", fontSize = 26.sp)
                }
            }
        }
    }
}

@Composable
private fun RuleSection(
    icon: ImageVector,
    title: String,
    summary: String,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var open by rememberSaveable { mutableStateOf(initiallyExpanded) }
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth()) {
            TextButton(
                onClick = { open = !open },
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(16.dp)
            ) {
                Icon(icon, null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    if (open) "Collapse $title" else "Expand $title"
                )
            }
            if (open) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun RuleSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = change)
    }
}

@Composable
private fun AutoPanicAndChromeEditor(store: ShieldStore, model: PlannerViewModel) {
    val rules by store.rules.collectAsState()
    var domain by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf("") }

    Text(
        "Detects restricted websites and trigger searches locally in <2ms across Chrome, mobile browsers, Google Search, Pinterest, YouTube Search, and X Search. Never reads or logs WhatsApp or private DMs.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    RuleSwitch("Check Chrome & Browser URLs", rules.chromeEnabled) { on ->
        store.update { it.copy(chromeEnabled = on) }
    }
    RuleSwitch("Check Search Bars (Pinterest, YouTube, Google, X)", rules.searchAppsAutoPanicEnabled) { on ->
        store.update { it.copy(searchAppsAutoPanicEnabled = on) }
    }
    RuleSwitch("110+ Built-in Adult & Relapse Trigger Keywords", rules.builtInKeywordsEnabled) { on ->
        store.update { it.copy(builtInKeywordsEnabled = on) }
    }
    RuleSwitch("Automatically Start Panic on Trigger Match", rules.autoPanic) { on ->
        store.update { it.copy(autoPanic = on) }
    }
    RuleSwitch("Progressive Escalation (1st = ${rules.firstStrikeMinutes}m ➔ Repeat = ${rules.secondStrikeMinutes}m)", rules.progressiveEscalationEnabled) { on ->
        store.update { it.copy(progressiveEscalationEnabled = on) }
    }

    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (rules.autoStrikeCount == 0) {
                    "Current Strike Level: 0 strikes · Next trigger locks for ${if (rules.progressiveEscalationEnabled) rules.firstStrikeMinutes else rules.panicMinutes} min"
                } else {
                    "⚠ Strike #${rules.autoStrikeCount} active · Next trigger within 12h locks for ${rules.secondStrikeMinutes} min"
                },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Last Event: ${rules.lastTriggerSummary}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (rules.autoStrikeCount > 0) {
                TextButton(onClick = { store.resetAutoStrikes() }) {
                    Text("Reset Strike Counter")
                }
            }
        }
    }

    HorizontalDivider()
    Text("Add Blocked Website Domain", fontWeight = FontWeight.SemiBold)
    OutlinedTextField(
        value = domain,
        onValueChange = { domain = it.take(253) },
        singleLine = true,
        label = { Text("Website · example.org") },
        modifier = Modifier.fillMaxWidth()
    )
    val host = domain.trim().lowercase(Locale.ROOT)
    Button(
        onClick = {
            store.update { it.copy(domains = it.domains + host) }
            domain = ""
            model.reportActionMessage("Added site $host to Shield")
        },
        enabled = DestinationRules.validDomain(host) && host !in rules.domains,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("+ Add Blocked Website")
    }
    rules.domains.sorted().forEach { item ->
        RemoveRule(item) { store.update { it.copy(domains = it.domains - item) } }
    }

    HorizontalDivider()
    Text("Add Custom Trigger Keyword or Phrase", fontWeight = FontWeight.SemiBold)
    OutlinedTextField(
        value = phrase,
        onValueChange = { phrase = it.take(80) },
        singleLine = true,
        label = { Text("Custom trigger keyword (min 3 chars)") },
        modifier = Modifier.fillMaxWidth()
    )
    val term = DestinationRules.normalize(phrase)
    Button(
        onClick = {
            store.update { it.copy(phrases = it.phrases + term) }
            phrase = ""
            model.reportActionMessage("Added custom trigger keyword to Active Protection")
        },
        enabled = term.length >= 3 && term !in rules.phrases,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("+ Add Custom Trigger Keyword")
    }
    if (rules.phrases.isNotEmpty()) {
        Text("Custom Keywords (${rules.phrases.size}):", style = MaterialTheme.typography.labelMedium)
        rules.phrases.sorted().forEach { item ->
            RemoveRule(item) { store.update { it.copy(phrases = it.phrases - item) } }
        }
    }

    HorizontalDivider()
    Text("Safe Rule Simulator (Preview Without Locking)", fontWeight = FontWeight.SemiBold)
    OutlinedTextField(
        value = preview,
        onValueChange = { preview = it.take(512) },
        singleLine = true,
        label = { Text("Test a website or search phrase here") },
        modifier = Modifier.fillMaxWidth()
    )
    if (preview.isNotBlank()) {
        val eval = DestinationRules.evaluateAddressOrSearchQuery(preview.trim(), rules.copy(chromeEnabled = true, searchAppsAutoPanicEnabled = true))
        Text(
            text = when (eval?.restricted) {
                true -> "✓ WOULD TRIGGER AUTO-PANIC · Preview only (phone not locked)"
                false -> "No trigger rule matches this input"
                null -> "Enter a website or search phrase to test"
            },
            fontWeight = FontWeight.SemiBold,
            color = if (eval?.restricted == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RemoveRule(text: String, remove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.weight(1f))
        IconButton(onClick = remove) {
            Icon(Icons.Default.Delete, "Remove $text")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BedtimeEditor(model: PlannerViewModel, state: PlannerUiState) {
    val plan = state.bedtimePlan ?: return
    val store = model.shield
    val rules by store.rules.collectAsState()
    val status by model.reminder.status.collectAsState()
    var start by rememberSaveable(plan.plannedLocalTimeHm) { mutableStateOf(plan.plannedLocalTimeHm) }
    var end by rememberSaveable(rules.releaseTime) { mutableStateOf(String.format(Locale.ROOT, "%02d:%02d", rules.releaseTime.hour, rules.releaseTime.minute)) }
    var block by rememberSaveable(rules.bedtimeEnabled) { mutableStateOf(rules.bedtimeEnabled) }
    var remind by rememberSaveable(plan.reminderEnabled) { mutableStateOf(plan.reminderEnabled) }
    var days by remember(plan.daysOfWeekCsv) {
        mutableStateOf(plan.daysOfWeekCsv.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet())
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.onAppResumed()
    }
    val startTime = parseTime(start)
    val endTime = parseTime(end)

    Text(
        "Select the nights when bedtime starts. Times use ${plan.timeZoneId}. Change the time zone in Settings.",
        style = MaterialTheme.typography.bodySmall
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEachIndexed { index, day ->
            FilterChip(
                selected = index in days,
                onClick = { days = if (index in days) days - index else days + index },
                label = { Text(day) }
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = start,
            onValueChange = { start = it.take(5) },
            label = { Text("Start (22:30)") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        OutlinedTextField(
            value = end,
            onValueChange = { end = it.take(5) },
            label = { Text("End (07:00)") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
    }
    RuleSwitch("Pause selected social apps during bedtime", block) { block = it }
    if (block) {
        Text(
            rules.selected.joinToString { it.label }.ifEmpty { "Choose at least one app in Social Media App Blocking." },
            style = MaterialTheme.typography.bodySmall
        )
    }
    RuleSwitch("Remind me 15 minutes before bedtime", remind) {
        remind = it
        if (it && Build.VERSION.SDK_INT >= 33) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val error = when {
        days.isEmpty() -> "Select at least one night."
        startTime == null || endTime == null -> "Use 24-hour HH:mm format, e.g. 22:30 and 07:00."
        startTime == endTime -> "Choose different start and end times."
        block && rules.selected.isEmpty() -> "Select at least one app or turn off app pause."
        else -> null
    }
    if (error != null) {
        Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    Button(
        onClick = {
            if (endTime != null) {
                model.saveBedtimeSchedule(start, days, remind, endTime, block)
            }
        },
        enabled = error == null,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text("Save bedtime")
    }
    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton(
        onClick = {
            val sent = model.reminder.notifyOwner(test = true)
            if (!sent && Build.VERSION.SDK_INT >= 33) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            model.reportActionMessage(
                if (sent) "Test notification sent" else "Enable notifications in Android settings",
                !sent
            )
        }
    ) {
        Text("Test reminder")
    }
}

private fun parseTime(value: String): LocalTime? =
    if (value.length != 5) null else runCatching { LocalTime.parse(value) }.getOrNull()
