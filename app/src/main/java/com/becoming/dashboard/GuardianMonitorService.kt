package com.becoming.dashboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.becoming.dashboard.domain.SessionLifecycleState
import com.becoming.dashboard.platform.AppRuntimeGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Lightweight background ticker service that runs while a user-initiated Focus Session
 * OR an active Panic countdown is running, keeping timers, process-death checkpoints,
 * and optional paired-laptop emergency unlock responsive.
 */
class GuardianMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var tickCounter = 0

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val graph = AppRuntimeGraph.get(this@GuardianMonitorService)
            val snap = graph.sessionCoordinator.onTick()
            val rules = graph.shield.rules.value
            val now = System.currentTimeMillis()
            val panicRemMs = (rules.panicUntil - now).coerceAtLeast(0L)
            val hasActiveFocus = snap != null && snap.isActiveOnDevice
            val hasActivePanic = panicRemMs > 0L

            if (snap != null && !snap.isActiveOnDevice && snap.state == SessionLifecycleState.COMPLETED) {
                graph.appScope.launch(Dispatchers.IO) {
                    graph.repository.commitFinishedFocusSession(
                        snapshot = snap,
                        primaryDayKey = graph.dayTracker.todayKey.value
                    )
                }
            }

            if (!hasActiveFocus && !hasActivePanic) {
                stopSelf()
                return
            }

            tickCounter++
            if (hasActiveFocus && snap != null && tickCounter % 5 == 0) {
                graph.appScope.launch(Dispatchers.IO) {
                    graph.repository.checkpointActiveFocusSession(
                        snapshot = snap,
                        primaryDayKey = graph.dayTracker.todayKey.value
                    )
                }
            }

            if (hasActivePanic && rules.laptopSyncEnabled && tickCounter % 3 == 0) {
                pollLaptopUnlockIfEnabled(graph, rules.laptopBaseUrl)
            }

            if (hasActivePanic) {
                updateForegroundNotification("🛡 Panic Shield", "Active Protection", panicRemMs, "shield")
            } else if (snap != null) {
                updateForegroundNotification(snap.presetName, snap.taskTitle ?: snap.presetName, snap.remainingFocusMs, "focus")
            }

            handler.postDelayed(this, 1000L)
        }
    }

    private fun pollLaptopUnlockIfEnabled(graph: AppRuntimeGraph, baseUrl: String) {
        Thread {
            runCatching {
                val url = URL("${baseUrl.trimEnd('/')}/api/phone-sync")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 1200
                conn.readTimeout = 1200
                conn.instanceFollowRedirects = false
                try {
                    if (conn.responseCode != 200) return@runCatching
                    var lastSync: String? = null
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            val trimmed = line.trim()
                            if (trimmed.startsWith("SYNC|")) lastSync = trimmed
                            line = reader.readLine()
                        }
                    }
                    lastSync?.split('|')?.forEach { part ->
                        if (part.startsWith("UNLOCK=")) {
                            val token = part.substringAfter("UNLOCK=").trim().toLongOrNull() ?: 0L
                            if (token > 0L) {
                                graph.shield.applyLaptopSyncUnlockIfNew(token, baseUrl)
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }.start()
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = AppRuntimeGraph.get(this)
        val snap = graph.sessionCoordinator.session.value
        val panicRem = (graph.shield.rules.value.panicUntil - System.currentTimeMillis()).coerceAtLeast(0L)
        val notif = if (panicRem > 0L) {
            buildNotification("🛡 Panic Shield", "Active Protection", panicRem, "shield")
        } else {
            buildNotification(
                titlePrefix = snap?.presetName ?: "Focus",
                subtitle = snap?.taskTitle ?: "Active Session",
                remainingMs = snap?.remainingFocusMs ?: 0L,
                destination = "focus"
            )
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
        if (!running) {
            running = true
            handler.post(tickRunnable)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateForegroundNotification(titlePrefix: String, subtitle: String, remainingMs: Long, destination: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(NOTIF_ID, buildNotification(titlePrefix, subtitle, remainingMs, destination))
        }
    }

    private fun buildNotification(titlePrefix: String, subtitle: String, remainingMs: Long, destination: String): Notification {
        val totalSec = ((remainingMs + 999L) / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("destination", destination)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("$titlePrefix · ${String.format(Locale.ROOT, "%02d:%02d", mins, secs)}")
            .setContentText(subtitle)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Active Focus & Shield Sessions",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "guardian_focus_session_channel"
        private const val NOTIF_ID = 4010

        fun startIfSessionActive(context: Context) {
            runCatching {
                val intent = Intent(context, GuardianMonitorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
