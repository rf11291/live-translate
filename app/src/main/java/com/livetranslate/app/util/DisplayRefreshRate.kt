package com.livetranslate.app.util

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display

/**
 * Unlocks the highest supported display refresh rate (90Hz / 120Hz / 144Hz / 165Hz+)
 * instead of letting OEM frame-rate governors throttle the app to 60Hz.
 */
object DisplayRefreshRate {
    data class ModeSpec(
        val modeId: Int,
        val width: Int,
        val height: Int,
        val refreshRate: Float,
    )

    /**
     * Picks the highest refresh-rate display mode matching the active physical
     * resolution (falling back to the overall fastest mode if none match).
     */
    internal fun pickHighestRefreshMode(
        modes: List<ModeSpec>,
        activeWidth: Int,
        activeHeight: Int,
    ): ModeSpec? {
        if (modes.isEmpty()) return null
        val sameResolution = modes.filter {
            it.width == activeWidth && it.height == activeHeight
        }
        val pool = sameResolution.ifEmpty { modes }
        return pool.maxByOrNull { it.refreshRate }
    }

    fun applyMaxRefreshRate(activity: Activity) {
        runCatching {
            val window = activity.window ?: return
            if (Build.VERSION.SDK_INT >= 35) {
                window.frameRateBoostOnTouchEnabled = true
            }
            @Suppress("DEPRECATION")
            val display: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display ?: activity.windowManager.defaultDisplay
            } else {
                activity.windowManager.defaultDisplay
            } ?: return

            val active = display.mode
            val specs = display.supportedModes.map {
                ModeSpec(
                    modeId = it.modeId,
                    width = it.physicalWidth,
                    height = it.physicalHeight,
                    refreshRate = it.refreshRate,
                )
            }
            val best = pickHighestRefreshMode(
                modes = specs,
                activeWidth = active.physicalWidth,
                activeHeight = active.physicalHeight,
            ) ?: return

            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != best.modeId ||
                attrs.preferredRefreshRate != best.refreshRate
            ) {
                attrs.preferredDisplayModeId = best.modeId
                attrs.preferredRefreshRate = best.refreshRate
                window.attributes = attrs
            }
        }
    }

    fun registerDisplayChangeObserver(activity: Activity): DisplayManager.DisplayListener? {
        val dm = activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            ?: return null
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    applyMaxRefreshRate(activity)
                }
            }
        }
        runCatching {
            dm.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        }
        return listener
    }

    fun unregisterDisplayChangeObserver(
        context: Context,
        listener: DisplayManager.DisplayListener?,
    ) {
        if (listener == null) return
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        runCatching { dm.unregisterDisplayListener(listener) }
    }
}
