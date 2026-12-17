package com.becoming.dashboard.platform

import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.becoming.dashboard.MainActivity
import com.becoming.dashboard.domain.ActiveSessionSnapshot

/**
 * Renders the non-intercepting top Feed Pill and the user-controlled Feed Cover
 * strictly inside positively identified selected feeds when a session with
 * feedRemindersEnabled == true is active.
 */
class FeedOverlayController(
    private val context: Context,
    private val onReturnToTask: () -> Unit,
    private val onTakeABreak: () -> Unit,
    private val onAllowTwoMoreMinutes: () -> Unit,
    private val onIncorrectMatch: () -> Unit,
    private val onEndSession: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null

    private var pillView: LinearLayout? = null
    private var pillLabelText: TextView? = null
    private var warning: Boolean? = null
    private var colorChange: ValueAnimator? = null
    private var isPillAttached = false

    private var coverView: ScrollView? = null
    private var coverHeaderText: TextView? = null
    private var coverTaskText: TextView? = null
    private var coverReturnBtn: Button? = null
    private var coverBreakBtn: Button? = null
    private var coverExtendBtn: Button? = null
    private var isCoverAttached = false

    private var lastAnnouncedThresholdSec: Int = -1

    @Volatile
    var isFeedCoverFeatureFlagEnabled: Boolean = false

    fun attachWindowManager(wm: WindowManager) {
        windowManager = wm
    }

    fun render(snapshot: ActiveSessionSnapshot?) {
        mainHandler.post {
            renderOnMainThread(snapshot)
        }
    }

    fun clearAll() {
        mainHandler.post {
            detachPill()
            detachCover()
            lastAnnouncedThresholdSec = -1
        }
    }

    private fun renderOnMainThread(snapshot: ActiveSessionSnapshot?) {
        val wm = windowManager ?: return
        val feed = snapshot?.feedAllowance

        if (snapshot == null || !snapshot.isActiveOnDevice || !snapshot.feedRemindersEnabled || feed == null) {
            detachPill()
            detachCover()
            lastAnnouncedThresholdSec = -1
            return
        }

        val remSec = ((feed.remainingAllowanceMs + 999L) / 1000L).toInt().coerceAtLeast(0)

        if (feed.shouldShowPill) {
            detachCover()
            ensurePillAttached(wm)
            val mins = remSec / 60
            val secs = remSec % 60
            val timeFormatted = String.format("%d:%02d", mins, secs)
            val feedName = feed.activeFeedLabel?.removePrefix("Instagram ")?.removePrefix("YouTube ") ?: "Feed"
            pillLabelText?.text = "$feedName · $timeFormatted left"
            updatePill(remSec <= 30, snapshot.isWindDown)

            // Meaningful TalkBack announcements ONLY at 60s, 30s, 10s (never every second!)
            if (remSec in setOf(60, 30, 10) && lastAnnouncedThresholdSec != remSec) {
                lastAnnouncedThresholdSec = remSec
                pillView?.announceForAccessibility("$feedName allowance: $remSec seconds remaining.")
            }
        } else if (feed.shouldShowCover && isFeedCoverFeatureFlagEnabled) {
            detachPill()
            ensureCoverAttached(wm, snapshot.isWindDown)
            val taskName = snapshot.taskTitle?.takeIf { it.isNotBlank() } ?: snapshot.presetName
            val feedName = feed.activeFeedLabel ?: "Selected feed"
            coverHeaderText?.text = "$feedName time is up"
            coverTaskText?.text = taskName
            coverReturnBtn?.text = if (snapshot.isWindDown) "Continue wind-down" else "Return to my task"
            if (feed.extensionUsed) {
                coverExtendBtn?.visibility = View.GONE
            } else {
                coverExtendBtn?.visibility = View.VISIBLE
                coverExtendBtn?.text = "Two more minutes"
            }

            if (lastAnnouncedThresholdSec != 0) {
                lastAnnouncedThresholdSec = 0
                coverView?.announceForAccessibility(
                    "Feed allowance expired. Current task: $taskName. Choose return to task, take a break, or end session."
                )
            }
        } else if (feed.shouldShowCover && !isFeedCoverFeatureFlagEnabled) {
            // Cover is gated behind feature flag until verified on physical phone: show non-blocking expired pill instead
            detachCover()
            ensurePillAttached(wm)
            val feedName = feed.activeFeedLabel?.removePrefix("Instagram ")?.removePrefix("YouTube ") ?: "Feed"
            pillLabelText?.text = "$feedName · 0:00 left"
            updatePill(true, snapshot.isWindDown)
        } else {
            detachPill()
            detachCover()
        }
    }

    private fun ensurePillAttached(wm: WindowManager) {
        if (pillView == null) {
            pillView = buildPillView()
        }
        if (!isPillAttached) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                // The window already excludes status bars and the display cutout.
                y = dp(6)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                }
            }
            runCatching {
                wm.addView(pillView, params)
                isPillAttached = true
            }
        }
    }

    private fun ensureCoverAttached(wm: WindowManager, isDarkBedtime: Boolean) {
        if (coverView == null) {
            coverView = buildCoverView()
        }
        applyCoverTheme(isDarkBedtime || (context.resources.configuration.uiMode and 0x30) == 0x20)
        if (!isCoverAttached) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            runCatching {
                wm.addView(coverView, params)
                isCoverAttached = true
            }
        }
    }

    private fun detachPill() {
        if (isPillAttached && pillView != null) {
            runCatching { windowManager?.removeViewImmediate(pillView) }
            isPillAttached = false
            colorChange?.cancel()
            warning = null
        }
    }

    private fun detachCover() {
        if (isCoverAttached && coverView != null) {
            runCatching { windowManager?.removeViewImmediate(coverView) }
            isCoverAttached = false
        }
    }

    private fun buildPillView(): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        background = GradientDrawable().apply { cornerRadius = dp(28).toFloat() }
        elevation = dp(3).toFloat()
        isFocusable = true
        setOnClickListener { onReturnToTask(); openMainApp() }
        val label = TextView(context).apply {
            setPadding(dp(18), dp(8), dp(18), dp(8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        pillLabelText = label
        addView(label)
    }

    private fun updatePill(urgent: Boolean, wind: Boolean) {
        val pill = pillView ?: return
        val action = if (wind) "Continue wind-down" else "Return to my task"
        pill.contentDescription = "${pillLabelText?.text}. $action"
        if (warning == urgent) return
        val shape = pill.background as GradientDrawable
        val normal = Color.parseColor("#E3EBDF")
        val amber = Color.parseColor("#FFCB72")
        pillLabelText?.setTextColor(Color.parseColor("#20231F"))
        colorChange?.cancel()
        val motion = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        if (urgent && warning == false && motion > 0f) {
            colorChange = ValueAnimator.ofArgb(normal, amber).apply {
                duration = 220
                addUpdateListener { shape.setColor(it.animatedValue as Int) }
                start()
            }
        } else shape.setColor(if (urgent) amber else normal)
        warning = urgent
    }

    private var coverCardContainer: LinearLayout? = null
    private var coverSubtitleView: TextView? = null

    private fun buildCoverView(): ScrollView {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(36))
        }
        coverCardContainer = root

        val header = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
        }
        coverHeaderText = header
        root.addView(header)

        val taskLine = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = Typeface.SERIF
            setPadding(0, dp(10), 0, dp(6))
        }
        coverTaskText = taskLine
        root.addView(taskLine)

        val sub = TextView(context).apply {
            text = "Choose what you’d like to do next."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, 0, 0, dp(24))
        }
        coverSubtitleView = sub
        root.addView(sub)

        val primaryBtn = makeCoverButton("Return to my task", "#315A47", "#FFFFFF").apply {
            setOnClickListener {
                onReturnToTask()
                openMainApp()
            }
        }
        coverReturnBtn = primaryBtn
        root.addView(primaryBtn)

        val breakBtn = makeCoverButton("Take a break", "#E6E1D6", "#20231F").apply {
            setOnClickListener {
                onTakeABreak()
            }
        }
        coverBreakBtn = breakBtn
        root.addView(breakBtn)

        val extBtn = makeCoverButton("Two more minutes", "#FEF3C7", "#92400E").apply {
            setOnClickListener {
                onAllowTwoMoreMinutes()
            }
        }
        coverExtendBtn = extBtn
        root.addView(extBtn)

        val incorrectBtn = makeCoverButton("Incorrect match", "#F3EFE6", "#4B5563").apply {
            setOnClickListener {
                onIncorrectMatch()
            }
        }
        root.addView(incorrectBtn)

        val endBtn = makeCoverButton("End session", "#FDE8E8", "#991B1B").apply {
            setOnClickListener {
                onEndSession()
            }
        }
        root.addView(endBtn)

        scroll.addView(root)
        return scroll
    }

    private fun applyCoverTheme(isDark: Boolean) {
        val bg = if (isDark) "#191D1A" else "#F7F4EC"
        val fg = if (isDark) "#F7F4EC" else "#20231F"
        val accent = if (isDark) "#B2D6BC" else "#315A47"
        val muted = if (isDark) "#CACDC1" else "#52525B"
        coverView?.setBackgroundColor(Color.parseColor(bg))
        coverCardContainer?.setBackgroundColor(Color.parseColor(bg))
        coverHeaderText?.setTextColor(Color.parseColor(fg))
        coverTaskText?.setTextColor(Color.parseColor(accent))
        coverSubtitleView?.setTextColor(Color.parseColor(muted))
    }

    private fun makeCoverButton(label: String, bgHex: String, textHex: String): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(textHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minHeight = dp(52) // >= 48dp touch target
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
        }
    }

    private fun openMainApp() {
        runCatching {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.RETURN_TO_FOCUS
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
        }
    }

    private fun dp(v: Int): Int {
        val d = context.resources.displayMetrics.density
        return Math.round(v * d)
    }
}
