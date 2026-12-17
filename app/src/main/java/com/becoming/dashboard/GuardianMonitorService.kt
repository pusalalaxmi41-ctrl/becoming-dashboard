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
import com.becoming.dashboard.platform.AppRuntimeGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Lightweight session ticker service that runs ONLY while a user-initiated Focus Session
 * is active, keeping countdowns and feed budgets independent of Activity UI lifecycle.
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
            graph.overlayController.render(snap)

            if (snap == null || !snap.isActiveOnDevice) {
                if (snap != null && snap.state == com.becoming.dashboard.domain.SessionLifecycleState.COMPLETED) {
                    graph.appScope.launch(Dispatchers.IO) {
                        graph.repository.commitFinishedFocusSession(
                            snapshot = snap,
                            primaryDayKey = graph.dayTracker.todayKey.value
                        )
                    }
                }
                stopSelf()
                return
            }

            // Checkpoint active session every 5 seconds for process-death & restart recovery
            tickCounter++
            if (tickCounter % 5 == 0) {
                graph.appScope.launch(Dispatchers.IO) {
                    graph.repository.checkpointActiveFocusSession(
                        snapshot = snap,
                        primaryDayKey = graph.dayTracker.todayKey.value
                    )
                }
            }

            updateForegroundNotification(snap.presetName, snap.taskTitle, snap.remainingFocusMs)
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = AppRuntimeGraph.get(this)
        val snap = graph.sessionCoordinator.session.value
        val notif = buildNotification(
            presetName = snap?.presetName ?: "Focus",
            taskTitle = snap?.taskTitle ?: "Active Session",
            remainingMs = snap?.remainingFocusMs ?: 0L
        )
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

    private fun updateForegroundNotification(presetName: String, taskTitle: String?, remainingMs: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(NOTIF_ID, buildNotification(presetName, taskTitle ?: presetName, remainingMs))
        }
    }

    private fun buildNotification(presetName: String, taskTitle: String, remainingMs: Long): Notification {
        val totalSec = (remainingMs / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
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
            .setContentTitle("$presetName · ${String.format("%02d:%02d", mins, secs)}")
            .setContentText(taskTitle)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Active Focus Sessions",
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
