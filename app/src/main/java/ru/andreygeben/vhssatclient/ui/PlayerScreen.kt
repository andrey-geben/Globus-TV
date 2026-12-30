package ru.andreygeben.vhssatclient.ui

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.CircularProgressIndicator
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.andreygeben.vhssatclient.globus.ArchiveGuide
import ru.andreygeben.vhssatclient.data.Channel
import ru.andreygeben.vhssatclient.globus.GlobusEntry
import ru.andreygeben.vhssatclient.globus.GlobusHealth
import ru.andreygeben.vhssatclient.globus.GlobusSource
import ru.andreygeben.vhssatclient.globus.TimeShift
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val PLAYER_TAG = "GlobusPlayer"
private const val PANEL_AUTO_CLOSE_MS = 5_000L
private const val MANUAL_MOVE_STEP_DP = 8
private const val ACTION_ARCHIVE = "Архив"
private const val ACTION_LIVE = "В эфир"

@Composable
fun PlayerScreen(
    channel: Channel,
    serverUrl: String,
    onBack: () -> Unit,
    onNextChannel: () -> Unit,
    onPrevChannel: () -> Unit,
    streamUrl: String? = null,
    streamHeaders: Map<String, String> = emptyMap(),
    /** Original playlist URL; used to re-resolve a muxed-audio media playlist. */
    streamSourceUrl: String? = null,
    /** Same playlist entry: carries optional provider archive metadata (never bundled). */
    archiveEntry: GlobusEntry? = null,
    cameras: List<CameraConfig> = emptyList(),
    loop: Boolean = false
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val frameStore = remember { FrameGeometryStore(context) }
    // One screen-wide profile for ALL channels (never keyed by channel id).
    var profile by remember { mutableStateOf(frameStore.load()) }
    var panelOpen by remember { mutableStateOf(false) }
    var panelOnActions by remember { mutableStateOf(false) }
    var actionIndex by remember { mutableStateOf(0) }
    var manualEditing by remember { mutableStateOf(false) }
    var manualDraft by remember { mutableStateOf<Quad?>(null) }
    var manualCorner by remember { mutableStateOf(0) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var videoAspect by remember { mutableStateOf(FRAME_ASPECT_16_9) }
    var activityTick by remember { mutableStateOf(0) }
    var statusNote by remember { mutableStateOf<String?>(null) }
    var showOverlay by remember(channel.id) { mutableStateOf(true) }
    val rootFocus = remember { FocusRequester() }
    val keyStepPx = with(density) { MANUAL_MOVE_STEP_DP.dp.toPx() }
    val initialUrl = streamUrl ?: "${serverUrl.trimEnd('/')}/hls/${channel.id}/index.m3u8"
    var playbackUrl by remember(channel.id, initialUrl) { mutableStateOf(initialUrl) }
    var isForeground by remember { mutableStateOf(true) }
    var ready by remember(channel.id) {
        mutableStateOf(streamUrl != null || !channel.onDemand || channel.running)
    }
    var audioIssue by remember { mutableStateOf<String?>(null) }
    var activeCamera by remember { mutableStateOf<CameraConfig?>(null) }
    var cameraFullscreen by remember { mutableStateOf(false) }
    val cameraScope = rememberCoroutineScope()
    var ptzSeq by remember { mutableStateOf(0) }
    // Provider-side TV archive (time shift). OK still opens the frame geometry
    // panel; Archive is an action inside that panel.
    var archivePlaybackUrl by remember(channel.id) { mutableStateOf<String?>(null) }
    var archiveStartSec by remember(channel.id) { mutableStateOf<Long?>(null) }
    var archivePickerOpen by remember { mutableStateOf(false) }
    var archiveChoice by remember { mutableStateOf(0) }
    var archiveChecking by remember { mutableStateOf(false) }
    var archiveNote by remember { mutableStateOf<String?>(null) }
    var archiveNowSec by remember { mutableStateOf(System.currentTimeMillis() / 1000L) }
    var archiveRequestSeq by remember(channel.id) { mutableStateOf(0) }
    val archiveAvailable = TimeShift.available(archiveEntry)
    val archiveHasGuide = ArchiveGuide.hasGuide(archiveEntry)
    var archiveGuideDays by remember(channel.id) { mutableStateOf<Map<Int, List<ArchiveGuide.Program>>>(emptyMap()) }
    var archiveGuideDay by remember { mutableStateOf(0) }
    var archiveGuideIndex by remember { mutableStateOf(0) }
    var archiveGuideLoading by remember { mutableStateOf(false) }
    var archiveGuideReady by remember { mutableStateOf(false) }
    var archiveGuideError by remember { mutableStateOf<String?>(null) }
    var archiveProgramTitle by remember(channel.id) { mutableStateOf<String?>(null) }

    fun currentPanelActions(): List<String> {
        val actions = mutableListOf("Настроить углы", "Сбросить")
        if (archivePlaybackUrl != null) actions.add(ACTION_LIVE)
        else if (archiveAvailable) actions.add(ACTION_ARCHIVE)
        actions.add("Готово")
        return actions
    }

    fun returnToLive(note: String? = null) {
        archiveRequestSeq++
        archiveChecking = false
        archivePlaybackUrl = null
        archiveStartSec = null
        archiveProgramTitle = null
        archivePickerOpen = false
        archiveNote = null
        archiveGuideLoading = false
        archiveGuideReady = false
        archiveGuideError = null
        panelOpen = false
        manualEditing = false
        manualDraft = null
        panelOnActions = false
        statusNote = note
        showOverlay = false
        activityTick++
    }

    fun openArchivePicker() {
        if (!archiveAvailable || archiveChecking) return
        val seq = ++archiveRequestSeq
        archiveChecking = false
        archiveNote = null
        archiveChoice = archiveChoice.coerceIn(0, TimeShift.choices.size - 1)
        archiveGuideDay = 0
        archiveGuideIndex = 0
        archiveGuideDays = emptyMap()
        archiveGuideError = null
        archiveGuideReady = false
        archiveGuideLoading = archiveHasGuide
        if (archiveHasGuide) {
            val entry = archiveEntry
            cameraScope.launch {
                val loaded = mutableMapOf<Int, List<ArchiveGuide.Program>>()
                if (entry != null) {
                    for (day in 0..3) {
                        val list = ArchiveGuide.fetchDay(entry, day)
                        if (list.isNotEmpty()) loaded[day] = list
                    }
                }
                if (seq != archiveRequestSeq) return@launch
                archiveGuideDays = loaded
                archiveGuideLoading = false
                archiveGuideReady = true
                if (loaded.isEmpty()) {
                    archiveGuideError = "Программа передач недоступна — выберите смещение."
                } else {
                    val nowSec = System.currentTimeMillis() / 1000L
                    val today = loaded[0].orEmpty().filter { it.startSec <= nowSec }
                    val current = today.indexOfFirst { it.stopSec > nowSec }
                    archiveGuideIndex = if (current >= 0) current else today.lastIndex.coerceAtLeast(0)
                }
            }
        }
        archivePickerOpen = true
        panelOpen = false
        manualEditing = false
        manualDraft = null
        panelOnActions = false
        statusNote = null
        showOverlay = false
        activityTick++
    }

    fun closeArchivePicker(reopenPanel: Boolean) {
        archiveRequestSeq++
        archiveChecking = false
        archiveNote = null
        archivePickerOpen = false
        archiveGuideLoading = false
        if (reopenPanel) {
            panelOpen = true
            panelOnActions = true
            actionIndex = currentPanelActions().indexOf(ACTION_ARCHIVE).coerceAtLeast(0)
        }
        activityTick++
    }

    fun chooseArchive(offsetSec: Int) {
        if (archiveChecking || archivePlaybackUrl != null) return
        val entry = archiveEntry ?: return
        val now = System.currentTimeMillis() / 1000L
        val start = (now - offsetSec).coerceAtLeast(0L)
        val url = TimeShift.archiveUrl(entry, start, offsetSec.toLong() + 120L)
        if (url == null) {
            archiveNote = "Архив для этого канала недоступен"
            return
        }
        val seq = ++archiveRequestSeq
        archiveChecking = true
        archiveNote = "Проверяю архив…"
        cameraScope.launch {
            val ok = withContext(Dispatchers.IO) { TimeShift.probe(url, streamHeaders) }
            if (seq != archiveRequestSeq) return@launch
            archiveChecking = false
            if (!ok) {
                archiveNote = "Архив для этого канала сейчас недоступен. Остаёмся в эфире."
                return@launch
            }
            archiveProgramTitle = null
            archiveStartSec = start
            archivePlaybackUrl = url
            archivePickerOpen = false
            archiveNote = null
            panelOpen = false
            manualEditing = false
            manualDraft = null
            panelOnActions = false
            statusNote = null
            showOverlay = false
            archiveNowSec = System.currentTimeMillis() / 1000L
            activityTick++
            Log.i(PLAYER_TAG, "Archive playback started, offset=${offsetSec}s")
        }
    }

    fun chooseArchiveProgram(program: ArchiveGuide.Program) {
        if (archiveChecking || archivePlaybackUrl != null) return
        if (program.startSec > System.currentTimeMillis() / 1000L) return
        val entry = archiveEntry ?: return
        val duration = (program.stopSec - program.startSec).coerceAtLeast(30L)
        val url = TimeShift.archiveUrl(entry, program.startSec, duration)
        if (url == null) {
            archiveNote = "Архив этой передачи недоступен."
            return
        }
        val seq = ++archiveRequestSeq
        archiveChecking = true
        archiveNote = "Проверяю архив…"
        cameraScope.launch {
            val ok = withContext(Dispatchers.IO) { TimeShift.probe(url, streamHeaders) }
            if (seq != archiveRequestSeq) return@launch
            archiveChecking = false
            if (!ok) {
                archiveNote = "Архив этой передачи сейчас недоступен. Остаёмся в эфире."
                return@launch
            }
            archiveProgramTitle = program.title.take(70)
            archiveStartSec = program.startSec
            archivePlaybackUrl = url
            archivePickerOpen = false
            archiveNote = null
            panelOpen = false
            manualEditing = false
            manualDraft = null
            panelOnActions = false
            statusNote = null
            showOverlay = false
            archiveNowSec = System.currentTimeMillis() / 1000L
            activityTick++
            Log.i(PLAYER_TAG, "Archive program playback started")
        }
    }

    // Panel/helper actions. Mode changes are applied and saved immediately;
    // Back closes the panel/manual editor without ever zapping on its own.
    fun openPanel() {
        archivePickerOpen = false
        panelOpen = true
        manualEditing = false
        panelOnActions = false
        actionIndex = 0
        statusNote = profile.mode.description
        showOverlay = false
        activityTick++
    }

    fun closePanel() {
        panelOpen = false
        manualEditing = false
        manualDraft = null
        panelOnActions = false
        statusNote = null
        activityTick++
    }

    fun applyMode(mode: FrameMode) {
        if (profile.mode != mode) {
            profile = profile.copy(mode = mode)
            frameStore.saveMode(mode)
            Log.i(PLAYER_TAG, "Frame mode -> ${mode.name}")
        }
        if (mode != FrameMode.MANUAL) manualDraft = null
        statusNote = mode.description
        activityTick++
    }

    fun cycleMode(delta: Int) {
        val modes = FrameMode.values()
        val next = modes[(profile.mode.ordinal + delta + modes.size) % modes.size]
        applyMode(next)
    }

    fun resetAllFrames() {
        profile = frameStore.reset()
        manualDraft = null
        manualEditing = false
        panelOpen = true
        panelOnActions = false
        actionIndex = 0
        statusNote = "Сброшено: «Вписать» — общий профиль для всех каналов"
        activityTick++
        Log.i(PLAYER_TAG, "Frame profile reset -> FIT")
    }

    fun startManualEditing() {
        if (profile.mode != FrameMode.MANUAL) {
            profile = profile.copy(mode = FrameMode.MANUAL)
            frameStore.saveMode(FrameMode.MANUAL)
        }
        manualDraft = profile.manual
        manualCorner = 0
        manualEditing = true
        panelOnActions = false
        statusNote = null
        activityTick++
        Log.i(PLAYER_TAG, "Manual frame editor opened")
    }

    fun saveManualAndReturn() {
        val quad = manualDraft
        profile = if (quad != null) {
            frameStore.saveManual(quad)
            FrameProfile(FrameMode.MANUAL, quad)
        } else {
            frameStore.saveMode(FrameMode.MANUAL)
            profile.copy(mode = FrameMode.MANUAL)
        }
        manualEditing = false
        manualDraft = null
        panelOpen = true
        panelOnActions = false
        actionIndex = 0
        statusNote = if (quad != null) "Ручная подгонка сохранена · общий профиль" else "Ручной режим без изменений"
        activityTick++
        Log.i(PLAYER_TAG, "Manual frame saved")
    }

    fun runPanelAction(index: Int) {
        when (currentPanelActions().getOrNull(index)) {
            "Настроить углы" -> startManualEditing()
            "Сбросить" -> resetAllFrames()
            ACTION_ARCHIVE -> openArchivePicker()
            ACTION_LIVE -> returnToLive()
            else -> closePanel()
        }
    }

    fun moveCorner(index: Int, dxPx: Float, dyPx: Float) {
        val w = viewSize.width.toFloat()
        val h = viewSize.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val base = manualDraft ?: profile.manual ?: fitQuad(w, h, videoAspect)
        val moved = moveManualCorner(base, index, dxPx / w, dyPx / h, w, h) ?: return
        if (moved != base) {
            manualDraft = moved
            activityTick++
        }
    }

    fun openCamera(cam: CameraConfig) {
        if (cam.rtspUrl.isNullOrBlank() && cam.snapshotUrl.isNullOrBlank()) return
        val old = activeCamera
        if (old != null && old.id != cam.id && old.ptzSupported) {
            ptzSeq++
            cameraScope.launch(Dispatchers.IO) { runCatching { OnvifClient.ptzStop(old) } }
        }
        ptzSeq++
        activeCamera = cam
        cameraFullscreen = false
        panelOpen = false
        archivePickerOpen = false
        archiveChecking = false
        archiveRequestSeq++
        archiveGuideLoading = false
        manualEditing = false
        manualDraft = null
        panelOnActions = false
        statusNote = null
        showOverlay = false
        activityTick++
        Log.i(PLAYER_TAG, "Camera ${cam.number} opened in PiP")
    }

    fun closeCamera() {
        val cam = activeCamera ?: return
        ptzSeq++
        if (cam.ptzSupported) cameraScope.launch(Dispatchers.IO) { runCatching { OnvifClient.ptzStop(cam) } }
        activeCamera = null
        cameraFullscreen = false
        Log.i(PLAYER_TAG, "Camera closed")
    }

    fun sendPtz(cam: CameraConfig, pan: Float, tilt: Float) {
        if (!cam.ptzSupported) return
        val seq = ++ptzSeq
        cameraScope.launch {
            withContext(Dispatchers.IO) { runCatching { OnvifClient.ptzMove(cam, pan, tilt, 0f) } }
            delay(2_500)
            if (ptzSeq == seq) {
                withContext(Dispatchers.IO) { runCatching { OnvifClient.ptzStop(cam) } }
            }
        }
    }

    fun stopPtz(cam: CameraConfig) {
        if (!cam.ptzSupported) return
        ptzSeq++
        cameraScope.launch(Dispatchers.IO) { runCatching { OnvifClient.ptzStop(cam) } }
    }

    // System Back closes the camera first, then the panel/editor, never the channel.
    BackHandler {
        when {
            activeCamera != null -> closeCamera()
            manualEditing -> saveManualAndReturn()
            archivePickerOpen -> closeArchivePicker(reopenPanel = true)
            panelOpen -> closePanel()
            archivePlaybackUrl != null -> returnToLive("В эфир")
            else -> onBack()
        }
    }

    // The server client keeps the original per-player hint. Globus-TV instead
    // owns one session-wide Activity window flag (MainActivity.keepGlobusAwake),
    // so leaving this screen can never clear the awake flag for the rest of the app.
    if (!channel.standaloneMode) {
        DisposableEffect(hostView) {
            hostView.keepScreenOn = true
            onDispose {
                hostView.keepScreenOn = false
            }
        }
    }

    // On-demand streams need ~10-15s for FFmpeg to publish a mature live HLS
    // window. Warm the channel before ExoPlayer starts so its default HTTP
    // read timeout does not expire while the server is still preparing it.
    LaunchedEffect(channel.id) {
        if (!ready) {
            if (channel.sourceType != "ambient") {
                withContext(Dispatchers.IO) { warmOnDemand(initialUrl) }
            }
            ready = true
        }
    }

    // Some providers' multiplexed HLS masters declare only avc1 in CODECS.
    // Media3 then hides the real muxed MPEG audio track. GlobusHealth.probe
    // inspects the newest segment and returns a media-playlist URL only when
    // muxed audio was actually proven. Resolve it in parallel with startup and
    // reconnect to it (same stream, same decoder policy) instead of waiting
    // forever on a master that can never expose audio.
    LaunchedEffect(ready, channel.id, streamSourceUrl) {
        if (!ready) return@LaunchedEffect
        val origin = streamSourceUrl?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (playbackUrl != origin) return@LaunchedEffect
        val resolved = resolvePlaybackDirectUrl(origin, streamHeaders, channel.name)
        // Never replace the media while the user is watching the archive.
        if (archivePlaybackUrl == null && resolved != null && resolved != playbackUrl) {
            Log.i(PLAYER_TAG, "Resolved a muxed-audio media playlist for playback")
            playbackUrl = resolved
        }
    }

    // Info plaque is useful while tuning in, then it gets out of the picture.
    // It starts only after the stream is ready (not during the HLS preparation).
    // Menu/Info toggles it back on for another five seconds.
    LaunchedEffect(channel.id, ready, showOverlay) {
        if (ready && showOverlay) {
            kotlinx.coroutines.delay(5_000)
            showOverlay = false
        }
    }

    // Zapping while the panel is closed gets rid of any stale panel state.
    LaunchedEffect(channel.id) {
        activeCamera = null
        cameraFullscreen = false
        ptzSeq++
        archiveRequestSeq++
        archiveChecking = false
        archivePickerOpen = false
        archiveNote = null
        archivePlaybackUrl = null
        archiveStartSec = null
        archiveProgramTitle = null
        archiveGuideLoading = false
        archiveGuideReady = false
        archiveGuideError = null
        panelOpen = false
        manualEditing = false
        manualDraft = null
        panelOnActions = false
        actionIndex = 0
        statusNote = null
        activityTick++
    }

    // Put real focus on the full-screen player root. Without a focus target a
    // Compose onPreviewKeyEvent is never called and the TV remote stays silent
    // (this was the 1.1.12 bug: OK did not open the panel). Re-request it
    // whenever the panel/editor closes so keys can never get stranded on a
    // removed button.
    LaunchedEffect(ready, channel.id, panelOpen, manualEditing) {
        if (!ready) return@LaunchedEffect
        delay(40)
        runCatching { rootFocus.requestFocus() }
    }

    // Auto-close the mode panel after five idle seconds. The manual editor is
    // an explicit edit session (Back saves, Reset returns to Fit), so its
    // timer is suspended until the user is back in the panel.
    LaunchedEffect(panelOpen, manualEditing, activityTick) {
        if (panelOpen && !manualEditing) {
            delay(PANEL_AUTO_CLOSE_MS)
            if (panelOpen && !manualEditing) {
                panelOpen = false
                statusNote = null
            }
        }
    }

    if (!ready) {
        PreparingScreen(channel)
        return
    }

    // Reuse one ExoPlayer across channel zapping: releasing/creating audio
    // renderers for every channel can race audio focus and leave TV silent.
    // Explicitly initialise the native FFmpeg build and its MPEG-L2 capability probe
    // BEFORE ExoPlayer is constructed. This is the state present in the diagnostic
    // build where MP2 playback on Kino TV was confirmed audible on the TV.
    remember {
        runCatching {
            io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary.isAvailable()
            io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary.supportsFormat("audio/mpeg-L2")
        }
    }
    val exoPlayer = remember(streamHeaders) {
        val renderers = NextRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val builder = ExoPlayer.Builder(context, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true
            )
        if (streamHeaders.isNotEmpty()) {
            val http = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(20_000).setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(streamHeaders)
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(http))
        }
        builder.build().apply {
            setHandleAudioBecomingNoisy(true)
            volume = 1f
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }
    // Silent, in-place recovery for HLS streams whose MPEG-TS audio PID appears
    // after the first video segments or whose master playlist hides muxed audio.
    // The user opens the channel once; we never leave PlayerScreen or change
    // the decoder policy. Up to three recovery attempts are made; each one
    // re-resolves a media playlist when muxed audio is proven, otherwise it
    // reconnects the same URL before reporting a problem.
    fun startStream() {
        // A backgrounded Activity must never restart audio (including from the
        // delayed audio-recovery loop). ON_RESUME re-arms playback explicitly.
        if (!isForeground) return
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.volume = 1f
        exoPlayer.setMediaItem(MediaItem.fromUri(playbackUrl))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }
    fun startArchiveStream(url: String) {
        if (!isForeground) return
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
        exoPlayer.volume = 1f
        exoPlayer.setMediaItem(MediaItem.fromUri(url))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }
    fun seekArchive(deltaMs: Long) {
        if (archivePlaybackUrl == null) return
        val duration = exoPlayer.duration
        var target = (exoPlayer.currentPosition.coerceAtLeast(0L) + deltaMs).coerceAtLeast(0L)
        if (duration != C.TIME_UNSET && duration > 0) {
            target = target.coerceAtMost((duration - 700L).coerceAtLeast(0L))
        }
        exoPlayer.seekTo(target)
        archiveNowSec = System.currentTimeMillis() / 1000L
        activityTick++
    }
    // Leaving the app (Home, switching apps, a finished task) only stops the
    // Activity; it does not remove PlayerScreen from composition. Without this
    // observer ExoPlayer keeps the audio renderer playing in the background.
    DisposableEffect(lifecycleOwner, exoPlayer) {
        var resumeAfterBackground = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isForeground = false
                    resumeAfterBackground = exoPlayer.playWhenReady
                    if (resumeAfterBackground) {
                        exoPlayer.pause()
                        Log.i(PLAYER_TAG, "Lifecycle pause: playback paused, will resume after ON_RESUME")
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    isForeground = false
                    // Belt and braces: a delayed callback cannot leave sound on.
                    if (exoPlayer.playWhenReady) exoPlayer.pause()
                }
                Lifecycle.Event.ON_RESUME -> {
                    isForeground = true
                    if (resumeAfterBackground) {
                        resumeAfterBackground = false
                        if (archivePlaybackUrl == null) {
                            // For a live HLS channel reconnecting to the live edge
                            // is preferable to resuming a stale buffered position.
                            startStream()
                        } else {
                            exoPlayer.playWhenReady = true
                        }
                        Log.i(PLAYER_TAG, "Lifecycle resume: playback re-armed")
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(exoPlayer, playbackUrl, archivePlaybackUrl) {
        audioIssue = null
        val archive = archivePlaybackUrl
        if (archive != null) {
            Log.i(PLAYER_TAG, "Starting archive playback (VOD, extension renderer mode ON)")
            startArchiveStream(archive)
            return@LaunchedEffect
        }
        Log.i(PLAYER_TAG, "Starting playback (extension renderer mode ON, no PREFER)")
        startStream()
        // A relaxing clip may legitimately have no audio track; only live TV
        // needs the silent-audio recovery loop.
        if (channel.sourceType == "ambient") return@LaunchedEffect
        var retries = 0
        while (true) {
            delay(if (retries == 0) 18_000L else 8_000L)
            val tracks = exoPlayer.currentTracks
            if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) return@LaunchedEffect
            if (retries >= 3) {
                audioIssue = "Звук не появился после трёх автоматических попыток. Видео доступно без звука."
                Log.w(PLAYER_TAG, "Audio recovery exhausted after 3 attempts")
                return@LaunchedEffect
            }
            retries++
            Log.i(PLAYER_TAG, "Audio group missing; recovery attempt $retries/3")
            val origin = streamSourceUrl?.takeIf { it.isNotBlank() }
            val resolved = if (origin != null) {
                resolvePlaybackDirectUrl(origin, streamHeaders, channel.name)
            } else {
                null
            }
            if (resolved != null && resolved != playbackUrl) {
                Log.i(PLAYER_TAG, "Switching to resolved muxed-audio media playlist")
                playbackUrl = resolved
                return@LaunchedEffect
            }
            startStream()
        }
    }
    // Advance the archive clock, and go live automatically when VOD reaches the live edge.
    LaunchedEffect(exoPlayer, archivePlaybackUrl) {
        if (archivePlaybackUrl == null) return@LaunchedEffect
        while (true) {
            archiveNowSec = System.currentTimeMillis() / 1000L
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                Log.i(PLAYER_TAG, "Archive reached the live edge; returning to live")
                returnToLive()
                break
            }
            delay(750L)
        }
    }

    fun updateVideoAspect(size: VideoSize) {
        val ratio = if (size.pixelWidthHeightRatio.isFinite() && size.pixelWidthHeightRatio > 0f) {
            size.pixelWidthHeightRatio
        } else {
            1f
        }
        if (size.width > 0 && size.height > 0) {
            videoAspect = size.width * ratio / size.height
            Log.i(PLAYER_TAG, "Video size ${size.width}x${size.height}, pixelRatio=$ratio, aspect=$videoAspect")
        }
    }
    val audioListener = remember(exoPlayer) {
        object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                updateVideoAspect(videoSize)
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.groups.isEmpty()) return
                val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (groups.isEmpty()) {
                    // Not final yet: LaunchedEffect retries the same stream in place.
                    return
                }
                val selected = groups.firstOrNull { it.isSelected }
                val problemGroup = selected ?: groups.firstOrNull { g ->
                    (0 until g.length).any { g.isTrackSupported(it) }
                }
                if (problemGroup != null) {
                    audioIssue = null
                    Log.i(PLAYER_TAG, "Audio available: groups=${groups.size}, alreadySelected=${problemGroup.isSelected}")
                    if (!problemGroup.isSelected) {
                        val idx = (0 until problemGroup.length).firstOrNull { problemGroup.isTrackSupported(it) }
                        if (idx != null) {
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                .setOverrideForType(TrackSelectionOverride(problemGroup.mediaTrackGroup, idx)).build()
                        }
                    }
                } else {
                    val fmt = groups.firstOrNull()?.getTrackFormat(0)
                    Log.w(PLAYER_TAG, "Unsupported audio track: ${fmt?.sampleMimeType}")
                    audioIssue = "Аудиокодек не поддерживается ТВ: ${fmt?.sampleMimeType ?: "неизвестный формат"}. Видео идёт без звука."
                }
            }
        }
    }
    DisposableEffect(exoPlayer, audioListener) {
        exoPlayer.addListener(audioListener)
        updateVideoAspect(exoPlayer.videoSize)
        onDispose { exoPlayer.removeListener(audioListener) }
    }

    fun handlePlayerKey(event: KeyEvent): Boolean {
        val cam = activeCamera
        if (cam != null) {
            when (event.key) {
                Key.DirectionUp -> { sendPtz(cam, 0f, 0.45f); return true }
                Key.DirectionDown -> { sendPtz(cam, 0f, -0.45f); return true }
                Key.DirectionLeft -> { sendPtz(cam, -0.45f, 0f); return true }
                Key.DirectionRight -> { sendPtz(cam, 0.45f, 0f); return true }
                Key.DirectionCenter, Key.Enter -> {
                    cameraFullscreen = !cameraFullscreen
                    return true
                }
            }
        }
        if (archivePickerOpen) {
            val guideMode = archiveHasGuide && (archiveGuideLoading || archiveGuideError == null)
            if (guideMode) {
                if (archiveGuideLoading) return true
                val nowSec = System.currentTimeMillis() / 1000L
                fun programsForDay(day: Int): List<ArchiveGuide.Program> =
                    archiveGuideDays[day].orEmpty().filter { it.startSec <= nowSec }
                fun defaultIndex(day: Int): Int {
                    val list = programsForDay(day)
                    if (list.isEmpty()) return 0
                    if (day == 0) {
                        val current = list.indexOfFirst { it.stopSec > nowSec }
                        return if (current >= 0) current else list.lastIndex
                    }
                    return list.lastIndex
                }
                when (event.key) {
                    Key.DirectionLeft -> {
                        val next = (archiveGuideDay + 1).coerceAtMost(3)
                        if (next != archiveGuideDay) {
                            archiveGuideDay = next
                            archiveGuideIndex = defaultIndex(next)
                            archiveNote = null
                            activityTick++
                        }
                        return true
                    }
                    Key.DirectionRight -> {
                        val next = (archiveGuideDay - 1).coerceAtLeast(0)
                        if (next != archiveGuideDay) {
                            archiveGuideDay = next
                            archiveGuideIndex = defaultIndex(next)
                            archiveNote = null
                            activityTick++
                        }
                        return true
                    }
                    Key.DirectionUp -> {
                        archiveGuideIndex = (archiveGuideIndex - 1).coerceAtLeast(0)
                        activityTick++
                        return true
                    }
                    Key.DirectionDown -> {
                        val last = (programsForDay(archiveGuideDay).size - 1).coerceAtLeast(0)
                        archiveGuideIndex = (archiveGuideIndex + 1).coerceAtMost(last)
                        activityTick++
                        return true
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        val list = programsForDay(archiveGuideDay)
                        if (!archiveChecking && list.isNotEmpty()) {
                            chooseArchiveProgram(list[archiveGuideIndex.coerceIn(0, list.lastIndex)])
                        }
                        return true
                    }
                    else -> return false
                }
            }
            when (event.key) {
                Key.DirectionLeft -> {
                    archiveChoice = (archiveChoice + TimeShift.choices.size - 1) % TimeShift.choices.size
                    activityTick++
                    return true
                }
                Key.DirectionRight -> {
                    archiveChoice = (archiveChoice + 1) % TimeShift.choices.size
                    activityTick++
                    return true
                }
                Key.DirectionUp -> {
                    archiveChoice = (archiveChoice - 5).coerceAtLeast(0)
                    activityTick++
                    return true
                }
                Key.DirectionDown -> {
                    archiveChoice = (archiveChoice + 5).coerceAtMost(TimeShift.choices.size - 1)
                    activityTick++
                    return true
                }
                Key.DirectionCenter, Key.Enter -> {
                    if (!archiveChecking) chooseArchive(TimeShift.choices[archiveChoice].first)
                    return true
                }
                else -> return false
            }
        }
        if (!panelOpen && !manualEditing && !archivePickerOpen) {
            val digit = when (event.key) {
                Key.One -> 1
                Key.Two -> 2
                Key.Three -> 3
                Key.Four -> 4
                Key.Five -> 5
                Key.Six -> 6
                Key.Seven -> 7
                Key.Eight -> 8
                Key.Nine -> 9
                else -> 0
            }
            if (digit != 0) {
                cameras.firstOrNull { it.number == digit }?.let { selected ->
                    openCamera(selected)
                    return true
                }
            }
        }
        when (event.key) {
            Key.DirectionUp -> {
                if (manualEditing) {
                    moveCorner(manualCorner, 0f, -keyStepPx)
                    return true
                }
                if (panelOpen) {
                    if (panelOnActions) {
                        panelOnActions = false
                        activityTick++
                    }
                    return true
                }
                onPrevChannel()
                return true
            }
            Key.DirectionDown -> {
                if (manualEditing) {
                    moveCorner(manualCorner, 0f, keyStepPx)
                    return true
                }
                if (panelOpen) {
                    if (!panelOnActions) {
                        panelOnActions = true
                        actionIndex = 0
                        activityTick++
                    }
                    return true
                }
                onNextChannel()
                return true
            }
            Key.DirectionLeft -> {
                if (manualEditing) {
                    moveCorner(manualCorner, -keyStepPx, 0f)
                    return true
                }
                if (panelOpen) {
                    if (panelOnActions) {
                        val actions = currentPanelActions()
                        actionIndex = (actionIndex + actions.size - 1) % actions.size
                        activityTick++
                    } else {
                        cycleMode(-1)
                    }
                    return true
                }
                if (archivePlaybackUrl != null) {
                    seekArchive(-30_000L)
                    return true
                }
                return false
            }
            Key.DirectionRight -> {
                if (manualEditing) {
                    moveCorner(manualCorner, keyStepPx, 0f)
                    return true
                }
                if (panelOpen) {
                    if (panelOnActions) {
                        val actions = currentPanelActions()
                        actionIndex = (actionIndex + 1) % actions.size
                        activityTick++
                    } else {
                        cycleMode(1)
                    }
                    return true
                }
                if (archivePlaybackUrl != null) {
                    seekArchive(30_000L)
                    return true
                }
                return false
            }
            Key.DirectionCenter, Key.Enter -> {
                if (manualEditing) {
                    manualCorner = (manualCorner + 1) % 4
                    activityTick++
                    return true
                }
                if (!panelOpen) {
                    openPanel()
                    return true
                }
                if (panelOnActions) {
                    runPanelAction(actionIndex)
                    return true
                }
                if (profile.mode == FrameMode.MANUAL) startManualEditing() else closePanel()
                return true
            }
            Key.Menu, Key.Info -> {
                if (!panelOpen && !manualEditing) {
                    showOverlay = !showOverlay
                    activityTick++
                }
                return true
            }
            Key.MediaPlayPause -> {
                if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                return true
            }
            Key.MediaNext -> {
                onNextChannel()
                return true
            }
            Key.MediaPrevious -> {
                onPrevChannel()
                return true
            }
            else -> return false
        }
    }

    fun handlePlayerKeyUp(event: KeyEvent): Boolean {
        val cam = activeCamera ?: return false
        if (event.key == Key.DirectionUp || event.key == Key.DirectionDown ||
            event.key == Key.DirectionLeft || event.key == Key.DirectionRight
        ) {
            stopPtz(cam)
            return true
        }
        return false
    }

    val renderedMode = if (manualEditing) FrameMode.MANUAL else profile.mode
    val renderedManual = if (manualEditing) {
        manualDraft
    } else if (profile.mode == FrameMode.MANUAL) {
        profile.manual
    } else {
        null
    }
    val editorQuad = if (manualEditing && viewSize.width > 0 && viewSize.height > 0) {
        manualDraft ?: profile.manual
            ?: fitQuad(viewSize.width.toFloat(), viewSize.height.toFloat(), videoAspect)
    } else {
        null
    }
    val archiveLagSec = archiveStartSec?.let { start ->
        val posSec = exoPlayer.currentPosition.coerceAtLeast(0L) / 1000L
        (archiveNowSec - (start + posSec)).coerceAtLeast(0L)
    } ?: 0L

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { viewSize = it }
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                when (event.type) {
                    KeyEventType.KeyDown -> handlePlayerKey(event)
                    KeyEventType.KeyUp -> handlePlayerKeyUp(event)
                    else -> false
                }
            }
            .focusable()
    ) {
        AndroidView(
            factory = { ctx -> GlobusVideoTextureView(ctx) },
            update = { view ->
                view.bindPlayer(exoPlayer)
                view.setFrameGeometry(renderedMode, renderedManual, videoAspect)
            },
            onRelease = { view -> view.bindPlayer(null) },
            modifier = Modifier.fillMaxSize()
        )
        audioIssue?.let { issue ->
            Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 28.dp, vertical = 90.dp)
                .clip(RoundedCornerShape(11.dp)).background(Color(0xE6191926))
                .border(1.dp, VhsColors.Rose.copy(alpha = .55f), RoundedCornerShape(11.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("🔇  $issue", color = Color(0xFFFFD5DC), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
            }
        }
        if (archivePlaybackUrl != null) {
            ArchiveBadge(lagSec = archiveLagSec, modifier = Modifier.align(Alignment.TopCenter))
        }

        AnimatedVisibility(
            visible = showOverlay && !panelOpen && !manualEditing,
            enter = fadeIn(tween(durationMillis = 220)),
            exit = fadeOut(tween(durationMillis = 450))
        ) {
            PlayerInfoCard(channel, timeShiftAvailable = archiveAvailable)
        }

        if (panelOpen && !manualEditing) {
            FrameControlPanel(
                mode = profile.mode,
                actions = currentPanelActions(),
                onActionsRow = panelOnActions,
                actionIndex = actionIndex,
                statusNote = statusNote,
                onModeClick = { mode -> applyMode(mode) },
                onActionClick = { index ->
                    actionIndex = index
                    runPanelAction(index)
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
        if (archivePickerOpen) {
            val guideMode = archiveHasGuide && (archiveGuideLoading || archiveGuideError == null)
            if (guideMode) {
                val nowSec = System.currentTimeMillis() / 1000L
                val programs = archiveGuideDays[archiveGuideDay].orEmpty().filter { it.startSec <= nowSec }
                ArchiveGuidePanel(
                    dayIndex = archiveGuideDay,
                    programs = programs,
                    selectedIndex = archiveGuideIndex.coerceIn(0, (programs.size - 1).coerceAtLeast(0)),
                    loading = archiveGuideLoading,
                    note = archiveNote,
                    onSelectDay = { day ->
                        archiveGuideDay = day
                        val list = archiveGuideDays[day].orEmpty().filter { it.startSec <= nowSec }
                        val current = if (day == 0) list.indexOfFirst { it.stopSec > nowSec } else list.lastIndex
                        archiveGuideIndex = (if (current >= 0) current else list.lastIndex).coerceAtLeast(0)
                        archiveNote = null
                        activityTick++
                    },
                    onSelectProgram = { index ->
                        val program = programs.getOrNull(index)
                        if (program != null) {
                            archiveGuideIndex = index
                            chooseArchiveProgram(program)
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            } else {
                ArchivePickerPanel(
                    choiceIndex = archiveChoice,
                    checking = archiveChecking,
                    note = archiveNote ?: archiveGuideError,
                    onPick = { index ->
                        archiveChoice = index
                        chooseArchive(TimeShift.choices[index].first)
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
        if (archivePlaybackUrl != null && !panelOpen && !manualEditing && !archivePickerOpen && activeCamera == null) {
            ArchiveTimeline(
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                durationMs = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L,
                title = archiveProgramTitle,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        if (manualEditing && editorQuad != null) {
            ManualFrameEditor(
                quad = editorQuad,
                selectedCorner = manualCorner,
                onSelectCorner = { corner ->
                    manualCorner = corner
                    activityTick++
                },
                onMoveCorner = { corner, dx, dy -> moveCorner(corner, dx, dy) },
                onReset = { resetAllFrames() },
                onSave = { saveManualAndReturn() }
            )
        }

        activeCamera?.let { camera ->
            if (cameraFullscreen) {
                CameraStage(
                    camera = camera,
                    fullscreen = true,
                    modifier = Modifier.matchParentSize()
                )
            } else {
                Box(Modifier.align(Alignment.BottomEnd).padding(18.dp)) {
                    CameraStage(
                        camera = camera,
                        fullscreen = false,
                        modifier = Modifier.width(400.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FrameControlPanel(
    mode: FrameMode,
    actions: List<String>,
    onActionsRow: Boolean,
    actionIndex: Int,
    statusNote: String?,
    onModeClick: (FrameMode) -> Unit,
    onActionClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    val hint = if (onActionsRow) {
        "◀ ▶ — выбрать действие   ·   OK — выполнить   ·   ▲ — режимы   ·   Back — закрыть"
    } else {
        val okHint = if (mode == FrameMode.MANUAL) "OK — открыть углы" else "OK — закрыть"
        "◀ ▶ — режим (применяется сразу)   ·   ▼ — действия   ·   $okHint   ·   Back — закрыть"
    }
    Column(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .widthIn(max = 880.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xE60A1520))
            .border(1.dp, VhsColors.Blue.copy(alpha = 0.45f), shape)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "ГЕОМЕТРИЯ КАДРА",
                    color = VhsColors.BlueSoft,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp
                    )
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Режим: ${mode.title}",
                    color = VhsColors.TextPrimary,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold)
                )
            }
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(VhsColors.Teal.copy(alpha = 0.14f))
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    "ОБЩИЙ ПРОФИЛЬ · ВСЕ КАНАЛЫ",
                    color = VhsColors.Teal,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp
                    )
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FrameMode.values().forEach { item ->
                FrameModeChip(
                    label = item.title,
                    selected = item == mode,
                    onClick = { onModeClick(item) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            statusNote ?: mode.description,
            color = VhsColors.TextSecondary,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(9.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actions.forEachIndexed { index, label ->
                FrameActionButton(
                    label = label,
                    highlighted = onActionsRow && actionIndex == index,
                    accent = VhsColors.Blue,
                    onClick = { onActionClick(index) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            hint,
            color = VhsColors.TextMuted,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ArchiveBadge(lagSec: Long, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .clip(shape)
            .background(Color(0xE60A1520))
            .border(1.dp, VhsColors.Teal.copy(alpha = 0.65f), shape)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "◀ АРХИВ · −${formatTimeShiftLag(lagSec)}",
            color = VhsColors.Teal,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold)
        )
        Spacer(Modifier.width(16.dp))
        Text(
            "◀ ▶ — ±30 с · OK — панель · Back — в эфир",
            color = VhsColors.TextSecondary,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp)
        )
    }
}

private fun formatTimeShiftLag(totalSec: Long): String {
    val sec = totalSec.coerceAtLeast(0L)
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

@Composable
private fun ArchivePickerPanel(
    choiceIndex: Int,
    checking: Boolean,
    note: String?,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    val choices = TimeShift.choices
    Column(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .widthIn(max = 880.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xE60A1520))
            .border(1.dp, VhsColors.Teal.copy(alpha = 0.45f), shape)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "ТАЙМ-ШИФТ · АРХИВ",
                    color = VhsColors.Teal,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp
                    )
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Смотреть с выбранного момента",
                    color = VhsColors.TextPrimary,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold)
                )
            }
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(VhsColors.Teal.copy(alpha = 0.14f))
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    "АРХИВ ПРОВАЙДЕРА",
                    color = VhsColors.Teal,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp
                    )
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            choices.take(5).forEachIndexed { index, (_, label) ->
                FrameModeChip(label = label, selected = choiceIndex == index, onClick = { onPick(index) })
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            choices.drop(5).forEachIndexed { offset, (_, label) ->
                val index = offset + 5
                FrameModeChip(label = label, selected = choiceIndex == index, onClick = { onPick(index) })
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            note ?: "Выберите, насколько вернуть эфир. В архиве ◀ ▶ — ±30 секунд.",
            color = when {
                checking -> VhsColors.BlueSoft
                note != null -> Color(0xFFFFD59A)
                else -> VhsColors.TextSecondary
            },
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "◀ ▶ ▲ ▼ — выбрать   ·   OK — включить архив   ·   Back — назад",
            color = VhsColors.TextMuted,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ArchiveGuidePanel(
    dayIndex: Int,
    programs: List<ArchiveGuide.Program>,
    selectedIndex: Int,
    loading: Boolean,
    note: String?,
    onSelectDay: (Int) -> Unit,
    onSelectProgram: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .widthIn(max = 880.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xE60A1520))
            .border(1.dp, VhsColors.Teal.copy(alpha = 0.45f), shape)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "АРХИВ · ПЕРЕДАЧИ",
                    color = VhsColors.Teal,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp
                    )
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Выберите передачу",
                    color = VhsColors.TextPrimary,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold)
                )
            }
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(VhsColors.Teal.copy(alpha = 0.14f))
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    "ПРОГРАММА ПЕРЕДАЧ",
                    color = VhsColors.Teal,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp
                    )
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (day in listOf(3, 2, 1, 0)) {
                FrameModeChip(label = guideDayLabel(day), selected = dayIndex == day, onClick = { onSelectDay(day) })
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            loading -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 14.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = VhsColors.Teal)
                Spacer(Modifier.width(12.dp))
                Text("Загружаю программу передач…", color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp))
            }
            programs.isEmpty() -> Text(
                "За этот день передач нет. Нажмите ◀, чтобы выбрать день раньше.",
                color = VhsColors.TextSecondary,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                modifier = Modifier.padding(vertical = 12.dp)
            )
            else -> {
                val rows = 6
                val start = (selectedIndex - 2).coerceIn(0, (programs.size - rows).coerceAtLeast(0))
                val end = (start + rows).coerceAtMost(programs.size)
                programs.subList(start, end).forEachIndexed { offset, program ->
                    val index = start + offset
                    GuideProgramRow(
                        time = guideTimeRange(program),
                        title = program.title,
                        selected = index == selectedIndex,
                        onClick = { onSelectProgram(index) }
                    )
                    if (offset < end - start - 1) Spacer(Modifier.height(4.dp))
                }
            }
        }
        note?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = Color(0xFFFFD59A), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "◀ ▶ — день   ·   ▲ ▼ — передача   ·   OK — смотреть   ·   Back — назад",
            color = VhsColors.TextMuted,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun GuideProgramRow(time: String, title: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) VhsColors.Blue.copy(alpha = 0.30f) else Color(0x14FFFFFF))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) VhsColors.Blue else Color(0x33FFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            time,
            color = if (selected) Color.White else VhsColors.TextSecondary,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
        )
        Spacer(Modifier.width(14.dp))
        Text(
            title,
            color = if (selected) Color.White else VhsColors.TextPrimary,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun guideDayLabel(dayOffset: Int): String = when (dayOffset) {
    0 -> "Сегодня"
    1 -> "Вчера"
    2 -> "Позавчера"
    else -> "$dayOffset дня назад"
}

private fun guideTimeRange(program: ArchiveGuide.Program): String {
    val format = SimpleDateFormat("HH:mm", Locale.US)
    return "${format.format(Date(program.startSec * 1000L))}–${format.format(Date(program.stopSec * 1000L))}"
}

@Composable
private fun ArchiveTimeline(positionMs: Long, durationMs: Long, title: String?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    Column(
        modifier = modifier
            .padding(start = 24.dp, end = 24.dp, bottom = 14.dp)
            .widthIn(max = 900.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xD90A1520))
            .border(1.dp, VhsColors.Teal.copy(alpha = 0.35f), shape)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title ?: "Архив",
                modifier = Modifier.weight(1f),
                color = VhsColors.TextPrimary,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "${formatTimeShiftLag(positionMs / 1000L)} / ${formatTimeShiftLag(durationMs / 1000L)}",
                color = VhsColors.BlueSoft,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            )
        }
        Spacer(Modifier.height(5.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color(0x33FFFFFF))
        ) {
            if (fraction > 0f) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction.coerceAtLeast(0.001f))
                        .fillMaxHeight()
                        .background(VhsColors.Teal)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "◀ −30 с   ·   ▶ +30 с   ·   OK — панель   ·   Back — в эфир",
            color = VhsColors.TextMuted,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FrameModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) VhsColors.Blue.copy(alpha = 0.28f) else Color(0x14FFFFFF))
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) VhsColors.Blue else Color(0x33FFFFFF),
                shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp)
    ) {
        Text(
            label,
            color = if (selected) Color.White else VhsColors.TextSecondary,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}

@Composable
private fun FrameActionButton(
    label: String,
    highlighted: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (highlighted) accent.copy(alpha = 0.26f) else Color(0x14FFFFFF))
            .border(
                if (highlighted) 1.5.dp else 1.dp,
                if (highlighted) accent else Color(0x33FFFFFF),
                shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            label,
            color = if (highlighted) Color.White else VhsColors.TextPrimary,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1
        )
    }
}

@Composable
private fun ManualFrameEditor(
    quad: Quad,
    selectedCorner: Int,
    onSelectCorner: (Int) -> Unit,
    onMoveCorner: (Int, Float, Float) -> Unit,
    onReset: () -> Unit,
    onSave: () -> Unit
) {
    val latestQuad by rememberUpdatedState(quad)
    val latestSelect by rememberUpdatedState(onSelectCorner)
    val latestMove by rememberUpdatedState(onMoveCorner)
    val grabRadiusPx = with(LocalDensity.current) { 44.dp.toPx() }
    val labelPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }

    Box(Modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    var dragCorner = -1
                    detectDragGestures(
                        onDragStart = { position ->
                            val q = latestQuad
                            val points = q.toPixelArray(size.width.toFloat(), size.height.toFloat())
                            var best = -1
                            var bestDistance = grabRadiusPx
                            for (i in 0 until 4) {
                                val distance = hypot(points[i * 2] - position.x, points[i * 2 + 1] - position.y)
                                if (distance <= bestDistance) {
                                    bestDistance = distance
                                    best = i
                                }
                            }
                            dragCorner = best
                            if (best >= 0) latestSelect(best)
                        },
                        onDrag = { change, dragAmount ->
                            if (dragCorner >= 0) {
                                change.consume()
                                latestMove(dragCorner, dragAmount.x, dragAmount.y)
                            }
                        },
                        onDragEnd = { dragCorner = -1 },
                        onDragCancel = { dragCorner = -1 }
                    )
                }
        ) {
            val w = size.width
            val h = size.height
            val points = quad.toPixelArray(w, h)
            drawRect(Color.Black.copy(alpha = 0.18f))
            val path = Path()
            path.moveTo(points[0], points[1])
            path.lineTo(points[2], points[3])
            path.lineTo(points[4], points[5])
            path.lineTo(points[6], points[7])
            path.close()
            drawPath(
                path,
                VhsColors.Blue.copy(alpha = 0.35f),
                style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawPath(
                path,
                Color.White,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            labelPaint.textSize = 13.dp.toPx()
            for (i in 0 until 4) {
                val center = Offset(points[i * 2], points[i * 2 + 1])
                val selected = i == selectedCorner
                val radius = (if (selected) 17.dp else 12.dp).toPx()
                if (selected) {
                    drawCircle(VhsColors.Amber.copy(alpha = 0.22f), radius + 9.dp.toPx(), center)
                }
                drawCircle(
                    if (selected) VhsColors.Amber else Color(0xE6071019),
                    radius,
                    center
                )
                drawCircle(
                    if (selected) Color.White else VhsColors.Blue,
                    radius,
                    center,
                    style = Stroke(width = if (selected) 3.5.dp.toPx() else 2.5.dp.toPx())
                )
                labelPaint.color = if (selected) 0xFF08131D.toInt() else android.graphics.Color.WHITE
                val baseline = center.y - (labelPaint.ascent() + labelPaint.descent()) / 2f
                drawContext.canvas.nativeCanvas.drawText((i + 1).toString(), center.x, baseline, labelPaint)
            }
        }

        val hintShape = RoundedCornerShape(16.dp)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 18.dp, start = 24.dp, end = 24.dp)
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .clip(hintShape)
                .background(Color(0xE60A1520))
                .border(1.dp, VhsColors.Amber.copy(alpha = 0.55f), hintShape)
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "РУЧНАЯ ПОДГОНКА КАДРА",
                    color = VhsColors.Amber,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp
                    )
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "общий профиль · все каналы",
                    color = VhsColors.Teal,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "OK — выбрать следующий угол   ·   стрелки — двигать угол",
                color = VhsColors.TextPrimary,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "Мышью или касанием — тянуть угол за маркер",
                color = VhsColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "Back — сохранить и вернуться к панели.  «Сбросить» → «Вписать»: кнопка ниже или ▼ → «Сбросить» в панели.",
                color = VhsColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        val barShape = RoundedCornerShape(16.dp)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 24.dp, end = 24.dp, bottom = 20.dp)
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .clip(barShape)
                .background(Color(0xE60A1520))
                .border(1.dp, VhsColors.Blue.copy(alpha = 0.45f), barShape)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val current = quad[selectedCorner]
            Column(Modifier.weight(1f)) {
                Text(
                    "Угол ${selectedCorner + 1} из 4 · ${FrameCornerNames[selectedCorner]}",
                    color = VhsColors.TextPrimary,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${(current.x * 100f).roundToInt()}% × ${(current.y * 100f).roundToInt()}%   ·   OK — к следующему углу",
                    color = VhsColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    maxLines = 1
                )
            }
            FrameActionButton(
                label = "Сбросить",
                highlighted = false,
                accent = VhsColors.Amber,
                onClick = onReset
            )
            Spacer(Modifier.width(8.dp))
            FrameActionButton(
                label = "Сохранить",
                highlighted = true,
                accent = VhsColors.Blue,
                onClick = onSave
            )
        }
    }
}

@Composable
private fun PreparingScreen(channel: Channel) {
    val accent = VhsColors.ChannelAccents[Math.floorMod(channel.id - 1, VhsColors.ChannelAccents.size)]
    val secondary = if (accent == VhsColors.Violet) VhsColors.Blue else VhsColors.Violet

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF07131D), VhsColors.Background, Color(0xFF050D14))
                )
            )
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.20f), accent.copy(alpha = 0f)),
                    center = Offset(size.width * 0.50f, size.height * 0.43f),
                    radius = size.width * 0.42f
                ),
                radius = size.width * 0.42f,
                center = Offset(size.width * 0.50f, size.height * 0.43f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(secondary.copy(alpha = 0.14f), secondary.copy(alpha = 0f)),
                    center = Offset(size.width * 0.82f, size.height * 0.92f),
                    radius = size.width * 0.34f
                ),
                radius = size.width * 0.34f,
                center = Offset(size.width * 0.82f, size.height * 0.92f)
            )
        }

        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Brush.linearGradient(listOf(accent, secondary))),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = channel.channelNumber.toString(),
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Black
                    ),
                    color = Color(0xFF06131D)
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = channel.name,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 35.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                ),
                color = VhsColors.TextPrimary
            )
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(25.dp),
                    color = accent,
                    strokeWidth = 2.5.dp
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    text = "Подготовка канала…",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp),
                    color = VhsColors.TextSecondary
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Настраиваем зрелый HLS-поток · обычно 10–15 секунд",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, letterSpacing = 0.2.sp),
                color = VhsColors.TextMuted
            )
        }
    }
}

@Composable
private fun PlayerInfoCard(channel: Channel, timeShiftAvailable: Boolean = false) {
    val accent = VhsColors.ChannelAccents[Math.floorMod(channel.id - 1, VhsColors.ChannelAccents.size)]
    val shape = RoundedCornerShape(19.dp)

    Row(
        modifier = Modifier
            .padding(start = 28.dp, end = 28.dp, top = 26.dp)
            .widthIn(max = 720.dp)
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0xEB0C1B27), Color(0xD90D2230), Color(0x990D2230))
                )
            )
            .border(1.dp, accent.copy(alpha = 0.40f), shape)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(accent.copy(alpha = 0.16f))
                .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = channel.channelNumber.toString(),
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Black
                ),
                color = lerp(accent, Color.White, 0.23f)
            )
        }
        Spacer(Modifier.width(15.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.2).sp
                    ),
                    color = VhsColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(12.dp))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(VhsColors.Green.copy(alpha = 0.13f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(VhsColors.Green)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "LIVE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp
                        ),
                        color = VhsColors.Green
                    )
                }
            }
            channel.epgNow?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Сейчас  ·  $it",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp),
                    color = VhsColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            channel.epgNext?.let {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Далее  ·  $it",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = VhsColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (timeShiftAvailable) {
                Spacer(Modifier.height(7.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(VhsColors.Teal.copy(alpha = 0.13f))
                        .border(1.dp, VhsColors.Teal.copy(alpha = 0.42f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TimeShiftClockIcon(Modifier.size(19.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "Тайм-шифт доступен",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = VhsColors.Teal,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "·  OK → Архив",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = VhsColors.TextSecondary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeShiftClockIcon(modifier: Modifier = Modifier, color: Color = VhsColors.Teal) {
    Canvas(modifier = modifier) {
        val stroke = 1.9.dp.toPx()
        val radius = (size.minDimension - stroke) / 2f
        val c = center
        drawCircle(color = color, radius = radius, style = Stroke(width = stroke))
        // minute hand: 12 o'clock
        drawLine(
            color = color,
            start = c,
            end = Offset(c.x, c.y - radius * 0.62f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        // hour hand: about 2 o'clock
        drawLine(
            color = color,
            start = c,
            end = Offset(c.x + radius * 0.36f, c.y - radius * 0.30f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawCircle(color = color, radius = stroke * 0.92f, center = c)
    }
}

private fun warmOnDemand(hlsUrl: String): Boolean {
    val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    return try {
        client.newCall(Request.Builder().url(hlsUrl).build()).execute().use { response ->
            response.isSuccessful
        }
    } catch (_: Exception) {
        false
    }
}

/**
 * Uses the same resolver as the health screen: only returns a different URL
 * when a segment was proven to contain muxed audio, so separate audio
 * renditions are never bypassed accidentally.
 */
private suspend fun resolvePlaybackDirectUrl(
    url: String,
    headers: Map<String, String>,
    channelName: String
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val entry = GlobusEntry(
            name = channelName,
            url = url,
            userAgent = headers["User-Agent"],
            referer = headers["Referer"]
        )
        val source = GlobusSource(title = "playback", kind = "url")
        val result = GlobusHealth.probe(entry, source)
        if (result.alive) result.directUrl?.takeIf { it != url } else null
    }.getOrNull()
}
