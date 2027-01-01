package com.ryno.classrecorder.ui.screens

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.ui.graphics.graphicsLayer
import com.ryno.classrecorder.ui.theme.DshMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.geometry.Offset
import com.ryno.classrecorder.ui.components.ListPageRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.ui.components.AppPage
import com.ryno.classrecorder.ui.components.DshBackdrop
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.CodeWell
import com.ryno.classrecorder.ui.components.DshConfirmSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.DshTextField
import com.ryno.classrecorder.ui.components.GlassIconButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.ListPageCard
import com.ryno.classrecorder.ui.components.OverviewGlyph
import com.ryno.classrecorder.ui.components.PageHero
import com.ryno.classrecorder.ui.components.PillSegment
import com.ryno.classrecorder.ui.components.SegmentedPill
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private val SPEED_SEGMENTS = listOf(
    PillSegment(0.5f, "0.5×"),
    PillSegment(1.0f, "1×"),
    PillSegment(1.25f, "1.25×"),
    PillSegment(1.5f, "1.5×"),
    PillSegment(2.0f, "2×")
)

/**
 * Full-screen lecture playback & note editor built on DSH Go's [AppPage] + [PageHero].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaybackScreen(
    recording: RecordingRecord,
    onDismiss: () -> Unit,
    onUpdateNotes: (String, String, List<String>) -> Unit,
    onDeleteRecording: (String) -> Unit,
    onExportRecording: (RecordingRecord, Uri) -> Unit = { _, _ -> },
    isExporting: Boolean = false,
    onShowMessage: (String) -> Unit = {},
    captureStrip: (@Composable () -> Unit)? = null,
    onCombineWithOthers: ((String) -> Unit)? = null,
    onDockHeightChanged: (Dp) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val mono = ClassRecorderTheme.mono
    val reduced = ClassRecorderTheme.reducedMotion

    var isPlaying by remember(recording.id) { mutableStateOf(false) }
    var isScrubbing by remember(recording.id) { mutableStateOf(false) }
    var currentPosMs by remember(recording.id) { mutableLongStateOf(0L) }
    var durationMs by remember(recording.id) { mutableLongStateOf(recording.durationMs.coerceAtLeast(1L)) }
    var speed by remember(recording.id) { mutableFloatStateOf(1.0f) }
    var showNotesSheet by rememberSaveable(recording.id) { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable(recording.id) { mutableStateOf(false) }
    var decodedPeaks by remember(recording.id) { mutableStateOf<List<Float>>(emptyList()) }
    var fileExists by remember(recording.filePath) { mutableStateOf(true) }
    var fileSizeLabel by remember(recording.filePath) { mutableStateOf("…") }
    var lastScrubSeekUptimeMs by remember { mutableLongStateOf(0L) }

    val fileName = remember(recording.filePath) { File(recording.filePath).name }
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val audioAttributes = remember {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    val exportAudioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/mp4")
    ) { uri: Uri? ->
        if (uri != null) {
            onExportRecording(recording, uri)
        }
    }

    LaunchedEffect(recording.id, recording.filePath) {
        val (exists, sizeStr) = withContext(Dispatchers.IO) {
            val f = File(recording.filePath)
            val len = f.length()
            val ok = f.isFile && len > 0L
            ok to (if (ok) UiFormatters.formatFileSize(len) else "Unavailable")
        }
        fileExists = exists
        fileSizeLabel = sizeStr
        decodedPeaks = AudioWaveformDecoder.extractPeaks(recording.filePath, bucketCount = 72)
    }

    var mediaPlayerRef by remember(recording.id) { mutableStateOf<MediaPlayer?>(null) }
    var isPrepared by remember(recording.id) { mutableStateOf(false) }

    val audioFocusRequest = remember(audioAttributes, recording.id) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                ) {
                    runCatching {
                        mediaPlayerRef?.let { mp ->
                            if (mp.isPlaying) mp.pause()
                        }
                    }
                    isPlaying = false
                }
            }
            .build()
    }

    fun abandonAudioFocus() {
        runCatching { audioManager?.abandonAudioFocusRequest(audioFocusRequest) }
    }

    fun pausePlayback() {
        val mp = mediaPlayerRef
        runCatching {
            if (mp != null && mp.isPlaying) {
                mp.pause()
            }
        }
        isPlaying = false
        abandonAudioFocus()
    }

    fun releaseMediaPlayer() {
        val mp = mediaPlayerRef
        isPrepared = false
        isPlaying = false
        mediaPlayerRef = null
        abandonAudioFocus()
        if (mp != null) {
            runCatching {
                mp.setOnPreparedListener(null)
                mp.setOnCompletionListener(null)
                mp.setOnErrorListener(null)
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
    }

    DisposableEffect(lifecycleOwner, recording.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                pausePlayback()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(recording.id, recording.filePath) {
        val mp = runCatching { MediaPlayer() }.getOrNull()
        if (mp == null) {
            isPrepared = false
            onShowMessage("Couldn't open the audio player.")
            return@DisposableEffect onDispose {}
        }
        mediaPlayerRef = mp
        isPrepared = false
        runCatching {
            mp.setAudioAttributes(audioAttributes)
            mp.setDataSource(recording.filePath)
            mp.setOnPreparedListener { prepared ->
                if (mediaPlayerRef === prepared) {
                    runCatching { prepared.duration.toLong().coerceAtLeast(1L) }
                        .onSuccess { durationMs = it; isPrepared = true }
                        .onFailure { releaseMediaPlayer(); onShowMessage("Couldn't play recording") }
                }
            }
            mp.setOnCompletionListener { completed ->
                if (mediaPlayerRef === completed) {
                    isPlaying = false
                    currentPosMs = durationMs
                    abandonAudioFocus()
                }
            }
            mp.setOnErrorListener { failed, _, _ ->
                if (mediaPlayerRef === failed) {
                    releaseMediaPlayer()
                    onShowMessage("Couldn't play recording")
                }
                true
            }
            mp.prepareAsync()
        }.onFailure {
            if (mediaPlayerRef === mp) {
                releaseMediaPlayer()
                onShowMessage("Couldn't play recording")
            }
        }
        onDispose {
            releaseMediaPlayer()
        }
    }

    LaunchedEffect(recording.id, isPlaying) {
        while (isPlaying) {
            val mp = mediaPlayerRef
            if (mp != null && isPrepared && !isScrubbing) {
                runCatching {
                    currentPosMs = mp.currentPosition.toLong().coerceIn(0L, durationMs)
                }
            }
            delay(32L)
        }
    }

    fun togglePlayPause() {
        val mp = mediaPlayerRef ?: return
        if (!isPrepared) return
        runCatching {
            if (mp.isPlaying) {
                pausePlayback()
            } else {
                val focusResult = audioManager?.requestAudioFocus(audioFocusRequest)
                    ?: AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    onShowMessage("Couldn't start playback. Try again.")
                    return
                }
                if (currentPosMs >= durationMs - 150L) {
                    mp.seekTo(0)
                    currentPosMs = 0L
                }
                // Always apply the selected rate, including when returning to 1× while paused.
                runCatching { mp.playbackParams = PlaybackParams().setSpeed(speed) }
                mp.start()
                isPlaying = true
            }
        }.onFailure {
            isPlaying = false
            abandonAudioFocus()
            onShowMessage("Couldn't play recording")
        }
    }

    fun seekTo(targetMs: Long, force: Boolean = true) {
        val clamped = targetMs.coerceIn(0L, durationMs)
        currentPosMs = clamped
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastScrubSeekUptimeMs < 80L) return
        lastScrubSeekUptimeMs = now
        val mp = mediaPlayerRef ?: return
        if (isPrepared) {
            runCatching { mp.seekTo(clamped.toInt()) }
        }
    }

    fun applySpeed(next: Float) {
        speed = next
        val mp = mediaPlayerRef ?: return
        if (isPrepared) runCatching {
            if (mp.isPlaying) mp.playbackParams = PlaybackParams().setSpeed(next)
        }.onFailure {
            pausePlayback()
            onShowMessage("Couldn't change playback speed")
        }
    }

    val courseTitle = recording.courseName.ifBlank { "Uncategorized" }
    val progress = (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    val currentDisplaySeconds = currentPosMs / 1000L

    // The prototype displays a relative date and a human duration. Internal timetable
    // slot identifiers (manual-UUID, import IDs) are not user-facing period names.
    val heroSubtitle = remember(recording.startedAt, durationMs) {
        val date = if (recording.startedAt > 0L) LibraryPresentation.dayLabel(UiFormatters.toLocalDate(recording.startedAt)) else ""
        listOfNotNull(date.takeIf { it.isNotBlank() }?.let { "$it, ${UiFormatters.formatClockTime(recording.startedAt)}" },
            LibraryPresentation.durationLabel(durationMs)).joinToString(" · ")
    }

    var showMore by rememberSaveable(recording.id) { mutableStateOf(false) }
    var showSpeed by rememberSaveable(recording.id) { mutableStateOf(false) }
    var showFile by rememberSaveable(recording.id) { mutableStateOf(false) }
    var newMarkAt by rememberSaveable(recording.id) { mutableStateOf<Long?>(null) }
    var notePage by rememberSaveable(recording.id, recording.notes) { mutableIntStateOf(0) }
    val notePreview = remember(recording.notes, notePage) { PlaybackNotePages.preview(recording.notes, notePage) }
    val noteLines = remember(notePreview) { notePreview.lines.map { it to CaptureMarks.parseLine(it) } }
    val marks by produceState<List<Long>>(emptyList(), recording.notes, durationMs) {
        val duration = durationMs
        value = withContext(Dispatchers.Default) { PlaybackNotePages.markers(recording.notes, duration) }
    }
    fun startExport() {
        if (isExporting) return
        if (!fileExists) { onShowMessage("The audio file is unavailable"); return }
        val safe = UiFormatters.sanitizePathSegment(fileName, "recording.m4a")
        val name = if (safe.endsWith(".m4a", ignoreCase = true)) safe else "$safe.m4a"
        runCatching { exportAudioLauncher.launch(name) }.onFailure { onShowMessage("No file picker available to save recording") }
    }

    // The controls are siblings of AppPage. The route owns one full-screen backdrop,
    // otherwise the translucent transport would reveal the underlying Recordings list.
    DshBackdrop(Modifier.fillMaxSize()) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compact = maxHeight < 480.dp
        val stripLimit = maxHeight * .32f
        val viewportHeight = maxHeight
        val viewportWidth = maxWidth
        val density = LocalDensity.current
        Column(Modifier.fillMaxSize()) {
            AppPage(title = courseTitle, onBack = onDismiss, sharedBackdrop = true, modifier = Modifier.weight(1f).onSizeChanged {
                // The sibling transport and optional live strip occupy the rest of this column.
                onDockHeightChanged((viewportHeight - with(density) { it.height.toDp() }).coerceAtLeast(0.dp))
            },
                actions = {
                    GlassIconButton(icon = DshIcons.MoreVertical, contentDescription = "Recording options", onClick = { showMore = true },
                        tier = GlassTier.Pill, iconTint = scheme.onSurfaceVariant)
                }, hero = {
                    MistRecordingIdentityHeader(courseTitle, heroSubtitle,
                        Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 22.dp))
                }) {
                item(key = "notes") {
                    ListPageCard(modifier = Modifier.padding(horizontal = 20.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Notes", style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp), modifier = Modifier.weight(1f))
                            DshSecondaryButton(label = "Edit", onClick = { showNotesSheet = true })
                        }
                        if (noteLines.isEmpty()) Text("No notes yet. Tap Add note while listening to save a timestamped note.",
                            color = dsh.textTertiary, modifier = Modifier.padding(vertical = 12.dp))
                        noteLines.forEach { (text, parsed) ->
                            if (parsed == null) Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
                                modifier = Modifier.padding(vertical = 8.dp))
                            else {
                                val (at, note) = parsed
                                val time = UiFormatters.formatDuration(at)
                                Row(modifier = Modifier.fillMaxWidth()
                                    .clickable(enabled = fileExists && isPrepared && at in 0..durationMs,
                                        role = Role.Button, onClickLabel = "Jump to $time") { seekTo(at) }
                                    .defaultMinSize(minHeight = 48.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(Modifier.defaultMinSize(minWidth = 58.dp, minHeight = 32.dp)
                                        .clip(RoundedCornerShape(8.dp)).background(scheme.primaryContainer)
                                        .padding(horizontal = 10.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                        Text(time, color = scheme.onPrimaryContainer,
                                            style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp).tabular())
                                    }
                                    Text(note.ifBlank { "Timestamped note" },
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
                                        modifier = Modifier.weight(1f).padding(top = 3.dp))
                                }
                            }
                        }
                        if (notePage > 0 || notePreview.hasNext) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DshSecondaryButton(label = "Previous notes", enabled = notePage > 0, onClick = { notePage-- })
                            DshSecondaryButton(label = "Next notes", enabled = notePreview.hasNext, onClick = { notePage++ })
                        }
                        if (recording.tags.isNotEmpty()) {
                            val fill = scheme.onSurface.copy(alpha = if (ClassRecorderTheme.surfaces.darkTheme) .08f else .055f)
                            FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                val labels = recording.tags.take(24).map { "#" + it.removePrefix("#").take(80) } +
                                    (if (recording.tags.size > 24) listOf("…") else emptyList())
                                labels.forEach { label ->
                                    Box(Modifier.defaultMinSize(minHeight = 32.dp).clip(RoundedCornerShape(8.dp))
                                        .background(fill).padding(horizontal = 12.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                        Text(label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                item(key = "file_details") {
                    val arrow by animateFloatAsState(if (showFile) 90f else 0f,
                        animationSpec = DshMotion.standardTween(reduced), label = "fileDetailsChevron")
                    ListPageCard(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        contentPadding = PaddingValues(0.dp)) {
                        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp)
                            .clickable(role = Role.Button, onClickLabel = if (showFile) "Collapse file details" else "Expand file details") {
                                showFile = !showFile
                            }.padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("File details", style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp), modifier = Modifier.weight(1f))
                            Icon(DshIcons.ChevronRight, if (showFile) "Collapse" else "Expand", tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = arrow })
                        }
                        // Keep only the current actions accessible even while their container shrinks.
                        Column(Modifier.fillMaxWidth().animateContentSize(DshMotion.standardTween(reduced))) {
                            if (showFile) {
                                CodeWell(label = "Audio file", text = fileName, onCopy = {
                                    UiFormatters.copyToClipboard(context, "Filename", fileName); onShowMessage("Copied filename")
                                })
                                ListPageRow(title = "File size", meta = fileSizeLabel, showChevron = false)
                                ListPageRow(title = "Format", meta = "AAC audio (.m4a)", showChevron = false)
                                if (recording.room.isNotBlank()) ListPageRow(title = "Room", meta = recording.room, showChevron = false)
                                if (recording.teacher.isNotBlank()) ListPageRow(title = "Teacher", subtitle = recording.teacher, showChevron = false)
                                recording.slot.takeIf { it.isNotBlank() && it.all(Char::isDigit) }?.let {
                                    ListPageRow(title = "Period", meta = it, showChevron = false)
                                }
                            }
                        }
                    }
                }
            }

            if (captureStrip != null) Box(Modifier.fillMaxWidth().heightIn(max = stripLimit)
                .verticalScroll(rememberScrollState()).padding(horizontal = AppSpace.gutter)) { captureStrip() }
            GlassSurface(modifier = Modifier.fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp,
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp),
                tier = GlassTier.Chrome, shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = if (compact) 8.dp else 12.dp)) {
                Column {
                    Box(Modifier.fillMaxWidth().height(if (compact) 44.dp else 56.dp)) {
                        ScrubWaveformCanvas(peaks = decodedPeaks, progress = progress, enabled = fileExists && isPrepared,
                            onScrub = { frac -> isScrubbing = true; seekTo((frac * durationMs).toLong(), force = false) },
                            onScrubFinished = { seekTo(currentPosMs); isScrubbing = false },
                            playedColor = scheme.primary, unplayedColor = dsh.textTertiary.copy(alpha = .55f),
                            playheadColor = scheme.onSurface, modifier = Modifier.fillMaxSize())
                        val markerColor = dsh.danger
                        Canvas(Modifier.matchParentSize()) {
                            val r = 3.dp.toPx()
                            marks.forEach { ms ->
                                val x = (ms.toFloat() / durationMs.coerceAtLeast(1L)) * size.width
                                drawCircle(markerColor, radius = r,
                                    center = Offset(x.coerceIn(r, (size.width - r).coerceAtLeast(r)), r))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        val readout = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tabular()
                        Text(UiFormatters.formatDuration(currentDisplaySeconds * 1000L), style = readout, color = scheme.onSurfaceVariant)
                        Text(UiFormatters.formatDuration(durationMs), style = readout, color = scheme.onSurfaceVariant)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly) {
                        Column(Modifier.weight(1f).defaultMinSize(minHeight = 56.dp)
                            .clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClickLabel = "Playback speed") { showSpeed = true },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text(SPEED_SEGMENTS.firstOrNull { it.value == speed }?.label ?: "${speed}×",
                                style = MaterialTheme.typography.titleMedium.tabular(), maxLines = 1)
                            Text("Speed", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                        MistPlaybackSkip(DshIcons.Replay5, "Rewind 5 seconds", Modifier.weight(1f),
                            enabled = fileExists && isPrepared, onClick = { seekTo(currentPosMs - 5_000) })
                        val transportTouch = remember { MutableInteractionSource() }
                        val transportPressed by transportTouch.collectIsPressedAsState()
                        val transportScale by animateFloatAsState(
                            if (transportPressed && !reduced) .95f else 1f,
                            animationSpec = DshMotion.pressSpring(reduced), label = "playPausePress")
                        val playSize = if (viewportWidth < 340.dp || compact) 56.dp else 68.dp
                        Box(Modifier.size(playSize)
                            .clickable(interactionSource = transportTouch, indication = null,
                                enabled = fileExists && isPrepared, role = Role.Button, onClick = ::togglePlayPause)
                            .graphicsLayer { scaleX = transportScale; scaleY = transportScale }
                            .clip(CircleShape)
                            .background(if (isPrepared && fileExists) scheme.primary else scheme.surfaceVariant)
                            .indication(transportTouch, ripple()),
                            contentAlignment = Alignment.Center) {
                            Icon(if (isPlaying) DshIcons.Pause else DshIcons.PlayArrow,
                                if (isPlaying) "Pause" else "Play", modifier = Modifier.size(34.dp),
                                tint = if (isPrepared && fileExists) scheme.onPrimary else dsh.textDisabled)
                        }
                        MistPlaybackSkip(DshIcons.Forward10, "Forward 10 seconds", Modifier.weight(1f),
                            enabled = fileExists && isPrepared, onClick = { seekTo(currentPosMs + 10_000) })
                        Column(Modifier.weight(1f).defaultMinSize(minHeight = 56.dp)
                            .clip(RoundedCornerShape(12.dp)).clickable(enabled = fileExists && isPrepared, role = Role.Button,
                                onClickLabel = "Add note at this moment") { newMarkAt = currentPosMs },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(DshIcons.EditNote, null, modifier = Modifier.size(24.dp),
                                tint = if (fileExists && isPrepared) scheme.onSurfaceVariant else dsh.textDisabled)
                            Text("Add note", style = MaterialTheme.typography.bodySmall,
                                color = if (fileExists && isPrepared) scheme.onSurfaceVariant else dsh.textDisabled)
                        }
                    }
                }
            }
        }
    }
    }

    if (showMore) RecordingOptionsSheet(recording, onDismiss = { showMore = false },
        onOpen = { showMore = false; showNotesSheet = true }, onExport = { showMore = false; startExport() },
        onCombine = onCombineWithOthers?.let { combine -> { showMore = false; combine(recording.id) } },
        onDelete = { showMore = false; showDeleteDialog = true }, openLabel = "Edit notes and tags")
    if (showSpeed) AppSheet(title = "Playback speed", onDismiss = { showSpeed = false }) {
        SegmentedPill(segments = SPEED_SEGMENTS, selected = speed, onSelect = ::applySpeed,
            modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpace.sheetGutter))
    }
    newMarkAt?.let { at ->
        var thought by rememberSaveable(recording.id, at) { mutableStateOf("") }
        AppSheet(title = "Note at ${UiFormatters.formatDuration(at)}", onDismiss = { newMarkAt = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = AppSpace.sheetGutter),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DshTextField(value = thought, onValueChange = { if (it.length <= 4096) thought = it else onShowMessage("For longer notes, tap Edit in the Notes section.") }, label = "Note", placeholder = "Add a note…")
                DshPrimaryButton(label = "Save note", onClick = {
                    val line = CaptureMarks.formatLine(at, thought)
                    val separator = if (recording.notes.isBlank() || recording.notes.endsWith("\n")) "" else "\n"
                    onUpdateNotes(recording.id, recording.notes + separator + line, recording.tags)
                    newMarkAt = null
                }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    if (showNotesSheet) {
        NotesEditorSheet(
            recordingId = recording.id,
            initialNotes = recording.notes,
            initialTags = recording.tags,
            onSave = { notes, tags ->
                onUpdateNotes(recording.id, notes, tags)
                showNotesSheet = false
            },
            onDismiss = { showNotesSheet = false }
        )
    }

    if (showDeleteDialog) {
        DshConfirmSheet(
            title = "Delete recording?",
            message = "“$fileName” will be permanently deleted from device storage.",
            confirmLabel = "Delete",
            danger = true,
            onConfirm = {
                showDeleteDialog = false
                releaseMediaPlayer()
                onDeleteRecording(recording.id)
                onDismiss()
            },
            onDismiss = { showDeleteDialog = false }
        )
    }
}

@Composable
private fun MistPlaybackSkip(icon: ImageVector, label: String, modifier: Modifier,
    enabled: Boolean, onClick: () -> Unit) {
    Box(modifier.defaultMinSize(minHeight = 48.dp).clip(CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else ClassRecorderTheme.dshColors.textDisabled,
            modifier = Modifier.size(28.dp))
    }
}

internal class PlaybackNotesDraft(val id: String, text: String, tags: List<String>) {
    val pages = PlaybackNotePages.chunks(text).toMutableStateList()
    val labels = tags.toMutableStateList()
    var page by mutableIntStateOf(0)
    var tagPage by mutableIntStateOf(0)
    var tagInput by mutableStateOf("")
    fun replacePage(text: String) {
        val parts = PlaybackNotePages.chunks(text)
        pages[page] = parts.first()
        if (parts.size > 1) pages.addAll(page + 1, parts.drop(1))
    }
    // Large drafts survive activity re-creation in the view model, never in a Binder bundle.
    // A real process death restores only a small draft, or the full last saved database entry.
    fun smallSave(): List<String> {
        val size = pages.sumOf { it.length.toLong() } + labels.sumOf { it.length.toLong() + 8 } + tagInput.length
        return if (size <= PlaybackNotePages.STATE_BUDGET) listOf(pages.joinToString(""), tagInput) + labels else emptyList()
    }
}

internal class PlaybackNotesDraftHolder : ViewModel() {
    var current: PlaybackNotesDraft? = null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotesEditorSheet(
    recordingId: String,
    initialNotes: String,
    initialTags: List<String>,
    onSave: (String, List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val holder: PlaybackNotesDraftHolder = viewModel()
    val draft = rememberSaveable(recordingId, saver = listSaver(
        save = { it: PlaybackNotesDraft -> it.smallSave() },
        restore = { saved: List<String> ->
            (holder.current?.takeIf { it.id == recordingId } ?: saved.takeIf { it.size >= 2 }?.let {
                PlaybackNotesDraft(recordingId, it[0], it.drop(2)).apply { tagInput = it[1] }
            })?.also { holder.current = it }
        }
    )) {
        holder.current?.takeIf { it.id == recordingId } ?: PlaybackNotesDraft(recordingId, initialNotes, initialTags).also { holder.current = it }
    }
    val tags = draft.labels
    var tagInput by draft::tagInput
    var requestedInitialFocus by rememberSaveable(recordingId) { mutableStateOf(false) }
    val notesFocusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(recordingId) {
        if (!requestedInitialFocus) {
            requestedInitialFocus = true
            delay(150L)
            runCatching { notesFocusRequester.requestFocus() }
        }
    }

    fun addTag() {
        val cleaned = tagInput.trim().removePrefix("#").trim()
        if (cleaned.isNotEmpty() && !tags.contains(cleaned)) {
            tags.add(cleaned)
        }
        tagInput = ""
    }

    AppSheet(
        onDismiss = { holder.current = null; onDismiss() },
        title = "Notes & tags"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = AppSpace.sheetGutter),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (draft.pages.size > 1) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshSecondaryButton(label = "Previous", enabled = draft.page > 0, onClick = { draft.page-- })
                Text("${draft.page + 1}/${draft.pages.size}")
                DshSecondaryButton(label = "Next", enabled = draft.page < draft.pages.lastIndex, onClick = { draft.page++ })
            }
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) { DshTextField(
                value = draft.pages[draft.page],
                onValueChange = draft::replacePage,
                modifier = Modifier.focusRequester(notesFocusRequester),
                label = "Lecture notes",
                placeholder = "Key takeaways, exam topics, timestamps…",
                singleLine = false,
                minLines = 4,
                maxLines = 8
            ) }

            DshTextField(
                value = tagInput,
                onValueChange = { tagInput = it.take(256) },
                label = "Tags",
                placeholder = "Add a tag (e.g. midterm, ch4)",
                imeAction = ImeAction.Done,
                onImeAction = ::addTag,
                trailing = {
                    GlassIconButton(
                        icon = DshIcons.Add,
                        contentDescription = "Add tag",
                        onClick = ::addTag,
                        tier = GlassTier.Pill,
                        visualSize = 36.dp,
                        iconSize = 18.dp
                    )
                }
            )

            if (tags.isNotEmpty()) {
                if (tags.size > 24) Row {
                    DshSecondaryButton(label = "Previous tags", enabled = draft.tagPage > 0, onClick = { draft.tagPage-- })
                    DshSecondaryButton(label = "Next tags", enabled = draft.tagPage < tags.lastIndex / 24, onClick = { draft.tagPage++ })
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val tagPage = minOf(draft.tagPage, tags.lastIndex.coerceAtLeast(0) / 24)
                    tags.drop(tagPage * 24).take(24).forEach { tag ->
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(AppShape.radiusLg)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Remove $tag",
                                    onClick = { tags.remove(tag) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            GlassSurface(
                                tier = GlassTier.Pill,
                                shape = AppShape.radiusLg,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "#$tag",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = scheme.onSurfaceVariant
                                    )
                                    Icon(
                                        imageVector = DshIcons.Close,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = scheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            DshPrimaryButton(
                label = "Save changes",
                onClick = { onSave(draft.pages.joinToString(""), tags.toList()); holder.current = null },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
