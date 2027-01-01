package com.ryno.classrecorder

import android.Manifest
import android.app.Activity
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ryno.classrecorder.ui.components.inactivePage
import com.ryno.classrecorder.ui.components.DshConfirmSheet
import com.ryno.classrecorder.ui.components.MistNavigationDock
import com.ryno.classrecorder.ui.components.MistSnackbarHost
import com.ryno.classrecorder.ui.screens.MicrophonePickerSheet
import com.ryno.classrecorder.ui.screens.InlineCaptureStrip
import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.PortalScheduleEndpoint
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.service.AndroidAudioInputMonitor
import com.ryno.classrecorder.ui.MainViewModel
import com.ryno.classrecorder.ui.components.BackdropVeil
import com.ryno.classrecorder.ui.components.DshBackdrop
import com.ryno.classrecorder.ui.components.rememberSafeSideInsets
import com.ryno.classrecorder.ui.screens.LibraryScreen
import com.ryno.classrecorder.ui.screens.PlaybackScreen
import com.ryno.classrecorder.ui.screens.ScheduleScreen
import com.ryno.classrecorder.ui.screens.rememberUniGentScreenshotImport
import com.ryno.classrecorder.ui.screens.SettingsScreen
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.rememberSettingsAxis
import com.ryno.classrecorder.ui.theme.tabAxisSpec
import com.ryno.classrecorder.ui.theme.tabAxisOffset
import com.ryno.classrecorder.ui.theme.tabPageVisible
import com.ryno.classrecorder.ui.theme.tabPageInteractive
import com.ryno.classrecorder.ui.theme.applyThemeSystemBars
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private var displayedDarkTheme: Boolean? = null

    private fun restoreDisplayedSystemBars() {
        displayedDarkTheme?.let { dark -> applyThemeSystemBars(window, dark) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A modal sheet or a permission activity can restore old window appearance.
        if (hasFocus) window.decorView.post { restoreDisplayedSystemBars() }
    }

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
                accentId = ui.accentId,
                systemBarsWindow = window
            ) {
                val dark = ClassRecorderTheme.surfaces.darkTheme
                SideEffect { displayedDarkTheme = dark }
                ClassRecorderApp(vm = vm, canPromptForMicAgain = {
                    shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                })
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
                doOnEnd {
                    splashProvider.remove()
                    // core-splashscreen 1.0.1 restores XML theme bar flags before this
                    // exit animation; Compose may have committed its real theme already.
                    restoreDisplayedSystemBars()
                    window.decorView.post { restoreDisplayedSystemBars() }
                }
                start()
            }
        }
    }
}

@Composable
fun ClassRecorderApp(vm: MainViewModel = viewModel(), canPromptForMicAgain: () -> Boolean = { true }) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    // Isolate the recorder’s high-frequency meter updates inside InlineCaptureStrip.
    val captureSession by remember(vm) {
        vm.recorderState.distinctUntilChanged { previous, next ->
            previous.isRecording == next.isRecording && previous.activeRecording?.id == next.activeRecording?.id
        }.map { it.isRecording to it.activeRecording?.id }
    }.collectAsStateWithLifecycle(initialValue = remember(vm) {
        vm.recorderState.value.let { it.isRecording to it.activeRecording?.id }
    })
    val isRecording = captureSession.first
    val displayedRecordingId = captureSession.second
    val activeNotes = remember(ui.recordings, captureSession.second) {
        captureSession.second?.let { id -> ui.recordings.firstOrNull { it.id == id }?.notes }.orEmpty()
    }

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
    val savedTab by vm.selectedTab.collectAsStateWithLifecycle()
    val tab = MainViewModel.clampTabIndex(savedTab)
    // Keep list position and other saveable state for both tabs without putting a
    // full-width horizontal pager over the timeline's day selector.
    val pages = rememberSaveableStateHolder()
    val pageScrollVeils = remember { mutableStateMapOf(0 to 0f, 1 to 0f) }
    var selecting by remember { mutableStateOf(false) }
    LaunchedEffect(tab) { if (tab != 1) selecting = false }
    var initialSelectionId by rememberSaveable { mutableStateOf<String?>(null) }

    var showSettings by rememberSaveable { mutableStateOf(false) }
    var activePlaybackId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastPlaybackSnapshot by remember { mutableStateOf<RecordingRecord?>(null) }

    // Rust also returns the row currently being written so its timestamped notes can
    // update live. Keep that row in recorder state, never in playable/exportable history.
    val completed = remember(ui.recordings) { MainViewModel.completedForLibrary(ui.recordings) }
    val libraryUi = if (completed.size == ui.recordings.size) ui else ui.copy(recordings = completed)
    val playbackRecording = remember(activePlaybackId, completed) {
        activePlaybackId?.let { id -> completed.find { it.id == id } }
    }
    LaunchedEffect(activePlaybackId, playbackRecording, ui.recordingsLoaded) {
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

    // Register first: nested selection, sheets, settings and playback handle Back first.
    BackHandler(enabled = MainViewModel.shouldInterceptRootBack(tab, overlayOpen || selecting)) {
        vm.selectTab(MainViewModel.DEFAULT_TAB_INDEX)
    }
    var micPermissionInFlight by rememberSaveable { mutableStateOf(false) }
    var showMicSettings by rememberSaveable { mutableStateOf(false) }
    var awaitingRecordPermission by rememberSaveable { mutableStateOf(false) }
    var pendingCourse by rememberSaveable { mutableStateOf<Array<String>?>(null) }

    fun startCapture(course: CourseSlot?, slot: String = "") {
        if (vm.recorderState.value.isRecording) return
        if (course != null) vm.startRecordingForCourse(course, slot)
        else {
            // A one-off course selection must not tag a later quick capture.
            vm.selectCourseOverride(null)
            vm.startRecording()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        micPermissionInFlight = false
        hasMicPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        vm.refreshAudioInputs()
        val requested = awaitingRecordPermission
        val pending = pendingCourse
        awaitingRecordPermission = false
        pendingCourse = null
        if (requested && hasMicPermission) {
            startCapture(pending?.let { CourseSlot(it[0], it[1], it[2]) }, pending?.get(3).orEmpty())
        } else if (!hasMicPermission) {
            // After repeated denial Android can return immediately without presenting a
            // prompt. The Settings row must offer a way back, not silently do nothing.
            if (grants.containsKey(Manifest.permission.RECORD_AUDIO) && !canPromptForMicAgain()) {
                showMicSettings = true
            } else {
                vm.showMessage("Allow microphone access to record.")
            }
        }
    }
    val bluetoothPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        vm.refreshAudioInputs()
        if (!granted) {
            vm.showMessage(
                if (vm.recorderState.value.isRecording) "Bluetooth access off. Current recording unchanged."
                else "Bluetooth access off · Using default mic"
            )
        }
    }
    val timetablePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importSchedule)
    }
    val importUniGentScreenshot = rememberUniGentScreenshotImport(
        busy = ui.isSyncing,
        onReplace = vm::replaceScreenshotClasses,
        onMessage = vm::showMessage
    )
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

    fun importSchedule() {
        timetablePicker.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
    }

    fun requestPermissions() {
        if (micPermissionInFlight) return
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        micPermissionInFlight = true
        try {
            permLauncher.launch(perms.toTypedArray())
        } catch (e: RuntimeException) {
            micPermissionInFlight = false
            awaitingRecordPermission = false
            pendingCourse = null
            android.util.Log.w("LectureShelf", "Microphone permission prompt unavailable", e)
            showMicSettings = true
        }
    }

    fun requestCapture(course: CourseSlot? = null, slot: String = "") {
        if (vm.recorderState.value.isRecording) {
            vm.showMessage("Stop the current recording first.")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCapture(course, slot)
        } else if (!micPermissionInFlight && !awaitingRecordPermission) {
            pendingCourse = course?.let { arrayOf(it.name, it.teacher, it.room, slot) }
            awaitingRecordPermission = true
            requestPermissions()
        }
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

    val settingsAxis = rememberSettingsAxis(showSettings, reduced)
    val settingsInMotion by remember { derivedStateOf { settingsAxis.position > 0f } }
    val rootStillVisible by remember { derivedStateOf { settingsAxis.position < 1f } }
    val settingsPresented = showSettings || (!reduced && settingsInMotion)
    val readingDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val canShowRootDock = playbackRecording == null && (!showSettings || isRecording || (!reduced && rootStillVisible))
    val selectionDock = tab == 1 && selecting && !overlayOpen
    val showNavigation = canShowRootDock && !selectionDock
    val showStrip = canShowRootDock && isRecording
    var panelHeightPx by remember { mutableIntStateOf(0) }
    var playbackDockHeight by remember { mutableStateOf(0.dp) }
    val measuredDock = with(density) { panelHeightPx.toDp() }
    val dockBase = if (selectionDock) 76.dp else 0.dp
    val dockHeight = if (!canShowRootDock) 0.dp else navBottom + dockBase +
        (if (showStrip || showNavigation) maxOf(measuredDock, if (showNavigation) 88.dp else 0.dp) else 0.dp)
    val bottomContentInset = dockHeight + 12.dp
    fun openSettings() {
        vm.refreshLanIp()
        showSettings = true
    }
    fun openPlayback(record: RecordingRecord) {
        if (record.status != "completed") return
        lastPlaybackSnapshot = record
        activePlaybackId = record.id
    }

    val renderStrip: @Composable (Boolean, Dp) -> Unit = { withStop, gap ->
        InlineCaptureStrip(
            recorderState = vm.recorderState,
            schedule = ui.schedule,
            onAssignCourse = vm::assignActiveRecordingCourse,
            microphoneSheet = { id, activeMic, dismiss ->
                fun ownsSession() = vm.recorderState.value.let { it.isRecording && it.activeRecording?.id == id }
                MicrophonePickerSheet(
                    state = ui.micState, isRecording = true, activeRecordingMic = activeMic,
                    hasMicPermission = hasMicPermission,
                    onSelectAuto = { if (ownsSession()) vm.selectAutoMicrophone() },
                    onSelectDevice = { if (ownsSession()) vm.selectMicrophone(it) },
                    onRequestBluetoothPermission = { if (ownsSession()) requestBluetoothPermission() },
                    onRefreshDevices = { if (ownsSession()) vm.refreshAudioInputs() },
                    onDismiss = dismiss
                )
            },
            bottomSpacing = gap,
            activeNotes = activeNotes,
            onAddMark = vm::addCaptureMark,
            onTogglePause = vm::togglePause,
            onDiscardRecording = vm::discardRecording,
            onStopRecording = if (withStop) vm::stopRecording else null,
            foldContext = "${tab}:${showSettings}:${activePlaybackId.orEmpty()}"
        )
    }
    DshBackdrop(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val (startInset, endInset) = rememberSafeSideInsets(maxWidth)
            val rootWidth = with(density) { maxWidth.toPx() }
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val position = if (reduced) (if (showSettings) 1f else 0f) else settingsAxis.position
                    translationX = tabAxisOffset(0, position, size.width, readingDirection)
                }.then(
                    if (overlayOpen) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier
                )
            ) {
                MistTabPage(pages, tab, reduced, revealed = !overlayOpen, depthCovered = playbackRecording != null) { page, interactive ->
                    // This check is evaluated when a callback runs, not when it was composed.
                    // An in-flight tap/key/event on a departing tree may not control new state.
                    fun current() = tabPageInteractive(page,
                        MainViewModel.clampTabIndex(vm.selectedTab.value),
                        !showSettings && activePlaybackId == null)
                    if (page == 0) {
                        ScheduleScreen(
                            ui = ui,
                            isActiveTab = interactive,
                            isRecording = isRecording,
                            onSyncSchedule = { if (current()) syncSchedule(it) },
                            onSignInSchedule = { if (current()) openPortalSync(it) },
                            onImportSchedule = { if (current()) importSchedule() },
                            onImportScreenshot = { if (current()) importUniGentScreenshot() },
                            onManualChange = { change, done ->
                                if (current()) vm.changeManualClass(change, done)
                                else done("Open Today to edit your timetable")
                            },
                            onRecordCourse = { course, slot -> if (current()) requestCapture(course, slot) },
                            topContentInset = statusTop,
                            bottomContentInset = bottomContentInset,
                            onScrolledUnderChange = { if (current()) pageScrollVeils[0] = it },
                            onOpenPlayback = { if (current()) openPlayback(it) },
                            onOpenSettings = { if (current()) openSettings() }
                        )
                    } else {
                        LibraryScreen(
                            ui = libraryUi,
                            isActiveTab = interactive,
                            allowInlinePlayback = !isRecording,
                            onUpdateNotes = { id, notes, tags -> if (current()) vm.updateNotes(id, notes, tags) },
                            onToggleMcp = { if (current()) vm.toggleMcpServer() },
                            onDeleteRecording = { if (current()) vm.deleteRecording(it) },
                            onDeleteRecordings = { if (current()) vm.deleteRecordings(it) },
                            onCombineRecordings = { records, delete, done ->
                                if (current()) vm.combineRecordings(records, delete, done)
                            },
                            onPrepareExport = { target, format -> if (current()) vm.prepareExport(target, format) },
                            onExportToUri = { uri, done -> if (current()) vm.exportRecordings(uri, done) },
                            onShowMessage = { if (current()) vm.showMessage(it) },
                            onOpenPlayback = { if (current()) openPlayback(it) },
                            topContentInset = statusTop,
                            bottomContentInset = bottomContentInset,
                            onSelectionModeChanged = { if (current()) selecting = it },
                            initialSelectionId = if (interactive) initialSelectionId else null,
                            onInitialSelectionConsumed = { if (current()) initialSelectionId = null },
                            onScrolledUnderChange = { if (current()) pageScrollVeils[1] = it },
                            onOpenSettings = { if (current()) openSettings() }
                        )
                    }
                }
                BackdropVeil(
                    fromTop = true, solidHeight = statusTop, feather = 12.dp,
                    alpha = pageScrollVeils[tab] ?: 0f, modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            PushScreenOverlay(visible = playbackRecording != null, reduced = reduced) {
                val rec = playbackRecording ?: lastPlaybackSnapshot
                if (rec != null) {
                    PlaybackScreen(
                        recording = rec,
                        onDismiss = { activePlaybackId = null },
                        captureStrip = { renderStrip(true, 0.dp) },
                        onDockHeightChanged = { playbackDockHeight = it },
                        onCombineWithOthers = { id ->
                            vm.selectTab(1)
                            initialSelectionId = id
                            activePlaybackId = null
                        },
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

            if (settingsPresented) Box(Modifier.fillMaxSize().graphicsLayer {
                val position = if (reduced) (if (showSettings) 1f else 0f) else settingsAxis.position
                translationX = tabAxisOffset(1, position, size.width, readingDirection)
            }.then(if (showSettings) Modifier else Modifier.inactivePage())) {
                SettingsScreen(
                    active = showSettings,
                    isStillActive = { showSettings },
                    outerAxis = settingsAxis,
                    ui = ui,
                    isRecording = isRecording,
                    hasMicPermission = hasMicPermission,
                    onDismiss = { showSettings = false },
                    bottomContentInset = if (isRecording) (dockHeight - navBottom).coerceAtLeast(0.dp) + 12.dp else 0.dp,
                    onRequestMicPermission = ::requestPermissions,
                    onRequestBluetoothPermission = ::requestBluetoothPermission,
                    onSelectAutoMicrophone = vm::selectAutoMicrophone,
                    onSelectMicrophone = vm::selectMicrophone,
                    onRefreshAudioInputs = vm::refreshAudioInputs,
                    onSelectThemeMode = vm::setThemeMode,
                    onSelectAccentId = vm::setAccentId,
                    onSaveFilenameTemplate = vm::saveFilenameTemplate,
                    onSyncSchedule = ::syncSchedule,
                    onImportSchedule = ::importSchedule,
                    onClearTimetable = vm::clearTimetable,
                    onImportScreenshot = importUniGentScreenshot,
                    onToggleMcp = vm::toggleMcpServer,
                    onCheckUpdates = { vm.checkForUpdates(manual = true) },
                    onInstallUpdate = vm::downloadAndInstallUpdate,
                    onShowMessage = vm::showMessage,
                    onOpenPortalSignIn = { endpoint -> openPortalSync(endpoint.url) }
                )
            }

            // Keep the strip mounted while idle so the last recording can animate out.
            if (playbackRecording == null) {
                Column(
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .graphicsLayer {
                            val position = if (reduced) (if (showSettings) 1f else 0f) else settingsAxis.position
                            translationX = if (isRecording) 0f else tabAxisOffset(0, position, rootWidth, readingDirection)
                        }
                        .then(if (!showSettings || isRecording) Modifier else Modifier.inactivePage())
                        .padding(start = startInset + 14.dp, end = endInset + 14.dp, bottom = navBottom + dockBase)
                        .widthIn(max = 560.dp).fillMaxWidth()
                        .onSizeChanged { panelHeightPx = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    renderStrip(!showNavigation, 12.dp)
                    if (showNavigation) {
                        MistNavigationDock(
                            selectedTab = tab, recording = isRecording,
                            onSelectTab = { index -> if (!showSettings || isRecording) { showSettings = false; vm.selectTab(index) } },
                            // Bind the action to the displayed icon, not a later session state.
                            onRecord = if (isRecording) {
                                {
                                    val live = vm.recorderState.value
                                    if (displayedRecordingId != null && live.isRecording && live.activeRecording?.id == displayedRecordingId) {
                                        vm.stopRecording()
                                    }
                                }
                            } else {
                                { if (!showSettings && !vm.recorderState.value.isRecording) requestCapture() }
                            }
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
            MistSnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).padding(
                    start = AppSpace.gutter + startInset, end = AppSpace.gutter + endInset,
                    bottom = when {
                        canShowRootDock -> bottomContentInset
                        playbackRecording != null -> maxOf(playbackDockHeight, navBottom) + 12.dp
                        else -> navBottom + 24.dp
                    }
                )
            )
        }
    }
    if (showMicSettings) {
        DshConfirmSheet(
            title = "Microphone access is off",
            message = "Open app settings, go to Permissions, and allow Microphone. Then return and tap Record.",
            confirmLabel = "Open settings",
            danger = false,
            onDismiss = { showMicSettings = false },
            onConfirm = {
                showMicSettings = false
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                runCatching { context.startActivity(intent) }
                    .onFailure { vm.showMessage("Open Android Settings, then Apps → LectureShelf → Permissions.") }
            }
        )
    }
}

/**
 * Two adjacent visual pages share ONE displacement during the crossover. No alpha
 * reset / per-page replay, so a quick reversal never teleports either page.
 * Only the selected, uncovered page may own input, focus, dialogs or callbacks.
 * Once settled the departing subtree is disposed (its saveable scroll state survives).
 */
@Composable
private fun MistTabPage(
    pages: SaveableStateHolder,
    tab: Int,
    reduced: Boolean,
    revealed: Boolean,
    depthCovered: Boolean,
    content: @Composable (page: Int, interactive: Boolean) -> Unit
) {
    val snap = reduced || !revealed
    // Switching animationSpec alone doesn't cancel an existing animateFloatAsState
    // target. Recreate the axis when it becomes hidden or motion is disabled, so
    // rapidly uncovering the page cannot revive an obsolete mid-slide coordinate.
    val moving = key(snap) {
        animateFloatAsState(targetValue = tab.toFloat(), animationSpec = tabAxisSpec(snap),
            label = "Root tab axis")
    }
    val focus = LocalFocusManager.current
    var lastTab by remember { mutableIntStateOf(tab) }
    LaunchedEffect(tab) {
        if (lastTab != tab) focus.clearFocus(force = true)
        lastTab = tab
    }
    val readingDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val covered by animateFloatAsState(if (!depthCovered || reduced) 0f else 1f,
        animationSpec = DshMotion.thumbSpring(reduced), label = "Page depth")
    // DerivedState tracks only membership, not each frame of translation. Motion is
    // applied by the graphics layer, so neither LazyColumn relayouts on every frame.
    Box(Modifier.fillMaxSize().clipToBounds()) {
        for (page in 0..1) key(page) {
            val shown by remember(page, tab, reduced, revealed) {
                derivedStateOf { tabPageVisible(page, tab, moving.value, reduced || !revealed) }
            }
            if (shown) {
                val interactive = tabPageInteractive(page, tab, revealed)
                pages.SaveableStateProvider(page) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            val position = if (reduced || !revealed) tab.toFloat() else moving.value
                            translationX = tabAxisOffset(page, position, size.width, readingDirection)
                            translationY = if (reduced) 0f else -6.dp.toPx() * covered
                        }.then(if (interactive) Modifier else Modifier
                            .clearAndSetSemantics { hideFromAccessibility() }
                            .focusProperties { canFocus = false }
                            .onPreviewKeyEvent { true }
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            })
                    ) { content(page, interactive) }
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
    // The covered root supplies the return motion. Dispose immediately on dismissal: keeping a
    // departing page alive would also retain its MediaPlayer, BackHandlers,
    // sheet actions and (potentially) a second active capture strip.
    if (!visible) return
    val entered = remember { MutableTransitionState(reduced).apply { targetState = true } }
    val rise = with(LocalDensity.current) { 14.dp.roundToPx() }
    val enterMs = if (reduced) 0 else 220
    AnimatedVisibility(
        visibleState = entered,
        enter = slideInVertically(tween(enterMs, easing = DshMotion.GlideEasing)) { rise } +
            fadeIn(tween(enterMs, easing = DshMotion.GlideEasing)),
        exit = ExitTransition.None,
        content = content
    )
}
