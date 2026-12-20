package ru.andreygeben.vhssatclient.ui

import android.graphics.Bitmap
import android.os.Handler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import kotlinx.coroutines.delay

/**
 * Camera window rendered above the channel picture inside Globus-TV.
 * It is muted, decodes RTSP through a separate ExoPlayer and shows a fresh
 * ONVIF/HTTP snapshot while the live stream is connecting (or as fallback).
 */
@Composable
internal fun CameraStage(
    camera: CameraConfig,
    fullscreen: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val rtspUrl = remember(camera.id, camera.rtspUrl, camera.username, camera.password) {
        CameraRuntime.playbackRtspUrl(camera)
    }
    val key = Triple(camera.id, camera.rtspUrl, camera.preferSubStream)
    var aspect by remember(key) { mutableStateOf(16f / 9f) }
    var firstFrame by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf(if (rtspUrl == null) "Поток не настроен — снимок" else null) }
    var snapshot by remember(key) { mutableStateOf<Bitmap?>(null) }

    val player = remember(key, rtspUrl) {
        if (rtspUrl == null) {
            null
        } else {
            runCatching {
                val factory = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(10_000)
                ExoPlayer.Builder(context, CameraSoftwareRenderersFactory(context))
                    .setMediaSourceFactory(factory)
                    .build()
                    .apply {
                        volume = 0f
                        trackSelectionParameters = trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                            .build()
                        setMediaItem(MediaItem.fromUri(rtspUrl))
                        prepare()
                        playWhenReady = true
                    }
            }.getOrNull()
        }
    }

    DisposableEffect(player) {
        onDispose { runCatching { player?.release() } }
    }

    if (player != null) {
        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    val ratio = if (videoSize.pixelWidthHeightRatio.isFinite() && videoSize.pixelWidthHeightRatio > 0f) {
                        videoSize.pixelWidthHeightRatio
                    } else {
                        1f
                    }
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        aspect = videoSize.width * ratio / videoSize.height
                    }
                }

                override fun onRenderedFirstFrame() {
                    firstFrame = true
                    error = null
                }

                override fun onPlayerError(playbackError: PlaybackException) {
                    error = "Нет RTSP-потока — показан снимок"
                    firstFrame = false
                }
            }
            player.addListener(listener)
            onDispose { player.removeListener(listener) }
        }
    }

    LaunchedEffect(key) {
        snapshot = CameraRuntime.fetchSnapshot(camera)
    }
    LaunchedEffect(key, error) {
        if (error == null) return@LaunchedEffect
        while (true) {
            delay(2_500)
            CameraRuntime.fetchSnapshot(camera)?.let { snapshot = it }
        }
    }

    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier.then(
            if (fullscreen) {
                Modifier.fillMaxSize().background(Color.Black)
            } else {
                Modifier
                    .clip(shape)
                    .background(Color(0xF20A1520))
                    .border(1.dp, VhsColors.Blue.copy(alpha = 0.65f), shape)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xDD071019))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "◉  КАМЕРА ${camera.number}  ·  ${camera.name}",
                color = VhsColors.BlueSoft,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 14.sp, fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    error != null -> "СНИМОК"
                    firstFrame -> "LIVE"
                    else -> "ПОДКЛЮЧЕНИЕ…"
                },
                color = when {
                    error != null -> VhsColors.Amber
                    firstFrame -> VhsColors.Green
                    else -> VhsColors.TextSecondary
                },
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold)
            )
        }
        Box(
            modifier = if (fullscreen) {
                Modifier.fillMaxWidth().weight(1f).background(Color.Black)
            } else {
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
            }
        ) {
            if (player != null) {
                AndroidView(
                    factory = { ctx -> GlobusVideoTextureView(ctx) },
                    update = { view ->
                        view.bindPlayer(player)
                        view.setFrameGeometry(FrameMode.FIT, null, aspect)
                    },
                    onRelease = { view -> view.bindPlayer(null) },
                    modifier = Modifier.fillMaxSize()
                )
            }
            val shownSnapshot = snapshot
            if ((!firstFrame || error != null) && shownSnapshot != null) {
                Image(
                    bitmap = shownSnapshot.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            }
            if (error != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xCC071019))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(error.orEmpty(), color = VhsColors.Amber, fontSize = 11.sp)
                }
            } else if (!firstFrame && shownSnapshot == null) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(24.dp),
                    color = VhsColors.BlueSoft,
                    strokeWidth = 2.dp
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xDD071019))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (fullscreen) {
                    "OK — вернуть окно  ·  стрелки — PTZ  ·  Back — закрыть"
                } else {
                    "OK — крупнее  ·  стрелки — PTZ  ·  Back — закрыть"
                },
                color = VhsColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!camera.ptzSupported) {
                Text("PTZ нет", color = VhsColors.TextMuted, fontSize = 11.sp)
            }
        }
    }
}

/**
 * The TV's single hardware video decoder must stay with the main channel.
 * The small camera window is decoded in software (NextLib FFmpeg) instead,
 * so opening it never steals/reinitialises the main ExoPlayer's decoder.
 * The main channel keeps EXTENSION_RENDERER_MODE_ON (never PREFER).
 */
private class CameraSoftwareRenderersFactory(context: android.content.Context) :
    DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: android.content.Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        out.add(FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, 0))
    }
}
