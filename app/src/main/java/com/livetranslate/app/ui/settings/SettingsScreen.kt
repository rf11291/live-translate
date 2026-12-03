package com.livetranslate.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.livetranslate.app.BuildConfig
import com.livetranslate.app.R
import com.livetranslate.app.data.ApiKeyStore
import com.livetranslate.app.data.UserSettings
import com.livetranslate.app.ui.components.PageTitle
import com.livetranslate.app.ui.components.SectionCard
import com.livetranslate.app.ui.components.SettingSwitchRow
import com.livetranslate.app.ui.theme.Booth
import kotlin.math.abs
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel,
    onOpenOverlayPermission: () -> Unit,
) {
    DisposableEffect(viewModel) {
        onDispose { viewModel.flushPendingSettingsNow() }
    }

    val scheme = MiuixTheme.colorScheme
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = scheme.onSurface,
        unfocusedTextColor = scheme.onSurface,
        disabledTextColor = scheme.disabledOnSurface,
        focusedBorderColor = Booth.Accent,
        unfocusedBorderColor = scheme.outline.copy(alpha = 0.42f),
        focusedLabelColor = Booth.Accent,
        unfocusedLabelColor = scheme.onSurfaceVariantSummary,
        cursorColor = Booth.Accent,
        focusedContainerColor = scheme.surface,
        unfocusedContainerColor = scheme.surface,
        focusedPlaceholderColor = scheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
        unfocusedPlaceholderColor = scheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            PageTitle(
                title = stringResource(R.string.settings_title),
                subtitle = stringResource(R.string.settings_subtitle),
            )
        }

        item(key = "api_title") {
            SmallTitle(
                text = stringResource(R.string.settings_api),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        item(key = "api_card") {
            ApiConnectionCard(
                viewModel = viewModel,
                fieldColors = fieldColors,
            )
        }

        item(key = "appearance_title") {
            SmallTitle(
                text = stringResource(R.string.settings_appearance),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        item(key = "appearance_card") {
            AppearanceCard(viewModel = viewModel)
        }

        item(key = "voice_title") {
            SmallTitle(
                text = stringResource(R.string.settings_voice),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        item(key = "voice_card") {
            VoiceCard(viewModel = viewModel)
        }

        item(key = "permissions_title") {
            SmallTitle(
                text = stringResource(R.string.settings_permissions),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        item(key = "permissions_card") {
            PermissionsCard(onOpenOverlayPermission = onOpenOverlayPermission)
        }

        item(key = "about_title") {
            SmallTitle(
                text = stringResource(R.string.settings_about),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        item(key = "about_card") {
            AboutCard()
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(28.dp))
        }
    }
}

private data class PendingDeleteTarget(
    val rowId: Long,
    val label: String,
    val isClearOnly: Boolean,
)

@Composable
private fun ApiConnectionCard(
    viewModel: SettingsViewModel,
    fieldColors: TextFieldColors,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val keyRows by viewModel.keyRows.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()

    var endpointField by remember {
        mutableStateOf(TextFieldValue(settings.endpoint, TextRange(settings.endpoint.length)))
    }
    var modelField by remember {
        mutableStateOf(TextFieldValue(settings.modelId, TextRange(settings.modelId.length)))
    }
    var testModelField by remember {
        mutableStateOf(TextFieldValue(settings.testModelId, TextRange(settings.testModelId.length)))
    }
    var revealAllKeys by remember { mutableStateOf(false) }

    var pendingDelete by remember { mutableStateOf<PendingDeleteTarget?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var pendingReplaceRaw by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(settings.endpoint) {
        if (settings.endpoint.isNotBlank() && endpointField.text.trim() != settings.endpoint) {
            endpointField = TextFieldValue(settings.endpoint, TextRange(settings.endpoint.length))
        }
    }
    LaunchedEffect(settings.modelId) {
        if (settings.modelId.isNotBlank() && modelField.text.trim() != settings.modelId) {
            modelField = TextFieldValue(settings.modelId, TextRange(settings.modelId.length))
        }
    }
    LaunchedEffect(settings.testModelId) {
        if (settings.testModelId.isNotBlank() && testModelField.text.trim() != settings.testModelId) {
            testModelField = TextFieldValue(settings.testModelId, TextRange(settings.testModelId.length))
        }
    }

    val filledCount = keyRows.count { it.key.text.isNotBlank() }

    SectionCard {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_api_desc),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            OutlinedTextField(
                value = endpointField,
                onValueChange = { v ->
                    endpointField = v
                    viewModel.updateDebounced(200L) { it.copy(endpoint = v.text.trim()) }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { androidx.compose.material3.Text(stringResource(R.string.settings_endpoint)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
            )

            // ---- Live Translate Model ID + Gemini 4 / 3.5 quick preset chips ----
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = modelField,
                    onValueChange = { v ->
                        modelField = v
                        viewModel.updateDebounced(200L) { it.copy(modelId = v.text.trim()) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { androidx.compose.material3.Text(stringResource(R.string.settings_model_id)) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModelPresetChip(
                        label = stringResource(R.string.settings_model_gemini4_badge),
                        selected = modelField.text.trim().removePrefix("models/") ==
                            UserSettings.Defaults.MODEL_ID,
                        onClick = {
                            val next = UserSettings.Defaults.MODEL_ID
                            modelField = TextFieldValue(next, TextRange(next.length))
                            viewModel.update { it.copy(modelId = next) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    ModelPresetChip(
                        label = stringResource(R.string.settings_model_gemini35_badge),
                        selected = modelField.text.trim().removePrefix("models/") ==
                            UserSettings.Defaults.LEGACY_MODEL_ID,
                        onClick = {
                            val next = UserSettings.Defaults.LEGACY_MODEL_ID
                            modelField = TextFieldValue(next, TextRange(next.length))
                            viewModel.update { it.copy(modelId = next) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // ---- Custom Test Model ID + presets (default gemini-3.5-flash-lite) ----
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = testModelField,
                    onValueChange = { v ->
                        testModelField = v
                        viewModel.updateDebounced(200L) { it.copy(testModelId = v.text.trim()) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { androidx.compose.material3.Text(stringResource(R.string.settings_test_model_id)) },
                    placeholder = { androidx.compose.material3.Text(UserSettings.Defaults.TEST_MODEL_ID) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                )

                val currentTestNorm = testModelField.text.trim().removePrefix("models/")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModelPresetChip(
                        label = stringResource(R.string.settings_test_model_flash_lite_badge),
                        selected = currentTestNorm == UserSettings.Defaults.TEST_MODEL_ID ||
                            currentTestNorm.isEmpty(),
                        onClick = {
                            val next = UserSettings.Defaults.TEST_MODEL_ID
                            testModelField = TextFieldValue(next, TextRange(next.length))
                            viewModel.update { it.copy(testModelId = next) }
                        },
                        modifier = Modifier.weight(1.35f),
                    )
                    ModelPresetChip(
                        label = stringResource(R.string.settings_test_model_hydrogen_badge),
                        selected = currentTestNorm == "gemini-4-hydrogen",
                        onClick = {
                            val next = "gemini-4-hydrogen"
                            testModelField = TextFieldValue(next, TextRange(next.length))
                            viewModel.update { it.copy(testModelId = next) }
                        },
                        modifier = Modifier.weight(0.85f),
                    )
                    ModelPresetChip(
                        label = stringResource(R.string.settings_test_model_38_flash_badge),
                        selected = currentTestNorm == "gemini-3.8-flash",
                        onClick = {
                            val next = "gemini-3.8-flash"
                            testModelField = TextFieldValue(next, TextRange(next.length))
                            viewModel.update { it.copy(testModelId = next) }
                        },
                        modifier = Modifier.weight(0.8f),
                    )
                }
            }

            // ---- Named API Keys Form Header + Batch Import / Export ----
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.settings_api_keys_section_title,
                        keyRows.size,
                        ApiKeyStore.MAX_KEYS,
                    ),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ActionPill(
                        icon = Icons.Outlined.FileDownload,
                        label = stringResource(R.string.settings_batch_import),
                        enabled = !testing,
                        onClick = { showImportDialog = true },
                    )
                    ActionPill(
                        icon = Icons.Outlined.FileUpload,
                        label = stringResource(R.string.settings_batch_export),
                        enabled = !testing,
                        onClick = {
                            if (viewModel.currentCleanedEntries().isEmpty()) {
                                viewModel.notifyMessage(
                                    "❌ ${context.getString(R.string.settings_batch_export_empty)}",
                                )
                            } else {
                                showExportDialog = true
                            }
                        },
                    )
                    ActionPill(
                        icon = if (revealAllKeys) {
                            Icons.Outlined.VisibilityOff
                        } else {
                            Icons.Outlined.Visibility
                        },
                        label = stringResource(
                            if (revealAllKeys) R.string.settings_hide else R.string.settings_show,
                        ),
                        enabled = true,
                        onClick = { revealAllKeys = !revealAllKeys },
                    )
                }
            }

            Text(
                text = stringResource(R.string.settings_api_keys_hint, ApiKeyStore.MAX_KEYS),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            // ---- Individual Name + Key Cards ----
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                keyRows.forEachIndexed { index, row ->
                    key(row.id) {
                        val rowLabel = row.name.text.trim().ifEmpty {
                            stringResource(R.string.settings_api_key_n, index + 1)
                        }
                        ApiKeyItemCard(
                            index = index,
                            totalRows = keyRows.size,
                            row = row,
                            revealKey = revealAllKeys,
                            globalTesting = testing,
                            fieldColors = fieldColors,
                            onNameChange = { viewModel.updateKeyName(row.id, it) },
                            onKeyChange = { viewModel.updateKeyValue(row.id, it) },
                            onTestSingle = { viewModel.testSingleKey(row.id) },
                            onRequestDelete = {
                                pendingDelete = PendingDeleteTarget(
                                    rowId = row.id,
                                    label = rowLabel,
                                    isClearOnly = keyRows.size <= 1,
                                )
                            },
                        )
                    }
                }
            }

            if (keyRows.size < ApiKeyStore.MAX_KEYS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .border(
                            width = 1.dp,
                            color = Booth.Accent.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable { viewModel.addApiKeyField() }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        tint = Booth.Accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.settings_add_key),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Booth.Accent,
                    )
                }
            }

            Button(
                onClick = viewModel::testConnection,
                enabled = !testing,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(
                    text = stringResource(
                        when {
                            testing -> R.string.settings_testing
                            filledCount <= 1 -> R.string.settings_save_and_test_single
                            else -> R.string.settings_save_and_test
                        },
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
            }

            TextButton(
                text = stringResource(R.string.settings_save_key_only),
                onClick = viewModel::saveApiKeys,
                modifier = Modifier.fillMaxWidth(),
            )

            if (!testResult.isNullOrBlank()) {
                val resultText = testResult.orEmpty()
                val hasOk = resultText.contains("✅")
                val hasFail = resultText.contains("❌")
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = resultText,
                        fontSize = 13.sp,
                        color = when {
                            hasOk && !hasFail -> Booth.Success
                            hasFail && !hasOk -> Booth.Danger
                            else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                        },
                    )
                }
            }
        }
    }

    // ---- Delete / Clear Secondary Confirmation Dialog ----
    pendingDelete?.let { target ->
        val scheme = MiuixTheme.colorScheme
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surfaceContainer,
            title = {
                androidx.compose.material3.Text(
                    text = stringResource(
                        if (target.isClearOnly) {
                            R.string.settings_clear_confirm_title
                        } else {
                            R.string.settings_delete_confirm_title
                        },
                    ),
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
            },
            text = {
                androidx.compose.material3.Text(
                    text = stringResource(
                        if (target.isClearOnly) {
                            R.string.settings_clear_confirm_body
                        } else {
                            R.string.settings_delete_confirm_body
                        },
                        target.label,
                    ),
                    color = scheme.onSurfaceVariantSummary,
                )
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingDelete = null }) {
                    androidx.compose.material3.Text(
                        text = stringResource(R.string.settings_confirm_cancel),
                        color = scheme.onSurfaceVariantSummary,
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val id = target.rowId
                        pendingDelete = null
                        viewModel.removeOrClearApiKeyField(id)
                    },
                ) {
                    androidx.compose.material3.Text(
                        text = stringResource(
                            if (target.isClearOnly) {
                                R.string.settings_clear_key
                            } else {
                                R.string.settings_confirm_delete
                            },
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = Booth.Danger,
                    )
                }
            },
        )
    }

    // ---- Batch Import Dialog ----
    if (showImportDialog) {
        BatchImportDialog(
            fieldColors = fieldColors,
            existingCount = viewModel.currentCleanedEntries().size,
            onDismiss = { showImportDialog = false },
            onAppend = { raw ->
                if (viewModel.importBatchKeys(raw, replaceAll = false)) {
                    showImportDialog = false
                }
            },
            onRequestReplace = { raw ->
                if (viewModel.currentCleanedEntries().isEmpty()) {
                    if (viewModel.importBatchKeys(raw, replaceAll = true)) {
                        showImportDialog = false
                    }
                } else {
                    pendingReplaceRaw = raw
                }
            },
        )
    }

    // ---- Secondary Confirmation for Replace-All Import ----
    pendingReplaceRaw?.let { rawToReplace ->
        val incomingCount = remember(rawToReplace) { ApiKeyStore.parseBatchInput(rawToReplace).size }
        val existingCount = viewModel.currentCleanedEntries().size
        val scheme = MiuixTheme.colorScheme
        AlertDialog(
            onDismissRequest = { pendingReplaceRaw = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surfaceContainer,
            title = {
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_batch_replace_confirm_title),
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
            },
            text = {
                androidx.compose.material3.Text(
                    text = stringResource(
                        R.string.settings_batch_replace_confirm_body,
                        existingCount,
                        incomingCount,
                    ),
                    color = scheme.onSurfaceVariantSummary,
                )
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingReplaceRaw = null }) {
                    androidx.compose.material3.Text(
                        text = stringResource(R.string.settings_confirm_cancel),
                        color = scheme.onSurfaceVariantSummary,
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val payload = rawToReplace
                        pendingReplaceRaw = null
                        if (viewModel.importBatchKeys(payload, replaceAll = true)) {
                            showImportDialog = false
                        }
                    },
                ) {
                    androidx.compose.material3.Text(
                        text = stringResource(R.string.settings_batch_confirm_replace),
                        fontWeight = FontWeight.SemiBold,
                        color = Booth.Danger,
                    )
                }
            },
        )
    }

    // ---- Batch Export Dialog ----
    if (showExportDialog) {
        BatchExportDialog(
            viewModel = viewModel,
            fieldColors = fieldColors,
            onDismiss = { showExportDialog = false },
        )
    }
}

@Composable
private fun ActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Booth.Accent.copy(alpha = if (enabled) 0.12f else 0.05f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) Booth.Accent else scheme.disabledOnSurface,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) Booth.Accent else scheme.disabledOnSurface,
        )
    }
}

@Composable
private fun BatchImportDialog(
    fieldColors: TextFieldColors,
    existingCount: Int,
    onDismiss: () -> Unit,
    onAppend: (String) -> Unit,
    onRequestReplace: (String) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    var rawText by remember { mutableStateOf(TextFieldValue("")) }
    val parsedCount = remember(rawText.text) { ApiKeyStore.parseBatchInput(rawText.text).size }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surfaceContainer,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_batch_import_title),
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = scheme.onSurface,
                )
                ActionPill(
                    icon = Icons.Outlined.ContentPaste,
                    label = stringResource(R.string.settings_batch_paste),
                    enabled = true,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clipText = cm?.primaryClip
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                            .orEmpty()
                        if (clipText.isNotEmpty()) {
                            rawText = TextFieldValue(clipText, TextRange(clipText.length))
                        }
                    },
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_batch_import_hint),
                    fontSize = 12.sp,
                    color = scheme.onSurfaceVariantSummary,
                )
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        androidx.compose.material3.Text(
                            stringResource(R.string.settings_batch_import_placeholder),
                        )
                    },
                    minLines = 5,
                    maxLines = 8,
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                )
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_batch_import_parsed_count, parsedCount),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (parsedCount > 0) Booth.Success else scheme.onSurfaceVariantSummary,
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                androidx.compose.material3.TextButton(onClick = onDismiss) {
                    androidx.compose.material3.Text(
                        text = stringResource(R.string.settings_confirm_cancel),
                        color = scheme.onSurfaceVariantSummary,
                    )
                }
                if (existingCount > 0) {
                    androidx.compose.material3.TextButton(
                        enabled = parsedCount > 0,
                        onClick = { onRequestReplace(rawText.text) },
                    ) {
                        androidx.compose.material3.Text(
                            text = stringResource(R.string.settings_batch_import_replace),
                            color = if (parsedCount > 0) Booth.Danger else scheme.disabledOnSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                enabled = parsedCount > 0,
                onClick = { onAppend(rawText.text) },
            ) {
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_batch_import_append),
                    fontWeight = FontWeight.SemiBold,
                    color = if (parsedCount > 0) Booth.Accent else scheme.disabledOnSurface,
                )
            }
        },
    )
}

@Composable
private fun BatchExportDialog(
    viewModel: SettingsViewModel,
    fieldColors: TextFieldColors,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    var asJson by remember { mutableStateOf(false) }
    val exported = remember(asJson) { viewModel.exportBatchText(asJson) }
    val count = remember { viewModel.currentCleanedEntries().size }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surfaceContainer,
        title = {
            androidx.compose.material3.Text(
                text = stringResource(R.string.settings_batch_export_title),
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = scheme.onSurface,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ModelPresetChip(
                        label = stringResource(R.string.settings_batch_export_format_text),
                        selected = !asJson,
                        onClick = { asJson = false },
                        modifier = Modifier.weight(1f),
                    )
                    ModelPresetChip(
                        label = stringResource(R.string.settings_batch_export_format_json),
                        selected = asJson,
                        onClick = { asJson = true },
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = exported,
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 8,
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                )
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_dialog_close),
                    color = scheme.onSurfaceVariantSummary,
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("LiveTranslate API Keys", exported))
                    viewModel.notifyMessage(context.getString(R.string.settings_batch_copied, count))
                    onDismiss()
                },
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = Booth.Accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                androidx.compose.material3.Text(
                    text = stringResource(R.string.settings_batch_copy),
                    fontWeight = FontWeight.SemiBold,
                    color = Booth.Accent,
                )
            }
        },
    )
}

@Composable
private fun ModelPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) {
        Booth.Accent.copy(alpha = 0.14f)
    } else {
        MiuixTheme.colorScheme.surface
    }
    val borderColor = if (selected) {
        Booth.Accent
    } else {
        MiuixTheme.colorScheme.outline.copy(alpha = 0.35f)
    }
    val textColor = if (selected) {
        Booth.Accent
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ApiKeyItemCard(
    index: Int,
    totalRows: Int,
    row: ApiKeyDraftRow,
    revealKey: Boolean,
    globalTesting: Boolean,
    fieldColors: TextFieldColors,
    onNameChange: (TextFieldValue) -> Unit,
    onKeyChange: (TextFieldValue) -> Unit,
    onTestSingle: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val isRowTesting = row.status is KeyRowTestStatus.Testing
    val borderColor = when (row.status) {
        is KeyRowTestStatus.Success -> Booth.Success.copy(alpha = 0.55f)
        is KeyRowTestStatus.Failure -> Booth.Danger.copy(alpha = 0.55f)
        is KeyRowTestStatus.Testing -> Booth.Accent.copy(alpha = 0.65f)
        KeyRowTestStatus.Idle -> scheme.outline.copy(alpha = 0.28f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surface.copy(alpha = 0.72f))
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Booth.Accent.copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "#${index + 1}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Booth.Accent,
                    )
                }
                val namePreview = row.name.text.trim()
                if (namePreview.isNotEmpty()) {
                    Text(
                        text = namePreview,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (!globalTesting) {
                                Booth.Accent.copy(alpha = 0.14f)
                            } else {
                                scheme.secondaryContainer
                            },
                        )
                        .clickable(enabled = !globalTesting, onClick = onTestSingle)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Speed,
                        contentDescription = stringResource(R.string.settings_test_single),
                        tint = if (!globalTesting) Booth.Accent else scheme.disabledOnSurface,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(
                            if (isRowTesting) {
                                R.string.settings_testing_single
                            } else {
                                R.string.settings_test_single
                            },
                        ),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (!globalTesting) Booth.Accent else scheme.disabledOnSurface,
                    )
                }

                IconButton(
                    onClick = onRequestDelete,
                    enabled = !globalTesting,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(
                            if (totalRows > 1) R.string.settings_remove_key else R.string.settings_clear_key,
                        ),
                        tint = Booth.Danger.copy(alpha = if (!globalTesting) 0.9f else 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        OutlinedTextField(
            value = row.name,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { androidx.compose.material3.Text(stringResource(R.string.settings_api_key_name)) },
            placeholder = {
                androidx.compose.material3.Text(
                    stringResource(R.string.settings_api_key_name_hint, index + 1),
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = fieldColors,
        )

        OutlinedTextField(
            value = row.key,
            onValueChange = onKeyChange,
            modifier = Modifier.fillMaxWidth(),
            label = {
                androidx.compose.material3.Text(
                    stringResource(R.string.settings_api_key_n, index + 1),
                )
            },
            placeholder = { androidx.compose.material3.Text("AIza...") },
            singleLine = true,
            visualTransformation = if (revealKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            shape = RoundedCornerShape(12.dp),
            colors = fieldColors,
        )

        when (val st = row.status) {
            KeyRowTestStatus.Idle -> Unit
            KeyRowTestStatus.Testing -> {
                Text(
                    text = stringResource(R.string.settings_test_running),
                    fontSize = 12.sp,
                    color = Booth.Accent,
                )
            }
            is KeyRowTestStatus.Success -> {
                Text(
                    text = stringResource(
                        R.string.settings_test_key_inline_ok,
                        st.firstTokenLatencyMs,
                        st.modelUsed,
                    ),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Booth.Success,
                )
            }
            is KeyRowTestStatus.Failure -> {
                Text(
                    text = stringResource(R.string.settings_test_key_inline_fail, st.message),
                    fontSize = 12.sp,
                    color = Booth.Danger,
                )
            }
        }
    }
}

@Composable
private fun AppearanceCard(viewModel: SettingsViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var localFontSize by remember { mutableFloatStateOf(settings.fontSizeSp) }
    var localBgAlpha by remember { mutableFloatStateOf(settings.backgroundAlpha) }

    LaunchedEffect(settings.fontSizeSp) {
        if (abs(localFontSize - settings.fontSizeSp) > 0.5f) {
            localFontSize = settings.fontSizeSp
        }
    }
    LaunchedEffect(settings.backgroundAlpha) {
        if (abs(localBgAlpha - settings.backgroundAlpha) > 0.02f) {
            localBgAlpha = settings.backgroundAlpha
        }
    }

    SectionCard {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_font_size, localFontSize.roundToInt()),
                fontSize = 13.sp,
            )
            Slider(
                value = localFontSize,
                onValueChange = { size ->
                    localFontSize = size
                    viewModel.updateDebounced(80L) { it.copy(fontSizeSp = size) }
                },
                valueRange = 12f..32f,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(
                    R.string.settings_bg_alpha,
                    (localBgAlpha * 100).roundToInt(),
                ),
                fontSize = 13.sp,
            )
            Slider(
                value = localBgAlpha,
                onValueChange = { a ->
                    localBgAlpha = a
                    viewModel.updateDebounced(80L) { it.copy(backgroundAlpha = a) }
                },
                valueRange = 0f..0.95f,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SettingSwitchRow(
            title = stringResource(R.string.settings_bilingual),
            summary = stringResource(
                if (settings.bilingual) {
                    R.string.settings_bilingual_on
                } else {
                    R.string.settings_bilingual_off
                },
            ),
            checked = settings.bilingual,
            onCheckedChange = { c -> viewModel.update { it.copy(bilingual = c) } },
        )
        TextButton(
            text = stringResource(R.string.settings_reset_appearance),
            onClick = {
                localFontSize = UserSettings.Defaults.FONT_SIZE_SP
                localBgAlpha = UserSettings.Defaults.BACKGROUND_ALPHA
                viewModel.resetSubtitleAppearance()
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun VoiceCard(viewModel: SettingsViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var localVolume by remember { mutableFloatStateOf(settings.translatedVolume.coerceIn(0f, 2f)) }

    LaunchedEffect(settings.translatedVolume) {
        if (abs(localVolume - settings.translatedVolume) > 0.03f) {
            localVolume = settings.translatedVolume.coerceIn(0f, 2f)
        }
    }

    SectionCard {
        SettingSwitchRow(
            title = stringResource(R.string.settings_play_voice),
            summary = stringResource(R.string.settings_play_voice_summary),
            checked = settings.playTranslatedAudio,
            onCheckedChange = { c -> viewModel.update { it.copy(playTranslatedAudio = c) } },
        )
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = buildString {
                    append(
                        stringResource(
                            R.string.settings_voice_volume,
                            (localVolume * 100).roundToInt(),
                        ),
                    )
                    if (localVolume > 1f) {
                        append(stringResource(R.string.settings_voice_volume_boost))
                    }
                },
                fontSize = 13.sp,
            )
            Slider(
                value = localVolume,
                onValueChange = { v ->
                    val clamped = v.coerceIn(0f, 2f)
                    localVolume = clamped
                    viewModel.updateDebounced(80L) { it.copy(translatedVolume = clamped) }
                },
                valueRange = 0f..2f,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.settings_voice_volume_hint),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun PermissionsCard(onOpenOverlayPermission: () -> Unit) {
    SectionCard {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextButton(
                text = stringResource(R.string.settings_open_overlay),
                onClick = onOpenOverlayPermission,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.settings_permissions_hint),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun AboutCard() {
    SectionCard {
        val context = LocalContext.current
        val githubUrl = stringResource(R.string.github_url).trim()
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = stringResource(R.string.settings_github),
                fontWeight = FontWeight.Medium,
            )
            if (githubUrl.isBlank()) {
                Text(
                    text = stringResource(R.string.settings_github_pending),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                Text(
                    text = githubUrl,
                    fontSize = 13.sp,
                    color = Booth.Accent,
                )
                TextButton(
                    text = stringResource(R.string.settings_github_open),
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(githubUrl)),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
