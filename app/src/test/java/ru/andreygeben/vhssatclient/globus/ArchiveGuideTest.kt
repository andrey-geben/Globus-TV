package ru.andreygeben.vhssatclient.globus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveGuideTest {
    @Test
    fun parsesPortalCsvProgramsAndSortsByStart() {
        val json = """
            {"jsonrpc":"2.0","id":1,"result":{"programs":[
              ["start","stop","title","description","age_limit"],
              ["2026-12-20 10:00:00+0500","2026-12-20 11:30:00+0500","Второй выпуск","Описание",16],
              ["2026-12-19 21:00:00+0500","2026-12-19 22:00:00+0500","Вечерняя передача","",6]
            ]}}
        """.trimIndent()
        val programs = ArchiveGuide.parsePrograms(json)
        assertEquals(2, programs.size)
        assertTrue(programs[0].startSec < programs[1].startSec)
        assertEquals("Вечерняя передача", programs[0].title)
        assertEquals(3600L, programs[0].stopSec - programs[0].startSec)
        assertEquals("Второй выпуск", programs[1].title)
        assertEquals(5400L, programs[1].stopSec - programs[1].startSec)
    }

    @Test
    fun ignoresHeaderAndMalformedRows() {
        val json = """{"result":{"programs":[["start","stop","title"],["bad","2026-12-20 10:00:00+0500","x"],["2026-12-20 10:00:00+0500","2026-12-20 10:30:00+0500"]]}}"""
        val programs = ArchiveGuide.parsePrograms(json)
        assertEquals(1, programs.size)
        // A missing title still plays; it gets a readable fallback.
        assertEquals("Без названия", programs[0].title)
    }

    @Test
    fun guideNeedsBothEndpointAndChannelId() {
        val entry = GlobusEntry(name = "Канал", url = "http://example/live", tvgId = "108237", epgEndpoint = "http://epg.example/jsonrpc/")
        assertTrue(ArchiveGuide.hasGuide(entry))
        assertFalse(ArchiveGuide.hasGuide(entry.copy(epgEndpoint = null)))
        assertFalse(ArchiveGuide.hasGuide(entry.copy(tvgId = null)))
        assertFalse(ArchiveGuide.hasGuide(null))
    }

    @Test
    fun errorResponseHasNoPrograms() {
        assertTrue(ArchiveGuide.parsePrograms("""{"jsonrpc":"2.0","error":{"code":-1,"message":"no epg"}}""").isEmpty())
        assertTrue(ArchiveGuide.parsePrograms("not json").isEmpty())
    }
}
