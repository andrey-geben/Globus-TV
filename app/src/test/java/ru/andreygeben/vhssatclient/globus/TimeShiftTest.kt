package ru.andreygeben.vhssatclient.globus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeShiftTest {
    @Test
    fun buildsFlussonicArchiveUrl() {
        val entry = GlobusEntry(name = "Канал", url = "http://example/live/index.m3u8", archiveBase = "http://example/live/")
        assertEquals("http://example/live/index-1700000000-900.m3u8", TimeShift.archiveUrl(entry, 1700000000L, 900L))
        assertTrue(TimeShift.available(entry))
    }

    @Test
    fun stripsPlaylistFileFromArchiveBase() {
        val entry = GlobusEntry(name = "Канал", url = "http://example/live/index.m3u8", archiveBase = "http://example/live/timeshift.m3u8")
        assertEquals("http://example/live/index-100-420.m3u8", TimeShift.archiveUrl(entry, 100L, 420L))
    }

    @Test
    fun expandsCatchupSourceTokens() {
        val entry = GlobusEntry(
            name = "Канал", url = "http://example/live",
            catchupSource = "http://example/archive?utc=\${start}&lutc=\${end}&d=\${duration}"
        )
        assertEquals("http://example/archive?utc=1000&lutc=1900&d=900", TimeShift.archiveUrl(entry, 1000L, 900L))
        assertTrue(TimeShift.available(entry))
    }

    @Test
    fun noMetadataMeansNoArchive() {
        val entry = GlobusEntry(name = "Канал", url = "http://example/live/index.m3u8")
        assertFalse(TimeShift.available(entry))
        assertNull(TimeShift.archiveUrl(entry, 1L, 1L))
        assertFalse(TimeShift.available(null))
    }

    @Test
    fun mergesArchiveBaseByTvgIdAndKeepsChannelsWithoutArchive() {
        val json = """
            {"channels":[
              {"id":"108237","number":1,"name":"Первый","url":"http://live/first/index.m3u8","archive_base":"http://archive/first"},
              {"id":"108239","number":3,"name":"Матч","url":"http://live/match/index.m3u8","archive_base":null}
            ]}
        """.trimIndent()
        val entries = listOf(
            GlobusEntry(name = "Первый", url = "http://live/first/index.m3u8", tvgId = "108237"),
            GlobusEntry(name = "Матч", url = "http://live/match/index.m3u8", tvgId = "108239")
        )
        val merged = TimeShift.mergeChannelsJson(entries, json)
        assertEquals("http://archive/first", merged[0].archiveBase)
        assertEquals("108237", merged[0].tvgId)
        assertNull(merged[1].archiveBase)
        assertEquals("http://live/first/index.m3u8", merged[0].url)
    }

    @Test
    fun mergesByLiveUrlWhenTvgIdIsMissing() {
        val json = """{"channels":[{"id":"x","url":"http://live/a/index.m3u8?token=1","archive_base":"http://archive/a/"}]}"""
        val entries = listOf(GlobusEntry(name = "Другое имя", url = "http://live/a/index.m3u8"))
        val merged = TimeShift.mergeChannelsJson(entries, json)
        assertEquals("http://archive/a", merged[0].archiveBase)
    }

    @Test
    fun mergesEpgEndpointEvenIntoAlreadyEnrichedEntries() {
        val json = """{"epg_rpc":"http://epg.example/jsonrpc/","epg_language_id":1,"channels":[{"id":"108237","url":"http://live/first/index.m3u8","archive_base":"http://archive/first"}]}"""
        val entries = listOf(
            GlobusEntry(name = "Первый", url = "http://live/first/index.m3u8", tvgId = "108237", archiveBase = "http://archive/first")
        )
        val merged = TimeShift.mergeChannelsJson(entries, json)
        assertEquals("http://epg.example/jsonrpc/", merged[0].epgEndpoint)
        assertEquals(1, merged[0].epgLanguageId)
    }

    @Test
    fun archiveChoicesAreOrderedFromRecentToOld() {
        assertEquals(9, TimeShift.choices.size)
        assertEquals(5 * 60, TimeShift.choices.first().first)
        assertEquals(72 * 60 * 60, TimeShift.choices.last().first)
    }
}
