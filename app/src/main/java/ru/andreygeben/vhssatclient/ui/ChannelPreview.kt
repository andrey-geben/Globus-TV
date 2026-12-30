package ru.andreygeben.vhssatclient.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

data class ChannelPreviewRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap()
)

/**
 * One small, muted preview player shared by the whole mosaic.
 *
 * It uses the platform decoder only, never the NextLib/FFmpeg renderers that
 * the full-screen player needs for exotic audio codecs. Keeping the audio
 * track disabled and the load control short makes hover previews cheap enough
 * for a 2 GB TV; a missing codec or a stream error simply falls back to the
 * channel logo.
 */
@Stable
internal class ChannelPreviewState(context: Context) {
    private val appContext = context.applicationContext
    private var exoPlayer: ExoPlayer? = null
    private var httpFactory: DefaultHttpDataSource.Factory? = null
    private var currentUrl: String? = null

    val player: ExoPlayer? get() = exoPlayer

    var channelId by mutableStateOf<Int?>(null)
        private set
    var firstFrame by mutableStateOf(false)
        private set
    var aspect by mutableStateOf(FRAME_ASPECT_16_9)
        private set

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (channelId != null) firstFrame = true
        }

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

        override fun onPlayerError(error: PlaybackException) {
            if (channelId != null) hide()
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
            .setAllowCrossProtocolRedirects(true)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 5_000, 1_000, 2_000)
            .build()
        val created = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setLoadControl(load)
            .build()
        created.volume = 0f
        created.trackSelectionParameters = created.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        created.addListener(listener)
        httpFactory = http
        exoPlayer = created
        return created
    }

    fun show(channelId: Int, request: ChannelPreviewRequest) {
        if (request.url.isBlank()) {
            hide()
            return
        }
        val exo = ensurePlayer()
        if (this.channelId == channelId && currentUrl == request.url && exo.playWhenReady) return

        this.channelId = null
        firstFrame = false
        aspect = FRAME_ASPECT_16_9
        runCatching {
            exo.stop()
            exo.clearMediaItems()
            exo.clearVideoSurface()
        }
        currentUrl = request.url
        httpFactory?.setDefaultRequestProperties(request.headers)
        this.channelId = channelId
        exo.setMediaItem(MediaItem.fromUri(request.url))
        exo.prepare()
        exo.playWhenReady = true
    }

    fun hide() {
        if (channelId == null && exoPlayer?.mediaItemCount == 0) {
            firstFrame = false
            return
        }
        channelId = null
        firstFrame = false
        currentUrl = null
        runCatching {
            exoPlayer?.stop()
            exoPlayer?.clearMediaItems()
            exoPlayer?.clearVideoSurface()
        }
    }

    fun release() {
        hide()
        runCatching { exoPlayer?.removeListener(listener) }
        runCatching { exoPlayer?.release() }
        exoPlayer = null
        httpFactory = null
    }
}

@Composable
internal fun ChannelPreviewSurface(
    player: ExoPlayer,
    aspect: Float,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { context -> GlobusVideoTextureView(context) },
        update = { view ->
            view.bindPlayer(player)
            view.setFrameGeometry(FrameMode.ZOOM, null, aspect)
        },
        onRelease = { view -> view.bindPlayer(null) },
        modifier = modifier
    )
}
