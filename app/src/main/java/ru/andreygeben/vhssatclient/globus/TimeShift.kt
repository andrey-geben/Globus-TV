package ru.andreygeben.vhssatclient.globus

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Provider-side TV archive (time shift). Convex/Flussonic exposes a seekable VOD
 * playlist at <archive_base>/index-<unix_start>-<duration>.m3u8.
 *
 * No provider addresses live in this file: archive_base comes from the user's
 * playlist catchup-source, or from a local sidecar JSON next to the playlist.
 * The sidecar is never bundled into the APK.
 */
object TimeShift {
    val choices: List<Pair<Int, String>> = listOf(
        5 * 60 to "−5 мин",
        15 * 60 to "−15 мин",
        30 * 60 to "−30 мин",
        60 * 60 to "−1 ч",
        3 * 60 * 60 to "−3 ч",
        6 * 60 * 60 to "−6 ч",
        12 * 60 * 60 to "−12 ч",
        24 * 60 * 60 to "−24 ч",
        72 * 60 * 60 to "−72 ч"
    )

    /** Archive is possible only when the user's data says where it lives. */
    fun available(entry: GlobusEntry?): Boolean =
        entry != null && (!entry.archiveBase.isNullOrBlank() || !entry.catchupSource.isNullOrBlank())

    /**
     * Builds the archive URL for a start point (Unix seconds) and duration.
     * Convex ignores a duration that reaches past the live edge, so the caller
     * may request the whole interval to live; the server clips it.
     * Standard catchup-source templates support ${start}, ${end}, ${duration}
     * (and the same tokens without the dollar sign).
     */
    fun archiveUrl(entry: GlobusEntry?, startSec: Long, durationSec: Long): String? {
        entry ?: return null
        val start = startSec.coerceAtLeast(0)
        val duration = durationSec.coerceAtLeast(1)
        val base = entry.archiveBase?.trim()?.takeIf { it.isNotEmpty() }
        if (base != null) {
            var g = base.trimEnd('/')
            if (g.endsWith(".m3u8", ignoreCase = true)) g = g.substringBeforeLast('/')
            return "$g/index-$start-$duration.m3u8"
        }
        val template = entry.catchupSource?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val end = start + duration
        return template
            .replace("\${start}", start.toString())
            .replace("\${end}", end.toString())
            .replace("\${duration}", duration.toString())
            .replace("{start}", start.toString())
            .replace("{end}", end.toString())
            .replace("{duration}", duration.toString())
    }

    /** File convention: Globus-provider.m3u → Globus-provider.archive.json. */
    fun sidecarFile(source: GlobusSource): File? {
        if (source.kind != "file" || source.url.isBlank()) return null
        val playlist = File(source.url)
        if (!playlist.isFile) return null
        return File(playlist.parentFile, playlist.nameWithoutExtension + ".archive.json")
    }

    /** Reads archive_base from the local sidecar JSON (if present) into the cached list. */
    fun enrichFromSidecar(source: GlobusSource, entries: List<GlobusEntry>): List<GlobusEntry> {
        val file = sidecarFile(source)?.takeIf { it.isFile } ?: return entries
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return entries
        return mergeChannelsJson(entries, text)
    }

    private data class ArchiveMeta(
        val id: String?,
        val number: Int?,
        val name: String?,
        val liveUrl: String?,
        val archiveBase: String
    )

    /**
     * Merges {"channels":[{"id":"…","number":1,"name":"…","url":"…","archive_base":"…"}]}
     * by tvg-id, then by exact live URL, then by name, and finally by number.
     * A channel without archive_base keeps its existing value.
     */
    fun mergeChannelsJson(entries: List<GlobusEntry>, text: String): List<GlobusEntry> {
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return entries
        val arr: JsonArray = (root["channels"] as? JsonArray)
            ?: (root["medialist"] as? JsonArray)
            ?: return entries
        val epgEndpoint = root.str("epg_rpc")?.trim()
            ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val epgLanguageId = root.str("epg_language_id")?.toIntOrNull() ?: 1
        val metas = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val base = o.str("archive_base")?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?: return@mapNotNull null
            ArchiveMeta(
                id = o.str("id"), number = o.str("number")?.toIntOrNull(),
                name = o.str("name"), liveUrl = o.str("url"), archiveBase = base.trimEnd('/')
            )
        }
        if (metas.isEmpty()) return entries
        return entries.mapIndexed { index, entry ->
            val live = normalize(entry.url)
            val match = metas.firstOrNull { !entry.tvgId.isNullOrBlank() && it.id == entry.tvgId }
                ?: metas.firstOrNull { it.liveUrl != null && normalize(it.liveUrl) == live }
                ?: metas.firstOrNull { it.name != null && it.name.trim().equals(entry.name.trim(), ignoreCase = true) }
                ?: metas.firstOrNull { it.number != null && it.number == index + 1 }
            if (match == null) entry else entry.copy(
                tvgId = entry.tvgId?.takeIf { it.isNotBlank() } ?: match.id,
                archiveBase = entry.archiveBase?.takeIf { it.isNotBlank() } ?: match.archiveBase,
                epgEndpoint = entry.epgEndpoint?.takeIf { it.isNotBlank() } ?: epgEndpoint,
                epgLanguageId = entry.epgLanguageId ?: if (epgEndpoint != null) epgLanguageId else entry.epgLanguageId
            )
        }
    }

    private fun normalize(url: String): String = url.trim().substringBefore('?').trimEnd('/')

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS).build()

    /** Returns true only when the provider answers with a non-empty HLS playlist. */
    fun probe(url: String, headers: Map<String, String> = emptyMap()): Boolean {
        return try {
            val builder = Request.Builder().url(url)
                .header("User-Agent", headers["User-Agent"]?.takeIf { it.isNotBlank() } ?: "Globus-TV/1.0 (Android TV)")
            headers.forEach { (name, value) -> if (!name.equals("User-Agent", true) && name.isNotBlank() && value.isNotBlank()) builder.header(name, value) }
            probeClient.newCall(builder.build()).execute().use { response ->
                response.isSuccessful && response.peekBody(64 * 1024).string().contains("#EXTINF")
            }
        } catch (_: Exception) {
            false
        }
    }
}

private fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull
