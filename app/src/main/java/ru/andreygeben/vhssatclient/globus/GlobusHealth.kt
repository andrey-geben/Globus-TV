package ru.andreygeben.vhssatclient.globus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class HealthResult(val alive: Boolean, val detail: String, val latencyMs: Long, val hasAudio: Boolean? = null,
                        val directUrl: String? = null)

/** Real network probes for standalone playlists (not just an icon or a playlist entry). */
object GlobusHealth {
    private val client = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true).build()

    fun headers(entry: GlobusEntry, source: GlobusSource): Map<String, String> {
        val out = linkedMapOf<String, String>()
        out["User-Agent"] = entry.userAgent?.takeIf { it.isNotBlank() }
            ?: source.userAgent.takeIf { it.isNotBlank() } ?: "Globus-TV/1.0 (Android TV)"
        val referer = entry.referer?.takeIf { it.isNotBlank() } ?: source.referer.takeIf { it.isNotBlank() }
        if (referer != null) out["Referer"] = referer
        return out
    }

    private data class Page(val code: Int, val url: String, val type: String, val bytes: ByteArray)

    private fun fetch(url: String, headers: Map<String, String>, maxBytes: Int): Page {
        val b = Request.Builder().url(url).header("Accept", "*/*")
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            val baos = ByteArrayOutputStream()
            if (r.isSuccessful) {
                val input = r.body?.byteStream()
                if (input != null) {
                    val buf = ByteArray(4096)
                    while (baos.size() < maxBytes) {
                        val n = input.read(buf, 0, minOf(buf.size, maxBytes - baos.size()))
                        if (n <= 0) break
                        baos.write(buf, 0, n)
                    }
                }
            }
            return Page(r.code, r.request.url.toString(), r.header("Content-Type").orEmpty(), baos.toByteArray())
        }
    }

    private fun attrs(line: String): Map<String, String> =
        Regex("([A-Z0-9-]+)=(\"([^\"]*)\"|([^,]*))", RegexOption.IGNORE_CASE).findAll(line)
            .associate { it.groupValues[1].uppercase() to (it.groupValues[3].ifEmpty { it.groupValues[4] }.trim()) }

    private val AUDIO_CODEC_PREFIXES = listOf(
        "mp4a", "mp3", "mp2", "mp1", "ac-3", "ec-3", "ac-4", "opus", "vorbis", "flac", "alac",
        "dtsc", "dtse", "dtsh", "dtsl", "dtsx", "mha1", "mhm1", "mpeg-l2"
    )
    private fun audioCodec(codecs: String?): String? =
        codecs?.split(',')?.map { it.trim() }?.firstOrNull { c ->
            val l = c.lowercase()
            AUDIO_CODEC_PREFIXES.any { p -> l.startsWith(p) }
        }

    private fun inspectHls(text: String, headers: Map<String, String>, baseUrl: String, depth: Int = 0,
                           audioHint: Boolean = false, hintLabel: String = ""): HealthResult? {
        if (!text.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) return null
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val master = lines.any { it.startsWith("#EXT-X-STREAM-INF", true) }
        if (master) {
            if (depth >= 2) return HealthResult(true, "HLS · мастер-плейлист", 0, if (audioHint) true else null)
            data class Variant(val bandwidth: Long, val uri: String, val codecs: String?, val audioGroup: String?)
            val variants = mutableListOf<Variant>()
            for (i in lines.indices) {
                if (!lines[i].startsWith("#EXT-X-STREAM-INF", true)) continue
                val a = attrs(lines[i])
                val uri = lines.drop(i + 1).firstOrNull { !it.startsWith("#") } ?: continue
                variants += Variant(a["BANDWIDTH"]?.toLongOrNull() ?: 0L, uri, a["CODECS"], a["AUDIO"])
            }
            if (variants.isEmpty()) return HealthResult(false, "HLS · нет вариантов потока", 0)
            val audioMedia = lines.any {
                it.startsWith("#EXT-X-MEDIA:", true) && attrs(it)["TYPE"].equals("AUDIO", true)
            }
            val variantWithAudio = variants.filter { audioCodec(it.codecs) != null }
            val chosen = variantWithAudio.maxByOrNull { it.bandwidth } ?: variants.maxByOrNull { it.bandwidth }!!
            val codec = audioCodec(chosen.codecs)
            val knownAudio = audioHint || audioMedia || codec != null
            val label = when {
                codec != null -> "CODECS $codec"
                audioMedia -> "отдельная AUDIO-группа"
                else -> hintLabel
            }
            val variant = runCatching { URI(baseUrl).resolve(chosen.uri).toString() }.getOrNull()
                ?: return HealthResult(false, "HLS · некорректный адрес варианта", 0)
            val page = fetch(variant, headers, 131072)
            if (page.code !in 200..299) return HealthResult(false, "HLS вариант HTTP ${page.code}", 0)
            return inspectHls(page.bytes.toString(Charsets.UTF_8), headers, page.url, depth + 1, knownAudio, label)
                ?: HealthResult(false, "HLS вариант не содержит EXTINF", 0)
        }
        val hasSegments = lines.any { it.startsWith("#EXTINF", true) }
        val segmentUri = lines.firstOrNull { !it.startsWith("#") }
        if (!hasSegments || segmentUri == null) return HealthResult(false, "HLS · в манифесте нет сегментов", 0)
        if (audioHint) return HealthResult(true, "HLS · звук есть ($hintLabel)", 0, true)
        val mediaAudio = lines.any { it.startsWith("#EXT-X-MEDIA:", true) && attrs(it)["TYPE"].equals("AUDIO", true) }
        if (mediaAudio) return HealthResult(true, "HLS · звук есть (AUDIO-группа)", 0, true)
        val (audio, why) = inspectSegmentAudio(lines, headers, baseUrl)
        // Some multiplexed HLS masters list only avc1 in CODECS. Media3 then hides
        // the real MPEG audio track. Playing the resolved media playlist directly
        // exposes audio again; only use this bypass when muxed audio was proven.
        return HealthResult(true, "HLS · сегменты есть · $why", 0, audio, if (audio == true) baseUrl else null)
    }

    /** Returns tri-state: true=audio track found, false=confidently video-only, null=could not determine. */
    private fun inspectSegmentAudio(lines: List<String>, headers: Map<String, String>, baseUrl: String): Pair<Boolean?, String> {
        if (lines.any { it.startsWith("#EXT-X-KEY:", true) && attrs(it)["METHOD"]?.uppercase() !in listOf(null, "NONE") })
            return null to "HLS зашифрован, звук не определён"
        val mapLine = lines.firstOrNull { it.startsWith("#EXT-X-MAP:", true) }
        val mapUri = mapLine?.let { attrs(it)["URI"] }
        // Live HLS playlists are chronological: take the newest segment, where
        // a slow-starting provider has most likely already enabled audio.
        val segRel = lines.lastOrNull { !it.startsWith("#") } ?: return null to "нет сегмента"
        val segUrl = runCatching { URI(baseUrl).resolve(segRel).toString() }.getOrNull() ?: return null to "звук не определён"
        return try {
            val fmp4Init = mapUri?.let { runCatching { URI(baseUrl).resolve(it).toString() }.getOrNull() }
                ?.let { runCatching { fetch(it, headers, 262144) }.getOrNull() }
            if (fmp4Init != null) {
                if (fmp4Init.code !in 200..299) return null to "init-сегмент недоступен, звук не определён"
                if (hasMp4Audio(fmp4Init.bytes)) return true to "fMP4 · аудиодорожка есть"
                if (hasMp4Video(fmp4Init.bytes)) return false to "fMP4 · только видео, без звука"
            }
            val seg = fetch(segUrl, headers, 196608)
            if (seg.code !in 200..299 || seg.bytes.isEmpty()) return null to "сегмент недоступен, звук не определён"
            val ts = inspectTs(seg.bytes)
            if (ts != null) return ts.first to ts.second
            if (mapLine != null || fmp4Init != null) {
                if (hasMp4Audio(seg.bytes) || hasMp4Audio(fmp4Init?.bytes ?: ByteArray(0))) return true to "fMP4 · аудиодорожка есть"
                if (hasMp4Video(seg.bytes) || hasMp4Video(fmp4Init?.bytes ?: ByteArray(0))) return false to "fMP4 · только видео, без звука"
            }
            val type = seg.type.lowercase()
            if (type.startsWith("audio/") || segUrl.lowercase().substringBefore('?').let { it.endsWith(".aac") || it.endsWith(".mp3") })
                return true to "аудиопоток"
            null to "звук не определён"
        } catch (_: Exception) {
            null to "звук не определён"
        }
    }

    private fun hasMp4Audio(b: ByteArray): Boolean = findBoxHandler(b, "soun")
    private fun hasMp4Video(b: ByteArray): Boolean = findBoxHandler(b, "vide")

    private fun findBoxHandler(b: ByteArray, handler: String): Boolean {
        val needle = "hdlr".toByteArray(Charsets.ISO_8859_1)
        for (i in 0..b.size - needle.size - 16) {
            var match = true
            for (j in needle.indices) if (b[i + j] != needle[j]) { match = false; break }
            if (!match) continue
            val h = String(b, i + 12, 4, Charsets.ISO_8859_1)
            if (h == handler) return true
        }
        return false
    }

    /** Minimal PAT/PMT parser over the first MPEG-TS packets. */
    private fun inspectTs(b: ByteArray): Pair<Boolean?, String>? {
        var start = -1
        for (i in 0 until minOf(b.size - 188, 4096)) {
            if (b[i].toInt() and 0xff == 0x47 && b[i + 188].toInt() and 0xff == 0x47) { start = i; break }
        }
        if (start < 0) return null
        val pmtPids = HashSet<Int>()
        var sawPat = false
        var pmtSeen = false
        var video = false
        val audio = mutableListOf<String>()
        val AUDIO_TYPES = mapOf(
            0x03 to "MPEG-1 audio", 0x04 to "MPEG-2 audio", 0x0F to "AAC ADTS", 0x11 to "AAC LATM",
            0x1C to "MPEG-4 audio", 0x81 to "AC-3", 0x87 to "E-AC-3"
        )
        val VIDEO_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x42, 0xD1, 0xEA)
        var off = start
        while (off + 187 < b.size) {
            if ((b[off].toInt() and 0xff) != 0x47) { off++; continue }
            val pusi = (b[off + 1].toInt() and 0x40) != 0
            val pid = ((b[off + 1].toInt() and 0x1f) shl 8) or (b[off + 2].toInt() and 0xff)
            val afc = (b[off + 3].toInt() shr 4) and 3
            var p = off + 4
            if (afc and 2 != 0) { if (p >= off + 188) { off += 188; continue }; p += 1 + (b[p].toInt() and 0xff) }
            val hasPayload = afc and 1 != 0 && p < off + 188
            if (!hasPayload) { off += 188; continue }
            if (pusi) {
                val pointer = b[p].toInt() and 0xff
                val s = p + 1 + pointer
                if (s + 12 > off + 188) { off += 188; continue }
                val table = b[s].toInt() and 0xff
                if (pid == 0 && table == 0x00) {
                    val sectionLen = ((b[s + 1].toInt() and 0x0f) shl 8) or (b[s + 2].toInt() and 0xff)
                    val end = minOf(s + 3 + sectionLen - 4, off + 188)
                    var q = s + 8
                    while (q + 4 <= end) {
                        val program = ((b[q].toInt() and 0xff) shl 8) or (b[q + 1].toInt() and 0xff)
                        val pmt = ((b[q + 2].toInt() and 0x1f) shl 8) or (b[q + 3].toInt() and 0xff)
                        if (program != 0) pmtPids += pmt
                        q += 4
                    }
                    if (pmtPids.isNotEmpty()) sawPat = true
                } else if (pid in pmtPids && table == 0x02) {
                    val sectionLen = ((b[s + 1].toInt() and 0x0f) shl 8) or (b[s + 2].toInt() and 0xff)
                    val progInfoLen = ((b[s + 10].toInt() and 0x0f) shl 8) or (b[s + 11].toInt() and 0xff)
                    val end = minOf(s + 3 + sectionLen - 4, off + 188)
                    var q = s + 12 + progInfoLen
                    while (q + 5 <= end) {
                        val streamType = b[q].toInt() and 0xff
                        val esLen = ((b[q + 3].toInt() and 0x0f) shl 8) or (b[q + 4].toInt() and 0xff)
                        if (streamType in AUDIO_TYPES) audio += AUDIO_TYPES[streamType]!!
                        else if (streamType in VIDEO_TYPES) video = true
                        else if (streamType == 0x06) {
                            // DVB private-data: AC-3/E-AC-3/DTS/Opus are declared by descriptors.
                            var d = q + 5; val dEnd = minOf(q + 5 + esLen, end)
                            while (d + 2 <= dEnd) {
                                val tag = b[d].toInt() and 0xff; val len = b[d + 1].toInt() and 0xff
                                if (d + 2 + len > dEnd) break
                                when (tag) {
                                    0x6A -> audio += "AC-3 (DVB descriptor)"
                                    0x7A -> audio += "E-AC-3 (DVB descriptor)"
                                    0x7B -> audio += "DTS (DVB descriptor)"
                                    0x05 -> {
                                        val reg = String(b, d + 2, minOf(4, len), Charsets.ISO_8859_1).trim()
                                        if (reg in setOf("AC-3", "EAC3", "DTS1", "DTS2", "DTS3", "Opus", "BSSD")) audio += reg
                                    }
                                }
                                d += 2 + len
                            }
                        }
                        q += 5 + esLen
                    }
                    pmtSeen = true
                    if (pmtSeen) break
                }
            }
            off += 188
        }
        if (pmtSeen && audio.isNotEmpty()) return true to "MPEG-TS · звук: ${audio.distinct().joinToString(", ")}"
        if (pmtSeen && video) return false to "MPEG-TS · только видео, без звука"
        return if (sawPat) null to "MPEG-TS · PAT найден, PMT без аудио не подтверждён" else null to "MPEG-TS · звук не определён"
    }

    fun probe(entry: GlobusEntry, source: GlobusSource): HealthResult {
        val t0 = System.nanoTime()
        fun took(r: HealthResult) = r.copy(latencyMs = (System.nanoTime() - t0) / 1_000_000)
        return try {
            val headers = headers(entry, source)
            val path = runCatching { URI(entry.url).path.orEmpty().lowercase() }.getOrDefault("")
            if (path.endsWith(".mpd")) return took(HealthResult(false, "DASH/MPD пока не поддерживается", 0))
            val page = fetch(entry.url, headers, if (path.endsWith(".m3u8") || path.endsWith(".m3u") || path.contains("m3u8")) 160000 else 65536)
            if (page.code !in 200..299) return took(HealthResult(false, "HTTP ${page.code}", 0))
            if (page.bytes.isEmpty()) return took(HealthResult(false, "Пустой ответ HTTP ${page.code}", 0))
            val text = page.bytes.toString(Charsets.UTF_8)
            val hls = inspectHls(text, headers, page.url)
            if (hls != null) return took(hls)
            val trim = text.trimStart('\uFEFF', ' ', '\r', '\n')
            if (trim.startsWith("<") || trim.startsWith("{") || trim.startsWith("[")) {
                return took(HealthResult(false, "Получен HTML/JSON, не медиапоток", 0))
            }
            val b = page.bytes
            var sync = 0; var checks = 0; var off = 0
            while (off + 187 < b.size) { checks++; if (b[off].toInt() and 0xff == 0x47) sync++; off += 188 }
            val tsLike = checks >= 2 && sync * 2 >= checks
            val audioOnly = page.type.lowercase().contains("audio") || path.endsWith(".mp3") || path.endsWith(".aac")
            if (tsLike) {
                val ts = inspectTs(b)
                val audio = ts?.first ?: audioOnly.takeIf { it }
                return took(HealthResult(true, "MPEG-TS · синхронизация 0x47 · ${ts?.second ?: "звук не определён"}", 0, audio))
            }
            if (b.size >= 1024 || audioOnly) {
                return took(HealthResult(true, "HTTP ${page.code} · поток данных", 0, if (audioOnly) true else null))
            }
            took(HealthResult(false, "Данные не похожи на MPEG-TS", 0))
        } catch (e: UnknownHostException) {
            took(HealthResult(false, "DNS не найден", 0))
        } catch (e: java.net.SocketTimeoutException) {
            took(HealthResult(false, "Таймаут · поток молчит", 0))
        } catch (e: Exception) {
            took(HealthResult(false, when (e.javaClass.simpleName) {
                "ConnectException" -> "Соединение отклонено"
                "SSLHandshakeException", "SSLPeerUnverifiedException" -> "Ошибка TLS"
                else -> "Сеть: ${e.message?.take(80) ?: e.javaClass.simpleName}"
            }, 0))
        }
    }

    private suspend fun pass(entries: List<GlobusEntry>, source: GlobusSource, concurrency: Int,
                             onProgress: (Int) -> Unit): List<GlobusEntry> = coroutineScope {
        val sem = Semaphore(concurrency.coerceIn(1, 32))
        val done = AtomicInteger(0)
        entries.map { e ->
            async(Dispatchers.IO) {
                val r = sem.withPermit { probe(e, source) }
                val left = done.incrementAndGet(); onProgress(left)
                e.copy(alive = r.alive, healthDetail = r.detail, latencyMs = r.latencyMs, checkedAt = System.currentTimeMillis(),
                    hasAudio = if (r.alive) r.hasAudio else null, audioDetail = if (r.alive) r.detail else null,
                    directUrl = if (r.alive) r.directUrl else null)
            }
        }.awaitAll()
    }

    /**
     * Patient two-stage check. First pass uses low concurrency. Any timeout /
     * cold-start failure and any "no audio yet" result is re-probed at very low
     * concurrency after a short pause, so a slow first segment doesn't remove
     * a working channel. Timeouts stay short; the low load is what avoids them.
     */
    suspend fun checkAll(entries: List<GlobusEntry>, source: GlobusSource, concurrency: Int = 4,
                         onProgress: (Int) -> Unit = {}): List<GlobusEntry> {
        if (entries.isEmpty()) return emptyList()
        val first = pass(entries, source, concurrency, onProgress)
        val result = first.toMutableList()
        val retry = first.indices.filter { i ->
            val e = first[i]
            (e.alive != true && e.healthDetail?.let { it.contains("Таймаут") || it.startsWith("Сеть:") || it.contains("отклонено") || it.contains("DNS") } == true)
                || (e.alive == true && e.hasAudio == false)
        }
        if (retry.isNotEmpty()) {
            delay(700)
            val again = pass(retry.map { first[it] }, source, 2, {})
            retry.forEachIndexed { n, idx -> result[idx] = again[n] }
        }
        // Retry progress reaches the end while UI is still in "checking" state.
        onProgress(entries.size)
        return result
    }
}
