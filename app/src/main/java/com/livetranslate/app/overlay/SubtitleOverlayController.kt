package com.livetranslate.app.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.livetranslate.app.R
import com.livetranslate.app.data.UserSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating subtitle window using classic Views (reliable with WindowManager).
 * - top control strip (grabber + lock button + close button): shown for 5s on
 *   start, then collapses away (its space is freed too); tap anywhere on the
 *   captions — a real tap, not a scroll — to pop it back out; auto-hides after
 *   5s idle
 * - lock toggle makes the caption window click-through (FLAG_NOT_TOUCHABLE,
 *   plus window alpha within Android 12+'s maximumObscuringOpacityForTouch)
 *   while keeping only a small touchable closed-lock window at the exact same
 *   spot so the user can unlock with one tap
 * - corner arc handle to resize box only (font size unchanged)
 * - clamps size/position on orientation change so the handle never goes off-screen
 * - bilingual: source + divider + translation, each with independent auto-scroll
 * - translation-only: single auto-scrolling pane
 * - same-language (input already equals target): force a single pane even if
 *   bilingual is enabled
 */
class SubtitleOverlayController(
    private val context: Context,
    private val onGeometryChanged: (isLandscape: Boolean, x: Int, y: Int, widthDp: Int, heightDp: Int) -> Unit,
    private val onCloseRequested: () -> Unit = {},
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var inputView: TextView? = null
    private var outputView: TextView? = null
    private var inputScroll: ScrollView? = null
    private var outputScroll: ScrollView? = null
    private var dividerView: View? = null
    private var inputSection: LinearLayout? = null
    private var container: LinearLayout? = null
    private var grabberRow: FrameLayout? = null
    private var lockButton: LockIconView? = null
    private var closeButton: View? = null
    private var resizeHandle: View? = null

    /**
     * When locked, the main overlay window becomes click-through and a tiny
     * touchable window sits directly over the lock icon's slot. After stillness,
     * [unlockBadgeView] fades to 100% transparent (anti-burn-in); touching the
     * slot wakes the lock button, and tapping while visible unlocks the overlay.
     */
    private var isLocked = false
    private var lockedWindowAlpha = 1f
    private var unlockWindowView: FrameLayout? = null
    private var unlockBadgeView: FrameLayout? = null
    private var unlockBadgeHidden = false
    private var unlockWindowParams: WindowManager.LayoutParams? = null
    private var lockPadHPx = 0
    private var lockPadVPx = 0
    private var lockButtonWidthPx = 0
    private var closeButtonWidthPx = 0
    private var headerButtonGapPx = 0
    private var unlockWindowWidthPx = 0
    private var unlockWindowHeightPx = 0
    private var unlockBadgeWidthPx = 0
    private var unlockBadgeHeightPx = 0

    /** Top control strip + backdrop: reveal on interaction, auto-fade to 100% transparent when idle. */
    private val controlsHandler = Handler(Looper.getMainLooper())
    private var controlsShown = false
    private var grabberRowHeightPx = 0
    private var rowAnimator: ValueAnimator? = null
    private var backdropFactor = 1f
    private var backdropAnimator: ValueAnimator? = null

    /**
     * Set when a touch began on an interactive child (grabber / resize handle /
     * lock / close) or woke the hidden overlay on ACTION_DOWN. A quick press-release
     * there must not toggle the strip away.
     */
    private var suppressNextToggle = false

    private var settings: UserSettings = UserSettings()
    private var sameLanguageMode: Boolean = false
    private var inputText: String = ""
    private var outputText: String = ""

    /** Last known layout line counts — scroll only when a new line is completed. */
    private var lastInputLineCount = 0
    private var lastOutputLineCount = 0

    private var lastScreenW = 0
    private var lastScreenH = 0
    private var lastIsLandscape: Boolean? = null

    private val recheckMetricsRunnable = Runnable {
        handleScreenOrOrientationChange(reason = "display-settle")
    }

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            handleScreenOrOrientationChange(reason = "config")
            controlsHandler.removeCallbacks(recheckMetricsRunnable)
            controlsHandler.postDelayed(recheckMetricsRunnable, ORIENTATION_SETTLE_DELAY_MS)
        }

        override fun onLowMemory() = Unit
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                handleScreenOrOrientationChange(reason = "display")
                controlsHandler.removeCallbacks(recheckMetricsRunnable)
                controlsHandler.postDelayed(recheckMetricsRunnable, ORIENTATION_SETTLE_DELAY_MS)
            }
        }
    }

    private var callbacksRegistered = false

    fun show(initial: UserSettings) {
        if (rootView != null) {
            updateSettings(initial)
            clampAndApply(persist = false, reason = "show-update")
            return
        }
        settings = initial

        val (screenW, screenH, density) = screenMetrics()
        val nowLandscape = isLandscapeMetrics(screenW, screenH)
        lastScreenW = screenW
        lastScreenH = screenH
        lastIsLandscape = nowLandscape

        val resolved = resolveOrientationGeometry(
            settings = initial,
            isLandscape = nowLandscape,
            screenW = screenW,
            screenH = screenH,
            density = density,
        )

        val params = WindowManager.LayoutParams(
            resolved.widthPx,
            resolved.heightPx,
            overlayWindowType(),
            BASE_WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = resolved.x
            this.y = resolved.y
            applyMaxRefreshRate(this)
        }
        layoutParams = params

        backdropFactor = 1f
        controlsShown = true
        val view = buildOverlayView(density)
        rootView = view
        windowManager.addView(view, params)
        registerCallbacks()
        applySettingsToViews()
        applyTranscriptsToViews()
        // Control strip + backdrop greet the user, then fade 100% transparent when idle.
        scheduleControlsHide()
    }

    fun updateSettings(value: UserSettings) {
        val bilingualChanged = value.bilingual != settings.bilingual
        val fontChanged = value.fontSizeSp != settings.fontSizeSp
        val alphaChanged = value.backgroundAlpha != settings.backgroundAlpha
        val (screenW, screenH, density) = screenMetrics()
        val nowLandscape = isLandscapeMetrics(screenW, screenH)
        val geometryReset = if (nowLandscape) {
            (value.overlayLandscapeX < 0 && settings.overlayLandscapeX >= 0) ||
                (value.overlayLandscapeY < 0 && settings.overlayLandscapeY >= 0)
        } else {
            (value.overlayX < 0 && settings.overlayX >= 0) ||
                (value.overlayY < 0 && settings.overlayY >= 0)
        }
        settings = value
        if (geometryReset) {
            layoutParams?.let { params ->
                val resolved = resolveOrientationGeometry(
                    settings = value,
                    isLandscape = nowLandscape,
                    screenW = screenW,
                    screenH = screenH,
                    density = density,
                )
                params.width = resolved.widthPx
                params.height = resolved.heightPx
                params.x = resolved.x
                params.y = resolved.y
                rootView?.let { v ->
                    runCatching { windowManager.updateViewLayout(v, params) }
                }
            }
        }
        if (alphaChanged || bilingualChanged || fontChanged || geometryReset) {
            if (isLocked) {
                animateBackdropTo(1f)
                revealLockedBadgeTemporarily()
            } else if (rootView != null) {
                revealControlsTemporarily()
            }
        }
        applySettingsToViews()
        applyLayoutMode()
        if (bilingualChanged || fontChanged || geometryReset) {
            // Layout geometry of lines changes — re-baseline counters
            lastInputLineCount = 0
            lastOutputLineCount = 0
        }
        clampAndApply(persist = false, reason = "settings")
        // After mode switch, re-apply text + scroll policy
        applyTranscriptsToViews()
    }

    /**
     * When the detected input language is already the target, collapse to one
     * caption line. Does not persist the bilingual setting.
     */
    fun setSameLanguageMode(enabled: Boolean) {
        if (sameLanguageMode == enabled) return
        sameLanguageMode = enabled
        lastInputLineCount = 0
        lastOutputLineCount = 0
        applyLayoutMode()
        applyTranscriptsToViews()
    }

    fun updateTranscripts(input: String?, output: String?) {
        if (input != null) inputText = input
        if (output != null) outputText = output
        applyTranscriptsToViews()
    }

    fun hide() {
        unregisterCallbacks()
        controlsHandler.removeCallbacksAndMessages(null)
        controlsShown = false
        isLocked = false
        unlockBadgeHidden = false
        lockedWindowAlpha = 1f
        rowAnimator?.removeAllListeners()
        rowAnimator?.cancel()
        rowAnimator = null
        backdropAnimator?.removeAllListeners()
        backdropAnimator?.cancel()
        backdropAnimator = null
        backdropFactor = 1f
        grabberRow?.animate()?.cancel()
        resizeHandle?.animate()?.cancel()
        removeUnlockWindow()
        val view = rootView ?: return
        runCatching { windowManager.removeView(view) }
        rootView = null
        layoutParams = null
        inputView = null
        outputView = null
        inputScroll = null
        outputScroll = null
        dividerView = null
        inputSection = null
        container = null
        grabberRow = null
        lockButton = null
        closeButton = null
        resizeHandle = null
        sameLanguageMode = false
        inputText = ""
        outputText = ""
        lastInputLineCount = 0
        lastOutputLineCount = 0
        lastIsLandscape = null
    }

    /**
     * Toggle locked (click-through) mode.
     *
     * When locked, the main subtitle window gets FLAG_NOT_TOUCHABLE (and
     * Android 12+-safe window alpha <= maximumObscuringOpacityForTouch) so
     * taps pass straight through to the app underneath. A separate small
     * touchable window sits directly over the lock icon's slot: after stillness
     * it fades to 100% transparent (preventing OLED burn-in and distraction);
     * touching that area reveals the padlock, and tapping while visible unlocks.
     */
    private fun setLocked(locked: Boolean) {
        if (isLocked == locked) return
        val root = rootView ?: return
        val params = layoutParams ?: return

        if (locked) {
            val bounds = computeCurrentUnlockBounds(useMeasuredAnchor = true) ?: return
            val density = context.resources.displayMetrics.density
            val icon = LockIconView(context).apply {
                this.locked = true
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }
            val badge = FrameLayout(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    unlockBadgeWidthPx.coerceAtLeast(1),
                    unlockBadgeHeightPx.coerceAtLeast(1),
                    Gravity.CENTER,
                )
                background = GradientDrawable().apply {
                    cornerRadius = 8 * density
                    setColor(
                        Color.argb(
                            (unlockBadgeBackdropAlpha(settings.backgroundAlpha) * 255).roundToInt(),
                            0,
                            0,
                            0,
                        ),
                    )
                }
                addView(icon)
            }
            val unlockView = FrameLayout(context).apply {
                contentDescription = context.getString(R.string.overlay_unlock)
                isClickable = true
                isFocusable = false
                background = null
                addView(badge)
                setOnClickListener { onUnlockWindowTapped() }
            }
            @SuppressLint("RtlHardcoded")
            val unlockParams = WindowManager.LayoutParams(
                bounds.width,
                bounds.height,
                overlayWindowType(),
                BASE_WINDOW_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                // Physical LEFT/TOP matches getLocationOnScreen() on both LTR and RTL.
                gravity = Gravity.TOP or Gravity.LEFT
                x = bounds.x
                y = bounds.y
                applyMaxRefreshRate(this)
            }

            // Add the touchable unlock window first; if WindowManager rejects it
            // we must never leave the main overlay stuck untouchable.
            val added = runCatching { windowManager.addView(unlockView, unlockParams) }
                .onFailure { Log.e(TAG, "addView(unlockWindow) failed", it) }
                .isSuccess
            if (!added) return

            isLocked = true
            unlockBadgeHidden = false
            unlockWindowView = unlockView
            unlockBadgeView = badge
            unlockWindowParams = unlockParams
            lockedWindowAlpha = maxTouchPassthroughAlpha()

            controlsHandler.removeCallbacks(hideControlsRunnable)
            controlsHandler.removeCallbacks(hideUnlockRunnable)
            controlsShown = false
            grabberRow?.let { row ->
                cancelRowAnimations(row)
                // Keep the strip height reserved while invisible so the closed lock
                // stays in-place without overlapping the first line of captions.
                row.isEnabled = false
                row.visibility = View.INVISIBLE
                row.alpha = 1f
                (row.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.height = grabberRowHeightPx
                    row.layoutParams = lp
                }
            }
            lockButton?.locked = true
            resizeHandle?.visibility = View.GONE

            params.flags = effectiveWindowFlags(params.flags, locked = true)
            params.alpha = lockedWindowAlpha
            val updated = runCatching { windowManager.updateViewLayout(root, params) }
                .onFailure { Log.e(TAG, "lock updateViewLayout failed", it) }
                .isSuccess
            if (!updated) {
                setLocked(false)
                return
            }
            applySettingsToViews()
            applyTranscriptsToViews()
            controlsHandler.postDelayed(hideUnlockRunnable, LOCK_IDLE_HIDE_DELAY_MS)
            // Re-sync after the snapped grabberRow lays out (e.g. if tapped mid-animation).
            root.post { if (isLocked) syncUnlockWindowLayout(useMeasuredAnchor = true) }
        } else {
            isLocked = false
            unlockBadgeHidden = false
            lockedWindowAlpha = 1f
            controlsHandler.removeCallbacks(hideUnlockRunnable)
            removeUnlockWindow()

            params.flags = effectiveWindowFlags(params.flags, locked = false)
            params.alpha = 1f
            runCatching { windowManager.updateViewLayout(root, params) }
                .onFailure { Log.e(TAG, "unlock updateViewLayout failed", it) }
            applySettingsToViews()

            lockButton?.apply {
                this.locked = false
                contentDescription = context.getString(R.string.overlay_lock)
            }
            resizeHandle?.apply {
                animate().cancel()
                visibility = View.VISIBLE
                alpha = 1f
            }
            animateBackdropTo(1f)
            grabberRow?.let { row ->
                cancelRowAnimations(row)
                row.isEnabled = true
                row.visibility = View.VISIBLE
                row.alpha = 1f
                (row.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.height = grabberRowHeightPx
                    row.layoutParams = lp
                }
            }
            controlsShown = true
            applyTranscriptsToViews()
            scheduleControlsHide()
        }
    }

    private fun onUnlockWindowTapped() {
        if (!isLocked) return
        if (unlockBadgeHidden) {
            revealLockedBadgeTemporarily()
        } else {
            setLocked(false)
        }
    }

    private fun revealLockedBadgeTemporarily() {
        if (!isLocked) return
        unlockBadgeHidden = false
        controlsHandler.removeCallbacks(hideUnlockRunnable)
        updateUnlockBackdrop()
        unlockBadgeView?.let { badge ->
            badge.animate().cancel()
            badge.visibility = View.VISIBLE
            badge.animate().alpha(1f).setDuration(160).start()
        }
        controlsHandler.postDelayed(hideUnlockRunnable, LOCK_IDLE_HIDE_DELAY_MS)
    }

    private val hideUnlockRunnable = Runnable {
        if (!isLocked) return@Runnable
        unlockBadgeHidden = true
        unlockBadgeView?.let { badge ->
            badge.animate().cancel()
            badge.animate()
                .alpha(0f)
                .setDuration(240)
                .withEndAction {
                    if (isLocked && unlockBadgeHidden) {
                        badge.visibility = View.INVISIBLE
                    }
                }
                .start()
        }
        animateBackdropTo(0f)
        applyTranscriptsToViews()
    }

    private fun removeUnlockWindow() {
        unlockBadgeView?.animate()?.cancel()
        unlockBadgeView = null
        val view = unlockWindowView ?: return
        view.animate().cancel()
        runCatching { windowManager.removeView(view) }
            .onFailure { Log.e(TAG, "removeView(unlockWindow) failed", it) }
        unlockWindowView = null
        unlockWindowParams = null
    }

    private fun updateUnlockBackdrop() {
        val bg = unlockBadgeView?.background as? GradientDrawable ?: return
        val alpha = if (unlockBadgeHidden) {
            0
        } else {
            val visibleBgAlpha = settings.backgroundAlpha * backdropFactor.coerceIn(0f, 1f)
            (unlockBadgeBackdropAlpha(visibleBgAlpha) * 255).roundToInt().coerceIn(0, 255)
        }
        bg.setColor(Color.argb(alpha, 0, 0, 0))
    }

    private fun syncUnlockWindowLayout(useMeasuredAnchor: Boolean) {
        if (!isLocked) return
        val unlockView = unlockWindowView ?: return
        val unlockParams = unlockWindowParams ?: return
        val bounds = computeCurrentUnlockBounds(useMeasuredAnchor) ?: return
        if (unlockParams.x == bounds.x &&
            unlockParams.y == bounds.y &&
            unlockParams.width == bounds.width &&
            unlockParams.height == bounds.height
        ) {
            return
        }
        unlockParams.x = bounds.x
        unlockParams.y = bounds.y
        unlockParams.width = bounds.width
        unlockParams.height = bounds.height
        runCatching { windowManager.updateViewLayout(unlockView, unlockParams) }
            .onFailure { Log.e(TAG, "syncUnlockWindowLayout failed", it) }
    }

    private fun computeCurrentUnlockBounds(useMeasuredAnchor: Boolean): UnlockWindowBounds? {
        val params = layoutParams ?: return null
        val root = rootView ?: return null
        val (screenW, screenH, _) = screenMetrics()
        val isRtl = root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val anchor = if (useMeasuredAnchor && root.isAttachedToWindow && root.width > 0) {
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            val anchorLeft = if (isRtl) {
                rootLoc[0] + lockPadHPx + closeButtonWidthPx + headerButtonGapPx
            } else {
                rootLoc[0] + root.width - lockPadHPx - closeButtonWidthPx - headerButtonGapPx - lockButtonWidthPx
            }
            intArrayOf(anchorLeft, rootLoc[1] + lockPadVPx, lockButtonWidthPx, grabberRowHeightPx)
        } else {
            computeFallbackLockAnchor(
                overlayX = params.x,
                overlayY = params.y,
                overlayWidth = params.width,
                screenWidth = screenW,
                padH = lockPadHPx,
                padV = lockPadVPx,
                closeWidth = closeButtonWidthPx,
                buttonGap = headerButtonGapPx,
                lockWidth = lockButtonWidthPx,
                rowHeight = grabberRowHeightPx,
                isRtl = isRtl,
            )
        }
        return computeUnlockWindowBounds(
            anchorLeft = anchor[0],
            anchorTop = anchor[1],
            anchorWidth = anchor[2],
            anchorHeight = anchor[3],
            unlockWidth = unlockWindowWidthPx,
            unlockHeight = unlockWindowHeightPx,
            screenWidth = screenW,
            screenHeight = screenH,
        )
    }

    private fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun maxTouchPassthroughAlpha(): Float {
        val maxOpacity = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val inputManager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager
            inputManager?.maximumObscuringOpacityForTouch ?: DEFAULT_MAX_OBSCURING_OPACITY
        } else {
            1f
        }
        return lockedWindowAlpha(Build.VERSION.SDK_INT, maxOpacity)
    }

    /**
     * A tap on the window toggles the strip: pop it out when hidden, tuck it
     * away immediately when shown (no need to wait out the 5s timer).
     */
    private fun onOverlayTapped() {
        if (isLocked) return
        if (suppressNextToggle) {
            suppressNextToggle = false
            return
        }
        if (controlsShown) {
            controlsHandler.removeCallbacks(hideControlsRunnable)
            hideControlsNow()
        } else {
            revealControlsTemporarily()
        }
    }

    /**
     * Reveal the control strip — it slides down out of the window's top edge and
     * its space is added back to the caption area — then auto-hide after idle.
     */
    private fun revealControlsTemporarily() {
        if (rootView == null || isLocked) return
        animateBackdropTo(1f)
        resizeHandle?.let { handle ->
            handle.animate().cancel()
            handle.visibility = View.VISIBLE
            if (handle.alpha < 1f) {
                handle.animate().alpha(1f).setDuration(180).start()
            }
        }
        if (!controlsShown) {
            controlsShown = true
            applyTranscriptsToViews()
            val row = grabberRow ?: return
            cancelRowAnimations(row)
            row.isEnabled = true
            row.visibility = View.VISIBLE
            val lp = row.layoutParams as? LinearLayout.LayoutParams ?: return
            val startH = if (row.height > 0) row.height.coerceAtMost(grabberRowHeightPx) else 0
            lp.height = startH
            row.layoutParams = lp
            if (startH < grabberRowHeightPx) {
                row.alpha = if (startH == 0) 0f else row.alpha
                row.animate().alpha(1f).setDuration(150).start()
                rowAnimator = ValueAnimator.ofInt(startH, grabberRowHeightPx).apply {
                    duration = 200
                    addUpdateListener { a ->
                        lp.height = a.animatedValue as Int
                        row.layoutParams = lp
                    }
                    start()
                }
            }
        }
        scheduleControlsHide()
    }

    /** Keep the strip + backdrop visible while the user is actively dragging/resizing. */
    private fun holdControlsVisible() {
        if (isLocked) return
        controlsHandler.removeCallbacks(hideControlsRunnable)
        animateBackdropTo(1f)
        resizeHandle?.apply {
            animate().cancel()
            visibility = View.VISIBLE
            alpha = 1f
        }
        if (!controlsShown) {
            controlsShown = true
            applyTranscriptsToViews()
            val row = grabberRow ?: return
            cancelRowAnimations(row)
            row.isEnabled = true
            row.visibility = View.VISIBLE
            row.alpha = 1f
            (row.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = grabberRowHeightPx
                row.layoutParams = lp
            }
        }
    }

    private fun scheduleControlsHide() {
        controlsHandler.removeCallbacks(hideControlsRunnable)
        controlsHandler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_MS)
    }

    private fun cancelRowAnimations(row: View) {
        rowAnimator?.removeAllListeners()
        rowAnimator?.cancel()
        rowAnimator = null
        row.animate().cancel()
    }

    private val hideControlsRunnable = Runnable { hideControlsNow() }

    private fun hideControlsNow() {
        if (isLocked) return
        val row = grabberRow ?: return
        controlsShown = false
        applyTranscriptsToViews()
        cancelRowAnimations(row)
        animateBackdropTo(0f)
        resizeHandle?.let { handle ->
            handle.animate().cancel()
            handle.animate()
                .alpha(0f)
                .setDuration(220)
                .withEndAction {
                    if (!controlsShown && !isLocked) {
                        handle.visibility = View.GONE
                    }
                }
                .start()
        }
        val lp = row.layoutParams as? LinearLayout.LayoutParams ?: return
        val startH = row.height.coerceIn(0, grabberRowHeightPx)
        row.animate().alpha(0f).setDuration(140).start()
        rowAnimator = ValueAnimator.ofInt(startH, 0).apply {
            duration = 200
            addUpdateListener { a ->
                lp.height = a.animatedValue as Int
                row.layoutParams = lp
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!controlsShown && !isLocked) {
                        // GONE frees the strip's space for the captions. Disabled
                        // so the hidden strip never swallows caption drags.
                        row.isEnabled = false
                        row.visibility = View.GONE
                        row.alpha = 1f
                        lp.height = grabberRowHeightPx
                        row.layoutParams = lp
                    }
                    rowAnimator = null
                }
            })
            start()
        }
    }

    private fun animateBackdropTo(targetFactor: Float) {
        val clampedTarget = targetFactor.coerceIn(0f, 1f)
        backdropAnimator?.removeAllListeners()
        backdropAnimator?.cancel()
        backdropAnimator = null
        val start = backdropFactor
        if (kotlin.math.abs(start - clampedTarget) < 0.01f) {
            backdropFactor = clampedTarget
            applyBackdropColor()
            return
        }
        backdropAnimator = ValueAnimator.ofFloat(start, clampedTarget).apply {
            duration = if (clampedTarget > start) 180L else 280L
            addUpdateListener { a ->
                backdropFactor = (a.animatedValue as Float).coerceIn(0f, 1f)
                applyBackdropColor()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    backdropFactor = clampedTarget
                    applyBackdropColor()
                    backdropAnimator = null
                }
            })
            start()
        }
    }

    private fun applyBackdropColor() {
        val effectiveWindowAlpha = if (isLocked) lockedWindowAlpha else 1f
        val bgAlpha = effectiveIdleBackdropAlpha(
            userBackgroundAlpha = settings.backgroundAlpha,
            windowAlpha = effectiveWindowAlpha,
            idleFactor = backdropFactor,
        )
        val alphaByte = (bgAlpha * 255).roundToInt().coerceIn(0, 255)
        (rootView?.background as? GradientDrawable)?.setColor(Color.argb(alphaByte, 0, 0, 0))
        val dividerAlpha = idleDividerAlpha(backdropFactor)
        dividerView?.setBackgroundColor(Color.argb(dividerAlpha, 255, 255, 255))
        updateUnlockBackdrop()
    }

    private fun handleScreenOrOrientationChange(reason: String) {
        val params = layoutParams ?: return
        val view = rootView ?: return
        val (screenW, screenH, density) = screenMetrics()
        if (screenW <= 0 || screenH <= 0) return

        val nowLandscape = isLandscapeMetrics(screenW, screenH)
        val orientationFlipped = lastIsLandscape != null && nowLandscape != lastIsLandscape
        val screenChanged = screenW != lastScreenW || screenH != lastScreenH
        if (!orientationFlipped && !screenChanged) return

        val prevScreenW = lastScreenW
        val prevScreenH = lastScreenH
        val prevX = params.x
        val prevY = params.y
        val prevW = params.width
        val prevH = params.height

        lastScreenW = screenW
        lastScreenH = screenH
        lastIsLandscape = nowLandscape

        if (orientationFlipped) {
            val resolved = resolveOrientationGeometry(
                settings = settings,
                isLandscape = nowLandscape,
                screenW = screenW,
                screenH = screenH,
                density = density,
                prevScreenW = prevScreenW,
                prevScreenH = prevScreenH,
                prevX = prevX,
                prevY = prevY,
                prevW = prevW,
                prevH = prevH,
            )
            params.width = resolved.widthPx
            params.height = resolved.heightPx
            params.x = resolved.x
            params.y = resolved.y
        } else {
            params.width = clampWidth(params.width, screenW, density)
            params.height = clampHeight(params.height, screenH, density)
            params.x = safeCoerce(params.x, 0, max(0, screenW - params.width))
            params.y = safeCoerce(params.y, 0, max(0, screenH - params.height))
        }

        applyMaxRefreshRate(params)
        Log.i(
            TAG,
            "adapt($reason, landscape=$nowLandscape): ${prevW}x${prevH}@${prevX},${prevY} -> " +
                "${params.width}x${params.height}@${params.x},${params.y} screen=${screenW}x${screenH}",
        )
        runCatching { windowManager.updateViewLayout(view, params) }
            .onFailure { Log.e(TAG, "updateViewLayout on orientation failed", it) }

        // Line wrapping changes with width; re-baseline and re-anchor scroll.
        lastInputLineCount = 0
        lastOutputLineCount = 0
        inputView?.let { scheduleLineScroll(it, inputScroll, isInput = true) }
        outputView?.let { scheduleLineScroll(it, outputScroll, isInput = false) }

        if (isLocked) {
            syncUnlockWindowLayout(useMeasuredAnchor = false)
            view.post { if (isLocked) syncUnlockWindowLayout(useMeasuredAnchor = true) }
        }
    }

    private fun clampAndApply(persist: Boolean, reason: String) {
        val params = layoutParams ?: return
        val view = rootView ?: return
        val (screenW, screenH, density) = screenMetrics()
        val nowLandscape = isLandscapeMetrics(screenW, screenH)
        if (lastIsLandscape != null && nowLandscape != lastIsLandscape) {
            handleScreenOrOrientationChange(reason = reason)
            return
        }

        val screenChanged = screenW != lastScreenW || screenH != lastScreenH
        lastScreenW = screenW
        lastScreenH = screenH
        lastIsLandscape = nowLandscape

        val oldW = params.width
        val oldH = params.height
        val oldX = params.x
        val oldY = params.y

        params.width = clampWidth(params.width, screenW, density)
        params.height = clampHeight(params.height, screenH, density)
        params.x = safeCoerce(params.x, 0, max(0, screenW - params.width))
        params.y = safeCoerce(params.y, 0, max(0, screenH - params.height))

        val changed = params.width != oldW || params.height != oldH ||
            params.x != oldX || params.y != oldY || screenChanged

        if (changed) {
            Log.i(
                TAG,
                "clamp($reason): ${oldW}x${oldH}@${oldX},${oldY} -> " +
                    "${params.width}x${params.height}@${params.x},${params.y} screen=${screenW}x${screenH}",
            )
            runCatching { windowManager.updateViewLayout(view, params) }
                .onFailure { Log.e(TAG, "updateViewLayout failed", it) }
            if (isLocked) {
                syncUnlockWindowLayout(useMeasuredAnchor = false)
                view.post { syncUnlockWindowLayout(useMeasuredAnchor = true) }
            }
            if (persist) {
                persistGeometry()
            }
        }
    }

    private fun applyMaxRefreshRate(params: WindowManager.LayoutParams) {
        runCatching {
            @Suppress("DEPRECATION")
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display
            } else {
                windowManager.defaultDisplay
            } ?: return
            val modes = display.supportedModes
            if (modes.isEmpty()) return
            val active = display.mode
            val sameResBest = modes
                .filter {
                    it.physicalWidth == active.physicalWidth &&
                        it.physicalHeight == active.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
            val best = sameResBest ?: modes.maxByOrNull { it.refreshRate } ?: return
            params.preferredDisplayModeId = best.modeId
            params.preferredRefreshRate = best.refreshRate
        }
    }

    private fun screenMetrics(): Triple<Int, Int, Float> {
        val density = context.resources.displayMetrics.density
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), density)
        } else {
            @Suppress("DEPRECATION")
            val display = windowManager.defaultDisplay
            val real = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(real)
            Triple(real.widthPixels, real.heightPixels, density)
        }
    }

    private fun clampWidth(width: Int, screenW: Int, density: Float = 1f): Int =
        clampWidthPx(width, screenW, density)

    private fun clampHeight(height: Int, screenH: Int, density: Float = 1f): Int =
        clampHeightPx(height, screenH, density)

    private fun safeCoerce(value: Int, start: Int, end: Int): Int {
        if (end < start) return start
        return value.coerceIn(start, end)
    }

    private fun registerCallbacks() {
        if (callbacksRegistered) return
        runCatching { context.applicationContext.registerComponentCallbacks(configCallbacks) }
        runCatching { displayManager?.registerDisplayListener(displayListener, controlsHandler) }
        callbacksRegistered = true
    }

    private fun unregisterCallbacks() {
        if (!callbacksRegistered) return
        runCatching { context.applicationContext.unregisterComponentCallbacks(configCallbacks) }
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        callbacksRegistered = false
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlayView(density: Float): View {
        // Root detects touches/taps anywhere in the window (even when controls are
        // GONE and captions don't overflow) so touching the transparent region wakes
        // it immediately while scrolls/drags still pass through untouched.
        val root = TapDetectLayout(
            context = context,
            onTouchDown = {
                if (!isLocked && !controlsShown) {
                    suppressNextToggle = true
                    revealControlsTemporarily()
                } else {
                    suppressNextToggle = false
                    if (!isLocked && controlsShown) {
                        controlsHandler.removeCallbacks(hideControlsRunnable)
                    }
                }
            },
            onTouchFinished = {
                if (!isLocked && controlsShown) {
                    scheduleControlsHide()
                }
            },
            onSingleTap = { onOverlayTapped() },
        )

        val bg = GradientDrawable().apply {
            cornerRadius = 12 * density
            setColor(Color.argb((settings.backgroundAlpha * 255).toInt().coerceIn(0, 242), 0, 0, 0))
        }
        root.background = bg
        val padH = (10 * density).roundToInt()
        val padV = (6 * density).roundToInt()
        lockPadHPx = padH
        lockPadVPx = padV
        root.setPadding(padH, padV, padH, padH)
        // The resize handle tucks into the padding to hug the corner; without
        // this it would be clipped away (clipToPadding defaults to true).
        root.clipToPadding = false
        // Re-align the floating unlock window if system bars / cutouts shift
        // this window (e.g. entering or exiting fullscreen video while locked).
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (isLocked) {
                v.post { syncUnlockWindowLayout(useMeasuredAnchor = true) }
            }
            v.onApplyWindowInsets(insets)
        }
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (isLocked) {
                v.post { syncUnlockWindowLayout(useMeasuredAnchor = true) }
            }
        }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        container = column

        // Thin grabber row: drag anywhere on the row to move; lock button just
        // to the left of the close button at the far right. The whole strip
        // reveals on tap and auto-hides when idle.
        val rowHeight = (22 * density).roundToInt()
        val closeWidth = (26 * density).roundToInt()
        val lockWidth = (26 * density).roundToInt()
        val buttonGap = (2 * density).roundToInt()
        grabberRowHeightPx = rowHeight
        closeButtonWidthPx = closeWidth
        lockButtonWidthPx = lockWidth
        headerButtonGapPx = buttonGap
        unlockBadgeWidthPx = (30 * density).roundToInt()
        unlockBadgeHeightPx = (24 * density).roundToInt()
        // Slightly larger invisible touch surface centered on the badge so touching
        // the corner area easily reveals the hidden lock button.
        unlockWindowWidthPx = (44 * density).roundToInt()
        unlockWindowHeightPx = (36 * density).roundToInt()
        val grabberRow = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                rowHeight,
            )
        }
        this.grabberRow = grabberRow
        val grabberBar = View(context).apply {
            val w = (36 * density).roundToInt()
            val h = (4 * density).roundToInt()
            layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
            background = GradientDrawable().apply {
                cornerRadius = 2 * density
                setColor(Color.argb(115, 255, 255, 255))
            }
        }
        grabberRow.addView(grabberBar)

        val lock = LockIconView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                lockWidth,
                rowHeight,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ).apply {
                marginEnd = closeWidth + buttonGap
            }
            locked = false
            contentDescription = context.getString(R.string.overlay_lock)
            setOnClickListener {
                suppressNextToggle = true
                setLocked(true)
            }
        }
        lockButton = lock
        grabberRow.addView(lock)

        val close = TextView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                closeWidth,
                rowHeight,
                Gravity.END or Gravity.CENTER_VERTICAL,
            )
            text = "×"
            textSize = 15f
            setTextColor(Color.argb(190, 255, 255, 255))
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.overlay_close)
            setOnClickListener {
                suppressNextToggle = true
                onCloseRequested()
            }
        }
        closeButton = close
        grabberRow.addView(close)

        grabberRow.setOnTouchListener(MoveTouchListener())
        column.addView(grabberRow)

        // ---- Source pane (bilingual only) ----
        val sourceSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            visibility = if (effectiveBilingual()) View.VISIBLE else View.GONE
        }
        inputSection = sourceSection

        val inScroll = ScrollView(context).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // Don't steal drag from grabber/resize; text area is display-only scroll
            isClickable = false
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
        }
        inputScroll = inScroll

        val input = TextView(context).apply {
            setTextColor(Color.argb(215, 255, 255, 255))
            typeface = Typeface.DEFAULT
            setLineSpacing(0f, 1.15f)
            setShadowLayer(4f * density, 0f, 1f * density, Color.argb(215, 0, 0, 0))
            // No maxLines — grow and scroll
            text = ""
        }
        inputView = input
        inScroll.addView(
            input,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        sourceSection.addView(inScroll)
        column.addView(sourceSection)

        // Divider between source and translation
        val divider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                max(1, (1 * density).roundToInt()),
            ).apply {
                topMargin = (4 * density).roundToInt()
                bottomMargin = (4 * density).roundToInt()
            }
            setBackgroundColor(Color.argb(70, 255, 255, 255))
            visibility = if (effectiveBilingual()) View.VISIBLE else View.GONE
        }
        dividerView = divider
        column.addView(divider)

        // ---- Translation pane (always) ----
        val outScroll = ScrollView(context).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isClickable = false
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        outputScroll = outScroll

        val output = TextView(context).apply {
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT
            setLineSpacing(0f, 1.15f)
            setShadowLayer(4.5f * density, 0f, 1f * density, Color.argb(228, 0, 0, 0))
            text = "…"
        }
        outputView = output
        outScroll.addView(
            output,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        column.addView(outScroll)

        root.addView(column)

        // Resize handle: a short arc hugging the window's bottom-right corner
        // radius. Larger touch target than the visible arc.
        val handleSize = (22 * density).roundToInt()
        val handle = ArcHandleView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                handleSize,
                handleSize,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                // Nudge the handle halfway into the root's padding so the arc
                // sits closer to the corner without crowding the edge.
                rightMargin = -(padH / 2)
                bottomMargin = -(padH / 2)
            }
        }
        handle.setOnTouchListener(ResizeTouchListener())
        resizeHandle = handle
        root.addView(handle)

        applyLayoutMode()
        return root
    }

    /**
     * Root container that reports real taps anywhere in the window. Watching at
     * the dispatch level (instead of click listeners) means taps still register
     * on areas consumed by the caption ScrollViews, while scrolls and drags —
     * anything moving past the touch slop — never trigger the reveal.
     *
     * Children run before [onSingleTap] on ACTION_UP so clicks on interactive
     * header buttons (lock / close) can suppress the strip toggle for the same
     * gesture.
     */
    private class TapDetectLayout(
        context: Context,
        private val onTouchDown: () -> Unit,
        private val onTouchFinished: () -> Unit,
        private val onSingleTap: () -> Unit,
    ) : FrameLayout(context) {
        private var downX = 0f
        private var downY = 0f
        private var downAt = 0L
        private val slop = ViewConfiguration.get(context).scaledTouchSlop

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = ev.x
                downY = ev.y
                downAt = SystemClock.uptimeMillis()
                onTouchDown()
            }
            val handled = super.dispatchTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    if (isAttachedToWindow) {
                        val dx = ev.x - downX
                        val dy = ev.y - downY
                        val quick = SystemClock.uptimeMillis() - downAt <= TAP_TIMEOUT_MS
                        if (quick && dx * dx + dy * dy <= slop * slop) {
                            onSingleTap()
                        } else {
                            onTouchFinished()
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> onTouchFinished()
            }
            // Always return true so ACTION_UP is delivered even when controls are
            // GONE and caption ScrollViews do not consume ACTION_DOWN.
            return handled || true
        }

        companion object {
            private const val TAP_TIMEOUT_MS = 400L
        }
    }

    /**
     * Minimal padlock icon matching the header's monochrome visual weight:
     * - unlocked: open shackle lifted away on the right, hollow body
     * - locked: closed symmetric shackle seated in the body, lightly filled body
     */
    private class LockIconView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.45f * density
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val bodyRect = RectF()
        private val shackleRect = RectF()
        private val shacklePath = Path()

        var locked: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            val scale = (14f * density) / 24f
            val ox = width / 2f - 12f * scale
            val oy = height / 2f - 12f * scale

            val strokeAlpha = if (locked) 235 else 190
            strokePaint.color = Color.argb(strokeAlpha, 255, 255, 255)

            // Padlock body (24x24 grid: x in [4, 20], y in [11, 21])
            bodyRect.set(
                ox + 4f * scale,
                oy + 11f * scale,
                ox + 20f * scale,
                oy + 21f * scale,
            )
            val corner = 2.4f * scale
            if (locked) {
                fillPaint.color = Color.argb(65, 255, 255, 255)
                canvas.drawRoundRect(bodyRect, corner, corner, fillPaint)
            }
            canvas.drawRoundRect(bodyRect, corner, corner, strokePaint)

            // Small keyhole dot centered in the body
            fillPaint.color = Color.argb(strokeAlpha, 255, 255, 255)
            val keyholeRadius = (if (locked) 1.3f else 1.15f) * scale
            canvas.drawCircle(ox + 12f * scale, oy + 16f * scale, keyholeRadius, fillPaint)

            // Shackle arch: closed meets body on both sides; open stops clear on the right.
            shacklePath.reset()
            if (locked) {
                val archCy = 7.5f
                val r = 4.5f
                shackleRect.set(
                    ox + (12f - r) * scale,
                    oy + (archCy - r) * scale,
                    ox + (12f + r) * scale,
                    oy + (archCy + r) * scale,
                )
                shacklePath.moveTo(ox + (12f - r) * scale, oy + 11f * scale)
                shacklePath.lineTo(ox + (12f - r) * scale, oy + archCy * scale)
                shacklePath.arcTo(shackleRect, 180f, 180f, false)
                shacklePath.lineTo(ox + (12f + r) * scale, oy + 11f * scale)
            } else {
                val archCy = 7.0f
                val r = 4.5f
                shackleRect.set(
                    ox + (12f - r) * scale,
                    oy + (archCy - r) * scale,
                    ox + (12f + r) * scale,
                    oy + (archCy + r) * scale,
                )
                shacklePath.moveTo(ox + (12f - r) * scale, oy + 11f * scale)
                shacklePath.lineTo(ox + (12f - r) * scale, oy + archCy * scale)
                shacklePath.arcTo(shackleRect, 180f, 155f, false)
            }
            canvas.drawPath(shacklePath, strokePaint)
        }
    }

    /**
     * Draws a thin quarter-arc parallel to the window's bottom-right rounded
     * corner — a subtle "drag diagonally" affordance instead of a big dot.
     */
    private class ArcHandleView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(165, 255, 255, 255)
            strokeWidth = 2.2f * density
        }
        private val cornerRadius = 12f * density
        private val arcRadius = 8.5f * density

        override fun onDraw(canvas: Canvas) {
            // Arc concentric with the window corner: center sits one corner-radius
            // in from this view's bottom-right corner.
            val cx = width - cornerRadius
            val cy = height - cornerRadius
            val rect = RectF(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)
            canvas.drawArc(rect, 0f, 90f, false, paint)
        }
    }

    private fun effectiveBilingual(): Boolean = settings.bilingual && !sameLanguageMode

    /** Switch bilingual (split + divider) vs translation-only (full height scroll). */
    private fun applyLayoutMode() {
        val bilingual = effectiveBilingual()
        inputSection?.visibility = if (bilingual) View.VISIBLE else View.GONE
        dividerView?.visibility = if (bilingual) View.VISIBLE else View.GONE

        // When translation-only, output takes all remaining weight.
        // When bilingual, both panes share weight 1f each.
        (inputSection?.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.weight = 1f
            lp.height = 0
            inputSection?.layoutParams = lp
        }
        (outputScroll?.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.weight = 1f
            lp.height = 0
            outputScroll?.layoutParams = lp
        }
    }

    private fun applySettingsToViews() {
        applyBackdropColor()
        inputView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.fontSizeSp * 0.9f)
        outputView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.fontSizeSp)
    }

    private fun applyTranscriptsToViews() {
        val inTv = inputView
        val outTv = outputView

        if (inTv != null) {
            val next = inputText
            if (inTv.text?.toString() != next) {
                inTv.text = next
                // Only scroll after layout, and only when line count increases
                scheduleLineScroll(inTv, inputScroll, isInput = true)
            }
        }
        if (outTv != null) {
            val next = displayOutputText(
                outputText = outputText,
                showPlaceholder = controlsShown && !isLocked,
            )
            if (outTv.text?.toString() != next) {
                outTv.text = next
                scheduleLineScroll(outTv, outputScroll, isInput = false)
            }
        }
    }

    /**
     * Auto-scroll policy: do NOT chase every character.
     * Only when the TextView's laid-out line count increases (a line filled and wrapped),
     * scroll so the newest line is visible — typically one line height at a time.
     *
     * When the display buffer is truncated from the head (long session), the laid-out
     * line count briefly drops. We must NOT snap to top in that case — that is what
     * makes the caption "jump" up and down. Only a real reset (text replaced with
     * something much shorter) snaps to top; truncation keeps the view anchored at the
     * bottom so the newest line stays visible.
     */
    private fun scheduleLineScroll(
        textView: TextView,
        scrollView: ScrollView?,
        isInput: Boolean,
    ) {
        if (scrollView == null) return
        textView.post {
            val layout = textView.layout
            val lineCount = when {
                layout != null && layout.lineCount > 0 -> layout.lineCount
                else -> textView.lineCount
            }.coerceAtLeast(0)

            val previous = if (isInput) lastInputLineCount else lastOutputLineCount
            val textLen = textView.text?.length ?: 0

            when (scrollAction(lineCount, previous, textLen)) {
                ScrollAction.ResetToTop -> {
                    if (isInput) lastInputLineCount = lineCount else lastOutputLineCount = lineCount
                    scrollView.scrollTo(0, 0)
                }
                ScrollAction.HoldSteady -> {
                    // Line count did not increase — keep eyes steady, no scroll.
                }
                ScrollAction.ShowLastLine -> {
                    if (isInput) lastInputLineCount = lineCount else lastOutputLineCount = lineCount
                    scrollToShowLastLine(textView, scrollView)
                }
            }
        }
    }

    private fun scrollToShowLastLine(textView: TextView, scrollView: ScrollView) {
        scrollView.post {
            val layout = textView.layout ?: return@post
            if (layout.lineCount <= 0) return@post
            val last = layout.lineCount - 1
            val lineBottom = layout.getLineBottom(last)
            val target = (lineBottom + scrollView.paddingBottom - scrollView.height)
                .coerceAtLeast(0)
            // Smooth-ish step: if we only grew by 1 line, this moves ~one line
            if (target != scrollView.scrollY) {
                scrollView.smoothScrollTo(0, target)
            }
        }
    }

    private fun persistGeometry() {
        val params = layoutParams ?: return
        val (screenW, screenH, rawDensity) = screenMetrics()
        val d = rawDensity.coerceAtLeast(0.5f)
        val nowLandscape = isLandscapeMetrics(screenW, screenH)
        val widthDp = (params.width / d).roundToInt().coerceAtLeast(1)
        val heightDp = (params.height / d).roundToInt().coerceAtLeast(1)
        settings = if (nowLandscape) {
            settings.copy(
                overlayLandscapeX = params.x,
                overlayLandscapeY = params.y,
                overlayLandscapeWidthDp = widthDp,
                overlayLandscapeHeightDp = heightDp,
            )
        } else {
            settings.copy(
                overlayX = params.x,
                overlayY = params.y,
                overlayWidthDp = widthDp,
                overlayHeightDp = heightDp,
            )
        }
        runCatching {
            onGeometryChanged(
                nowLandscape,
                params.x,
                params.y,
                widthDp,
                heightDp,
            )
        }.onFailure { Log.e(TAG, "persistGeometry failed", it) }
    }

    private inner class MoveTouchListener : View.OnTouchListener {
        private var lastX = 0f
        private var lastY = 0f
        private var dragScreenW = 0
        private var dragScreenH = 0
        private var dragDensity = 1f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (isLocked) return false
            val params = layoutParams ?: return false
            val root = rootView ?: return false
            return try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        holdControlsVisible()
                        suppressNextToggle = true
                        val (sw, sh, d) = screenMetrics()
                        dragScreenW = sw
                        dragScreenH = sh
                        dragDensity = d
                        clampAndApply(persist = false, reason = "move-down")
                        lastX = event.rawX
                        lastY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - lastX
                        val dy = event.rawY - lastY
                        lastX = event.rawX
                        lastY = event.rawY
                        val screenW = if (dragScreenW > 0) dragScreenW else screenMetrics().first
                        val screenH = if (dragScreenH > 0) dragScreenH else screenMetrics().second
                        params.width = clampWidth(params.width, screenW, dragDensity)
                        params.height = clampHeight(params.height, screenH, dragDensity)
                        params.x = safeCoerce(
                            params.x + dx.roundToInt(),
                            0,
                            max(0, screenW - params.width),
                        )
                        params.y = safeCoerce(
                            params.y + dy.roundToInt(),
                            0,
                            max(0, screenH - params.height),
                        )
                        windowManager.updateViewLayout(root, params)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        clampAndApply(persist = false, reason = "move-up")
                        // Persist once per gesture. Writing DataStore on MOVE
                        // retriggers settings collection and fights the drag.
                        persistGeometry()
                        scheduleControlsHide()
                        true
                    }
                    else -> false
                }
            } catch (t: Throwable) {
                Log.e(TAG, "move touch failed", t)
                clampAndApply(persist = true, reason = "move-error")
                true
            }
        }
    }

    private inner class ResizeTouchListener : View.OnTouchListener {
        private var lastX = 0f
        private var lastY = 0f
        private var resizeScreenW = 0
        private var resizeScreenH = 0
        private var resizeDensity = 1f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (isLocked) return false
            val params = layoutParams ?: return false
            val root = rootView ?: return false
            return try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        holdControlsVisible()
                        suppressNextToggle = true
                        val (sw, sh, d) = screenMetrics()
                        resizeScreenW = sw
                        resizeScreenH = sh
                        resizeDensity = d
                        clampAndApply(persist = false, reason = "resize-down")
                        lastX = event.rawX
                        lastY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - lastX
                        val dy = event.rawY - lastY
                        lastX = event.rawX
                        lastY = event.rawY
                        val screenW = if (resizeScreenW > 0) resizeScreenW else screenMetrics().first
                        val screenH = if (resizeScreenH > 0) resizeScreenH else screenMetrics().second
                        val marginPx = max(EDGE_MARGIN_PX, (EDGE_MARGIN_DP * resizeDensity).roundToInt())
                        val minW = min(max(MIN_WIDTH_PX, (MIN_WIDTH_DP * resizeDensity).roundToInt()), screenW)
                        val minH = min(max(MIN_HEIGHT_PX, (MIN_HEIGHT_DP * resizeDensity).roundToInt()), screenH)
                        val maxW = max(minW, screenW - params.x - marginPx)
                        val maxH = max(
                            minH,
                            min((screenH * MAX_HEIGHT_RATIO).roundToInt(), screenH - params.y - marginPx),
                        )
                        params.width = safeCoerce(params.width + dx.roundToInt(), minW, maxW)
                        params.height = safeCoerce(params.height + dy.roundToInt(), minH, maxH)
                        params.x = safeCoerce(params.x, 0, max(0, screenW - params.width))
                        params.y = safeCoerce(params.y, 0, max(0, screenH - params.height))
                        windowManager.updateViewLayout(root, params)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        clampAndApply(persist = false, reason = "resize-up")
                        persistGeometry()
                        scheduleControlsHide()
                        true
                    }
                    else -> false
                }
            } catch (t: Throwable) {
                Log.e(TAG, "resize touch failed", t)
                clampAndApply(persist = true, reason = "resize-error")
                true
            }
        }
    }

    /**
     * Decision for [scheduleLineScroll] based on how the laid-out line count and
     * text length changed since the last update.
     */
    enum class ScrollAction { ResetToTop, HoldSteady, ShowLastLine }

    /** Screen-space bounds (physical LEFT/TOP pixels) for the touchable unlock window. */
    data class UnlockWindowBounds(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
    )

    /** Resolved pixel position and size for an orientation. */
    data class OverlayGeometry(
        val x: Int,
        val y: Int,
        val widthPx: Int,
        val heightPx: Int,
    )

    companion object {
        private const val TAG = "SubtitleOverlay"
        private const val MIN_WIDTH_PX = 200
        private const val MIN_HEIGHT_PX = 80
        private const val MIN_WIDTH_DP = 200
        private const val MIN_HEIGHT_DP = 76
        private const val EDGE_MARGIN_PX = 8
        private const val EDGE_MARGIN_DP = 8
        private const val MAX_HEIGHT_RATIO = 0.58f
        private const val CONTROLS_AUTO_HIDE_MS = 3_500L
        private const val LOCK_IDLE_HIDE_DELAY_MS = 3_000L
        private const val ORIENTATION_SETTLE_DELAY_MS = 100L
        private const val DEFAULT_MAX_OBSCURING_OPACITY = 0.8f
        private const val MIN_PASSTHROUGH_ALPHA = 0.05f
        private const val MAX_BACKGROUND_ALPHA = 0.95f
        private const val UNLOCK_BACKDROP_THRESHOLD = 0.25f
        private const val UNLOCK_BACKDROP_MAX_ALPHA = 0.42f

        internal const val BASE_WINDOW_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        fun isLandscapeMetrics(screenWidth: Int, screenHeight: Int): Boolean =
            screenWidth > screenHeight

        fun clampWidthPx(width: Int, screenW: Int, density: Float = 1f): Int {
            if (screenW <= 0) return width.coerceAtLeast(1)
            val marginPx = max(EDGE_MARGIN_PX, (EDGE_MARGIN_DP * density).roundToInt())
            val minW = min(max(MIN_WIDTH_PX, (MIN_WIDTH_DP * density).roundToInt()), screenW)
            val maxW = max(minW, screenW - marginPx * 2)
            return width.coerceIn(minW, maxW)
        }

        fun clampHeightPx(height: Int, screenH: Int, density: Float = 1f): Int {
            if (screenH <= 0) return height.coerceAtLeast(1)
            val marginPx = max(EDGE_MARGIN_PX, (EDGE_MARGIN_DP * density).roundToInt())
            val minH = min(max(MIN_HEIGHT_PX, (MIN_HEIGHT_DP * density).roundToInt()), screenH)
            val maxH = max(minH, min((screenH * MAX_HEIGHT_RATIO).roundToInt(), screenH - marginPx * 2))
            return height.coerceIn(minH, maxH)
        }

        /**
         * Resolve pixel `(x, y, widthPx, heightPx)` for portrait or landscape:
         * - Restores independent saved coordinates if the user has customized that orientation.
         * - Otherwise maps relative alignment proportionally when rotating from a previous
         *   screen (keeping centered boxes centered and mapping vertical placement smoothly),
         *   or falls back to clean bottom-center defaults (`72%` portrait, `76%` landscape).
         */
        fun resolveOrientationGeometry(
            settings: UserSettings,
            isLandscape: Boolean,
            screenW: Int,
            screenH: Int,
            density: Float,
            prevScreenW: Int = 0,
            prevScreenH: Int = 0,
            prevX: Int = 0,
            prevY: Int = 0,
            prevW: Int = 0,
            prevH: Int = 0,
        ): OverlayGeometry {
            val d = density.coerceAtLeast(0.5f)
            val savedX = if (isLandscape) settings.overlayLandscapeX else settings.overlayX
            val savedY = if (isLandscape) settings.overlayLandscapeY else settings.overlayY
            val savedWidthDp = if (isLandscape) settings.overlayLandscapeWidthDp else settings.overlayWidthDp
            val savedHeightDp = if (isLandscape) settings.overlayLandscapeHeightDp else settings.overlayHeightDp

            val widthPx = clampWidthPx((savedWidthDp * d).roundToInt(), screenW, d)
            val heightPx = clampHeightPx((savedHeightDp * d).roundToInt(), screenH, d)
            val maxX = max(0, screenW - widthPx)
            val maxY = max(0, screenH - heightPx)

            if (savedX >= 0 && savedY >= 0) {
                return OverlayGeometry(
                    x = savedX.coerceIn(0, maxX),
                    y = savedY.coerceIn(0, maxY),
                    widthPx = widthPx,
                    heightPx = heightPx,
                )
            }

            if (prevScreenW > 0 && prevScreenH > 0 && prevW > 0 && prevH > 0) {
                val prevCenterRatioX = (prevX + prevW * 0.5f) / prevScreenW.toFloat()
                val x = if (kotlin.math.abs(prevCenterRatioX - 0.5f) <= 0.08f) {
                    (screenW - widthPx) / 2
                } else {
                    val xRatio = (prevX.toFloat() / max(1, prevScreenW - prevW)).coerceIn(0f, 1f)
                    (xRatio * maxX).roundToInt()
                }
                val yRatio = (prevY.toFloat() / max(1, prevScreenH - prevH)).coerceIn(0f, 1f)
                val y = (yRatio * maxY).roundToInt()
                return OverlayGeometry(
                    x = x.coerceIn(0, maxX),
                    y = y.coerceIn(0, maxY),
                    widthPx = widthPx,
                    heightPx = heightPx,
                )
            }

            val defaultYRatio = if (isLandscape) 0.76f else 0.72f
            return OverlayGeometry(
                x = ((screenW - widthPx) / 2).coerceIn(0, maxX),
                y = (screenH * defaultYRatio).roundToInt().coerceIn(0, maxY),
                widthPx = widthPx,
                heightPx = heightPx,
            )
        }

        /**
         * Bilingual divider alpha (`0..255`) fades all the way to `0` when idle so
         * zero static lines remain on OLED screens.
         */
        fun idleDividerAlpha(idleFactor: Float): Int =
            (70f * idleFactor.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)

        /**
         * Output caption text to render: only show `"…"` while unlocked controls
         * are actively visible; when idle or locked with no speech, render `""`
         * so zero static pixels remain on screen.
         */
        fun displayOutputText(outputText: String, showPlaceholder: Boolean): String =
            if (outputText.isNotBlank()) outputText else if (showPlaceholder) "…" else ""

        /** Add or remove FLAG_NOT_TOUCHABLE while preserving all other window flags. */
        fun effectiveWindowFlags(baseFlags: Int, locked: Boolean): Int =
            if (locked) {
                baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                baseFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }

        /**
         * On Android 12+ (API 31+), touches pass through a TYPE_APPLICATION_OVERLAY
         * window with FLAG_NOT_TOUCHABLE only if LayoutParams.alpha <=
         * InputManager.getMaximumObscuringOpacityForTouch() (default 0.8f).
         */
        fun lockedWindowAlpha(sdkInt: Int, maxObscuringOpacity: Float): Float {
            if (sdkInt < Build.VERSION_CODES.S) return 1f
            return maxObscuringOpacity.coerceIn(MIN_PASSTHROUGH_ALPHA, 1f)
        }

        /**
         * Compensate the root background drawable opacity for reduced window alpha
         * in locked mode so the backdrop looks visually steady up to the OS ceiling.
         */
        fun compensatedBackgroundAlpha(userBackgroundAlpha: Float, windowAlpha: Float): Float {
            val clamped = userBackgroundAlpha.coerceIn(0f, MAX_BACKGROUND_ALPHA)
            return if (windowAlpha > 0.01f && windowAlpha < 1f) {
                (clamped / windowAlpha).coerceIn(0f, 1f)
            } else {
                clamped
            }
        }

        /**
         * Effective backdrop drawable alpha factoring in the idle auto-fade
         * factor (`1f` while active, `0f` when idle/hidden).
         */
        fun effectiveIdleBackdropAlpha(
            userBackgroundAlpha: Float,
            windowAlpha: Float,
            idleFactor: Float,
        ): Float {
            val scaled = userBackgroundAlpha.coerceIn(0f, MAX_BACKGROUND_ALPHA) *
                idleFactor.coerceIn(0f, 1f)
            return compensatedBackgroundAlpha(scaled, windowAlpha)
        }

        /**
         * When the user sets a fully or nearly transparent subtitle background,
         * give the floating closed-lock button a subtle dark pill behind it so
         * the white padlock stays visible over bright apps.
         */
        fun unlockBadgeBackdropAlpha(userBackgroundAlpha: Float): Float {
            val clamped = userBackgroundAlpha.coerceIn(0f, 1f)
            if (clamped >= UNLOCK_BACKDROP_THRESHOLD) return 0f
            return ((UNLOCK_BACKDROP_THRESHOLD - clamped) / UNLOCK_BACKDROP_THRESHOLD) *
                UNLOCK_BACKDROP_MAX_ALPHA
        }

        /**
         * Fallback physical screen anchor `[left, top, width, height]` for the lock
         * button derived from overlay layout params (used before layout / mid-rotation).
         */
        fun computeFallbackLockAnchor(
            overlayX: Int,
            overlayY: Int,
            overlayWidth: Int,
            screenWidth: Int,
            padH: Int,
            padV: Int,
            closeWidth: Int,
            buttonGap: Int,
            lockWidth: Int,
            rowHeight: Int,
            isRtl: Boolean,
        ): IntArray {
            val physicalRootLeft = if (isRtl) screenWidth - overlayX - overlayWidth else overlayX
            val lockLeft = if (isRtl) {
                physicalRootLeft + padH + closeWidth + buttonGap
            } else {
                physicalRootLeft + overlayWidth - padH - closeWidth - buttonGap - lockWidth
            }
            return intArrayOf(lockLeft, overlayY + padV, lockWidth, rowHeight)
        }

        /**
         * Center the touchable unlock window over the lock icon's anchor rectangle
         * and clamp within screen bounds.
         */
        fun computeUnlockWindowBounds(
            anchorLeft: Int,
            anchorTop: Int,
            anchorWidth: Int,
            anchorHeight: Int,
            unlockWidth: Int,
            unlockHeight: Int,
            screenWidth: Int,
            screenHeight: Int,
        ): UnlockWindowBounds {
            val centerX = anchorLeft + anchorWidth / 2
            val centerY = anchorTop + anchorHeight / 2
            val maxX = max(0, screenWidth - unlockWidth)
            val maxY = max(0, screenHeight - unlockHeight)
            val x = (centerX - unlockWidth / 2).coerceIn(0, maxX)
            val y = (centerY - unlockHeight / 2).coerceIn(0, maxY)
            return UnlockWindowBounds(x = x, y = y, width = unlockWidth, height = unlockHeight)
        }

        /**
         * Pure decision: given the current line count, the previous one, and the
         * current text length, decide how to scroll.
         *
         * - Lines grew → show the newest line.
         * - Lines shrank because the head was truncated (text is still long) → keep
         *   anchored at the bottom (ShowLastLine), NOT top. This is the fix for the
         *   ~7-minute "jumping up and down" bug: head truncation used to snap to top.
         * - Lines shrank to almost nothing → real reset (clear / mode switch) → top.
         * - No change → hold steady.
         */
        fun scrollAction(
            lineCount: Int,
            previousLineCount: Int,
            textLength: Int,
        ): ScrollAction {
            if (lineCount > previousLineCount) return ScrollAction.ShowLastLine
            if (lineCount == previousLineCount) return ScrollAction.HoldSteady
            // lineCount < previousLineCount: distinguish truncation from reset.
            return if (lineCount <= 1 && textLength < 32) {
                ScrollAction.ResetToTop
            } else {
                // Truncation dropped a few lines from the head but text is still
                // substantial — stay anchored to the newest content.
                ScrollAction.ShowLastLine
            }
        }
    }
}
