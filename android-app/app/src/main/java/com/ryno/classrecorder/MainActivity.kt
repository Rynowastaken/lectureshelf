package com.ryno.classrecorder

import android.Manifest
import android.app.Activity
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.activity.ComponentActivity
import androidx.core.animation.doOnEnd
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ryno.classrecorder.core.PortalScheduleEndpoint
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.service.AndroidAudioInputMonitor
import com.ryno.classrecorder.ui.MainViewModel
import com.ryno.classrecorder.ui.components.BackdropVeil
import com.ryno.classrecorder.ui.components.DshBackdrop
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.GlassIconButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.LocalBackdropLayer
import com.ryno.classrecorder.ui.components.PillSegment
import com.ryno.classrecorder.ui.components.SegmentedPill
import com.ryno.classrecorder.ui.components.rememberSafeSideInsets
import com.ryno.classrecorder.ui.screens.LibraryScreen
import com.ryno.classrecorder.ui.screens.PlaybackScreen
import com.ryno.classrecorder.ui.screens.RecordScreen
import com.ryno.classrecorder.ui.screens.ScheduleScreen
import com.ryno.classrecorder.ui.screens.SettingsScreen
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.StatusTone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val ROOT_TABS = listOf(
    PillSegment(0, "Recorder"),
    PillSegment(1, "Schedule"),
    PillSegment(2, "Recordings")
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        installSplashExitAnimation(splashScreen)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        setContent {
            val vm: MainViewModel = viewModel()
            val ui by vm.ui.collectAsStateWithLifecycle()
            ClassRecorderTheme(
                themeMode = ui.themeMode,
                accentId = ui.accentId
            ) {
                ClassRecorderApp(vm = vm)
            }
        }
    }

    private fun installSplashExitAnimation(splashScreen: androidx.core.splashscreen.SplashScreen) {
        val animScale = runCatching {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        if (animScale <= 0f) return

        splashScreen.setOnExitAnimationListener { splashProvider ->
            val root = splashProvider.view
            val icon = runCatching { splashProvider.iconView }.getOrNull()
            val fadeOut = ObjectAnimator.ofFloat(root, View.ALPHA, 1f, 0f)
            val animators = mutableListOf<android.animation.Animator>(fadeOut)
            if (icon != null) {
                animators += ObjectAnimator.ofFloat(icon, View.SCALE_X, 1f, 1.08f)
                animators += ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1f, 1.08f)
            }
            AnimatorSet().apply {
                playTogether(animators)
                duration = 260L
                interpolator = DecelerateInterpolator()
                doOnEnd { splashProvider.remove() }
                start()
            }
        }
    }
}

@Composable
fun ClassRecorderApp(vm: MainViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    // Observe ONLY the boolean recording flag at the root shell so 30 fps amplitude/timer
    // updates never recompose HorizontalPager, SegmentedPill, or rootBackdropLayer.
    val isRecording by remember(vm) {
        vm.recorderState.map { it.isRecording }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    LaunchedEffect(vm, lifecycleOwner, context) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            hasMicPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            vm.refreshAudioInputs()
            vm.refreshLanIp()
            while (true) {
                vm.refreshForegroundTick()
                delay(4_000L)
            }
        }
    }

    DisposableEffect(context, vm) {
        val unregister = AndroidAudioInputMonitor.registerDeviceCallback(context) {
            vm.refreshAudioInputs()
        }
        onDispose { unregister() }
    }

    val reduced = ClassRecorderTheme.reducedMotion
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val rootBackdropLayer = rememberGraphicsLayer()

    val savedTab by vm.selectedTab.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(
        initialPage = MainViewModel.clampTabIndex(savedTab, ROOT_TABS.size),
        pageCount = { ROOT_TABS.size }
    )
    LaunchedEffect(pagerState) {
        val target = MainViewModel.clampTabIndex(vm.selectedTab.value, ROOT_TABS.size)
        if (pagerState.currentPage != target) {
            pagerState.scrollToPage(target)
        }
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page -> vm.selectTab(page) }
    }
    val pageScrollVeils = remember { mutableStateMapOf(0 to 0f, 1 to 0f, 2 to 0f) }

    var showSettings by rememberSaveable { mutableStateOf(false) }
    var activePlaybackId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastPlaybackSnapshot by remember { mutableStateOf<RecordingRecord?>(null) }

    val playbackRecording = remember(activePlaybackId, ui.recordings) {
        activePlaybackId?.let { id -> ui.recordings.find { it.id == id } }
    }
    LaunchedEffect(playbackRecording, ui.recordingsLoaded) {
        if (playbackRecording != null) {
            lastPlaybackSnapshot = playbackRecording
        } else if (MainViewModel.shouldClearActivePlayback(
                activePlaybackId = activePlaybackId,
                resolvedRecordingPresent = false,
                recordingsLoaded = ui.recordingsLoaded
            )
        ) {
            activePlaybackId = null
        }
    }

    val overlayOpen = playbackRecording != null || showSettings

    // Registered before HorizontalPager and PushScreenOverlay so child BackHandlers
    // (Library multi-select, ModalBottomSheet/AppSheet, and AppPage PredictiveBackHandler)
    // always take priority over returning to the Recorder tab.
    BackHandler(
        enabled = MainViewModel.shouldInterceptRootBack(
            currentTab = pagerState.currentPage,
            overlayOpen = overlayOpen
        )
    ) {
        vm.selectTab(MainViewModel.DEFAULT_TAB_INDEX)
        scope.launch {
            pagerState.animateScrollToPage(
                page = MainViewModel.DEFAULT_TAB_INDEX,
                animationSpec = DshMotion.quickTween(reduced)
            )
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        hasMicPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        vm.refreshAudioInputs()
    }
    val bluetoothPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        vm.refreshAudioInputs()
        if (!granted) {
            vm.showMessage("Bluetooth permission denied · Using default mic")
        }
    }
    val timetablePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importSchedule)
    }
    val portalSync = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val source = result.data?.getStringExtra(PortalScheduleSyncActivity.SOURCE_URL)
            val json = result.data?.getStringExtra(PortalScheduleSyncActivity.SCHEDULE_JSON)
            if (source != null && json != null) vm.syncSignedInPortal(source, json)
        }
    }

    fun openPortalSync(sourceUrl: String) {
        portalSync.launch(Intent(context, PortalScheduleSyncActivity::class.java)
            .putExtra(PortalScheduleSyncActivity.SOURCE_URL, sourceUrl))
    }

    fun syncSchedule(sourceUrl: String) {
        val endpoint = PortalScheduleEndpoint.parse(sourceUrl)
        if (endpoint != null && vm.usesPortalSignIn(endpoint.url)) {
            openPortalSync(endpoint.url)
        } else {
            vm.syncSchedule(if (endpoint != null && "://" !in sourceUrl) endpoint.url else sourceUrl)
        }
    }

    fun requestPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    LaunchedEffect(ui.statusMessage) {
        ui.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearMessage()
        }
    }

    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val minChromeBarHeight = 56.dp
    var measuredChromeBarHeightPx by remember { mutableIntStateOf(0) }
    val chromeBarHeight = if (measuredChromeBarHeightPx > 0) {
        maxOf(minChromeBarHeight, with(density) { measuredChromeBarHeightPx.toDp() })
    } else {
        minChromeBarHeight
    }
    val topReserved = statusTop + chromeBarHeight

    val currentVeilAlpha = pageScrollVeils[pagerState.currentPage] ?: 0f

    DshBackdrop(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val (startInset, endInset) = rememberSafeSideInsets(maxWidth)

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (overlayOpen) {
                            Modifier
                                .semantics { hideFromAccessibility() }
                                .clearAndSetSemantics {}
                        } else Modifier
                    )
            ) {
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    userScrollEnabled = !overlayOpen,
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            rootBackdropLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(rootBackdropLayer)
                        }
                ) { tab ->
                    when (tab) {
                        0 -> RecordScreen(
                            ui = ui,
                            recorderState = vm.recorderState,
                            hasMicPermission = hasMicPermission,
                            onRequestMicPermission = ::requestPermissions,
                            onRequestBluetoothPermission = ::requestBluetoothPermission,
                            onSelectAutoMicrophone = vm::selectAutoMicrophone,
                            onSelectMicrophone = vm::selectMicrophone,
                            onRefreshAudioInputs = vm::refreshAudioInputs,
                            onStartRecording = vm::startRecording,
                            onStopRecording = vm::stopRecording,
                            onDiscardRecording = vm::discardRecording,
                            onTogglePause = vm::togglePause,
                            onSelectCourseOverride = vm::selectCourseOverride,
                            onOpenSchedule = {
                                vm.selectTab(1)
                                scope.launch {
                                    pagerState.animateScrollToPage(1, animationSpec = DshMotion.standardTween(reduced))
                                }
                            },
                            onToggleMcp = vm::toggleMcpServer,
                            onShowMessage = vm::showMessage,
                            topContentInset = topReserved,
                            onScrolledUnderChange = { pageScrollVeils[0] = it }
                        )
                        1 -> ScheduleScreen(
                            ui = ui,
                            onSyncSchedule = ::syncSchedule,
                            onSignInSchedule = ::openPortalSync,
                            onImportSchedule = {
                                timetablePicker.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
                            },
                            onRecordCourse = { course, slot ->
                                if (hasMicPermission) {
                                    vm.startRecordingForCourse(course, slot)
                                    vm.selectTab(MainViewModel.DEFAULT_TAB_INDEX)
                                    scope.launch {
                                        pagerState.animateScrollToPage(
                                            MainViewModel.DEFAULT_TAB_INDEX,
                                            animationSpec = DshMotion.standardTween(reduced)
                                        )
                                    }
                                } else {
                                    requestPermissions()
                                }
                            },
                            topContentInset = topReserved,
                            onScrolledUnderChange = { pageScrollVeils[1] = it }
                        )
                        else -> LibraryScreen(
                            ui = ui,
                            isActiveTab = pagerState.currentPage == 2 && !overlayOpen && !isRecording,
                            onToggleMcp = vm::toggleMcpServer,
                            onDeleteRecording = vm::deleteRecording,
                            onDeleteRecordings = vm::deleteRecordings,
                            onCombineRecordings = vm::combineRecordings,
                            onPrepareExport = vm::prepareExport,
                            onExportToUri = vm::exportRecordings,
                            onShowMessage = vm::showMessage,
                            onOpenPlayback = { rec ->
                                lastPlaybackSnapshot = rec
                                activePlaybackId = rec.id
                            },
                            topContentInset = topReserved,
                            onScrolledUnderChange = { pageScrollVeils[2] = it }
                        )
                    }
                }

                BackdropVeil(
                    fromTop = true,
                    solidHeight = topReserved,
                    feather = 28.dp,
                    alpha = currentVeilAlpha,
                    modifier = Modifier.align(Alignment.TopCenter)
                )

                Row(
                    modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusTop)
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = minChromeBarHeight)
                    .onSizeChanged { sz ->
                        if (sz.height > 0 && sz.height != measuredChromeBarHeightPx) {
                            measuredChromeBarHeightPx = sz.height
                        }
                    }
                    .padding(
                        start = AppSpace.floatInset + startInset,
                        end = AppSpace.floatInset + endInset,
                        top = 4.dp,
                        bottom = 4.dp
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SegmentedPill(
                        segments = ROOT_TABS,
                        selected = pagerState.currentPage,
                        onSelect = { targetPage ->
                            vm.selectTab(targetPage)
                            scope.launch {
                                pagerState.animateScrollToPage(
                                    page = targetPage,
                                    animationSpec = DshMotion.quickTween(reduced)
                                )
                            }
                        },
                        chromeGlass = true,
                        pagerState = pagerState,
                        modifier = Modifier.weight(1f)
                    )

                    Spacer(Modifier.width(8.dp))

                    GlassIconButton(
                        icon = DshIcons.Settings,
                        contentDescription = when {
                            ui.updateState.availableUpdate != null -> "Settings, update available"
                            ui.mcpStatus.running -> "Settings, MCP server running"
                            else -> "Settings"
                        },
                        onClick = {
                            vm.refreshLanIp()
                            showSettings = true
                        },
                        tier = GlassTier.Chrome,
                        badgeTone = when {
                            ui.updateState.availableUpdate != null -> StatusTone.Busy
                            ui.mcpStatus.running -> StatusTone.Ok
                            else -> null
                        }
                    )
                }
            }

            PushScreenOverlay(visible = playbackRecording != null, reduced = reduced) {
                val rec = playbackRecording ?: lastPlaybackSnapshot
                if (rec != null) {
                    PlaybackScreen(
                        recording = rec,
                        onDismiss = { activePlaybackId = null },
                        onUpdateNotes = vm::updateNotes,
                        onDeleteRecording = { id ->
                            activePlaybackId = null
                            vm.deleteRecording(id)
                        },
                        onExportRecording = { record, uri ->
                            vm.exportSingleRecording(record, uri)
                        },
                        isExporting = ui.exportProgress != null,
                        onShowMessage = vm::showMessage
                    )
                }
            }

            PushScreenOverlay(visible = showSettings, reduced = reduced) {
                SettingsScreen(
                    ui = ui,
                    isRecording = isRecording,
                    hasMicPermission = hasMicPermission,
                    onDismiss = { showSettings = false },
                    onRequestMicPermission = ::requestPermissions,
                    onRequestBluetoothPermission = ::requestBluetoothPermission,
                    onSelectAutoMicrophone = vm::selectAutoMicrophone,
                    onSelectMicrophone = vm::selectMicrophone,
                    onRefreshAudioInputs = vm::refreshAudioInputs,
                    onSelectThemeMode = vm::setThemeMode,
                    onSelectAccentId = vm::setAccentId,
                    onSaveFilenameTemplate = vm::saveFilenameTemplate,
                    onSyncSchedule = ::syncSchedule,
                    onToggleMcp = vm::toggleMcpServer,
                    onCheckUpdates = { vm.checkForUpdates(manual = true) },
                    onInstallUpdate = vm::downloadAndInstallUpdate,
                    onShowMessage = vm::showMessage,
                    onOpenPortalSignIn = { endpoint -> openPortalSync(endpoint.url) }
                )
            }

            CompositionLocalProvider(
                LocalBackdropLayer provides if (!overlayOpen) rootBackdropLayer else null
            ) {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = AppSpace.gutter + startInset,
                            end = AppSpace.gutter + endInset,
                            bottom = navBottom + if (overlayOpen) 24.dp else 104.dp
                        )
                ) { data ->
                    GlassSurface(
                        tier = GlassTier.Chrome,
                        shape = AppShape.radiusLg,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = data.visuals.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PushScreenOverlay(
    visible: Boolean,
    reduced: Boolean,
    content: @Composable AnimatedVisibilityScope.() -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(
            animationSpec = DshMotion.glideTween(reduced),
            initialOffsetX = { full -> full / 5 }
        ) + fadeIn(DshMotion.quickTween(reduced)),
        exit = slideOutHorizontally(
            animationSpec = DshMotion.glideTween(reduced),
            targetOffsetX = { full -> full / 5 }
        ) + fadeOut(DshMotion.quickTween(reduced)),
        content = content
    )
}
