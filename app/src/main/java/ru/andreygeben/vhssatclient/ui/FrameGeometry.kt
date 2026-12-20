package ru.andreygeben.vhssatclient.ui

import java.util.Locale
import kotlin.math.max

/**
 * Frame geometry for the video output only. Nothing here touches the bitstream,
 * the audio renderers or the network layer: it only decides where the decoded
 * picture corners are painted on the screen.
 *
 * Coordinates of [Quad] are normalized to the video view: (0, 0) is its top-left
 * corner and (1, 1) its bottom-right corner. The manual profile therefore uses
 * the same normalized corners on every channel and on every screen size.
 */
enum class FrameMode(val title: String, val description: String) {
    FIT("Вписать", "Весь кадр целиком, пропорции сохранены"),
    ZOOM("Заполнить", "Заполнить экран, лишние края обрезаны"),
    FILL("Растянуть", "Растянуть изображение на весь экран"),
    RATIO_4_3("4:3", "Принудительная пропорция 4:3"),
    RATIO_16_9("16:9", "Принудительная пропорция 16:9"),
    MANUAL("Ручная", "Свободные углы — общий профиль экрана");

    companion object {
        fun fromKey(key: String?): FrameMode = values().firstOrNull { it.name == key } ?: FIT
    }
}

val FrameCornerNames = listOf(
    "левый верхний",
    "правый верхний",
    "правый нижний",
    "левый нижний"
)

/** Manual corners may go a little past the screen edge to crop/overscan the picture. */
const val MANUAL_OVERSCAN = 0.35f

const val FRAME_ASPECT_4_3 = 4f / 3f
const val FRAME_ASPECT_16_9 = 16f / 9f

data class NormPoint(val x: Float, val y: Float)

data class Quad(val points: List<NormPoint>) {
    init {
        require(points.size == 4) { "A frame quad needs exactly four corners" }
    }

    operator fun get(index: Int): NormPoint = points[index]

    fun withPoint(index: Int, point: NormPoint): Quad =
        Quad(points.mapIndexed { i, old -> if (i == index) point else old })

    /** Flattened [x0,y0, x1,y1, x2,y2, x3,y3] in pixels. */
    fun toPixelArray(viewWidth: Float, viewHeight: Float): FloatArray {
        val out = FloatArray(8)
        points.forEachIndexed { i, p ->
            out[i * 2] = p.x * viewWidth
            out[i * 2 + 1] = p.y * viewHeight
        }
        return out
    }
}

fun quadOf(
    tlX: Float, tlY: Float,
    trX: Float, trY: Float,
    brX: Float, brY: Float,
    blX: Float, blY: Float
): Quad = Quad(
    listOf(
        NormPoint(tlX, tlY),
        NormPoint(trX, trY),
        NormPoint(brX, brY),
        NormPoint(blX, blY)
    )
)

data class FrameRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

private fun safeAspect(aspect: Float): Float =
    if (aspect.isFinite() && aspect > 0.01f) aspect else FRAME_ASPECT_16_9

/** Largest rectangle with the requested aspect that fits completely. */
fun fitRect(viewWidth: Float, viewHeight: Float, aspect: Float): FrameRect {
    if (viewWidth <= 0f || viewHeight <= 0f) return FrameRect(0f, 0f, max(viewWidth, 0f), max(viewHeight, 0f))
    val a = safeAspect(aspect)
    val viewAspect = viewWidth / viewHeight
    val w: Float
    val h: Float
    if (viewAspect > a) {
        h = viewHeight
        w = h * a
    } else {
        w = viewWidth
        h = w / a
    }
    val left = (viewWidth - w) / 2f
    val top = (viewHeight - h) / 2f
    return FrameRect(left, top, left + w, top + h)
}

/** Smallest rectangle with the requested aspect that covers the whole view. */
fun coverRect(viewWidth: Float, viewHeight: Float, aspect: Float): FrameRect {
    if (viewWidth <= 0f || viewHeight <= 0f) return FrameRect(0f, 0f, max(viewWidth, 0f), max(viewHeight, 0f))
    val a = safeAspect(aspect)
    val viewAspect = viewWidth / viewHeight
    val w: Float
    val h: Float
    if (viewAspect > a) {
        w = viewWidth
        h = w / a
    } else {
        h = viewHeight
        w = h * a
    }
    val left = (viewWidth - w) / 2f
    val top = (viewHeight - h) / 2f
    return FrameRect(left, top, left + w, top + h)
}

fun fullRect(viewWidth: Float, viewHeight: Float): FrameRect = FrameRect(0f, 0f, viewWidth, viewHeight)

private fun quadFromRect(rect: FrameRect, viewWidth: Float, viewHeight: Float): Quad = Quad(
    listOf(
        NormPoint(rect.left / viewWidth, rect.top / viewHeight),
        NormPoint(rect.right / viewWidth, rect.top / viewHeight),
        NormPoint(rect.right / viewWidth, rect.bottom / viewHeight),
        NormPoint(rect.left / viewWidth, rect.bottom / viewHeight)
    )
)

fun fitQuad(viewWidth: Float, viewHeight: Float, aspect: Float): Quad {
    if (viewWidth <= 0f || viewHeight <= 0f) {
        return quadOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
    }
    return quadFromRect(fitRect(viewWidth, viewHeight, aspect), viewWidth, viewHeight)
}

/**
 * Destination corners for a mode. The corners are always ordered
 * top-left, top-right, bottom-right, bottom-left.
 */
fun resolveFrameQuad(
    mode: FrameMode,
    manual: Quad?,
    viewWidth: Float,
    viewHeight: Float,
    videoAspect: Float
): Quad {
    if (viewWidth <= 0f || viewHeight <= 0f) {
        return quadOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
    }
    when (mode) {
        FrameMode.MANUAL -> {
            val candidate = manual
            if (candidate != null && isQuadConvex(candidate.toPixelArray(viewWidth, viewHeight))) return candidate
            return fitQuad(viewWidth, viewHeight, videoAspect)
        }
        else -> {
            val rect = when (mode) {
                FrameMode.FIT -> fitRect(viewWidth, viewHeight, videoAspect)
                FrameMode.ZOOM -> coverRect(viewWidth, viewHeight, videoAspect)
                FrameMode.FILL -> fullRect(viewWidth, viewHeight)
                FrameMode.RATIO_4_3 -> fitRect(viewWidth, viewHeight, FRAME_ASPECT_4_3)
                FrameMode.RATIO_16_9 -> fitRect(viewWidth, viewHeight, FRAME_ASPECT_16_9)
                FrameMode.MANUAL -> error("handled above")
            }
            return quadFromRect(rect, viewWidth, viewHeight)
        }
    }
}

/**
 * A quad is valid if its corners stay in clockwise order (the screen's Y axis
 * points down) and no corner is folded across a neighbour. This keeps each
 * corner independent while preventing a self-intersecting transform.
 */
fun isQuadConvex(pixelPoints: FloatArray, minCross: Float = 4f): Boolean {
    if (pixelPoints.size != 8) return false
    if (pixelPoints.any { !it.isFinite() }) return false
    for (i in 0 until 4) {
        val ax = pixelPoints[i * 2]
        val ay = pixelPoints[i * 2 + 1]
        val j = (i + 1) % 4
        val k = (i + 2) % 4
        val bx = pixelPoints[j * 2]
        val by = pixelPoints[j * 2 + 1]
        val cx = pixelPoints[k * 2]
        val cy = pixelPoints[k * 2 + 1]
        val cross = (bx - ax) * (cy - by) - (by - ay) * (cx - bx)
        if (cross <= minCross) return false
    }
    return true
}

/**
 * Moves one corner by normalized deltas. Returns null when the move would make
 * the quad degenerate/self-intersecting, in which case the caller keeps its
 * previous valid quad. Overscan is clamped symmetrically to [MANUAL_OVERSCAN].
 */
fun moveManualCorner(
    quad: Quad,
    corner: Int,
    dxNorm: Float,
    dyNorm: Float,
    viewWidth: Float,
    viewHeight: Float,
    limit: Float = MANUAL_OVERSCAN
): Quad? {
    if (corner !in 0..3 || viewWidth <= 0f || viewHeight <= 0f) return null
    if (!dxNorm.isFinite() || !dyNorm.isFinite()) return null
    val old = quad[corner]
    val nx = (old.x + dxNorm).coerceIn(-limit, 1f + limit)
    val ny = (old.y + dyNorm).coerceIn(-limit, 1f + limit)
    if (nx == old.x && ny == old.y) return quad
    val candidate = quad.withPoint(corner, NormPoint(nx, ny))
    return if (isQuadConvex(candidate.toPixelArray(viewWidth, viewHeight))) candidate else null
}

fun encodeQuad(quad: Quad): String =
    quad.points.joinToString(";") { String.format(Locale.US, "%.5f,%.5f", it.x, it.y) }

fun decodeQuad(raw: String?): Quad? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split(';')
    if (parts.size != 4) return null
    val points = ArrayList<NormPoint>(4)
    for (part in parts) {
        val xy = part.split(',')
        if (xy.size != 2) return null
        val x = xy[0].trim().toFloatOrNull() ?: return null
        val y = xy[1].trim().toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite()) return null
        if (x < -MANUAL_OVERSCAN - 0.01f || x > 1f + MANUAL_OVERSCAN + 0.01f) return null
        if (y < -MANUAL_OVERSCAN - 0.01f || y > 1f + MANUAL_OVERSCAN + 0.01f) return null
        points += NormPoint(x, y)
    }
    val quad = Quad(points)
    return if (isQuadConvex(quad.toPixelArray(1000f, 1000f), minCross = 0.0001f)) quad else null
}
