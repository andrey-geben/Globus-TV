package ru.andreygeben.vhssatclient.globus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class GlobusWeatherTest {
    @Test fun clearSkyUsesDayAndNightSymbols() {
        assertEquals("Ясно", GlobusWeather.label(0))
        assertEquals("☀", GlobusWeather.symbol(0, isDay = true))
        assertEquals("☾", GlobusWeather.symbol(0, isDay = false))
    }

    @Test fun knownWeatherCodesHaveReadableDescriptions() {
        assertEquals("Дождь", GlobusWeather.label(63))
        assertEquals("Снег", GlobusWeather.label(75))
        assertEquals("Гроза", GlobusWeather.label(95))
        assertEquals("Туман", GlobusWeather.label(48))
        assertEquals("Погода", GlobusWeather.label(1234))
    }

    @Test fun timeZoneFallbackCoversRussianAndCisRegions() {
        val ekb = GlobusWeather.cityForTimeZone("Asia/Yekaterinburg")
        assertNotNull(ekb)
        assertEquals("Екатеринбург", ekb?.city)
        assertEquals(56.8389, ekb?.latitude ?: 0.0, 0.0001)
        assertEquals("Москва", GlobusWeather.cityForTimeZone("Europe/Moscow")?.city)
        assertEquals("Владивосток", GlobusWeather.cityForTimeZone("Asia/Vladivostok")?.city)
        assertEquals(null, GlobusWeather.cityForTimeZone("Pacific/Honolulu"))
    }
}
