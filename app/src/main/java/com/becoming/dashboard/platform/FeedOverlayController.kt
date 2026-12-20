package com.becoming.dashboard.platform

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import com.becoming.dashboard.domain.PanicExitRequest
import android.os.Looper
import android.provider.Settings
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
import com.becoming.dashboard.domain.AutoPanicKeywords
import com.becoming.dashboard.domain.FeedAllowanceSnapshot
import java.util.Locale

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
    private var coverIncorrectBtn: Button? = null
    private var coverEndBtn: Button? = null
    private var isCoverAttached = false

    private var panicOverlayView: ScrollView? = null
    private var panicBadgeText: TextView? = null
    private var panicTimerText: TextView? = null
    private var panicBreathText: TextView? = null
    private var panicAffirmationText: TextView? = null
    private var panicExtendCallback: (() -> Unit)? = null
    private val shield by lazy { AppRuntimeGraph.get(context).shield }
    private var exitRequest: PanicExitRequest? = null
    private var exitButton: Button? = null
    private var cancelExitButton: Button? = null

    private fun refreshExitControls() {
        val rules = shield.rules.value
        if (exitRequest?.deadline != rules.panicUntil) exitRequest = null
        val wait = exitRequest?.secondsLeft(SystemClock.elapsedRealtime())
        exitButton?.text = when {
            wait == null && rules.protectPanic -> "End Panic early · 30s wait"
            wait == null -> "End Panic"
            wait > 0 -> "Confirm in ${wait}s"
            else -> "Confirm end Panic"
        }
        exitButton?.isEnabled = wait == null || wait == 0L
        cancelExitButton?.visibility = if (wait == null) View.GONE else View.VISIBLE
    }
    private var affIndex = 0
    private var isPanicAttached = false

    private var lastAnnouncedThresholdSec: Int = -1

    @Volatile
    var isFeedCoverFeatureFlagEnabled: Boolean = false

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    fun attachWindowManager(wm: WindowManager) {
        windowManager = wm
    }

    fun render(snapshot: ActiveSessionSnapshot?) {
        onMain {
            renderOnMainThread(snapshot)
        }
    }

    fun renderEverydayFeed(feed: FeedAllowanceSnapshot?, coverEnabled: Boolean) {
        onMain {
            val wm = windowManager ?: return@onMain
            detachPanic()
            if (feed == null || (!feed.shouldShowPill && !feed.shouldShowCover)) {
                detachPill()
                detachCover()
                lastAnnouncedThresholdSec = -1
                return@onMain
            }
            val remSec = ((feed.remainingAllowanceMs + 999L) / 1000L).toInt().coerceAtLeast(0)
            if (feed.shouldShowPill || (feed.shouldShowCover && !coverEnabled)) {
                detachCover()
                ensurePillAttached(wm)
                val timeFormatted = String.format(Locale.ROOT, "%d:%02d", remSec / 60, remSec % 60)
                val feedName = feed.activeFeedLabel?.removePrefix("Instagram ")?.removePrefix("YouTube ") ?: "Feed"
                pillLabelText?.text = "$feedName · $timeFormatted left"
                updatePill(remSec <= 30, false)
            } else {
                detachPill()
                ensureCoverAttached(wm, false)
                val feedName = feed.activeFeedLabel ?: "Selected feed"
                coverHeaderText?.text = "Time to leave $feedName"
                coverTaskText?.text = "Your 2-minute everyday visit is up"
                coverSubtitleView?.text = "Leave both feeds for 15 minutes to reset your visit."
                coverReturnBtn?.text = "Leave feed"
                coverReturnBtn?.setOnClickListener {
                    onReturnToTask()
                    openMainApp("shield")
                }
                coverBreakBtn?.visibility = View.GONE
                coverExtendBtn?.visibility = if (feed.extensionUsed) View.GONE else View.VISIBLE
                coverExtendBtn?.text = "Two more minutes"
                coverExtendBtn?.setOnClickListener { onAllowTwoMoreMinutes() }
                coverIncorrectBtn?.visibility = View.VISIBLE
                coverIncorrectBtn?.text = "Incorrect match"
                coverIncorrectBtn?.setOnClickListener { onIncorrectMatch() }
                coverEndBtn?.visibility = View.GONE
            }
        }
    }

    fun showBlock(
        title: String,
        detail: String,
        dark: Boolean,
        chrome: Boolean,
        onOpenShield: () -> Unit,
        onChromeBack: () -> Unit
    ) {
        onMain {
            val wm = windowManager ?: return@onMain
            detachPill()
            detachPanic()
            ensureCoverAttached(wm, dark)
            coverHeaderText?.text = title
            coverTaskText?.text = detail
            coverSubtitleView?.text = "You can review your timer or rules in Becoming Shield."
            coverReturnBtn?.text = "Open Shield"
            coverReturnBtn?.setOnClickListener { onOpenShield() }
            coverBreakBtn?.visibility = View.GONE
            coverExtendBtn?.visibility = View.GONE
            coverEndBtn?.visibility = View.GONE
            coverIncorrectBtn?.text = "Go back"
            coverIncorrectBtn?.visibility = if (chrome) View.VISIBLE else View.GONE
            coverIncorrectBtn?.setOnClickListener { onChromeBack() }
        }
    }

    fun showPanicBlackout(
        reasonLabel: String,
        remainingMs: Long,
        breathStep: Int,
        onExtendFiveMinutes: () -> Unit,
        onOpenShield: () -> Unit
    ) {
        onMain {
            val wm = windowManager ?: return@onMain
            detachPill()
            detachCover()
            panicExtendCallback = onExtendFiveMinutes

            ensurePanicAttached(wm)

            val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
            val mins = totalSec / 60L
            val secs = totalSec % 60L
            panicTimerText?.text = String.format(Locale.ROOT, "%02d:%02d", mins, secs)
            panicBadgeText?.text = "🛡 ${reasonLabel.uppercase(Locale.ROOT)}"

            val phase = (breathStep / 4) % 4
            val secLeft = 4 - (breathStep % 4)
            val phases = arrayOf(
                "🫁 Box Breath: Inhale Slowly Through Nose... (${secLeft}s)",
                "🫁 Box Breath: Hold Gently... (${secLeft}s)",
                "🫁 Box Breath: Exhale Completely... (${secLeft}s)",
                "🫁 Box Breath: Stay Grounded... (${secLeft}s)"
            )
            panicBreathText?.text = phases[phase]
            refreshExitControls()
        }
    }

    fun clearAll() {
        onMain {
            detachPill()
            detachCover()
            detachPanic()
            lastAnnouncedThresholdSec = -1
        }
    }

    private fun renderOnMainThread(snapshot: ActiveSessionSnapshot?) {
        val wm = windowManager ?: return
        detachPanic()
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
            val timeFormatted = String.format(Locale.ROOT, "%d:%02d", mins, secs)
            val feedName = feed.activeFeedLabel?.removePrefix("Instagram ")?.removePrefix("YouTube ") ?: "Feed"
            pillLabelText?.text = "$feedName · $timeFormatted left"
            updatePill(remSec <= 30, snapshot.isWindDown)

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
            coverSubtitleView?.text = "Choose what you’d like to do next."
            coverReturnBtn?.text = if (snapshot.isWindDown) "Continue wind-down" else "Return to my task"
            coverReturnBtn?.setOnClickListener {
                onReturnToTask()
                openMainApp("focus")
            }
            coverBreakBtn?.visibility = View.VISIBLE
            coverBreakBtn?.setOnClickListener { onTakeABreak() }
            if (feed.extensionUsed) {
                coverExtendBtn?.visibility = View.GONE
            } else {
                coverExtendBtn?.visibility = View.VISIBLE
                coverExtendBtn?.text = "Two more minutes"
                coverExtendBtn?.setOnClickListener { onAllowTwoMoreMinutes() }
            }
            coverIncorrectBtn?.visibility = View.VISIBLE
            coverIncorrectBtn?.text = "Incorrect match"
            coverIncorrectBtn?.setOnClickListener { onIncorrectMatch() }
            coverEndBtn?.visibility = View.VISIBLE
            coverEndBtn?.setOnClickListener { onEndSession() }

            if (lastAnnouncedThresholdSec != 0) {
                lastAnnouncedThresholdSec = 0
                coverView?.announceForAccessibility(
                    "Feed allowance expired. Current task: $taskName. Choose return to task, take a break, or end session."
                )
            }
        } else if (feed.shouldShowCover && !isFeedCoverFeatureFlagEnabled) {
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
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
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

    private fun ensurePanicAttached(wm: WindowManager) {
        if (panicOverlayView == null) {
            panicOverlayView = buildPanicBlackoutView()
        }
        if (!isPanicAttached) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.OPAQUE
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            runCatching {
                wm.addView(panicOverlayView, params)
                isPanicAttached = true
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

    private fun detachPanic() {
        exitRequest = null
        if (isPanicAttached && panicOverlayView != null) {
            runCatching { windowManager?.removeViewImmediate(panicOverlayView) }
            isPanicAttached = false
        }
    }

    private fun buildPillView(): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        background = GradientDrawable().apply { cornerRadius = dp(28).toFloat() }
        elevation = dp(3).toFloat()
        isFocusable = true
        setOnClickListener { onReturnToTask(); openMainApp("focus") }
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
        val motion = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        if (urgent && warning == false && motion > 0f) {
            colorChange = ValueAnimator.ofArgb(normal, amber).apply {
                duration = 220
                addUpdateListener { shape.setColor(it.animatedValue as Int) }
                start()
            }
        } else {
            shape.setColor(if (urgent) amber else normal)
        }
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
                openMainApp("focus")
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
        coverIncorrectBtn = incorrectBtn
        root.addView(incorrectBtn)

        val endBtn = makeCoverButton("End session", "#FDE8E8", "#991B1B").apply {
            setOnClickListener {
                onEndSession()
            }
        }
        coverEndBtn = endBtn
        root.addView(endBtn)

        scroll.addView(root)
        return scroll
    }

    private fun buildPanicBlackoutView(): ScrollView {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(Color.parseColor("#050811"))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#050811"))
            setPadding(dp(20), dp(42), dp(20), dp(28))
            isClickable = true
            isFocusable = true
        }

        val badge = TextView(context).apply {
            text = "🛡 INSTANT PANIC SHIELD ACTIVE"
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#2A1215"))
                setStroke(dp(1), Color.parseColor("#EF4444"))
            }
        }
        panicBadgeText = badge
        root.addView(badge)

        val timer = TextView(context).apply {
            text = "15:00"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 68f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(6))
        }
        panicTimerText = timer
        root.addView(timer)

        val breath = TextView(context).apply {
            text = "🫁 Box Breath: Inhale Slowly Through Nose... (4s)"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        }
        panicBreathText = breath
        root.addView(breath)

        val affCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#10B981"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        affCard.addView(TextView(context).apply {
            text = "LOOK AT YOURSELF & SPEAK OUT LOUD:"
            setTextColor(Color.parseColor("#34D399"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        })
        val affBody = TextView(context).apply {
            text = AutoPanicKeywords.AFFIRMATIONS[0]
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(12))
        }
        panicAffirmationText = affBody
        affCard.addView(affBody)

        val nextAffBtn = makeCoverButton("✓ I Spoke This Out Loud — Next Affirmation ➔", "#059669", "#FFFFFF").apply {
            setOnClickListener {
                affIndex = (affIndex + 1) % AutoPanicKeywords.AFFIRMATIONS.size
                panicAffirmationText?.text = AutoPanicKeywords.AFFIRMATIONS[affIndex]
            }
        }
        affCard.addView(nextAffBtn)
        root.addView(affCard)

        val chalCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B211D"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#065F46"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        chalCard.addView(TextView(context).apply {
            text = "IMMEDIATE PHYSICAL RESET"
            setTextColor(Color.parseColor("#F59E0B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        })
        chalCard.addView(TextView(context).apply {
            text = "Distraction blocked to protect your focus and dopamine. Put the phone down, do 20 pushups, and drink a glass of cold water."
            setTextColor(Color.parseColor("#ECFDF5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(6), 0, 0)
        })
        root.addView(chalCard)

        val extBtn = makeCoverButton("+5 Minutes Extra Protection", "#1E293B", "#CBD5E1").apply {
            setOnClickListener { panicExtendCallback?.invoke() }
        }
        root.addView(extBtn)

        exitButton = makeCoverButton("End Panic", "#18181B", "#F59E0B").apply {
            setOnClickListener {
                val rules = shield.rules.value
                if (rules.changesPaused(System.currentTimeMillis()) && exitRequest == null) {
                    exitRequest = PanicExitRequest(rules.panicUntil, SystemClock.elapsedRealtime())
                } else {
                    shield.endPanic(exitRequest)
                    exitRequest = null
                }
                refreshExitControls()
            }
            root.addView(this)
        }
        cancelExitButton = makeCoverButton("Keep Panic on", "#18181B", "#FFFFFF").apply {
            setOnClickListener {
                exitRequest = null
                refreshExitControls()
            }
            root.addView(this)
        }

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
            minHeight = dp(52)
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

    private fun openMainApp(destination: String) {
        runCatching {
            val intent = Intent(context, MainActivity::class.java).apply {
                if (destination == "focus") {
                    action = MainActivity.RETURN_TO_FOCUS
                }
                putExtra("destination", destination)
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
