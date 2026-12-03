package com.livetranslate.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_settings")

class UserSettingsRepository(private val context: Context) {
    private object Keys {
        val endpoint = stringPreferencesKey("endpoint")
        val modelId = stringPreferencesKey("model_id")
        val testModelId = stringPreferencesKey("test_model_id")
        val targetLanguage = stringPreferencesKey("target_language")
        val fontSizeSp = floatPreferencesKey("font_size_sp")
        val backgroundAlpha = floatPreferencesKey("background_alpha")
        val bilingual = booleanPreferencesKey("bilingual")
        val playTranslatedAudio = booleanPreferencesKey("play_translated_audio")
        val translatedVolume = floatPreferencesKey("translated_volume")
        val overlayX = intPreferencesKey("overlay_x")
        val overlayY = intPreferencesKey("overlay_y")
        val overlayWidthDp = intPreferencesKey("overlay_width_dp")
        val overlayHeightDp = intPreferencesKey("overlay_height_dp")
        val overlayLandscapeX = intPreferencesKey("overlay_landscape_x")
        val overlayLandscapeY = intPreferencesKey("overlay_landscape_y")
        val overlayLandscapeWidthDp = intPreferencesKey("overlay_landscape_width_dp")
        val overlayLandscapeHeightDp = intPreferencesKey("overlay_landscape_height_dp")
        val audioSourceMode = stringPreferencesKey("audio_source_mode")
        val migratedGemini4Model = booleanPreferencesKey("migrated_gemini4_model")
    }

    val settings: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        prefs.toSettings()
    }

    suspend fun migrateDefaultModelIfNeeded() {
        context.dataStore.edit { prefs ->
            if (prefs[Keys.migratedGemini4Model] == true) return@edit
            val rawModel = prefs[Keys.modelId]?.trim()?.removePrefix("models/")
            if (rawModel.isNullOrEmpty() || rawModel == UserSettings.Defaults.LEGACY_MODEL_ID) {
                prefs[Keys.modelId] = UserSettings.Defaults.MODEL_ID
            }
            prefs[Keys.migratedGemini4Model] = true
        }
    }

    suspend fun update(transform: (UserSettings) -> UserSettings) {
        context.dataStore.edit { prefs ->
            val current = prefs.toSettings()
            val next = transform(current)
            prefs[Keys.endpoint] = next.endpoint
            prefs[Keys.modelId] = next.modelId
            prefs[Keys.testModelId] = next.testModelId.trim().ifBlank { UserSettings.Defaults.TEST_MODEL_ID }
            prefs[Keys.migratedGemini4Model] = true
            prefs[Keys.targetLanguage] = next.targetLanguageCode
            prefs[Keys.fontSizeSp] = next.fontSizeSp
            prefs[Keys.backgroundAlpha] = next.backgroundAlpha
            prefs[Keys.bilingual] = next.bilingual
            prefs[Keys.playTranslatedAudio] = next.playTranslatedAudio
            prefs[Keys.translatedVolume] = next.translatedVolume
            prefs[Keys.overlayX] = next.overlayX
            prefs[Keys.overlayY] = next.overlayY
            prefs[Keys.overlayWidthDp] = next.overlayWidthDp
            prefs[Keys.overlayHeightDp] = next.overlayHeightDp
            prefs[Keys.overlayLandscapeX] = next.overlayLandscapeX
            prefs[Keys.overlayLandscapeY] = next.overlayLandscapeY
            prefs[Keys.overlayLandscapeWidthDp] = next.overlayLandscapeWidthDp
            prefs[Keys.overlayLandscapeHeightDp] = next.overlayLandscapeHeightDp
            prefs[Keys.audioSourceMode] = next.audioSourceMode.name
        }
    }

    suspend fun resetSubtitleAppearance() {
        update {
            it.copy(
                fontSizeSp = UserSettings.Defaults.FONT_SIZE_SP,
                backgroundAlpha = UserSettings.Defaults.BACKGROUND_ALPHA,
                bilingual = UserSettings.Defaults.BILINGUAL,
                overlayX = UserSettings.Defaults.OVERLAY_X,
                overlayY = UserSettings.Defaults.OVERLAY_Y,
                overlayWidthDp = UserSettings.Defaults.OVERLAY_WIDTH_DP,
                overlayHeightDp = UserSettings.Defaults.OVERLAY_HEIGHT_DP,
                overlayLandscapeX = UserSettings.Defaults.OVERLAY_LANDSCAPE_X,
                overlayLandscapeY = UserSettings.Defaults.OVERLAY_LANDSCAPE_Y,
                overlayLandscapeWidthDp = UserSettings.Defaults.OVERLAY_LANDSCAPE_WIDTH_DP,
                overlayLandscapeHeightDp = UserSettings.Defaults.OVERLAY_LANDSCAPE_HEIGHT_DP,
            )
        }
    }

    private fun Preferences.toSettings(): UserSettings {
        val migrated = this[Keys.migratedGemini4Model] == true
        val storedModel = this[Keys.modelId]?.trim()
        val resolvedModel = when {
            storedModel.isNullOrEmpty() -> UserSettings.Defaults.MODEL_ID
            !migrated && storedModel.removePrefix("models/") == UserSettings.Defaults.LEGACY_MODEL_ID ->
                UserSettings.Defaults.MODEL_ID
            else -> storedModel
        }
        val storedTestModel = this[Keys.testModelId]?.trim()
        return UserSettings(
            endpoint = this[Keys.endpoint] ?: UserSettings.Defaults.ENDPOINT,
            modelId = resolvedModel,
            testModelId = if (storedTestModel.isNullOrEmpty()) {
                UserSettings.Defaults.TEST_MODEL_ID
            } else {
                storedTestModel
            },
            targetLanguageCode = SupportedLanguages.canonicalOrDefault(
                this[Keys.targetLanguage] ?: UserSettings.Defaults.TARGET_LANGUAGE,
            ),
            fontSizeSp = this[Keys.fontSizeSp] ?: UserSettings.Defaults.FONT_SIZE_SP,
            backgroundAlpha = this[Keys.backgroundAlpha] ?: UserSettings.Defaults.BACKGROUND_ALPHA,
            bilingual = this[Keys.bilingual] ?: UserSettings.Defaults.BILINGUAL,
            playTranslatedAudio = this[Keys.playTranslatedAudio]
                ?: UserSettings.Defaults.PLAY_TRANSLATED_AUDIO,
            translatedVolume = this[Keys.translatedVolume] ?: UserSettings.Defaults.TRANSLATED_VOLUME,
            overlayX = this[Keys.overlayX] ?: UserSettings.Defaults.OVERLAY_X,
            overlayY = this[Keys.overlayY] ?: UserSettings.Defaults.OVERLAY_Y,
            overlayWidthDp = this[Keys.overlayWidthDp] ?: UserSettings.Defaults.OVERLAY_WIDTH_DP,
            overlayHeightDp = this[Keys.overlayHeightDp] ?: UserSettings.Defaults.OVERLAY_HEIGHT_DP,
            overlayLandscapeX = this[Keys.overlayLandscapeX]
                ?: UserSettings.Defaults.OVERLAY_LANDSCAPE_X,
            overlayLandscapeY = this[Keys.overlayLandscapeY]
                ?: UserSettings.Defaults.OVERLAY_LANDSCAPE_Y,
            overlayLandscapeWidthDp = this[Keys.overlayLandscapeWidthDp]
                ?: UserSettings.Defaults.OVERLAY_LANDSCAPE_WIDTH_DP,
            overlayLandscapeHeightDp = this[Keys.overlayLandscapeHeightDp]
                ?: UserSettings.Defaults.OVERLAY_LANDSCAPE_HEIGHT_DP,
            audioSourceMode = AudioSourceMode.fromStorage(this[Keys.audioSourceMode]),
        )
    }
}
