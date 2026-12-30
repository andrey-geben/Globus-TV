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
    val p = Offset(cx + rx * cos(angle), cy + ry * sin(angle))
    val glow = 0.72f + 0.28f * sin(angle * 2f + spec.initial)

    rotate(spec.tilt, Offset(cx, cy)) {
        // Soft luminous halo behind the silver body.
        val haloRadius = 36f * 1.dp.toPx()
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    spec.color.copy(alpha = 0.20f * glow),
                    spec.color.copy(alpha = 0.07f * glow),
                    Color.Transparent,
                ),
                center = p,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = p,
        )

        // Undo the orbit tilt so the satellite keeps the reference attitude:
        // dish at lower-left, cylindrical bus rising to upper-right.
        rotate(-spec.tilt, p) {
            drawReferenceSatellite(p)
        }
    }
}

private const val SAT_REF_ANCHOR_X = 270f
private const val SAT_REF_ANCHOR_Y = 176.5f
private const val SAT_REF_SCALE_DP = 0.1333f

private fun quadPath(a: Offset, b: Offset, c: Offset, d: Offset): Path = Path().apply {
    moveTo(a.x, a.y)
    lineTo(b.x, b.y)
    lineTo(c.x, c.y)
    lineTo(d.x, d.y)
    close()
}

/**
 * Vector redraw of the supplied satellite reference. Coordinates are in the
 * 540x360 reference space; the outer transform maps them into the orbit.
 * The artwork is intentionally assembled from paths and gradients only, so
 * it stays crisp on every Android TV density and needs no bitmap asset.
 */
private fun DrawScope.drawReferenceSatellite(center: Offset) {
    val unit = SAT_REF_SCALE_DP * 1.dp.toPx()
    withTransform({
        translate(center.x, center.y)
        scale(unit, unit, pivot = Offset.Zero)
        translate(-SAT_REF_ANCHOR_X, -SAT_REF_ANCHOR_Y)
    }) {
        drawSatellitePanel(
            a = Offset(48f, 88f),
            b = Offset(117f, 48f),
            c = Offset(255f, 129f),
            d = Offset(185f, 164f),
        )
        drawSatellitePanel(
            a = Offset(283f, 225f),
            b = Offset(354f, 184f),
            c = Offset(494f, 266f),
            d = Offset(422f, 307f),
        )

        // Short mounting arms from the bus to each photovoltaic wing.
        drawLine(
            color = Color(0xFF919BA6),
            start = Offset(228f, 150f),
            end = Offset(246f, 133f),
            strokeWidth = 5.4f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0xFF707983),
            start = Offset(311f, 193f),
            end = Offset(302f, 207f),
            strokeWidth = 5.4f,
            cap = StrokeCap.Round,
        )

        drawSatelliteBus()
        drawSatelliteDish()
    }
}

private fun DrawScope.drawSatellitePanel(
    a: Offset,
    b: Offset,
    c: Offset,
    d: Offset,
) {
    // Visible side/underside of the solar array, then the blue face.
    val thick = Offset(3.2f, 4.8f)
    drawPath(
        quadPath(a + thick, b + thick, c + thick, d + thick),
        Color(0xFF343E4A),
    )
    val face = quadPath(a, b, c, d)
    drawPath(
        face,
        brush = Brush.linearGradient(
            colors = listOf(
                Color(0xFF3B8BD7),
                Color(0xFF2462A9),
                Color(0xFF123E71),
            ),
            start = a,
            end = d,
        ),
    )
    drawPath(
        face,
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.15f),
                Color.Transparent,
                Color.Black.copy(alpha = 0.10f),
            ),
            start = b,
            end = d,
        ),
    )

    // 13 columns along the wing and 6 rows across it, as on the reference.
    val du = b - a
    val dv = d - a
    fun point(u: Float, v: Float) = Offset(
        a.x + du.x * u + dv.x * v,
        a.y + du.y * u + dv.y * v,
    )
    val grid = Color(0xFFC7D9EC)
    for (i in 1 until 13) {
        val u = i / 13f
        drawLine(
            color = grid.copy(alpha = 0.48f),
            start = point(u, 0.015f),
            end = point(u, 0.985f),
            strokeWidth = 1.25f,
            cap = StrokeCap.Round,
        )
    }
    for (j in 1 until 6) {
        val v = j / 6f
        drawLine(
            color = grid.copy(alpha = if (j == 3) 0.78f else 0.50f),
            start = point(0.012f, v),
            end = point(0.988f, v),
            strokeWidth = if (j == 3) 2.0f else 1.25f,
            cap = StrokeCap.Round,
        )
    }

    drawPath(
        face,
        color = Color(0xFFCCD3DB),
        style = Stroke(width = 2.0f, join = StrokeJoin.Round),
    )
    drawPath(
        face,
        color = Color(0xFF0B2A4D).copy(alpha = 0.45f),
        style = Stroke(width = 0.85f, join = StrokeJoin.Round),
    )
    drawLine(
        color = Color.White.copy(alpha = 0.42f),
        start = a,
        end = b,
        strokeWidth = 1.8f,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawSatelliteBus() {
    val ax = SAT_REF_ANCHOR_X
    val ay = SAT_REF_ANCHOR_Y
    rotate(-28f, pivot = Offset(ax, ay)) {
        fun cylinder(
            x0: Float,
            x1: Float,
            radius: Float,
            colors: List<Color>,
            corner: Float,
            outline: Color = Color(0xFF6E7882).copy(alpha = 0.85f),
        ) {
            val topLeft = Offset(ax + x0, ay - radius)
            val size = Size(x1 - x0, radius * 2f)
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = colors,
                    start = Offset(ax + x0, ay - radius),
                    end = Offset(ax + x0, ay + radius),
                ),
                topLeft = topLeft,
                size = size,
                cornerRadius = CornerRadius(corner, corner),
            )
            drawRoundRect(
                color = outline,
                topLeft = topLeft,
                size = size,
                cornerRadius = CornerRadius(corner, corner),
                style = Stroke(width = 1.4f),
            )
        }

        val silver = listOf(
            Color(0xFF7E8791),
            Color(0xFFD8DEE5),
            Color(0xFFFFFFFF),
            Color(0xFFF4F6F9),
            Color(0xFFD5DCE3),
            Color(0xFF9DA7B2),
            Color(0xFF6F7983),
        )
        val darkMetal = listOf(
            Color(0xFF8A929B),
            Color(0xFF4E5660),
            Color(0xFF2B3037),
            Color(0xFF454D56),
            Color(0xFF7C858E),
        )
        val collar = listOf(
            Color(0xFF7F8891),
            Color(0xFF444C55),
            Color(0xFF2A3037),
            Color(0xFF3E454D),
            Color(0xFF6F7780),
        )

        // Dark connector between the main bus and the rear canister.
        cylinder(62f, 96f, 24f, collar, 6f, Color(0xFF2A3036).copy(alpha = 0.9f))
        // Rear white canister.
        cylinder(89f, 126f, 29f, silver, 10f, Color(0xFF78828C).copy(alpha = 0.8f))
        drawOval(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFE5E9ED), Color(0xFFC4CBD2), Color(0xFF89939E)),
                start = Offset(ax + 118f, ay - 29f),
                end = Offset(ax + 128f, ay + 29f),
            ),
            topLeft = Offset(ax + 118f, ay - 29f),
            size = Size(12f, 58f),
        )
        // Rear nozzle.
        cylinder(124f, 139f, 12.5f, darkMetal, 10f, Color(0xFF2C3238).copy(alpha = 0.95f))
        drawLine(
            color = Color(0xFFD4DAE0).copy(alpha = 0.55f),
            start = Offset(ax + 126f, ay - 5f),
            end = Offset(ax + 136f, ay - 5f),
            strokeWidth = 2.2f,
            cap = StrokeCap.Round,
        )
        // Front hub, mostly hidden behind the reflector dish.
        cylinder(-76f, -45f, 22f, collar, 9f, Color(0xFF2A3036).copy(alpha = 0.9f))
        // Main white/silver cylindrical bus.
        cylinder(-47f, 68f, 37f, silver, 19f, Color(0xFF6E7882).copy(alpha = 0.85f))
        drawOval(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF9AA4AE), Color(0xFFE1E6EB), Color(0xFF7B858F)),
                start = Offset(ax + 58f, ay - 37f),
                end = Offset(ax + 72f, ay + 37f),
            ),
            topLeft = Offset(ax + 58f, ay - 37f),
            size = Size(15f, 74f),
        )
        drawOval(
            color = Color(0xFF6C7680).copy(alpha = 0.65f),
            topLeft = Offset(ax + 58f, ay - 37f),
            size = Size(15f, 74f),
            style = Stroke(width = 1.4f),
        )
        drawOval(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF7F8993), Color(0xFFCBD2D9), Color(0xFF98A2AC)),
                start = Offset(ax - 53f, ay - 37f),
                end = Offset(ax - 37f, ay + 37f),
            ),
            topLeft = Offset(ax - 53f, ay - 37f),
            size = Size(15f, 74f),
        )
        drawLine(
            color = Color.White.copy(alpha = 0.55f),
            start = Offset(ax - 33f, ay - 24f),
            end = Offset(ax + 49f, ay - 24f),
            strokeWidth = 5f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0xFF5E6974).copy(alpha = 0.16f),
            start = Offset(ax - 32f, ay + 30f),
            end = Offset(ax + 49f, ay + 30f),
            strokeWidth = 7f,
            cap = StrokeCap.Round,
        )
        for (x in listOf(-30f, 50f)) {
            drawLine(
                color = Color(0xFF5B6671).copy(alpha = 0.14f),
                start = Offset(ax + x, ay - 35f),
                end = Offset(ax + x, ay + 35f),
                strokeWidth = 4f,
            )
            drawLine(
                color = Color.White.copy(alpha = 0.35f),
                start = Offset(ax + x + 3.5f, ay - 33f),
                end = Offset(ax + x + 3.5f, ay + 31f),
                strokeWidth = 1.6f,
            )
        }
        // Highlight on the rear canister.
        drawLine(
            color = Color.White.copy(alpha = 0.50f),
            start = Offset(ax + 96f, ay - 18f),
            end = Offset(ax + 118f, ay - 18f),
            strokeWidth = 3.4f,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawSatelliteDish() {
    val dishCenter = Offset(184f, 223f)
    rotate(-11f, dishCenter) {
        val outer = Size(116f, 128f)
        val outerTopLeft = Offset(dishCenter.x - outer.width / 2f, dishCenter.y - outer.height / 2f)
        drawOval(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFFF4F6F8),
                    Color(0xFFD3D8DE),
                    Color(0xFF8E97A1),
                    Color(0xFFC9CFD6),
                ),
                start = Offset(dishCenter.x - 55f, dishCenter.y - 65f),
                end = Offset(dishCenter.x + 55f, dishCenter.y + 65f),
            ),
            topLeft = outerTopLeft,
            size = outer,
        )
        drawOval(
            color = Color(0xFF6B747E).copy(alpha = 0.85f),
            topLeft = outerTopLeft,
            size = outer,
            style = Stroke(width = 2.2f),
        )
        val inner = Size(104f, 112f)
        val innerTopLeft = Offset(dishCenter.x - inner.width / 2f, dishCenter.y - inner.height / 2f)
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFD9DDE1),
                    Color(0xFFB1B6BC),
                    Color(0xFF878F97),
                    Color(0xFF6E767E),
                ),
                center = Offset(dishCenter.x - 20f, dishCenter.y - 30f),
                radius = 95f,
            ),
            topLeft = innerTopLeft,
            size = inner,
        )
        drawOval(
            color = Color(0xFF4D555E).copy(alpha = 0.65f),
            topLeft = innerTopLeft,
            size = inner,
            style = Stroke(width = 1.6f),
        )
        drawArc(
            color = Color.White.copy(alpha = 0.55f),
            startAngle = 205f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = outerTopLeft,
            size = outer,
            style = Stroke(width = 2.2f, cap = StrokeCap.Round),
        )
    }

    // Three feed struts crossing the bowl and converging on the receiver horn.
    val feed = Offset(108f, 267f)
    for (target in listOf(Offset(157f, 168f), Offset(238f, 239f), Offset(199f, 285f))) {
        drawLine(
            color = Color(0xFF4D5560).copy(alpha = 0.95f),
            start = feed,
            end = target,
            strokeWidth = 2.4f,
            cap = StrokeCap.Round,
        )
    }
    val hornCenter = Offset(98f, 270f)
    rotate(-25f, hornCenter) {
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFF2F3F5), Color(0xFFC9CFD6), Color(0xFF8E979F)),
                start = Offset(84f, 265f),
                end = Offset(84f, 275f),
            ),
            topLeft = Offset(84f, 265.5f),
            size = Size(27f, 9f),
            cornerRadius = CornerRadius(4.5f, 4.5f),
        )
        drawRoundRect(
            color = Color(0xFF7A838D),
            topLeft = Offset(84f, 265.5f),
            size = Size(27f, 9f),
            cornerRadius = CornerRadius(4.5f, 4.5f),
            style = Stroke(width = 1.2f),
        )
        drawRoundRect(
            color = Color(0xFF646D77),
            topLeft = Offset(84.5f, 266f),
            size = Size(5f, 8f),
            cornerRadius = CornerRadius(2f, 2f),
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
