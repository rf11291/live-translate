package com.livetranslate.app.ui.main

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.livetranslate.app.LiveTranslateApp
import com.livetranslate.app.R
import com.livetranslate.app.data.AudioSourceMode
import com.livetranslate.app.service.SessionBus
import com.livetranslate.app.service.SubtitleSessionService
import com.livetranslate.app.ui.settings.SettingsScreen
import com.livetranslate.app.ui.settings.SettingsViewModel
import com.livetranslate.app.ui.settings.SettingsViewModelFactory
import com.livetranslate.app.ui.subtitle.SubtitleScreen
import com.livetranslate.app.ui.subtitle.SubtitleViewModel
import com.livetranslate.app.ui.subtitle.SubtitleViewModelFactory
import com.livetranslate.app.ui.theme.AppTheme
import com.livetranslate.app.util.DisplayRefreshRate
import com.livetranslate.app.util.PermissionUtils
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDisplayMode
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

class MainActivity : ComponentActivity() {
    private var displayListener: DisplayManager.DisplayListener? = null
    private val overlayGrantedState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DisplayRefreshRate.applyMaxRefreshRate(this)
        displayListener = DisplayRefreshRate.registerDisplayChangeObserver(this)
        overlayGrantedState.value = PermissionUtils.canDrawOverlays(this)

        val app = application as LiveTranslateApp

        setContent {
            AppTheme {
                val scope = rememberCoroutineScope()
                val focusManager = LocalFocusManager.current
                var tab by remember { mutableIntStateOf(0) }

                val subtitleVm: SubtitleViewModel = viewModel(
                    factory = SubtitleViewModelFactory(
                        application as Application,
                        app.settingsRepository,
                        app.apiKeyStore,
                    ),
                )
                val settingsVm: SettingsViewModel = viewModel(
                    factory = SettingsViewModelFactory(app.settingsRepository, app.apiKeyStore),
                )

                var pendingStart by remember { mutableStateOf(false) }

                val projectionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) { result ->
                    val mode = subtitleVm.settings.value.audioSourceMode
                    if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                        runCatching {
                            SubtitleSessionService.start(
                                this,
                                audioSource = mode,
                                resultCode = result.resultCode,
                                data = result.data!!,
                            )
                        }.onFailure {
                            Log.e(TAG, "start service failed", it)
                            SessionBus.setStatus(
                                SessionBus.Status.Error,
                                getString(R.string.msg_service_start_failed, it.message.orEmpty()),
                            )
                        }
                    } else {
                        SessionBus.setStatus(
                            SessionBus.Status.Error,
                            getString(R.string.msg_projection_cancelled),
                        )
                    }
                }

                val overlayLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) {
                    val canDraw = PermissionUtils.canDrawOverlays(this)
                    overlayGrantedState.value = canDraw
                    if (canDraw && pendingStart) {
                        pendingStart = false
                        continueStartAfterPermissions(
                            subtitleVm.settings.value.audioSourceMode,
                            projectionLauncher::launch,
                        )
                    }
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) { granted ->
                    val ok = granted.values.all { it }
                    if (!ok) {
                        SessionBus.setStatus(
                            SessionBus.Status.Error,
                            getString(R.string.msg_need_permissions),
                        )
                        return@rememberLauncherForActivityResult
                    }
                    val canDraw = PermissionUtils.canDrawOverlays(this)
                    overlayGrantedState.value = canDraw
                    if (!canDraw) {
                        pendingStart = true
                        overlayLauncher.launch(PermissionUtils.overlaySettingsIntent(this))
                    } else {
                        continueStartAfterPermissions(
                            subtitleVm.settings.value.audioSourceMode,
                            projectionLauncher::launch,
                        )
                    }
                }

                fun requestStartSubtitle() {
                    try {
                        settingsVm.flushPendingSettingsNow()
                        if (!app.apiKeyStore.hasApiKey()) {
                            SessionBus.setStatus(
                                SessionBus.Status.Error,
                                getString(R.string.msg_need_api_key),
                            )
                            tab = 1
                            return
                        }
                        val mode = subtitleVm.settings.value.audioSourceMode
                        val needed = buildList {
                            if (mode.needsMicrophone || mode.needsMediaProjection) {
                                add(Manifest.permission.RECORD_AUDIO)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.distinct().filter {
                            ContextCompat.checkSelfPermission(this, it) !=
                                PackageManager.PERMISSION_GRANTED
                        }
                        if (needed.isNotEmpty()) {
                            permissionLauncher.launch(needed.toTypedArray())
                            return
                        }
                        val canDraw = PermissionUtils.canDrawOverlays(this)
                        overlayGrantedState.value = canDraw
                        if (!canDraw) {
                            pendingStart = true
                            overlayLauncher.launch(PermissionUtils.overlaySettingsIntent(this))
                            return
                        }
                        continueStartAfterPermissions(mode, projectionLauncher::launch)
                    } catch (t: Throwable) {
                        Log.e(TAG, "requestStartSubtitle", t)
                        SessionBus.setStatus(
                            SessionBus.Status.Error,
                            getString(R.string.msg_start_failed, t.message.orEmpty()),
                        )
                    }
                }

                val tabProgress by animateFloatAsState(
                    targetValue = tab.toFloat(),
                    animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing),
                    label = "tab-progress",
                )

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MiuixTheme.colorScheme.surface,
                    bottomBar = {
                        NavigationBar(mode = NavigationBarDisplayMode.IconAndText) {
                            NavigationBarItem(
                                selected = tab == 0,
                                onClick = {
                                    if (tab != 0) {
                                        focusManager.clearFocus()
                                        settingsVm.flushPendingSettingsNow()
                                        tab = 0
                                    }
                                },
                                icon = Icons.Outlined.Subtitles,
                                label = stringResource(R.string.tab_subtitle),
                            )
                            NavigationBarItem(
                                selected = tab == 1,
                                onClick = {
                                    if (tab != 1) {
                                        tab = 1
                                    }
                                },
                                icon = Icons.Outlined.Settings,
                                label = stringResource(R.string.tab_settings),
                            )
                        }
                    },
                ) { padding ->
                    // Keep both tabs composed and animate strictly on the RenderThread
                    // via graphicsLayer — eliminates heavy TextField/Slider teardown &
                    // re-composition frame drops when switching tabs.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        val subtitleActive = tab == 0
                        SubtitleScreen(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(if (subtitleActive) 1f else 0f)
                                .graphicsLayer {
                                    val p = (1f - tabProgress).coerceIn(0f, 1f)
                                    alpha = p
                                    translationX = -24.dp.toPx() * (1f - p)
                                }
                                .blockTouchesWhen(!subtitleActive),
                            viewModel = subtitleVm,
                            onStart = { requestStartSubtitle() },
                            onStop = {
                                scope.launch {
                                    runCatching {
                                        SessionBus.stop()
                                        SubtitleSessionService.stop(this@MainActivity)
                                    }
                                }
                            },
                            canDrawOverlays = overlayGrantedState.value,
                        )

                        val settingsActive = tab == 1
                        SettingsScreen(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(if (settingsActive) 1f else 0f)
                                .graphicsLayer {
                                    val p = tabProgress.coerceIn(0f, 1f)
                                    alpha = p
                                    translationX = 24.dp.toPx() * (1f - p)
                                }
                                .blockTouchesWhen(!settingsActive),
                            viewModel = settingsVm,
                            onOpenOverlayPermission = {
                                startActivity(
                                    PermissionUtils.overlaySettingsIntent(this@MainActivity),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DisplayRefreshRate.applyMaxRefreshRate(this)
        overlayGrantedState.value = PermissionUtils.canDrawOverlays(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            DisplayRefreshRate.applyMaxRefreshRate(this)
        }
    }

    override fun onDestroy() {
        DisplayRefreshRate.unregisterDisplayChangeObserver(this, displayListener)
        displayListener = null
        super.onDestroy()
    }

    private fun continueStartAfterPermissions(
        mode: AudioSourceMode,
        launchProjection: (Intent) -> Unit,
    ) {
        if (mode.needsMediaProjection) {
            SessionBus.setStatus(
                SessionBus.Status.Starting,
                getString(R.string.msg_requesting_projection),
            )
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            launchProjection(mpm.createScreenCaptureIntent())
        } else {
            runCatching {
                SubtitleSessionService.start(this, audioSource = mode)
            }.onFailure {
                SessionBus.setStatus(
                    SessionBus.Status.Error,
                    getString(R.string.msg_service_start_failed, it.message.orEmpty()),
                )
            }
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}

private fun Modifier.blockTouchesWhen(blocked: Boolean): Modifier =
    if (!blocked) {
        this
    } else {
        this.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }
