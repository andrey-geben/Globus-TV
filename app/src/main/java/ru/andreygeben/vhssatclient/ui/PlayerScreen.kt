package ru.andreygeben.vhssatclient.ui

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import androidx.media3.ui.PlayerView
import androidx.compose.material3.CircularProgressIndicator
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.andreygeben.vhssatclient.data.Channel
import java.util.concurrent.TimeUnit

@Composable
fun PlayerScreen(
    channel: Channel,
    serverUrl: String,
    onBack: () -> Unit,
    onNextChannel: () -> Unit,
    onPrevChannel: () -> Unit,
    streamUrl: String? = null,
    streamHeaders: Map<String, String> = emptyMap(),
    loop: Boolean = false
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    var showOverlay by remember(channel.id) { mutableStateOf(true) }
    val hlsUrl = streamUrl ?: "${serverUrl.trimEnd('/')}/hls/${channel.id}/index.m3u8"
    var ready by remember(channel.id) {
        mutableStateOf(streamUrl != null || !channel.onDemand || channel.running)
    }
    var audioIssue by remember { mutableStateOf<String?>(null) }

    // System Back must return to the channel grid, including during warm-up.
    BackHandler(onBack = onBack)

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
            withContext(Dispatchers.IO) { warmOnDemand(hlsUrl) }
            ready = true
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
    LaunchedEffect(exoPlayer, hlsUrl) {
        audioIssue = null
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.volume = 1f
        exoPlayer.setMediaItem(MediaItem.fromUri(hlsUrl))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }
    val audioListener = remember(exoPlayer) {
        object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.groups.isEmpty()) return
                val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (groups.isEmpty()) {
                    audioIssue = "В этом потоке нет аудиодорожки"
                    return
                }
                val selected = groups.firstOrNull { it.isSelected }
                val problemGroup = selected ?: groups.firstOrNull { g ->
                    (0 until g.length).any { g.isTrackSupported(it) }
                }
                if (problemGroup != null) {
                    audioIssue = null
                    if (!problemGroup.isSelected) {
                        val idx = (0 until problemGroup.length).firstOrNull { problemGroup.isTrackSupported(it) }
                        if (idx != null) {
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                .setOverrideForType(TrackSelectionOverride(problemGroup.mediaTrackGroup, idx)).build()
                        }
                    }
                } else {
                    val fmt = groups.firstOrNull()?.getTrackFormat(0)
                    audioIssue = "Аудиокодек не поддерживается ТВ: ${fmt?.sampleMimeType ?: "неизвестный формат"}. Видео идёт без звука."
                }
            }
        }
    }
    DisposableEffect(exoPlayer, audioListener) {
        exoPlayer.addListener(audioListener)
        onDispose { exoPlayer.removeListener(audioListener) }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    keepScreenOn = !channel.standaloneMode
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        audioIssue?.let { issue ->
            Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 28.dp, vertical = 90.dp)
                .clip(RoundedCornerShape(11.dp)).background(Color(0xE6191926))
                .border(1.dp, VhsColors.Rose.copy(alpha = .55f), RoundedCornerShape(11.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("🔇  $issue", color = Color(0xFFFFD5DC), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (keyEvent.key) {
                        Key.DirectionUp -> { onPrevChannel(); true }
                        Key.DirectionDown -> { onNextChannel(); true }
                        Key.Back -> { onBack(); true }
                        Key.Menu, Key.Info -> { showOverlay = !showOverlay; true }
                        Key.MediaPlayPause -> {
                            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                            true
                        }
                        Key.MediaNext -> { onNextChannel(); true }
                        Key.MediaPrevious -> { onPrevChannel(); true }
                        else -> false
                    }
                }
        )

        AnimatedVisibility(
            visible = showOverlay,
            enter = fadeIn(tween(durationMillis = 220)),
            exit = fadeOut(tween(durationMillis = 450))
        ) {
            PlayerInfoCard(channel)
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
private fun PlayerInfoCard(channel: Channel) {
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
        }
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
