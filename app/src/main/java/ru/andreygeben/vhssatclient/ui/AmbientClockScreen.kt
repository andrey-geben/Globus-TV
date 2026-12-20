package ru.andreygeben.vhssatclient.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private data class DialTick(val position: Offset, val inward: Offset)

/**
 * A red city beacon on the hologram globe plus a compact two-line label:
 * the city name above, its numeric HH:MM:SS below. Both lines share one ink
 * and one type size. columnX is the common left rail for the left column and
 * the mirrored right rail for the right column (which is right-aligned);
 * attachY is the vertical centre of the two-line block as a screen fraction.
 */
private data class GlobeCityClock(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val timeZoneId: String,
    val russianCity: Boolean,
    val leftColumn: Boolean,
    val columnX: Float,
    val attachY: Float
)

private const val CLOCK_LEFT_COLUMN = .142f
private const val CLOCK_RIGHT_COLUMN = 1f - CLOCK_LEFT_COLUMN // mirrored right rail, .858w
private const val CLOCK_ROW_1 = .252f
private const val CLOCK_ROW_2 = .321f
private const val CLOCK_ROW_3 = .390f
private const val CLOCK_ROW_4 = .610f
private const val CLOCK_ROW_5 = .679f
private const val CLOCK_ROW_6 = .748f

private val GLOBE_CITY_CLOCKS = listOf(
    // Left column: dots run west→east, rows run top→bottom without crossing.
    GlobeCityClock("London", 51.5074, -0.1278, "Europe/London", false, true, CLOCK_LEFT_COLUMN, CLOCK_ROW_1),
    GlobeCityClock("Paris", 48.8566, 2.3522, "Europe/Paris", false, true, CLOCK_LEFT_COLUMN, CLOCK_ROW_2),
    GlobeCityClock("Berlin", 52.5200, 13.4050, "Europe/Berlin", false, true, CLOCK_LEFT_COLUMN, CLOCK_ROW_3),
    GlobeCityClock("Санкт-Петербург", 59.9343, 30.3351, "Europe/Moscow", true, true, CLOCK_LEFT_COLUMN, CLOCK_ROW_4),
    GlobeCityClock("Москва", 55.7558, 37.6173, "Europe/Moscow", true, true, CLOCK_LEFT_COLUMN, CLOCK_ROW_5),
    GlobeCityClock("Симферополь", 44.9521, 34.1024, "Europe/Simferopol", true, true, CLOCK_LEFT_COLUMN, CLOCK_ROW_6),
    // Right column: three Russian cities on top (Petropavlovsk→Magadan→Vladivostok),
    // three green foreign cities below. The 3+3 grid mirrors the left column
    // under a 180° turn: green top-left ↔ green bottom-right, burgundy vice versa.
    GlobeCityClock("Петропавловск-Камчатский", 53.0370, 158.6559, "Asia/Kamchatka", true, false, CLOCK_RIGHT_COLUMN, CLOCK_ROW_1),
    GlobeCityClock("Магадан", 59.5638, 150.8035, "Asia/Magadan", true, false, CLOCK_RIGHT_COLUMN, CLOCK_ROW_2),
    GlobeCityClock("Владивосток", 43.1155, 131.8855, "Asia/Vladivostok", true, false, CLOCK_RIGHT_COLUMN, CLOCK_ROW_3),
    GlobeCityClock("Beijing", 39.9042, 116.4074, "Asia/Shanghai", false, false, CLOCK_RIGHT_COLUMN, CLOCK_ROW_4),
    GlobeCityClock("Karachi", 24.8607, 67.0011, "Asia/Karachi", false, false, CLOCK_RIGHT_COLUMN, CLOCK_ROW_5),
    GlobeCityClock("Dubai", 25.2048, 55.2708, "Asia/Dubai", false, false, CLOCK_RIGHT_COLUMN, CLOCK_ROW_6)
)

private data class CityClockFormatters(
    val city: GlobeCityClock,
    val time: SimpleDateFormat
)

/**
 * Orthographic projection matching tools/generate_globe_map.py:
 * centre 55N 70E, unit disk +y down. Returns the point on the visible sphere
 * in screen pixels, or null if a city lies beyond the globe horizon.
 */
private fun projectCityOnGlobe(latitude: Double, longitude: Double, cx: Float, cy: Float, radius: Float): Offset? {
    val phi = Math.toRadians(latitude)
    val dLambda = Math.toRadians(longitude) - Math.toRadians(70.0)
    val phi0 = Math.toRadians(55.0)
    val cosC = kotlin.math.sin(phi0) * kotlin.math.sin(phi) + kotlin.math.cos(phi0) * kotlin.math.cos(phi) * kotlin.math.cos(dLambda)
    if (cosC <= 0.002) return null
    val x = kotlin.math.cos(phi) * kotlin.math.sin(dLambda)
    val y = -(kotlin.math.cos(phi0) * kotlin.math.sin(phi) - kotlin.math.sin(phi0) * kotlin.math.cos(phi) * kotlin.math.cos(dLambda))
    return Offset(cx + radius * x.toFloat(), cy + radius * y.toFloat())
}

/** City name for the time zone currently selected on the TV (not hard-coded to Yekaterinburg). */
private fun homeZoneCity(zoneId: String): String = when (zoneId) {
    "Europe/Kaliningrad" -> "Калининград"
    "Europe/Moscow" -> "Москва"
    "Europe/Samara" -> "Самара"
    "Asia/Yekaterinburg" -> "Екатеринбург"
    "Asia/Omsk" -> "Омск"
    "Asia/Krasnoyarsk" -> "Красноярск"
    "Asia/Irkutsk" -> "Иркутск"
    "Asia/Yakutsk" -> "Якутск"
    "Asia/Vladivostok" -> "Владивосток"
    "Asia/Magadan" -> "Магадан"
    "Asia/Kamchatka" -> "Петропавловск-Камчатский"
    "Europe/Simferopol" -> "Симферополь"
    else -> zoneId.substringAfterLast('/').replace('_', ' ')
}

private fun utcOffsetLabel(offsetMillis: Int): String {
    val minutes = offsetMillis / 60000
    val sign = if (minutes >= 0) "+" else "−"
    val absolute = abs(minutes)
    return String.format(Locale.ROOT, "UTC%s%02d:%02d", sign, absolute / 60, absolute % 60)
}

/**
 * Walks clockwise from 12 o'clock around a rounded rectangle border.
 * Position is relative to the dial centre; inward is a unit vector.
 */
private fun tickOnRoundedRect(distance: Float, halfWidth: Float, halfHeight: Float, radius: Float): DialTick {
    val r = radius.coerceIn(1f, minOf(halfWidth, halfHeight) - 1f)
    val sx = halfWidth - r
    val sy = halfHeight - r
    val arc = (PI.toFloat() * r) / 2f
    val perimeter = 4f * (sx + sy) + 4f * arc
    var d = distance % perimeter
    if (d <= sx) return DialTick(Offset(d, -halfHeight), Offset(0f, 1f))
    d -= sx
    if (d <= arc) {
        val cx = sx; val cy = -sy; val angle = -PI.toFloat() / 2f + d / r
        val pos = Offset(cx + r * cos(angle), cy + r * sin(angle))
        return DialTick(pos, Offset((cx - pos.x) / r, (cy - pos.y) / r))
    }
    d -= arc
    if (d <= 2f * sy) return DialTick(Offset(halfWidth, -sy + d), Offset(-1f, 0f))
    d -= 2f * sy
    if (d <= arc) {
        val cx = sx; val cy = sy; val angle = d / r
        val pos = Offset(cx + r * cos(angle), cy + r * sin(angle))
        return DialTick(pos, Offset((cx - pos.x) / r, (cy - pos.y) / r))
    }
    d -= arc
    if (d <= 2f * sx) return DialTick(Offset(sx - d, halfHeight), Offset(0f, -1f))
    d -= 2f * sx
    if (d <= arc) {
        val cx = -sx; val cy = sy; val angle = PI.toFloat() / 2f + d / r
        val pos = Offset(cx + r * cos(angle), cy + r * sin(angle))
        return DialTick(pos, Offset((cx - pos.x) / r, (cy - pos.y) / r))
    }
    d -= arc
    if (d <= 2f * sy) return DialTick(Offset(-halfWidth, sy - d), Offset(1f, 0f))
    d -= 2f * sy
    if (d <= arc) {
        val cx = -sx; val cy = -sy; val angle = PI.toFloat() + d / r
        val pos = Offset(cx + r * cos(angle), cy + r * sin(angle))
        return DialTick(pos, Offset((cx - pos.x) / r, (cy - pos.y) / r))
    }
    d -= arc
    return DialTick(Offset(-sx + d.coerceAtMost(sx), -halfHeight), Offset(0f, 1f))
}

/**
 * Full-screen real-time analog clock, a built-in Globus-TV pseudo-channel.
 * Rectangular TV-panel dial; same hologram globe and blue/violet/cyan/amber
 * palette as the launch animation. Hands stay well inside the panel.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AmbientClockScreen(onBack: () -> Unit, onNext: () -> Unit, onPrev: () -> Unit) {
    val now by produceState(System.currentTimeMillis()) {
        while (isActive) {
            value = System.currentTimeMillis()
            delay(100)
        }
    }
    BackHandler(onBack = onBack)
    val locale = Locale.forLanguageTag("ru-RU")
    val nowDate = Date(now)
    val dateText = SimpleDateFormat("EEEE, d MMMM yyyy", locale).format(nowDate)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    val cityClockFormats = remember {
        GLOBE_CITY_CLOCKS.map { city ->
            val zone = TimeZone.getTimeZone(city.timeZoneId)
            CityClockFormatters(
                city = city,
                time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).apply { timeZone = zone }
            )
        }
    }
    val systemZone = TimeZone.getDefault()
    val homeZoneText = "ВАШ ПОЯС  ·  ${homeZoneCity(systemZone.id).uppercase(locale)}  ·  ${utcOffsetLabel(systemZone.getOffset(now))}"
    val globe = remember { ProjectedGlobe() }
    val starColors = remember { listOf(Color(0xFFE2F2FF), VhsColors.BlueSoft, Color(0xFFC4B5FD), Color(0xFF99F6E4)) }

    Box(
        Modifier.fillMaxSize().background(Color(0xFF040A12)).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.Back -> { onBack(); true }
                Key.DirectionUp -> { onPrev(); true }
                Key.DirectionDown -> { onNext(); true }
                else -> false
            }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val dial = Rect(w * .065f, h * .108f, w * .935f, h * .862f)
            val center = dial.center
            val phase = (now % 60000L) / 60000f * 2f * PI.toFloat()
            val pulse = (now % 5200L) / 5200f
            val breathe = 0.80f + 0.20f * (0.5f + 0.5f * sin(phase * 2f))
            val cyan = Color(0xFFE2F2FF)

            // Launch-animation palette: deep space + breathing cyan/violet aura.
            drawRect(Brush.verticalGradient(listOf(Color(0xFF050D14), Color(0xFF081A2B), Color(0xFF030912))))
            drawCircle(
                Brush.radialGradient(listOf(VhsColors.Blue.copy(alpha = .17f * breathe), VhsColors.Violet.copy(alpha = .115f * breathe), Color.Transparent), center = Offset(w * .5f, h * .45f), radius = w * .47f),
                radius = w * .47f, center = Offset(w * .5f, h * .45f)
            )
            drawCircle(
                Brush.radialGradient(listOf(VhsColors.Teal.copy(alpha = .085f), Color.Transparent), center = Offset(w * .82f, h * .63f), radius = w * .30f),
                radius = w * .30f, center = Offset(w * .82f, h * .63f)
            )

            // Half as thick, strictly square corners, muted antique gold.
            val thin = h * .0028f
            val wide = h * .011f
            val goldSoft = Color(0xFFB59B66)
            val goldMid = Color(0xFF9F8554)
            val goldDeep = Color(0xFF806A43)
            val goldLight = Color(0xFFD0B57B)
            val goldShadow = Color(0xFF352817)
            // Very restrained warm aura behind the TV-panel bezel.
            drawRect(
                color = goldDeep.copy(alpha = .07f),
                topLeft = Offset(dial.left - wide * .32f, dial.top - wide * .32f),
                size = Size(dial.width + wide * .64f, dial.height + wide * .64f),
                style = Stroke(width = wide * 1.25f)
            )
            // Glass screen of the TV panel — sharp rectangular screen, no rounded corners.
            drawRect(
                brush = Brush.verticalGradient(listOf(Color(0xFF0D2539), Color(0xFF071827), Color(0xFF040D19))),
                topLeft = dial.topLeft, size = dial.size
            )
            // Subtle colour wash inside the screen, like the hologram glow.
            drawRect(
                brush = Brush.linearGradient(
                    listOf(VhsColors.Blue.copy(alpha = .065f), Color.Transparent, VhsColors.Violet.copy(alpha = .055f)),
                    start = dial.topLeft, end = Offset(dial.right, dial.bottom)
                ),
                topLeft = dial.topLeft, size = dial.size
            )

            // Quiet star field in the launch palette.
            for (i in 0 until 48) {
                val fx = ((i * 73 + 19) % 101) / 100f
                val fy = ((i * 47 + 13) % 97) / 96f
                val p = Offset(fx * w, fy * h)
                val twinkle = .13f + .15f * (0.5f + 0.5f * sin(i * 1.91f + phase * 3.2f))
                drawCircle(starColors[i % starColors.size].copy(alpha = twinkle), radius = (.65f + (i % 3) * .42f) * density, center = p)
            }

            // Three square trim bands in dim gold. The outer lip catches light,
            // the wide bevel shades diagonally, and the inner lip is a dark recessed shadow.
            val insetOuter = thin / 2f
            drawRect(
                brush = Brush.linearGradient(
                    listOf(goldLight.copy(alpha = .90f), goldSoft.copy(alpha = .82f), goldDeep.copy(alpha = .92f)),
                    start = dial.topLeft, end = Offset(dial.right, dial.bottom)
                ),
                topLeft = Offset(dial.left + insetOuter, dial.top + insetOuter),
                size = Size(dial.width - 2f * insetOuter, dial.height - 2f * insetOuter),
                style = Stroke(width = thin)
            )
            val insetWide = thin + wide / 2f
            drawRect(
                brush = Brush.linearGradient(
                    listOf(goldSoft.copy(alpha = .90f), goldMid.copy(alpha = .92f), goldDeep.copy(alpha = .96f), Color(0xFF6B5635).copy(alpha = .96f)),
                    start = dial.topLeft, end = Offset(dial.right, dial.bottom)
                ),
                topLeft = Offset(dial.left + insetWide, dial.top + insetWide),
                size = Size(dial.width - 2f * insetWide, dial.height - 2f * insetWide),
                style = Stroke(width = wide)
            )
            val insetInner = thin + wide + thin / 2f
            drawRect(
                brush = Brush.linearGradient(
                    listOf(goldShadow.copy(alpha = .96f), Color(0xFF5D482B).copy(alpha = .94f), goldShadow.copy(alpha = .96f)),
                    start = Offset(dial.left, dial.bottom), end = Offset(dial.right, dial.top)
                ),
                topLeft = Offset(dial.left + insetInner, dial.top + insetInner),
                size = Size(dial.width - 2f * insetInner, dial.height - 2f * insetInner),
                style = Stroke(width = thin)
            )
            // Soft cast shadow inside the bezel + a faint warm lip at the lower/right
            // inner edge: the face now reads as a slightly recessed TV glass panel.
            val faceInset = thin + wide + thin
            val faceTopLeft = Offset(dial.left + faceInset, dial.top + faceInset)
            val faceSize = Size(dial.width - 2f * faceInset, dial.height - 2f * faceInset)
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = .43f), Color.Black.copy(alpha = .15f), Color.Transparent, Color(0xFFD0B57B).copy(alpha = .040f)),
                    startY = faceTopLeft.y, endY = faceTopLeft.y + faceSize.height
                ), topLeft = faceTopLeft, size = faceSize
            )
            drawRect(
                brush = Brush.horizontalGradient(
                    listOf(Color.Black.copy(alpha = .27f), Color.Black.copy(alpha = .07f), Color.Transparent, Color(0xFFD0B57B).copy(alpha = .028f)),
                    startX = faceTopLeft.x, endX = faceTopLeft.x + faceSize.width
                ), topLeft = faceTopLeft, size = faceSize
            )

            // Minute track follows the square rectangular bezel; every mark points inward.
            val tickInset = insetInner + thin / 2f + h * .020f
            val halfW = dial.width / 2f - tickInset
            val halfH = dial.height / 2f - tickInset
            val tickRadius = 1f
            val perimeter = 4f * ((halfW - tickRadius) + (halfH - tickRadius)) + 2f * PI.toFloat() * tickRadius
            for (i in 0 until 60) {
                val p = tickOnRoundedRect(i / 60f * perimeter, halfW, halfH, tickRadius)
                val at = Offset(center.x + p.position.x, center.y + p.position.y)
                val major = i % 5 == 0
                // XII, III, VI, IX are numerals only — no tick underneath them.
                if (i % 15 == 0) continue
                val length = if (major) h * .040f else h * .017f
                // Radial pointers: from every position on the square track straight toward the dial centre.
                val vx = center.x - at.x
                val vy = center.y - at.y
                val distance = sqrt(vx * vx + vy * vy)
                val inside = Offset(at.x + vx / distance * length, at.y + vy / distance * length)
                drawLine(
                    color = if (major) cyan.copy(alpha = .84f) else VhsColors.BlueSoft.copy(alpha = .34f),
                    start = at, end = inside,
                    strokeWidth = if (major) h * .0062f else h * .0027f, cap = StrokeCap.Round
                )
            }

            val verticalLabelInset = h * .039f
            val sideLabelInset = h * .093f
            val numerals = listOf(
                "XII" to Offset(center.x, center.y - halfH + verticalLabelInset),
                "III" to Offset(center.x + halfW - sideLabelInset, center.y),
                "VI" to Offset(center.x, center.y + halfH - verticalLabelInset),
                "IX" to Offset(center.x - halfW + sideLabelInset, center.y)
            )
            val numeralPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = h * .080f
                typeface = Typeface.create("serif", Typeface.NORMAL)
                color = Color(0xFFBFA36A).copy(alpha = .94f).toArgb()
                letterSpacing = 0.035f
            }
            numerals.forEach { (label, at) ->
                drawContext.canvas.nativeCanvas.drawText(label, at.x, at.y - (numeralPaint.ascent() + numeralPaint.descent()) / 2f, numeralPaint)
            }

            // The exact hologram globe from the introductory animation, seated at the dial centre.
            drawHologramGlobe(center.x, center.y, h * .203f, pulse, 0.86f + .10f * breathe, globe)

            val cal = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = now }
            val hours = cal.get(Calendar.HOUR_OF_DAY) % 12
            val minutes = cal.get(Calendar.MINUTE)
            val seconds = cal.get(Calendar.SECOND)
            val millis = cal.get(Calendar.MILLISECOND)
            val smoothSeconds = seconds + millis / 1000f

            fun hand(length: Float, units: Float, width: Float, color: Color, tail: Float = 0f) {
                val angle = (units * 6f - 90f) * PI.toFloat() / 180f
                val dx = cos(angle); val dy = sin(angle)
                val px = -dy; val py = dx
                val base = Offset(center.x - dx * tail, center.y - dy * tail)
                val tip = Offset(center.x + dx * length, center.y + dy * length)
                fun blade(baseWidth: Float, tipWidth: Float): Path {
                    val half = baseWidth / 2f
                    val tipHalf = tipWidth / 2f
                    return Path().apply {
                        moveTo(base.x + px * half, base.y + py * half)
                        // Flat, narrow truncated-cone end — no round caps, no needle point.
                        lineTo(tip.x + px * tipHalf, tip.y + py * tipHalf)
                        lineTo(tip.x - px * tipHalf, tip.y - py * tipHalf)
                        lineTo(base.x - px * half, base.y - py * half)
                        close()
                    }
                }
                // Soft halo + slim contrasting edge + solid tapered blade.
                val tipWidth = width * .40f
                drawPath(blade(width + h * .0075f, tipWidth + h * .003f), color.copy(alpha = .16f))
                drawPath(blade(width + h * .0032f, tipWidth + h * .0013f), Color(0xFF041321).copy(alpha = .76f))
                drawPath(blade(width, tipWidth), color)
            }

            // Slender truncated-cone blades: second is longest, minute next, hour shortest.
            hand(h * .185f, hours * 5f + minutes / 12f + seconds / 720f, h * .030f, Color(0xFFF5FAFF), tail = h * .006f)
            hand(h * .225f, minutes + seconds / 60f + millis / 60000f, h * .019f, Color(0xFFE8F5FF), tail = h * .010f)
            hand(h * .260f, smoothSeconds, h * .0075f, VhsColors.Amber, tail = h * .011f)

            // Small warm jewel at the exact centre; diameters are half the previous hub.
            drawCircle(Color.Black.copy(alpha = .38f), radius = h * .018f, center = center)
            drawCircle(Color(0xFF041321).copy(alpha = .88f), radius = h * .0155f, center = center)
            drawCircle(VhsColors.Amber.copy(alpha = .30f), radius = h * .0115f, center = center)
            drawCircle(Color(0xFFE7B55C), radius = h * .007f, center = center)
            drawCircle(Color(0xFF07131F), radius = h * .00275f, center = center)

            // Red only on the tiny city points. The two-line annotation uses a
            // restrained slate-blue three tones lighter than the dark glass;
            // its dashed leaders are two tones lighter still, hence quieter than text.
            val beaconRed = Color(0xFFFF5B55)
            // Russian cities and their clocks: deep velvet burgundy.
            val russianInk = Color(0xFF9F3A55)
            // Non-Russian cities and their clocks: translucent dark malachite green.
            val foreignInk = Color(0xFF1B9C86).copy(alpha = .76f)
            val cityText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = h * .023f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                letterSpacing = .012f
                fontFeatureSettings = "tnum"
                color = russianInk.toArgb()
            }
            val metrics = cityText.fontMetrics
            val lineStep = h * .032f
            val calloutLine = Color(0xFF9BBACB).copy(alpha = .22f)
            for (formatter in cityClockFormats) {
                val city = formatter.city
                val dot = projectCityOnGlobe(city.latitude, city.longitude, center.x, center.y, h * .203f) ?: continue
                val cityName = city.name
                val cityTime = formatter.time.format(nowDate)
                cityText.color = (if (city.russianCity) russianInk else foreignInk).toArgb()
                val blockWidth = maxOf(cityText.measureText(cityName), cityText.measureText(cityTime))
                // Mirror symmetry: the left column is left-aligned and its leaders
                // meet each block's actual right edge; the right column is right-
                // aligned on a mirrored rail and its leaders meet each actual left edge.
                val anchorX = w * city.columnX
                val attachY = h * city.attachY
                val gap = w * .0125f
                val end = Offset(
                    if (city.leftColumn) anchorX + blockWidth + gap else anchorX - blockWidth - gap,
                    attachY
                )
                // Dashed leader: each dash is drawn inward from the dot to the label.
                val vx = end.x - dot.x
                val vy = end.y - dot.y
                val lineLength = sqrt(vx * vx + vy * vy)
                val ux = vx / lineLength
                val uy = vy / lineLength
                val dash = h * .0064f
                val step = h * .0125f
                var along = 0f
                while (along < lineLength) {
                    val to = minOf(along + dash, lineLength)
                    drawLine(
                        calloutLine,
                        start = Offset(dot.x + ux * along, dot.y + uy * along),
                        end = Offset(dot.x + ux * to, dot.y + uy * to),
                        strokeWidth = h * .0013f, cap = StrokeCap.Round
                    )
                    along += step
                }
                // Tiny red points, not pins; a faint red halo keeps them legible over land/graticule.
                drawCircle(beaconRed.copy(alpha = .18f), radius = h * .0070f, center = dot)
                drawCircle(beaconRed, radius = h * .0028f, center = dot)
                drawCircle(Color(0xFF9B302B).copy(alpha = .55f), radius = h * .00070f, center = dot)

                val firstBaseline = attachY - (lineStep + metrics.descent + metrics.ascent) / 2f
                val secondBaseline = firstBaseline + lineStep
                cityText.textAlign = if (city.leftColumn) Paint.Align.LEFT else Paint.Align.RIGHT
                drawContext.canvas.nativeCanvas.apply {
                    drawText(cityName, anchorX, firstBaseline, cityText)
                    drawText(cityTime, anchorX, secondBaseline, cityText)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 46.dp, vertical = 30.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("GLOBUS-TV  ·  ЧАСЫ", style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.0.sp), color = VhsColors.BlueSoft.copy(alpha = .86f))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    homeZoneText,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.25.sp),
                    color = Color(0xFFCDB37B).copy(alpha = .76f), maxLines = 1, softWrap = false
                )
            }
            Text(dateText.uppercase(locale), style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp), color = VhsColors.TextSecondary.copy(alpha = .9f))
        }
        Text(
            "Back — к каналам   ·   ▲▼ — другие сцены",
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 25.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 1.2.sp),
            color = VhsColors.BlueSoft.copy(alpha = .34f)
        )
    }
}
