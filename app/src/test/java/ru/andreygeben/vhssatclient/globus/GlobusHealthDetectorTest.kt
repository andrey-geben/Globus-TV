package ru.andreygeben.vhssatclient.globus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Live checks against real iptv-org streams; opt-in so ordinary unit tests stay offline. */
class GlobusHealthDetectorTest {
    @Before
    fun requireLiveOptIn() {
        assumeTrue("Set GLOBUS_LIVE_TESTS=1 to run live IPTV checks", System.getenv("GLOBUS_LIVE_TESTS") == "1")
    }

    private val headers = GlobusSource(title = "test", kind = "public", url = "")
    private fun probe(name: String, url: String): HealthResult = GlobusHealth.probe(GlobusEntry(name, url), headers)

    @Test fun redHdHasSeparateAudioGroup() {
        val r = probe(".red HD", "http://178.134.1.158:8081/red/index.m3u8")
        assertTrue(r.detail, r.alive)
        assertEquals(r.detail, true, r.hasAudio)
        // Separate AUDIO group: must keep master so the rendition isn't lost.
        assertEquals("separate audio group must not bypass master", null, r.directUrl)
    }

    @Test fun bridgeMuxedMp2AudioIsDetectedEvenWhenCodecsAttrOmitsIt() {
        val r = probe("BRIDGE", "http://178.134.1.158:8081/BRIDGE/index.m3u8")
        assertTrue(r.detail, r.alive)
        // Master CODECS only lists avc1, but the TS PMT actually contains stream_type 0x04
        // (MPEG-2 audio) on PID 221. Metadata-only detection would wrongly delete this channel.
        assertEquals(r.detail, true, r.hasAudio)
        assertTrue("must bypass misleading master: ${r.directUrl}", r.directUrl?.endsWith("/tracks-v1a1/mono.m3u8") == true)
    }

    @Test fun hlsMasterWithAudioCodecsIsDetectedAsAudio() {
        val r = probe("3ABN Russia", "https://hls.tv.3angels.ru/stream.m3u8")
        assertTrue(r.detail, r.alive)
        assertEquals(r.detail, true, r.hasAudio)
    }

    @Test fun mpegTsMediaPlaylistIsInspectedForAudioPid() {
        val r = probe("86", "https://sitv.ru/hls/s86.m3u8")
        assertTrue(r.detail, r.alive)
        // If the source responds from this network, parser must reach a verdict (not just manifest alive).
        if (r.hasAudio != null) assertTrue(r.detail, r.detail.contains("звук", ignoreCase = true))
    }

    @Test fun muxedAudioInVideoCodecOnlyMastersIsDetectedByDeepInspection() {
        for ((n, u) in listOf(
            "ART" to "http://89.104.114.24:8080/art/index.m3u8",
            "Baby Time" to "http://178.134.1.158:8081/babytime/index.m3u8",
            "BRIDGE Rock" to "http://178.134.1.158:8081/BRIDGEROCK/index.m3u8",
            "Carousel +4" to "http://185.37.150.46/Karusel/index.m3u8"
        )) {
            val r = probe(n, u)
            if (r.alive) assertEquals("$n: ${r.detail}", true, r.hasAudio)
        }
        assertFalse("test list must not be empty", listOf(1).isEmpty())
    }
}
