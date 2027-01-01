package ru.andreygeben.vhssatclient.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.andreygeben.vhssatclient.globus.GlobusWeather
import ru.andreygeben.vhssatclient.globus.GlobusWeatherSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local clock/date plus current conditions; weather failure never blocks the header. */
@Composable
internal fun GlobusClockWeatherPill(modifier: Modifier = Modifier) {
    val locale = remember { Locale.forLanguageTag("ru-RU") }
    val timeFormat = remember(locale) { SimpleDateFormat("HH:mm", locale) }
    val dateFormat = remember(locale) { SimpleDateFormat("EEE, d MMMM yyyy", locale) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var weather by remember { mutableStateOf<GlobusWeatherSnapshot?>(GlobusWeather.cached()) }
    var weatherLoading by remember { mutableStateOf(weather == null) }

    LaunchedEffect(Unit) {
        while (true) {
            val millis = System.currentTimeMillis()
            now = millis
            delay(60_000L - (millis % 60_000L) + 40L)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            val updated = withContext(Dispatchers.IO) {
                runCatching { GlobusWeather.refreshIfNeeded() }.getOrNull()
            }
            if (updated != null) weather = updated
            weatherLoading = false
            delay(if (updated == null) 60_000L else 5 * 60_000L)
        }
    }

    val time = timeFormat.format(Date(now))
    val date = dateFormat.format(Date(now)).replaceFirstChar { it.titlecase(locale) }
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(Brush.horizontalGradient(listOf(VhsColors.SurfaceRaised, VhsColors.Surface)))
            .border(1.dp, VhsColors.Blue.copy(alpha = .32f), CircleShape)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = time,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
            color = VhsColors.TextPrimary,
            maxLines = 1,
            softWrap = false
        )
        PillSeparator()
        Text(
            text = date,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = VhsColors.BlueSoft,
            maxLines = 1,
            softWrap = false
        )
        if (weather != null) {
            PillSeparator()
            val current = weather!!
            Text(
                text = current.symbol,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                color = weatherColor(current.weatherCode),
                maxLines = 1,
                softWrap = false
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = temperature(current.temperatureC),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                color = VhsColors.TextPrimary,
                maxLines = 1,
                softWrap = false
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = current.label,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = VhsColors.TextSecondary,
                maxLines = 1,
                softWrap = false
            )
        } else if (weatherLoading) {
            PillSeparator()
            Text(
                text = "Погода…",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = VhsColors.TextMuted,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun PillSeparator() {
    Text(
        text = "·",
        modifier = Modifier.padding(horizontal = 7.dp),
        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
        color = VhsColors.TextMuted.copy(alpha = .65f),
        maxLines = 1,
        softWrap = false
    )
}

private fun temperature(celsius: Int): String = when {
    celsius > 0 -> "+$celsius°"
    celsius < 0 -> "−${-celsius}°"
    else -> "0°"
}

private fun weatherColor(code: Int) = when {
    code == 0 || code >= 95 -> VhsColors.Amber
    code in 71..77 || code in 85..86 -> VhsColors.TextPrimary
    code in 45..48 -> VhsColors.TextMuted
    code in 51..67 || code in 80..82 -> VhsColors.Blue
    else -> VhsColors.BlueSoft
}
