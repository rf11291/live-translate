package com.livetranslate.app.data

/**
 * All user-facing settings that are safe to put in DataStore (not the API key).
 *
 * Live Translate has no source-language field; only [targetLanguageCode] is sent.
 */
data class UserSettings(
    val endpoint: String = Defaults.ENDPOINT,
    val modelId: String = Defaults.MODEL_ID,
    val testModelId: String = Defaults.TEST_MODEL_ID,
    val targetLanguageCode: String = Defaults.TARGET_LANGUAGE,
    val fontSizeSp: Float = Defaults.FONT_SIZE_SP,
    val backgroundAlpha: Float = Defaults.BACKGROUND_ALPHA,
    val bilingual: Boolean = Defaults.BILINGUAL,
    val playTranslatedAudio: Boolean = Defaults.PLAY_TRANSLATED_AUDIO,
    val translatedVolume: Float = Defaults.TRANSLATED_VOLUME,
    val overlayX: Int = Defaults.OVERLAY_X,
    val overlayY: Int = Defaults.OVERLAY_Y,
    val overlayWidthDp: Int = Defaults.OVERLAY_WIDTH_DP,
    val overlayHeightDp: Int = Defaults.OVERLAY_HEIGHT_DP,
    val overlayLandscapeX: Int = Defaults.OVERLAY_LANDSCAPE_X,
    val overlayLandscapeY: Int = Defaults.OVERLAY_LANDSCAPE_Y,
    val overlayLandscapeWidthDp: Int = Defaults.OVERLAY_LANDSCAPE_WIDTH_DP,
    val overlayLandscapeHeightDp: Int = Defaults.OVERLAY_LANDSCAPE_HEIGHT_DP,
    val audioSourceMode: AudioSourceMode = Defaults.AUDIO_SOURCE,
) {
    object Defaults {
        const val ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val MODEL_ID = "gemini-4-live-translate"
        const val LEGACY_MODEL_ID = "gemini-3.5-live-translate-preview"
        val PRESET_MODELS = listOf(
            MODEL_ID,
            LEGACY_MODEL_ID,
        )
        /**
         * Highest free-tier text generation allowance in AI Studio (15 RPM / 250K TPM / 500 RPD),
         * fast TTFT, and resilient against cold-start 503s.
         */
        const val TEST_MODEL_ID = "gemini-3.5-flash-lite"
        val PRESET_TEST_MODELS = listOf(
            TEST_MODEL_ID,
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
        )
        const val TARGET_LANGUAGE = "zh-Hans"
        const val FONT_SIZE_SP = 18f
        const val BACKGROUND_ALPHA = 0.65f
        const val BILINGUAL = false
        const val PLAY_TRANSLATED_AUDIO = false
        const val TRANSLATED_VOLUME = 0.8f
        const val OVERLAY_X = -1
        const val OVERLAY_Y = -1
        const val OVERLAY_WIDTH_DP = 360
        const val OVERLAY_HEIGHT_DP = 120
        const val OVERLAY_LANDSCAPE_X = -1
        const val OVERLAY_LANDSCAPE_Y = -1
        const val OVERLAY_LANDSCAPE_WIDTH_DP = 520
        const val OVERLAY_LANDSCAPE_HEIGHT_DP = 104
        val AUDIO_SOURCE: AudioSourceMode = AudioSourceMode.MEDIA
    }
}
