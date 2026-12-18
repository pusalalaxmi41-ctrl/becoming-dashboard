package com.becoming.dashboard.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import com.becoming.dashboard.data.local.*
import com.becoming.dashboard.domain.*
import android.app.TimePickerDialog
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import java.util.Locale

@Composable
internal fun SettingsScreen(state: PlannerUiState, vm: PlannerViewModel, show: (Overlay) -> Unit,
    export: () -> Unit, restore: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val online = networkAvailable()
    val prefs = state.preferences
    val device = prefs?.pairedDeviceName
    val syncStatus = when {
        !online -> "Offline · Changes stay on this device"
        !vm.cloudConfigured -> "Local only · Sync unavailable"
        device == null -> "No paired device"
        !vm.hasCredentials -> "Pairing incomplete"
        else -> "${state.pendingOutboxCount} changes queued"
    }
    BackHandler(page != null) { page = null }
    key(page) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(gutters),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (page != null) TextButton({ page = null }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, null)
                Text("Settings")
            }
            PageTitle(page ?: "Settings")
            Panel {
                when (page) {
                    null -> {
                        Line("Shield & Auto-Panic", Icons.Outlined.Shield, "Panic, keywords, Reels/Shorts & bedtime") { vm.selectTab(MainTab.SHIELD) }
                        Line("Presets", Icons.Outlined.Timelapse, "${state.presets.size} presets") { page = "Presets" }
                        Line("Feed rules", Icons.Outlined.Shield) { page = "Feed rules" }
                        Line("Permissions", Icons.Outlined.Key, if (state.isFeedAccessibilityEnabled) "Accessibility on" else "Accessibility off") { page = "Permissions" }
                        Line("Paired devices", Icons.Outlined.Devices, syncStatus) { page = "Paired devices" }
                        Line("Bedtime & calendar", Icons.Outlined.DarkMode, prefs?.timeZoneId) { page = "Bedtime & calendar" }
                        Line("Privacy & data", Icons.Outlined.Lock) { page = "Privacy & data" }
                    }
                    "Presets" -> {
                        state.presets.forEach { p ->
                            Line(p.name, Icons.Outlined.Edit, "${p.defaultDurationMinutes} min · Reminders ${if (p.feedRemindersEnabled) "on" else "off"}") {
                                show(Overlay.Preset(p))
                            }
                        }
                        Primary("Add preset") { show(Overlay.Preset()) }
                    }
                    "Feed rules" -> FeedRules(state, vm)
                    "Permissions" -> {
                        Access(state, vm)
                        val context = LocalContext.current
                        val enabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
                        Line("App permissions", Icons.Outlined.Notifications, if (enabled) "Notifications on" else "Notifications off") {
                            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:${context.packageName}"))) }
                                .onFailure { vm.reportActionMessage("App settings unavailable.", true) }
                        }
                    }
                    "Paired devices" -> {
                        Text(Build.MODEL, style = type.titleLarge)
                        Text(syncStatus)
                        Hint(if (online) "Connected to Supabase Cloud" else "No validated internet connection")
                        Hint("Pending changes · ${state.pendingOutboxCount}   Conflicts · ${state.conflicts.size}")
                        Hint(prefs?.lastSyncEpochMs?.let { "Last sync · " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) }
                            ?: "No successful sync recorded")
                        HorizontalDivider()
                        val activeEmail = vm.signedInEmail
                        if (vm.isSignedIn && !activeEmail.isNullOrBlank()) {
                            Text("Signed in · $activeEmail")
                            Primary("Sync now", online && vm.cloudConfigured) { vm.runManualSync() }
                            TextButton({ vm.signOutCloudAccount() }) { Text("Sign out") }
                        } else {
                            var email by rememberSaveable { mutableStateOf("") }
                            var password by rememberSaveable { mutableStateOf("") }
                            Text("Cloud Account (Optional Sync)")
                            Hint("Create an account or sign in to back up and sync across devices.")
                            OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true)
                            OutlinedTextField(
                                password,
                                { password = it },
                                Modifier.fillMaxWidth(),
                                label = { Text("Password (6+ chars)") },
                                singleLine = true,
                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    { vm.signInCloudAccount(email, password) },
                                    enabled = online && email.isNotBlank() && password.isNotBlank()
                                ) { Text("Sign in") }
                                OutlinedButton(
                                    { vm.signUpCloudAccount(email, password) },
                                    enabled = online && email.isNotBlank() && password.length >= 6
                                ) { Text("Create account") }
                            }
                        }
                        HorizontalDivider()
                        if (device != null && vm.hasCredentials) {
                            Text("Registered device · $device")
                            TextButton(vm::removePairedDevice) { Text("Remove device") }
                        } else {
                            Primary("Pair a device", online && vm.cloudConfigured && vm.isSignedIn) { vm.beginDevicePairing(Build.MODEL) }
                            state.activePairingChallenge?.let { ch ->
                                var code by rememberSaveable { mutableStateOf("") }
                                Text("Pairing code · ${ch.challengeCode}")
                                OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Companion code") })
                                OutlinedButton({ vm.confirmDevicePairing(code, "Companion Device") }, enabled = online && code.isNotBlank()) {
                                    Text("Confirm pairing")
                                }
                            }
                        }
                    }
                    "Bedtime & calendar" -> CalendarSettings(state, vm)
                    else -> {
                        val rules by vm.shield.rules.collectAsState()
                        val guarded = rules.changesPaused(System.currentTimeMillis())
                        Hint("Journals and voice reflections stay on this device. Feed reminders use screen structure to identify selected feeds.")
                        Hint("Export includes active tasks, routines, check-ins and captures. Sessions, bedtimes and journals are excluded.")
                        if (guarded) {
                            Hint("Protect Panic is active: backup import and data deletion are temporarily disabled until Panic ends.")
                        }
                        Primary("Export data") { export() }
                        OutlinedButton(restore, Modifier.fillMaxWidth(), enabled = !guarded) { Text("Import backup") }
                        var confirm by remember { mutableStateOf(false) }
                        TextButton({ confirm = true }, enabled = !guarded) { Text("Delete data", color = if (guarded) colors.onSurfaceVariant else colors.error) }
                        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Delete planner data?") },
                            text = { Text("This permanently clears tasks, logs, sessions, captures, bedtimes and private reflections. The export covers only part of this data.") },
                            confirmButton = {
                                Column {
                                    TextButton({ confirm = false; vm.deleteData(true, false) }) { Text("Delete local data") }
                                    if (vm.cloudConfigured && vm.hasCredentials) TextButton({ confirm = false; vm.deleteData(true, true) }) {
                                        Text("Delete local and queue synced deletion")
                                    }
                                }
                            }, dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
                    }
                }
            }
        }
    }
}

@Composable
private fun networkAvailable(): Boolean {
    val manager = LocalContext.current.getSystemService(ConnectivityManager::class.java)
    fun connected() = manager?.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    var online by remember { mutableStateOf(connected()) }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { online = connected() }
            override fun onLost(network: Network) { online = connected() }
        }
        manager?.registerDefaultNetworkCallback(callback)
        onDispose { manager?.unregisterNetworkCallback(callback) }
    }
    return online
}

@Composable
private fun Access(state: PlannerUiState, vm: PlannerViewModel) {
    val context = LocalContext.current
    Hint("Accessibility access lets Becoming recognize selected feeds during focus. Planning and timers work without it.")
    Line("Accessibility", Icons.Outlined.Accessibility, if (state.isFeedAccessibilityEnabled) "Enabled" else "Off") {
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .onFailure { vm.reportActionMessage("Accessibility settings unavailable.", true) }
    }
}

@Composable
internal fun FeedRules(state: PlannerUiState, vm: PlannerViewModel) {
    val prefs = state.preferences ?: return
    val reels = "INSTAGRAM_REELS" in prefs.enabledFeedsCsv
    val shorts = "YOUTUBE_SHORTS" in prefs.enabledFeedsCsv
    val shadow = prefs.shadowFeedMode
    val cover = prefs.feedCoverFeatureFlagEnabled
    Toggle("Instagram Reels", reels) { vm.updateFeedSettings(it, shorts, shadow, cover) }
    Toggle("YouTube Shorts", shorts) { vm.updateFeedSettings(reels, it, shadow, cover) }
    Toggle("Cover feed at zero", cover) { vm.updateFeedSettings(reels, shorts, shadow, it) }
    Hint("With the cover off, the countdown stays visible at zero.")
    Toggle("Observe without reminders", shadow) { vm.updateFeedSettings(reels, shorts, it, cover) }
    if (shadow) Hint("The countdown and cover are hidden for new sessions.")
    HorizontalDivider()
    Access(state, vm)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalendarSettings(state: PlannerUiState, vm: PlannerViewModel) {
    val plan = state.bedtimePlan
    val context = LocalContext.current
    val time = plan?.plannedLocalTimeHm ?: "22:30"
    Line("Planned bedtime", Icons.Outlined.DarkMode, time) {
        TimePickerDialog(context, { _, h, m ->
            vm.saveBedtimeSchedule(String.format(Locale.ROOT, "%02d:%02d", h, m),
                PlannerRepository.parseDaysCsv(plan?.daysOfWeekCsv ?: "0,1,2,3,4,5,6"), false)
        }, time.substringBefore(':').toIntOrNull() ?: 22, time.substringAfter(':').toIntOrNull() ?: 30, true).show()
    }
    Hint("Bedtime notifications are unavailable. You can start Wind-down from Focus.")
    Section("Time zone")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Asia/Kolkata", "UTC", "Europe/London", "America/New_York").forEach { zone ->
            FilterChip(state.preferences?.timeZoneId == zone, { vm.updateTimeZone(zone) }, { Text(zone) })
        }
    }
}
