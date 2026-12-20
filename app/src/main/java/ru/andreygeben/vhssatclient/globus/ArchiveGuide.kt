package ru.andreygeben.vhssatclient.globus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Program guide (EPG) for archive selection. The user's IPTVPORTAL-compatible
 * endpoint comes from the local sidecar and is queried with JSON-RPC get_epg.
 * Nothing provider-specific is compiled into the APK.
 */
object ArchiveGuide {
    data class Program(
        val startSec: Long,
        val stopSec: Long,
        val title: String,
        val description: String = ""
    )

    /** Midnight of today minus dayOffset days, in device local time, Unix seconds. */
    fun dayStartSec(dayOffset: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -dayOffset)
        }
        return cal.timeInMillis / 1000L
    }

    fun hasGuide(entry: GlobusEntry?): Boolean =
        entry != null && !entry.epgEndpoint.isNullOrBlank() && !entry.tvgId.isNullOrBlank()

    suspend fun fetchDay(entry: GlobusEntry, dayOffset: Int): List<Program> = withContext(Dispatchers.IO) {
        val endpoint = entry.epgEndpoint?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: return@withContext emptyList()
        val mediaId = entry.tvgId?.takeIf { it.isNotBlank() } ?: return@withContext emptyList()
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(dayStartSec(dayOffset) * 1000L))
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "get_epg")
            putJsonObject("params") {
                put("version", 2)
                put("result_as", "csv")
                put("media_id", mediaId)
                put("language_id", entry.epgLanguageId ?: 1)
                put("start", "$day 00:00:00")
                put("stop", "$day 23:59:59")
            }
        }.toString()
        runCatching {
            val request = Request.Builder().url(endpoint)
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", "Globus-TV/1.0 (Android TV)")
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                parsePrograms(response.body?.string().orEmpty())
            }
        }.getOrDefault(emptyList())
    }

    /** Parses IPTVPORTAL JSON-RPC result.programs (header row + [start,stop,title,description,age]). */
    fun parsePrograms(text: String): List<Program> {
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        val result = root["result"] as? JsonObject ?: return emptyList()
        val rows = result["programs"] as? JsonArray ?: return emptyList()
        val out = ArrayList<Program>()
        for (el in rows) {
            val row = el as? JsonArray ?: continue
            val startRaw = (row.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: continue
            val stopRaw = (row.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: continue
            val start = parseTime(startRaw) ?: continue
            val stop = parseTime(stopRaw) ?: continue
            if (stop <= start) continue
            val title = (row.getOrNull(2) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "Без названия"
            val description = (row.getOrNull(3) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            out.add(Program(start, stop, title, description))
        }
        out.sortBy { it.startSec }
        return out
    }

    private fun parseTime(value: String): Long? {
        val trimmed = value.trim()
        for (pattern in listOf("yyyy-MM-dd HH:mm:ssZ", "yyyy-MM-dd HH:mm:ssXXX", "yyyy-MM-dd HH:mm:ss")) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getDefault()
                }
                format.parse(trimmed)?.let { return it.time / 1000L }
            } catch (_: Exception) {
                // try the next accepted timestamp shape
            }
        }
        return null
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
}
