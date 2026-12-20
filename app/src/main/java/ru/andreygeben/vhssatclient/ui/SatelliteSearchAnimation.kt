package ru.andreygeben.vhssatclient.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private data class OrbitSpec(
    val tilt: Float,
    val rxFactor: Float,
    val ryFactor: Float,
    val color: Color,
    val initial: Float,
    val target: Float,
    val durationMs: Int,
    val direction: Int,
)

// One satellite on a broad tilted track around the enlarged Northern Hemisphere.
private val ORBIT = OrbitSpec(-23f, 0.365f, 0.172f, VhsColors.Blue, -40f, 320f, 6200, +1)

private val STAR_COLORS = listOf(
    Color(0xFFE2F2FF), VhsColors.BlueSoft, Color(0xFFC4B5FD), Color(0xFF99F6E4),
)

internal class ProjectedGlobe {
    val otherLand: List<Path> = GlobeMapData.otherNorthernLand.map(::closedPath)
    val eurasia: List<Path> = GlobeMapData.eurasia.map(::closedPath)
    val ussr: List<Path> = GlobeMapData.ussrOutline.map(::closedPath)
    val graticule: List<Path> = GlobeMapData.graticule.map(::openPath)
    val equator: Path = openPath(GlobeMapData.equator)

    private companion object {
        fun closedPath(a: FloatArray): Path = Path().apply {
            moveTo(a[0], a[1])
            var i = 2
            while (i + 1 < a.size) {
                lineTo(a[i], a[i + 1])
                i += 2
            }
            close()
        }

        fun openPath(a: FloatArray): Path = Path().apply {
            moveTo(a[0], a[1])
            var i = 2
            while (i + 1 < a.size) {
                lineTo(a[i], a[i + 1])
                i += 2
            }
        }
    }
}

/**
 * Hero animation for the startup/server-search stage: a large luminous globe
 * showing the Northern Hemisphere, real Eurasia geography and the historical
 * 1960 USSR border in amber; one satellite with silver body and two solar wings
 * circles it on a tilted orbit. Everything is pure Compose Canvas (no bitmaps,
 * network or runtime GIS library).
 */
@Composable
fun SatelliteSearchAnimation(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "satellite-search")
    val angle by transition.animateFloat(
        initialValue = ORBIT.initial,
        targetValue = ORBIT.target,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = ORBIT.durationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "satellite-orbit",
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2700, easing = LinearEasing), RepeatMode.Restart),
        label = "signal-pulse",
    )
    val breathe by transition.animateFloat(
        initialValue = 0.82f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1900), RepeatMode.Reverse),
        label = "atmosphere-breathe",
    )
    val globe = remember { ProjectedGlobe() }

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h * 0.505f
        val center = Offset(cx, cy)
        // 440×340dp canvas -> globe radius ~114.6dp (229dp diameter), ~1.6×
        // larger than the previous globe; leaves room for the orbiting satellite.
        val radius = minOf(w * 0.29f, h * 0.337f)

        // Quiet star field around the planet, gently twinkling with the pulse.
        for (i in 0 until 34) {
            val fx = ((i * 73 + 19) % 101) / 100f
            val fy = ((i * 47 + 13) % 97) / 96f
            val star = Offset(fx * w, fy * h)
            val dx = star.x - cx
            val dy = star.y - cy
            if (dx * dx + dy * dy < (radius * 1.30f).pow(2)) continue
            val twinkle = 0.26f + 0.24f * sin(i * 1.91f + pulse * 2f * PI.toFloat())
            drawCircle(
                color = STAR_COLORS[i % STAR_COLORS.size].copy(alpha = twinkle.coerceIn(0.08f, 0.55f)),
                radius = (0.65f + (i % 3) * 0.42f).dp.toPx(),
                center = star,
            )
        }

        // Wide cyan/violet atmosphere behind the enlarged globe.
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    VhsColors.Blue.copy(alpha = 0.19f * breathe),
                    VhsColors.Violet.copy(alpha = 0.105f * breathe),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = radius * 2.25f,
            ),
            radius = radius * 2.25f,
            center = center,
        )

        // Two radar/link pulses expanding out from the globe but staying in frame.
        for (ring in 0 until 2) {
            val phase = (pulse + ring * 0.5f) % 1f
            drawCircle(
                color = VhsColors.BlueSoft.copy(alpha = (1f - phase) * 0.20f),
                radius = radius * (1.045f + phase * 0.44f),
                center = center,
                style = Stroke(width = 1.35.dp.toPx()),
            )
        }

        drawOrbitPath(ORBIT, cx, cy, w, h, angle)
        drawHologramGlobe(cx, cy, radius, pulse, breathe, globe)
        drawSatellite(ORBIT, cx, cy, w, h, angle)
    }
}

private fun DrawScope.drawOrbitPath(
    spec: OrbitSpec,
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    angle: Float,
) {
    val rx = w * spec.rxFactor
    val ry = h * spec.ryFactor
    val topLeft = Offset(cx - rx, cy - ry)
    val oval = Size(rx * 2f, ry * 2f)
    rotate(spec.tilt, Offset(cx, cy)) {
        drawOval(
            color = spec.color.copy(alpha = 0.25f),
            topLeft = topLeft,
            size = oval,
            style = Stroke(
                width = 1.05.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(
                    intervals = floatArrayOf(2.6.dp.toPx(), 6.2.dp.toPx()),
                    phase = 0f,
                ),
            ),
        )
        val sweep = 31f
        val start = if (spec.direction > 0) angle - sweep else angle
        drawArc(
            color = spec.color.copy(alpha = 0.70f),
            startAngle = start,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = topLeft,
            size = oval,
            style = Stroke(width = 2.15.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

private fun DrawScope.drawSatellite(
    spec: OrbitSpec,
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    angleDeg: Float,
) {
    val rx = w * spec.rxFactor
    val ry = h * spec.ryFactor
    val angle = angleDeg * PI.toFloat() / 180f
    val c = cos(angle)
    val s = sin(angle)
    val px = cx + rx * c
    val py = cy + ry * s
    val vx = -rx * s * spec.direction
    val vy = ry * c * spec.direction
    val tangent = atan2(vy, vx) * 180f / PI.toFloat()
    val p = Offset(px, py)
    val glow = 0.72f + 0.28f * sin(angle * 2f + spec.initial)
    val dp = 1.dp.toPx()

    rotate(spec.tilt, Offset(cx, cy)) {
        // Local luminous halo around the satellite.
        drawCircle(spec.color.copy(alpha = 0.13f * glow), radius = 21f * dp, center = p)
        drawCircle(spec.color.copy(alpha = 0.22f * glow), radius = 10.5f * dp, center = p)

        rotate(tangent, p) {
            // Two photovoltaic wings either side of the metallic bus. Deep blue
            // cells with cyan grid-lines read unmistakably as solar panels.
            val wingW = 9.2f * dp
            val wingH = 10.4f * dp
            val wingTop = py - wingH / 2f
            val corner = CornerRadius(1.55f * dp, 1.55f * dp)
            val left = px - 17.3f * dp
            val right = px + 8.1f * dp
            val cellBrush = Brush.linearGradient(
                colors = listOf(Color(0xFF0EA5E9), Color(0xFF2563EB), Color(0xFF4338CA)),
                start = Offset(px - 17.3f * dp, py - 5f * dp),
                end = Offset(px + 17.3f * dp, py + 5f * dp),
            )
            drawRoundRect(
                brush = cellBrush,
                topLeft = Offset(left, wingTop),
                size = Size(wingW, wingH),
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = cellBrush,
                topLeft = Offset(right, wingTop),
                size = Size(wingW, wingH),
                cornerRadius = corner,
            )
            val edge = Color(0xFFBAE6FD).copy(alpha = 0.78f)
            drawRoundRect(
                color = edge,
                topLeft = Offset(left, wingTop),
                size = Size(wingW, wingH),
                cornerRadius = corner,
                style = Stroke(width = 0.85f * dp),
            )
            drawRoundRect(
                color = edge,
                topLeft = Offset(right, wingTop),
                size = Size(wingW, wingH),
                cornerRadius = corner,
                style = Stroke(width = 0.85f * dp),
            )
            // PV cell grid: two columns × three rows per wing.
            val cellColor = Color(0xFFDDF5FF).copy(alpha = 0.41f)
            for (wx in listOf(left, right)) {
                for (fraction in listOf(1f / 3f, 2f / 3f)) {
                    val x = wx + wingW * fraction
                    drawLine(
                        color = cellColor,
                        start = Offset(x, wingTop + 1.1f * dp),
                        end = Offset(x, wingTop + wingH - 1.1f * dp),
                        strokeWidth = 0.58f * dp,
                    )
                }
                for (fraction in listOf(1f / 3f, 2f / 3f)) {
                    val y = wingTop + wingH * fraction
                    drawLine(
                        color = cellColor,
                        start = Offset(wx + 0.9f * dp, y),
                        end = Offset(wx + wingW - 0.9f * dp, y),
                        strokeWidth = 0.58f * dp,
                    )
                }
            }
            // Short mounting struts into the central bus.
            drawLine(
                color = edge.copy(alpha = 0.86f),
                start = Offset(px - 8.2f * dp, py),
                end = Offset(px + 8.2f * dp, py),
                strokeWidth = 1.35f * dp,
            )
        }

        // Polished spherical silver bus, a subtle hemisphere seam and accent rim.
        val bodyRadius = 6.5f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White,
                    Color(0xFFD8E7F7),
                    Color(0xFF94AEC9),
                    Color(0xFF38516D),
                    Color(0xFF0B1829),
                ),
                center = Offset(px - 2.25f * dp, py - 2.55f * dp),
                radius = 9.6f * dp,
            ),
            radius = bodyRadius * dp,
            center = p,
        )
        rotate(tangent, p) {
            drawOval(
                color = Color(0xFF0B1B2D).copy(alpha = 0.34f),
                topLeft = Offset(px - 2.15f * dp, py - bodyRadius * dp),
                size = Size(4.3f * dp, bodyRadius * 2f * dp),
                style = Stroke(width = 0.75f * dp),
            )
        }
        drawCircle(
            color = Color(0xFFBAE6FD).copy(alpha = 0.82f),
            radius = bodyRadius * dp,
            center = p,
            style = Stroke(width = 1.0f * dp),
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.88f),
            radius = 1.30f * dp,
            center = Offset(px - 2.15f * dp, py - 2.35f * dp),
        )
        // Tiny warm photodiode/status glint, echoing the amber USSR outline.
        drawCircle(
            color = VhsColors.Amber.copy(alpha = 0.90f),
            radius = 0.95f * dp,
            center = Offset(px + 1.65f * dp, py + 1.7f * dp),
        )
    }
}

internal fun DrawScope.drawHologramGlobe(
    cx: Float,
    cy: Float,
    r: Float,
    pulse: Float,
    breathe: Float,
    globe: ProjectedGlobe,
) {
    val dp = 1.dp.toPx()
    val center = Offset(cx, cy)
    // Outer rim atmosphere.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                VhsColors.Blue.copy(alpha = 0.24f * breathe),
                VhsColors.Blue.copy(alpha = 0.085f),
                Color.Transparent,
            ),
            center = center,
            radius = r * 1.24f,
        ),
        radius = r * 1.24f,
        center = center,
    )
    // Dark ocean-glass sphere with a cool upper-left reflection. It is kept
    // deeper than the land so the geographic fills and amber border stay crisp.
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFF2B8FCC),
                Color(0xFF155784),
                Color(0xFF0A2746),
                Color(0xFF050F20),
            ),
            center = Offset(cx - r * 0.36f, cy - r * 0.42f),
            radius = r * 1.62f,
        ),
        radius = r,
        center = center,
    )
    val sphere = Path().apply { addOval(Rect(cx - r, cy - r, cx + r, cy + r)) }
    clipPath(sphere) {
        withTransform({
            translate(cx, cy)
            scale(r, r, pivot = Offset.Zero)
        }) {
            drawMap(globe, r)
        }
        // Soft radar scan line sweeps north -> south across the maps.
        val scanY = cy - r + (r * 2f) * pulse
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(
                    Color.Transparent,
                    VhsColors.BlueSoft.copy(alpha = 0.20f),
                    Color.White.copy(alpha = 0.24f),
                    VhsColors.BlueSoft.copy(alpha = 0.20f),
                    Color.Transparent,
                ),
                startX = cx - r,
                endX = cx + r,
            ),
            start = Offset(cx - r, scanY),
            end = Offset(cx + r, scanY),
            strokeWidth = 1.25f * dp,
        )
    }
    // Fine luminous rim and a short glassy highlight on the upper-left edge.
    drawCircle(
        color = Color(0xFFBAE6FD).copy(alpha = 0.54f),
        radius = r,
        center = center,
        style = Stroke(width = 1.35f * dp),
    )
    drawCircle(
        color = VhsColors.BlueSoft.copy(alpha = 0.13f * breathe),
        radius = r + 3.6f * dp,
        center = center,
        style = Stroke(width = 1.2f * dp),
    )
    drawArc(
        color = Color.White.copy(alpha = 0.46f),
        startAngle = 202f,
        sweepAngle = 68f,
        useCenter = false,
        topLeft = Offset(cx - r, cy - r),
        size = Size(r * 2f, r * 2f),
        style = Stroke(width = 1.8f * dp, cap = StrokeCap.Round),
    )
}

/** Draw projected geodata in normalized unit-disk coordinates. */
private fun DrawScope.drawMap(globe: ProjectedGlobe, r: Float) {
    // r is the scale factor of the enclosing withTransform (in pixels).
    val unit = 1.dp.toPx() / r
    // Other northern land (North America, Greenland, north/west Africa):
    // present for geographic context, intentionally dimmer than Eurasia.
    for (path in globe.otherLand) {
        drawPath(path, color = Color(0xFF17435B).copy(alpha = 0.78f))
        drawPath(
            path,
            color = Color(0xFF55B7CD).copy(alpha = 0.24f),
            style = Stroke(width = 0.55f * unit, join = StrokeJoin.Round),
        )
    }
    // Eurasia: the bright teal focal landmass.
    for (path in globe.eurasia) {
        drawPath(path, color = Color(0xFF117D96).copy(alpha = 0.91f))
        drawPath(
            path,
            color = Color(0xFF67E8F9).copy(alpha = 0.38f),
            style = Stroke(width = 0.62f * unit, join = StrokeJoin.Round),
        )
    }
    // Former USSR (historical 1960 border): brighter fill first.
    for (path in globe.ussr) {
        drawPath(path, color = Color(0xFF1FA8C0).copy(alpha = 0.86f))
    }
    // Lat/long graticule of the orthographic Northern-Hemisphere view.
    val gridColor = Color(0xFFA5DFF5).copy(alpha = 0.18f)
    for (path in globe.graticule) {
        drawPath(
            path,
            color = gridColor,
            style = Stroke(width = 0.68f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
    // Equator is the southern edge of what we reveal: a slightly stronger arc.
    drawPath(
        globe.equator,
        color = VhsColors.BlueSoft.copy(alpha = 0.52f),
        style = Stroke(width = 1.15f * unit, cap = StrokeCap.Round),
    )
    // USSR border: soft amber halo + crisp gold line. The real country shape
    // (including Kaliningrad, Sakhalin, Chukotka, Central Asia, Baltics,
    // Ukraine, Belarus, Caucasus) comes from the historical 1960 polygon.
    for (path in globe.ussr) {
        drawPath(
            path,
            color = VhsColors.Amber.copy(alpha = 0.20f),
            style = Stroke(width = 5.1f * unit, join = StrokeJoin.Round, cap = StrokeCap.Round),
        )
        drawPath(
            path,
            color = Color(0xFFFFD27A),
            style = Stroke(width = 1.80f * unit, join = StrokeJoin.Round, cap = StrokeCap.Round),
        )
    }
}
