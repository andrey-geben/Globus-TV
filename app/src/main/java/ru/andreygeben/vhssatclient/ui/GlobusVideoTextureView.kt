package ru.andreygeben.vhssatclient.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.media3.exoplayer.ExoPlayer

/**
 * ExoPlayer video surface based on TextureView.
 *
 * Unlike SurfaceView, a TextureView is composited in the normal view hierarchy.
 * That lets the Compose frame panel, manual corner markers and ADB screenshots
 * see the picture. The output geometry is a projective transform of the four
 * texture corners; the stream/decoders are untouched.
 *
 * The texture content fills this view by default, so the matrix maps the view
 * rectangle (0,0)-(width,height) onto the destination corners chosen by the mode.
 */
class GlobusVideoTextureView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TextureView(context, attrs), TextureView.SurfaceTextureListener {

    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    private var frameMode: FrameMode = FrameMode.FIT
    private var manualQuad: Quad? = null
    private var videoAspect: Float = FRAME_ASPECT_16_9
    private val matrix = Matrix()
    private val src = FloatArray(8)
    private val dst = FloatArray(8)

    init {
        surfaceTextureListener = this
        isOpaque = true
    }

    /** Pass null when the Compose AndroidView is released. */
    fun bindPlayer(newPlayer: ExoPlayer?) {
        if (player === newPlayer) return
        runCatching { player?.clearVideoSurface() }
        player = newPlayer
        val currentSurface = surface
        if (newPlayer != null && currentSurface != null && currentSurface.isValid) {
            runCatching { newPlayer.setVideoSurface(currentSurface) }
                .onFailure { Log.w(TAG, "Could not attach video surface", it) }
        }
    }

    fun setFrameGeometry(mode: FrameMode, manual: Quad?, aspect: Float) {
        if (frameMode == mode && manualQuad == manual && videoAspect == aspect) return
        frameMode = mode
        manualQuad = manual
        videoAspect = aspect
        applyFrameMatrix()
    }

    private fun applyFrameMatrix() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val destination = resolveFrameQuad(frameMode, manualQuad, w, h, videoAspect)
            .toPixelArray(w, h)
        src[0] = 0f; src[1] = 0f
        src[2] = w; src[3] = 0f
        src[4] = w; src[5] = h
        src[6] = 0f; src[7] = h
        System.arraycopy(destination, 0, dst, 0, 8)
        val ok = matrix.setPolyToPoly(src, 0, dst, 0, 4)
        if (ok) {
            setTransform(matrix)
        } else {
            Log.w(TAG, "Invalid frame quad, falling back to identity")
            setTransform(Matrix())
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyFrameMatrix()
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        runCatching { surface?.release() }
        surface = Surface(st)
        val p = player
        val s = surface
        if (p != null && s != null) {
            runCatching { p.setVideoSurface(s) }
                .onFailure { Log.w(TAG, "Could not attach video surface", it) }
        }
        applyFrameMatrix()
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        applyFrameMatrix()
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        runCatching { player?.clearVideoSurface() }
        runCatching { surface?.release() }
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    companion object {
        private const val TAG = "GlobusVideo"
    }
}
