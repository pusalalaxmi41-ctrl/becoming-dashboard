package com.becoming.dashboard.platform

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.becoming.dashboard.MainActivity
import com.becoming.dashboard.data.local.BedtimePlanEntity
import com.becoming.dashboard.domain.ShieldRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class BedtimeReminder(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val channelId = "shield_bedtime"
    private val operation = PendingIntent.getBroadcast(
        context,
        411,
        Intent(context, BedtimeAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )
    private val state = context.getSharedPreferences("bedtime_alarm", Context.MODE_PRIVATE)
    val status = MutableStateFlow("Reminders off")

    private fun canNotify(): Boolean {
        val nm = notifications ?: return false
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Bedtime reminder", NotificationManager.IMPORTANCE_DEFAULT)
            )
            if (nm.getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
        }
        return nm.areNotificationsEnabled()
    }

    @Synchronized
    fun refresh(plan: BedtimePlanEntity?, rules: ShieldRules) {
        val now = Instant.now()
        val hours = plan?.hours(rules.releaseTime)
        val due = state.getLong("due", 0L)
        if (due > 0L && now.toEpochMilli() - due in 0L until 900_000L &&
            plan?.reminderEnabled == true &&
            hours?.nextReminder(Instant.ofEpochMilli(due - 1), 15, rules.skippedNight)?.toEpochMilli() == due &&
            state.getLong("sent", 0L) != due && notifyOwner(false)
        ) {
            state.edit().putLong("sent", due).apply()
        }

        val next = hours?.nextReminder(now, 15, rules.skippedNight)
        alarms?.cancel(operation)
        state.edit().remove("due").apply()
        status.value = when {
            plan?.reminderEnabled != true -> "Reminders off"
            !canNotify() -> "Notifications disabled · check Android settings"
            next == null || hours == null -> "Check your bedtime and weekdays"
            else -> schedule(next, hours.zone)
        }
    }

    private fun schedule(next: Instant, zone: ZoneId): String = runCatching {
        alarms?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), operation)
        state.edit().putLong("due", next.toEpochMilli()).apply()
        val local = next.atZone(zone).format(DateTimeFormatter.ofPattern("EEE, HH:mm"))
        "Next reminder around $local"
    }.getOrDefault("Couldn’t schedule · tap Save to retry")

    fun notifyOwner(test: Boolean): Boolean {
        val nm = notifications ?: return false
        if (!canNotify()) return false
        val openIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("destination", "shield")
        val open = PendingIntent.getActivity(
            context,
            412,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, channelId)
        } else {
            Notification.Builder(context)
        }
        val note = builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (test) "Bedtime reminder test" else "Time to wind down")
            .setContentText(if (test) "Your bedtime reminders are working on this phone." else "Your planned bedtime is coming up in 15 minutes.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        return runCatching { nm.notify(411, note) }.isSuccess
    }
}

class BedtimeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val graph = AppRuntimeGraph.get(context)
        graph.appScope.launch(Dispatchers.IO) {
            try {
                graph.reminder.refresh(graph.repository.dao.getBedtimePlan(), graph.shield.rules.value)
            } finally {
                pending.finish()
            }
        }
    }
}
