package com.livetranslate.app.overlay

import android.os.Build
import android.view.WindowManager
import com.livetranslate.app.data.UserSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure lock / click-through calculations in
 * [SubtitleOverlayController].
 */
class SubtitleOverlayControllerLockTest {

    @Test
    fun lockingAddsNotTouchableAndPreservesBaseFlags() {
        val base = SubtitleOverlayController.BASE_WINDOW_FLAGS
        val locked = SubtitleOverlayController.effectiveWindowFlags(base, locked = true)
        assertTrue((locked and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertEquals(base, locked and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv())
    }

    @Test
    fun unlockingClearsNotTouchableAndPreservesBaseFlags() {
        val base = SubtitleOverlayController.BASE_WINDOW_FLAGS
        val locked = SubtitleOverlayController.effectiveWindowFlags(base, locked = true)
        val unlocked = SubtitleOverlayController.effectiveWindowFlags(locked, locked = false)
        assertFalse((unlocked and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertEquals(base, unlocked)
    }

    @Test
    fun lockedWindowAlphaStaysOpaqueBeforeAndroid12() {
        assertEquals(
            1f,
            SubtitleOverlayController.lockedWindowAlpha(
                sdkInt = Build.VERSION_CODES.R,
                maxObscuringOpacity = 0.8f,
            ),
            1e-6f,
        )
    }

    @Test
    fun lockedWindowAlphaRespectsAndroid12ObscuringLimit() {
        assertEquals(
            0.8f,
            SubtitleOverlayController.lockedWindowAlpha(
                sdkInt = Build.VERSION_CODES.S,
                maxObscuringOpacity = 0.8f,
            ),
            1e-6f,
        )
        assertEquals(
            0.7f,
            SubtitleOverlayController.lockedWindowAlpha(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                maxObscuringOpacity = 0.7f,
            ),
            1e-6f,
        )
        assertEquals(
            0.05f,
            SubtitleOverlayController.lockedWindowAlpha(
                sdkInt = Build.VERSION_CODES.S,
                maxObscuringOpacity = 0f,
            ),
            1e-6f,
        )
        assertEquals(
            1f,
            SubtitleOverlayController.lockedWindowAlpha(
                sdkInt = Build.VERSION_CODES.S,
                maxObscuringOpacity = 1.5f,
            ),
            1e-6f,
        )
    }

    @Test
    fun compensatedBackgroundAlphaMatchesVisualOpacityUpToCeiling() {
        // 0.65 / 0.80 = 0.8125 → effective 0.8125 * 0.80 = 0.65 (no visual jump).
        assertEquals(
            0.8125f,
            SubtitleOverlayController.compensatedBackgroundAlpha(
                userBackgroundAlpha = 0.65f,
                windowAlpha = 0.8f,
            ),
            1e-4f,
        )
        // High user opacity saturates cleanly at drawable alpha 1.0 (effective = windowAlpha).
        assertEquals(
            1f,
            SubtitleOverlayController.compensatedBackgroundAlpha(
                userBackgroundAlpha = 0.95f,
                windowAlpha = 0.8f,
            ),
            1e-6f,
        )
        // Fully transparent stays fully transparent.
        assertEquals(
            0f,
            SubtitleOverlayController.compensatedBackgroundAlpha(
                userBackgroundAlpha = 0f,
                windowAlpha = 0.8f,
            ),
            1e-6f,
        )
        // Unlocked (windowAlpha == 1) leaves user alpha untouched.
        assertEquals(
            0.65f,
            SubtitleOverlayController.compensatedBackgroundAlpha(
                userBackgroundAlpha = 0.65f,
                windowAlpha = 1f,
            ),
            1e-6f,
        )
    }

    @Test
    fun idleBackdropAlphaFadesToTransparentWhenIdle() {
        assertEquals(
            0.65f,
            SubtitleOverlayController.effectiveIdleBackdropAlpha(
                userBackgroundAlpha = 0.65f,
                windowAlpha = 1f,
                idleFactor = 1f,
            ),
            1e-6f,
        )
        assertEquals(
            0f,
            SubtitleOverlayController.effectiveIdleBackdropAlpha(
                userBackgroundAlpha = 0.65f,
                windowAlpha = 1f,
                idleFactor = 0f,
            ),
            1e-6f,
        )
        assertEquals(
            0f,
            SubtitleOverlayController.effectiveIdleBackdropAlpha(
                userBackgroundAlpha = 0.85f,
                windowAlpha = 0.8f,
                idleFactor = 0f,
            ),
            1e-6f,
        )
    }

    @Test
    fun unlockBadgeBackdropOnlyAppearsForNearlyTransparentOverlay() {
        assertEquals(0f, SubtitleOverlayController.unlockBadgeBackdropAlpha(0.65f), 1e-6f)
        assertEquals(0f, SubtitleOverlayController.unlockBadgeBackdropAlpha(0.25f), 1e-6f)
        assertTrue(SubtitleOverlayController.unlockBadgeBackdropAlpha(0.10f) > 0f)
        assertTrue(
            SubtitleOverlayController.unlockBadgeBackdropAlpha(0f) >
                SubtitleOverlayController.unlockBadgeBackdropAlpha(0.10f),
        )
    }

    @Test
    fun fallbackAnchorPlacesLockLeftOfCloseInLtrAndMirrorsInRtl() {
        // LTR: root spans [100, 500], padH=20, closeW=50, gap=4, lockW=50
        // close is [430, 480], lock is [376, 426], top is 200 + 12 = 212
        val ltr = SubtitleOverlayController.computeFallbackLockAnchor(
            overlayX = 100,
            overlayY = 200,
            overlayWidth = 400,
            screenWidth = 1080,
            padH = 20,
            padV = 12,
            closeWidth = 50,
            buttonGap = 4,
            lockWidth = 50,
            rowHeight = 44,
            isRtl = false,
        )
        assertArrayEquals(intArrayOf(376, 212, 50, 44), ltr)

        // RTL: Gravity.START is RIGHT, so overlayX=100 from right means physical root left = 1080-100-400 = 580.
        // close (Gravity.END = physical left) is [600, 650], lock is [654, 704].
        val rtl = SubtitleOverlayController.computeFallbackLockAnchor(
            overlayX = 100,
            overlayY = 200,
            overlayWidth = 400,
            screenWidth = 1080,
            padH = 20,
            padV = 12,
            closeWidth = 50,
            buttonGap = 4,
            lockWidth = 50,
            rowHeight = 44,
            isRtl = true,
        )
        assertArrayEquals(intArrayOf(654, 212, 50, 44), rtl)
    }

    @Test
    fun unlockBoundsCenterOnAnchorAndClampWithinScreen() {
        val centered = SubtitleOverlayController.computeUnlockWindowBounds(
            anchorLeft = 376,
            anchorTop = 212,
            anchorWidth = 50,
            anchorHeight = 44,
            unlockWidth = 64,
            unlockHeight = 52,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        // centerX = 401 -> x = 401 - 32 = 369; centerY = 234 -> y = 234 - 26 = 208
        assertEquals(SubtitleOverlayController.UnlockWindowBounds(369, 208, 64, 52), centered)

        // Near top-left corner clamps to >= 0
        val topLeft = SubtitleOverlayController.computeUnlockWindowBounds(
            anchorLeft = 0,
            anchorTop = 0,
            anchorWidth = 20,
            anchorHeight = 20,
            unlockWidth = 64,
            unlockHeight = 52,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(SubtitleOverlayController.UnlockWindowBounds(0, 0, 64, 52), topLeft)

        // Past bottom-right corner clamps within screen
        val bottomRight = SubtitleOverlayController.computeUnlockWindowBounds(
            anchorLeft = 1070,
            anchorTop = 2390,
            anchorWidth = 20,
            anchorHeight = 20,
            unlockWidth = 64,
            unlockHeight = 52,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(SubtitleOverlayController.UnlockWindowBounds(1016, 2348, 64, 52), bottomRight)
    }

    @Test
    fun idleDividerAndPlaceholderDisappearCompletelyWhenIdle() {
        assertEquals(0, SubtitleOverlayController.idleDividerAlpha(0f))
        assertEquals(70, SubtitleOverlayController.idleDividerAlpha(1f))
        assertEquals("…", SubtitleOverlayController.displayOutputText("", showPlaceholder = true))
        assertEquals("", SubtitleOverlayController.displayOutputText("", showPlaceholder = false))
        assertEquals("你好", SubtitleOverlayController.displayOutputText("你好", showPlaceholder = false))
    }

    @Test
    fun orientationGeometryAdaptsBetweenPortraitAndLandscapeIndependently() {
        val defaults = UserSettings()
        assertFalse(SubtitleOverlayController.isLandscapeMetrics(1080, 2400))
        assertTrue(SubtitleOverlayController.isLandscapeMetrics(2400, 1080))

        // Default portrait: 360dp*2.5 = 900px centered in 1080px -> x = 90
        val portrait = SubtitleOverlayController.resolveOrientationGeometry(
            settings = defaults,
            isLandscape = false,
            screenW = 1080,
            screenH = 2400,
            density = 2.5f,
        )
        assertEquals(900, portrait.widthPx)
        assertEquals(300, portrait.heightPx)
        assertEquals(90, portrait.x)

        // Rotate centered portrait -> unconfigured landscape (2400x1080):
        // 520dp*2.5 = 1300px centered in 2400px -> x = 550, y stays in lower subtitle zone.
        val rotatedLandscape = SubtitleOverlayController.resolveOrientationGeometry(
            settings = defaults,
            isLandscape = true,
            screenW = 2400,
            screenH = 1080,
            density = 2.5f,
            prevScreenW = 1080,
            prevScreenH = 2400,
            prevX = portrait.x,
            prevY = portrait.y,
            prevW = portrait.widthPx,
            prevH = portrait.heightPx,
        )
        assertEquals(1300, rotatedLandscape.widthPx)
        assertEquals(260, rotatedLandscape.heightPx)
        assertEquals(550, rotatedLandscape.x)
        assertTrue(rotatedLandscape.y in 550..(1080 - rotatedLandscape.heightPx))

        // Saved portrait and landscape coordinates stay independent.
        val customized = defaults.copy(
            overlayX = 40,
            overlayY = 300,
            overlayWidthDp = 320,
            overlayHeightDp = 110,
            overlayLandscapeX = 420,
            overlayLandscapeY = 680,
            overlayLandscapeWidthDp = 560,
            overlayLandscapeHeightDp = 100,
        )
        val customPortrait = SubtitleOverlayController.resolveOrientationGeometry(
            settings = customized,
            isLandscape = false,
            screenW = 1080,
            screenH = 2400,
            density = 2.5f,
        )
        val customLandscape = SubtitleOverlayController.resolveOrientationGeometry(
            settings = customized,
            isLandscape = true,
            screenW = 2400,
            screenH = 1080,
            density = 2.5f,
        )
        assertEquals(40, customPortrait.x)
        assertEquals(300, customPortrait.y)
        assertEquals(420, customLandscape.x)
        assertEquals(680, customLandscape.y)
    }
}
