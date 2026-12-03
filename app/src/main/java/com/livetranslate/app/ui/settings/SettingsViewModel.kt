package com.livetranslate.app.ui.settings

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.livetranslate.app.R
import com.livetranslate.app.data.ApiKeyEntry
import com.livetranslate.app.data.ApiKeyStore
import com.livetranslate.app.data.SupportedLanguages
import com.livetranslate.app.data.UserSettings
import com.livetranslate.app.data.UserSettingsRepository
import com.livetranslate.app.live.ApiKeyTester
import com.livetranslate.app.util.AppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

@Immutable
sealed interface KeyRowTestStatus {
    data object Idle : KeyRowTestStatus
    data object Testing : KeyRowTestStatus
    data class Success(val firstTokenLatencyMs: Long, val modelUsed: String) : KeyRowTestStatus
    data class Failure(val message: String) : KeyRowTestStatus
}

@Immutable
data class ApiKeyDraftRow(
    val id: Long,
    val name: TextFieldValue,
    val key: TextFieldValue,
    val status: KeyRowTestStatus = KeyRowTestStatus.Idle,
)

class SettingsViewModel(
    private val settingsRepository: UserSettingsRepository,
    private val apiKeyStore: ApiKeyStore,
) : ViewModel() {
    val settings: StateFlow<UserSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserSettings())

    private val nextRowId = AtomicLong(1L)

    private val _keyRows = MutableStateFlow<List<ApiKeyDraftRow>>(
        listOf(newDraftRow("", "")),
    )
    val keyRows: StateFlow<List<ApiKeyDraftRow>> = _keyRows.asStateFlow()

    private val _testResult = MutableStateFlow<String?>(null)
    val testResult: StateFlow<String?> = _testResult.asStateFlow()

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    private var debounceSettingsJob: Job? = null
    private var pendingSettingsTransform: ((UserSettings) -> UserSettings)? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = apiKeyStore.getEntries()
            val hydrated = if (saved.isEmpty()) {
                listOf(newDraftRow("", ""))
            } else {
                saved.map { newDraftRow(it.name, it.key) }
            }
            _keyRows.value = hydrated
        }
    }

    private fun newDraftRow(name: String, key: String): ApiKeyDraftRow = ApiKeyDraftRow(
        id = nextRowId.getAndIncrement(),
        name = TextFieldValue(name, TextRange(name.length)),
        key = TextFieldValue(key, TextRange(key.length)),
    )

    fun updateKeyName(rowId: Long, value: TextFieldValue) {
        _keyRows.value = _keyRows.value.map { row ->
            if (row.id == rowId) row.copy(name = value) else row
        }
    }

    fun updateKeyValue(rowId: Long, value: TextFieldValue) {
        _keyRows.value = _keyRows.value.map { row ->
            if (row.id == rowId) row.copy(key = value, status = KeyRowTestStatus.Idle) else row
        }
    }

    fun addApiKeyField() {
        val list = _keyRows.value
        if (list.size >= ApiKeyStore.MAX_KEYS) return
        _keyRows.value = list + newDraftRow("", "")
    }

    fun removeOrClearApiKeyField(rowId: Long) {
        val list = _keyRows.value
        val updated = if (list.size <= 1) {
            listOf(
                list.first().copy(
                    name = TextFieldValue(""),
                    key = TextFieldValue(""),
                    status = KeyRowTestStatus.Idle,
                ),
            )
        } else {
            list.filterNot { it.id == rowId }
        }
        _keyRows.value = updated
        val cleaned = buildCleanedEntries(updated)
        viewModelScope.launch(Dispatchers.IO) {
            apiKeyStore.setEntries(cleaned)
        }
    }

    fun currentCleanedEntries(): List<ApiKeyEntry> = buildCleanedEntries(_keyRows.value)

    fun exportBatchText(asJson: Boolean): String {
        val entries = currentCleanedEntries()
        if (entries.isEmpty()) return ""
        return if (asJson) {
            ApiKeyStore.formatBatchJson(entries)
        } else {
            ApiKeyStore.formatBatchLines(entries)
        }
    }

    fun importBatchKeys(raw: String, replaceAll: Boolean): Boolean {
        val incoming = ApiKeyStore.parseBatchInput(raw)
        if (incoming.isEmpty()) {
            _testResult.value = "❌ ${AppStrings.get(R.string.settings_batch_import_empty)}"
            return false
        }
        val merged = ApiKeyStore.mergeEntries(
            existing = currentCleanedEntries(),
            incoming = incoming,
            replaceAll = replaceAll,
        )
        viewModelScope.launch(Dispatchers.IO) {
            apiKeyStore.setEntries(merged)
        }
        _keyRows.value = if (merged.isEmpty()) {
            listOf(newDraftRow("", ""))
        } else {
            merged.map { newDraftRow(it.name, it.key) }
        }
        _testResult.value = "✅ ${AppStrings.get(R.string.settings_batch_import_ok, merged.size)}"
        return true
    }

    fun notifyMessage(msg: String) {
        _testResult.value = msg
    }

    private fun buildCleanedEntries(rows: List<ApiKeyDraftRow>): List<ApiKeyEntry> =
        ApiKeyStore.cleanEntries(
            rows.mapNotNull { row ->
                val k = row.key.text.trim()
                if (k.isEmpty()) null else ApiKeyEntry(name = row.name.text.trim(), key = k)
            },
        )

    fun saveApiKeys() {
        flushPendingSettingsNow()
        val rows = _keyRows.value
        val entries = buildCleanedEntries(rows)
        viewModelScope.launch(Dispatchers.IO) {
            apiKeyStore.setEntries(entries)
        }
        _keyRows.value = if (entries.isEmpty()) {
            listOf(newDraftRow("", ""))
        } else {
            entries.map { newDraftRow(it.name, it.key) }
        }
        _testResult.value = "✅ ${AppStrings.get(R.string.msg_key_saved)}"
    }

    fun update(transform: (UserSettings) -> UserSettings) {
        viewModelScope.launch { settingsRepository.update(transform) }
    }

    fun updateDebounced(delayMs: Long = 120L, transform: (UserSettings) -> UserSettings) {
        val prev = pendingSettingsTransform
        pendingSettingsTransform = if (prev == null) {
            transform
        } else {
            { s -> transform(prev(s)) }
        }
        debounceSettingsJob?.cancel()
        debounceSettingsJob = viewModelScope.launch {
            delay(delayMs)
            val combined = pendingSettingsTransform ?: return@launch
            pendingSettingsTransform = null
            settingsRepository.update(combined)
        }
    }

    fun flushPendingSettingsNow() {
        val combined = pendingSettingsTransform ?: return
        pendingSettingsTransform = null
        debounceSettingsJob?.cancel()
        debounceSettingsJob = null
        viewModelScope.launch {
            settingsRepository.update(combined)
        }
    }

    fun resetSubtitleAppearance() {
        debounceSettingsJob?.cancel()
        pendingSettingsTransform = null
        viewModelScope.launch {
            settingsRepository.resetSubtitleAppearance()
        }
    }

    fun testSingleKey(rowId: Long) {
        if (_testing.value) return
        viewModelScope.launch {
            flushPendingSettingsNow()
            val rows = _keyRows.value
            val index = rows.indexOfFirst { it.id == rowId }
            if (index < 0) return@launch
            val targetRow = rows[index]
            val trimmedKey = targetRow.key.text.trim()
            val label = targetRow.name.text.trim().ifEmpty {
                AppStrings.get(R.string.settings_api_key_n, index + 1)
            }

            if (trimmedKey.isEmpty()) {
                val msg = AppStrings.get(R.string.settings_test_key_empty_fail)
                setRowStatus(rowId, KeyRowTestStatus.Failure(msg))
                _testResult.value = "❌ $msg"
                return@launch
            }

            val validEntries = buildCleanedEntries(rows)
            if (validEntries.isNotEmpty()) {
                withContext(Dispatchers.IO) { apiKeyStore.setEntries(validEntries) }
            }

            if (trimmedKey.length < 16) {
                val shortMsg = AppStrings.get(R.string.settings_test_key_too_short, label)
                setRowStatus(rowId, KeyRowTestStatus.Failure(shortMsg.removePrefix("❌ ").trim()))
                _testResult.value = shortMsg
                return@launch
            }

            _testing.value = true
            setRowStatus(rowId, KeyRowTestStatus.Testing)
            _testResult.value = AppStrings.get(R.string.settings_test_running_one, label)

            val s = settings.value
            val endpoint = s.endpoint.trim().ifBlank { UserSettings.Defaults.ENDPOINT }
            val modelId = s.modelId.trim().ifBlank { UserSettings.Defaults.MODEL_ID }
            val testModelId = s.testModelId.trim().ifBlank { UserSettings.Defaults.TEST_MODEL_ID }
            val targetLang = SupportedLanguages.canonicalOrDefault(s.targetLanguageCode)

            val outcome = ApiKeyTester.testApiKey(
                endpoint = endpoint,
                apiKey = trimmedKey,
                testModelId = testModelId,
                fallbackLiveModelId = modelId,
                targetLanguageCode = targetLang,
            )

            outcome.fold(
                onSuccess = { ok ->
                    setRowStatus(
                        rowId,
                        KeyRowTestStatus.Success(ok.firstTokenLatencyMs, ok.modelUsed),
                    )
                    _testResult.value = AppStrings.get(
                        R.string.settings_test_key_ok,
                        label,
                        ok.firstTokenLatencyMs,
                        ok.modelUsed,
                    )
                },
                onFailure = { err ->
                    val errText = err.message.orEmpty().ifBlank { "Error" }
                    setRowStatus(rowId, KeyRowTestStatus.Failure(errText))
                    _testResult.value = AppStrings.get(
                        R.string.settings_test_key_fail,
                        label,
                        errText,
                    )
                },
            )
            _testing.value = false
        }
    }

    fun testConnection() {
        if (_testing.value) return
        viewModelScope.launch {
            flushPendingSettingsNow()
            val rawRows = _keyRows.value
            val entries = buildCleanedEntries(rawRows)
            if (entries.isEmpty()) {
                _testResult.value = "❌ ${AppStrings.get(R.string.settings_test_key_empty_fail)}"
                return@launch
            }

            _testing.value = true
            _testResult.value = AppStrings.get(R.string.settings_test_running)

            withContext(Dispatchers.IO) {
                apiKeyStore.setEntries(entries)
            }
            val normalizedRows = entries.map { newDraftRow(it.name, it.key) }
            _keyRows.value = normalizedRows

            val s = settings.value
            val endpoint = s.endpoint.trim().ifBlank { UserSettings.Defaults.ENDPOINT }
            val modelId = s.modelId.trim().ifBlank { UserSettings.Defaults.MODEL_ID }
            val testModelId = s.testModelId.trim().ifBlank { UserSettings.Defaults.TEST_MODEL_ID }
            val targetLang = SupportedLanguages.canonicalOrDefault(s.targetLanguageCode)

            val lines = mutableListOf<String>()
            val latencies = mutableListOf<Long>()
            var okCount = 0

            for ((i, row) in normalizedRows.withIndex()) {
                val n = i + 1
                val key = row.key.text.trim()
                val label = row.name.text.trim().ifEmpty {
                    AppStrings.get(R.string.settings_api_key_n, n)
                }
                setRowStatus(row.id, KeyRowTestStatus.Testing)
                _testResult.value = AppStrings.get(
                    R.string.settings_test_running_key,
                    label,
                    n,
                    normalizedRows.size,
                )

                if (key.length < 16) {
                    val msg = AppStrings.get(R.string.settings_test_key_too_short, label)
                    setRowStatus(row.id, KeyRowTestStatus.Failure(msg.removePrefix("❌ ").trim()))
                    lines += msg
                    continue
                }

                val result = ApiKeyTester.testApiKey(
                    endpoint = endpoint,
                    apiKey = key,
                    testModelId = testModelId,
                    fallbackLiveModelId = modelId,
                    targetLanguageCode = targetLang,
                )

                result.fold(
                    onSuccess = { ok ->
                        okCount++
                        latencies += ok.firstTokenLatencyMs
                        setRowStatus(
                            row.id,
                            KeyRowTestStatus.Success(ok.firstTokenLatencyMs, ok.modelUsed),
                        )
                        lines += AppStrings.get(
                            R.string.settings_test_key_ok,
                            label,
                            ok.firstTokenLatencyMs,
                            ok.modelUsed,
                        )
                    },
                    onFailure = { err ->
                        val errText = err.message.orEmpty().ifBlank { "Error" }
                        setRowStatus(row.id, KeyRowTestStatus.Failure(errText))
                        lines += AppStrings.get(R.string.settings_test_key_fail, label, errText)
                    },
                )
            }

            val avgLatency = if (latencies.isNotEmpty()) latencies.average().toLong() else 0L
            _testResult.value = buildString {
                append(lines.joinToString("\n"))
                append('\n')
                when {
                    okCount == normalizedRows.size && normalizedRows.size == 1 ->
                        append(AppStrings.get(R.string.settings_test_one_ok, avgLatency))
                    okCount == normalizedRows.size ->
                        append(AppStrings.get(R.string.settings_test_all_ok, normalizedRows.size, avgLatency))
                    okCount > 0 ->
                        append(AppStrings.get(R.string.settings_test_some_ok, okCount, normalizedRows.size))
                    else ->
                        append(AppStrings.get(R.string.settings_test_hint))
                }
            }
            _testing.value = false
        }
    }

    private fun setRowStatus(rowId: Long, status: KeyRowTestStatus) {
        _keyRows.value = _keyRows.value.map { row ->
            if (row.id == rowId) row.copy(status = status) else row
        }
    }
}

class SettingsViewModelFactory(
    private val settingsRepository: UserSettingsRepository,
    private val apiKeyStore: ApiKeyStore,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return SettingsViewModel(settingsRepository, apiKeyStore) as T
    }
}
