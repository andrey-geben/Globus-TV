package ru.andreygeben.vhssatclient.globus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class GlobusWeatherSnapshot(
    val temperatureC: Int,
    val weatherCode: Int,
    val isDay: Boolean,
    val city: String,
    val fetchedAt: Long
) {
    val label: String get() = GlobusWeather.label(weatherCode)
    val symbol: String get() = GlobusWeather.symbol(weatherCode, isDay)
}

private data class GlobusWeatherGeo(
    val latitude: Double,
    val longitude: Double,
    val city: String,
    val timeZoneId: String,
    val fetchedAt: Long
)

internal data class GlobusWeatherCity(
    val latitude: Double,
    val longitude: Double,
    val city: String
)

/**
 * Current conditions without location permission or API keys.
 *
 * Coordinates come from IP geolocation only when its time zone agrees with the
 * TV's clock; a VPN/proxy can otherwise move the result to another country.
 * In that case a representative city for the device time zone is used, so a
 * Yekaterinburg TV does not show London weather. Weather itself is Open-Meteo.
 */
object GlobusWeather {
    private const val WEATHER_TTL_MS = 15 * 60 * 1000L
    private const val LOCATION_TTL_MS = 12 * 60 * 60 * 1000L
    private const val WEATHER_URL = "https://api.open-meteo.com/v1/forecast"
    private const val USER_AGENT = "Globus-TV/1.0 (Android TV)"

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
    private val mutex = Mutex()

    @Volatile private var cachedWeather: GlobusWeatherSnapshot? = null
    @Volatile private var cachedGeo: GlobusWeatherGeo? = null

    fun cached(): GlobusWeatherSnapshot? = cachedWeather

    suspend fun refreshIfNeeded(): GlobusWeatherSnapshot? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val old = cachedWeather
            if (old != null && now - old.fetchedAt < WEATHER_TTL_MS) return@withContext old
            try {
                val geo = cachedGeo?.takeIf { now - it.fetchedAt < LOCATION_TTL_MS }
                    ?: resolveLocation(now).also { cachedGeo = it }
                val fresh = fetchWeather(geo, now)
                cachedWeather = fresh
                fresh
            } catch (_: Exception) {
                old
            }
        }
    }

    private fun resolveLocation(now: Long): GlobusWeatherGeo {
        val fromIp = runCatching { fetchIpLocation(now) }.getOrNull()
        val deviceZone = TimeZone.getDefault()
        val ipZone = fromIp?.timeZoneId?.takeIf { it.isNotBlank() }?.let { TimeZone.getTimeZone(it) }
        if (fromIp != null && ipZone != null && sameOffset(deviceZone, ipZone, now)) return fromIp
        val fallback = cityForTimeZone(deviceZone.id)
        if (fallback != null) return GlobusWeatherGeo(
            latitude = fallback.latitude,
            longitude = fallback.longitude,
            city = fallback.city,
            timeZoneId = deviceZone.id,
            fetchedAt = now
        )
        return fromIp ?: throw IOException("Не удалось определить местоположение")
    }

    private fun sameOffset(a: TimeZone, b: TimeZone, now: Long): Boolean =
        abs(a.getOffset(now) - b.getOffset(now)) <= 30 * 60 * 1000

    private fun fetchIpLocation(now: Long): GlobusWeatherGeo {
        val fromIpWho = runCatching {
            val json = JSONObject(httpGet("https://ipwho.is/"))
            if (!json.optBoolean("success", false)) throw IOException("ipwho.is")
            val lat = json.optDouble("latitude", Double.NaN)
            val lon = json.optDouble("longitude", Double.NaN)
            val city = json.optString("city")
            val tz = json.optJSONObject("timezone")?.optString("id").orEmpty()
            if (!lat.isFinite() || !lon.isFinite()) throw IOException("ipwho.is coordinates")
            GlobusWeatherGeo(lat, lon, city, tz, now)
        }.getOrNull()
        if (fromIpWho != null) return fromIpWho

        val json = JSONObject(httpGet("https://ipapi.co/json/"))
        val lat = json.optDouble("latitude", Double.NaN)
        val lon = json.optDouble("longitude", Double.NaN)
        if (!lat.isFinite() || !lon.isFinite()) throw IOException("ipapi.co coordinates")
        return GlobusWeatherGeo(lat, lon, json.optString("city"), json.optString("timezone"), now)
    }

    private fun fetchWeather(geo: GlobusWeatherGeo, now: Long): GlobusWeatherSnapshot {
        val lat = String.format(Locale.US, "%.4f", geo.latitude)
        val lon = String.format(Locale.US, "%.4f", geo.longitude)
        val json = JSONObject(
            httpGet("$WEATHER_URL?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code,is_day&timezone=auto")
        )
        val current = json.getJSONObject("current")
        return GlobusWeatherSnapshot(
            temperatureC = Math.round(current.getDouble("temperature_2m")).toInt(),
            weatherCode = current.optInt("weather_code"),
            isDay = current.optInt("is_day", 1) == 1,
            city = geo.city,
            fetchedAt = now
        )
    }

    private fun httpGet(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return response.body?.string() ?: throw IOException("Пустой ответ")
        }
    }

    internal fun cityForTimeZone(zoneId: String): GlobusWeatherCity? = when (zoneId) {
        "Europe/Kaliningrad" -> GlobusWeatherCity(54.7104, 20.4522, "Калининград")
        "Europe/Moscow" -> GlobusWeatherCity(55.7558, 37.6173, "Москва")
        "Europe/Volgograd" -> GlobusWeatherCity(48.7080, 44.5133, "Волгоград")
        "Europe/Kirov" -> GlobusWeatherCity(58.6036, 49.6682, "Киров")
        "Europe/Astrakhan" -> GlobusWeatherCity(46.3497, 48.0408, "Астрахань")
        "Europe/Saratov" -> GlobusWeatherCity(51.5336, 46.0343, "Саратов")
        "Europe/Ulyanovsk" -> GlobusWeatherCity(54.3186, 48.4026, "Ульяновск")
        "Europe/Samara" -> GlobusWeatherCity(53.1959, 50.1002, "Самара")
        "Asia/Yekaterinburg" -> GlobusWeatherCity(56.8389, 60.6057, "Екатеринбург")
        "Asia/Omsk" -> GlobusWeatherCity(54.9885, 73.3242, "Омск")
        "Asia/Novosibirsk" -> GlobusWeatherCity(55.0084, 82.9357, "Новосибирск")
        "Asia/Barnaul" -> GlobusWeatherCity(53.3498, 83.7798, "Барнаул")
        "Asia/Tomsk" -> GlobusWeatherCity(56.4846, 84.9476, "Томск")
        "Asia/Novokuznetsk" -> GlobusWeatherCity(53.7557, 87.1099, "Новокузнецк")
        "Asia/Krasnoyarsk" -> GlobusWeatherCity(56.0153, 92.8932, "Красноярск")
        "Asia/Irkutsk" -> GlobusWeatherCity(52.2871, 104.3050, "Иркутск")
        "Asia/Chita" -> GlobusWeatherCity(52.0340, 113.4994, "Чита")
        "Asia/Yakutsk" -> GlobusWeatherCity(62.0355, 129.6755, "Якутск")
        "Asia/Vladivostok" -> GlobusWeatherCity(43.1155, 131.8855, "Владивосток")
        "Asia/Magadan" -> GlobusWeatherCity(59.5638, 150.8035, "Магадан")
        "Asia/Sakhalin" -> GlobusWeatherCity(46.9591, 142.7380, "Южно-Сахалинск")
        "Asia/Kamchatka" -> GlobusWeatherCity(53.0191, 158.6472, "Петропавловск-Камчатский")
        "Asia/Anadyr" -> GlobusWeatherCity(64.7314, 177.5016, "Анадырь")
        "Asia/Srednekolymsk" -> GlobusWeatherCity(67.4577, 153.7114, "Среднеколымск")
        "Asia/Ust-Nera" -> GlobusWeatherCity(64.5667, 143.2333, "Усть-Нера")
        "Europe/Minsk" -> GlobusWeatherCity(53.9006, 27.5590, "Минск")
        "Europe/Kyiv", "Europe/Kiev" -> GlobusWeatherCity(50.4501, 30.5234, "Киев")
        "Europe/Chisinau" -> GlobusWeatherCity(47.0105, 28.8638, "Кишинёв")
        "Asia/Almaty" -> GlobusWeatherCity(43.2389, 76.8897, "Алматы")
        "Asia/Aqtobe" -> GlobusWeatherCity(50.2839, 57.1670, "Актобе")
        "Asia/Atyrau" -> GlobusWeatherCity(47.1164, 51.8833, "Атырау")
        "Asia/Oral" -> GlobusWeatherCity(51.2333, 51.3667, "Уральск")
        "Asia/Qyzylorda" -> GlobusWeatherCity(44.8488, 65.4823, "Кызылорда")
        "Asia/Qostanay" -> GlobusWeatherCity(53.2144, 63.6246, "Костанай")
        "Asia/Tashkent" -> GlobusWeatherCity(41.2995, 69.2401, "Ташкент")
        "Asia/Samarkand" -> GlobusWeatherCity(39.6270, 66.9750, "Самарканд")
        "Asia/Bishkek" -> GlobusWeatherCity(42.8746, 74.5698, "Бишкек")
        "Asia/Dushanbe" -> GlobusWeatherCity(38.5598, 68.7870, "Душанбе")
        "Asia/Ashgabat" -> GlobusWeatherCity(37.9601, 58.3261, "Ашхабад")
        "Asia/Yerevan" -> GlobusWeatherCity(40.1792, 44.4991, "Ереван")
        "Asia/Baku" -> GlobusWeatherCity(40.4093, 49.8671, "Баку")
        "Asia/Tbilisi" -> GlobusWeatherCity(41.7151, 44.8271, "Тбилиси")
        else -> null
    }

    fun label(code: Int): String = when (code) {
        0 -> "Ясно"
        1 -> "Малооблачно"
        2 -> "Облачно"
        3 -> "Пасмурно"
        45, 48 -> "Туман"
        51, 53, 55 -> "Морось"
        56, 57 -> "Ледяная морось"
        61, 63, 65 -> "Дождь"
        66, 67 -> "Ледяной дождь"
        71, 73, 75, 77 -> "Снег"
        80, 81, 82 -> "Ливень"
        85, 86 -> "Снегопад"
        95, 96, 99 -> "Гроза"
        else -> "Погода"
    }

    fun symbol(code: Int, isDay: Boolean): String = when (code) {
        0 -> if (isDay) "☀" else "☾"
        1, 2, 3 -> "☁"
        45, 48 -> "≡"
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> "☂"
        71, 73, 75, 77, 85, 86 -> "❄"
        95, 96, 99 -> "⚡"
        else -> "◌"
    }
}
