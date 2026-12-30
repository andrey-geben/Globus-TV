package ru.andreygeben.vhssatclient.globus

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Globus-TV standalone models. Nothing here contacts or depends on VHS-Sat-Lite. */
@Serializable
data class GlobusSource(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val kind: String, // url | file | xtream | iptvportal
    val url: String = "",
    val username: String = "",
    val encryptedPassword: String = "",
    /** Stable terminal identifier returned by IPTVPORTAL after first registration. */
    val portalMac: String = "",
    val epgUrl: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    @kotlinx.serialization.Transient val password: String = ""
) {
    val kindLabel: String get() = when (kind) {
        "xtream" -> "XTREAM CODES"
        "file" -> "ФАЙЛ"
        "iptvportal" -> "IPTVPORTAL"
        else -> "M3U / M3U8"
    }
    val detail: String get() = when (kind) {
        "file" -> url
        "xtream" -> url
        else -> url.substringAfter("://").substringBefore("/")
    }
}

@Serializable
data class GlobusEntry(
    val name: String,
    val url: String,
    val logo: String? = null,
    val group: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val alive: Boolean? = null,
    val healthDetail: String? = null,
    val latencyMs: Long? = null,
    val checkedAt: Long = 0,
    val adult: Boolean = false,
    val hasAudio: Boolean? = null,
    val audioDetail: String? = null,
    /** Resolved HLS media playlist for masters whose CODECS wrongly omit muxed audio. */
    val directUrl: String? = null,
    /** Provider-side archive metadata; never embedded, comes from playlist/sidecar. */
    val tvgId: String? = null,
    val archiveBase: String? = null,
    val catchupSource: String? = null,
    val catchupDays: Int? = null,
    /** IPTVPORTAL-compatible EPG JSON-RPC endpoint from local sidecar. */
    val epgEndpoint: String? = null,
    val epgLanguageId: Int? = null
)

data class GlobusCatalogItem(
    val id: String, val title: String, val subtitle: String,
    val url: String, val keywords: String
)

/** Optional public catalog; used only when the user explicitly opens the search button. */
object GlobusCatalog {
    private const val BASE = "https://iptv-org.github.io/iptv/"
    val items = listOf(
        GlobusCatalogItem("all", "Все открытые каналы", "iptv-org · общий публичный плейлист", BASE + "index.m3u", "все все каналы мир world all global открытые iptv"),
        GlobusCatalogItem("ru", "Россия", "iptv-org · страны · Россия", BASE + "countries/ru.m3u", "россия ru russia русские российские федеральные"),
        GlobusCatalogItem("rus", "Русский язык", "iptv-org · язык · русский", BASE + "languages/rus.m3u", "русский язык снг руск русские russian"),
        GlobusCatalogItem("news", "Новости", "iptv-org · категория · news", BASE + "categories/news.m3u", "новости news информация"),
        GlobusCatalogItem("movies", "Кино", "iptv-org · категория · movies", BASE + "categories/movies.m3u", "кино фильмы movies cinema"),
        GlobusCatalogItem("music", "Музыка", "iptv-org · категория · music", BASE + "categories/music.m3u", "музыка music музыкальные"),
        GlobusCatalogItem("sports", "Спорт", "iptv-org · категория · sports", BASE + "categories/sports.m3u", "спорт sports футбол"),
        GlobusCatalogItem("documentary", "Документальные", "iptv-org · категория · documentary", BASE + "categories/documentary.m3u", "документальные documentary познавательные"),
        GlobusCatalogItem("kids", "Детям", "iptv-org · категория · kids", BASE + "categories/kids.m3u", "детям детские мультфильмы kids children"),
        GlobusCatalogItem("science", "Наука", "iptv-org · категория · science", BASE + "categories/science.m3u", "наука science научные")
    )
    fun search(query: String): List<GlobusCatalogItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return items
        return items.filter { it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q) || it.keywords.contains(q) }
    }
}

data class GlobusAmbientItem(
    val id: Int,
    val title: String,
    val description: String,
    val fileName: String,
    val kind: String = "video",
    /** Absolute local path for kind == "local"; never used for bundled scenes. */
    val path: String = ""
)

/** User-selected video referenced from local storage; the file is not copied into the APK. */
@Serializable
data class GlobusCustomAmbient(
    val id: Int,
    val title: String,
    val path: String,
    val addedAt: Long = System.currentTimeMillis()
)

/** Original calming pseudo-channels bundled with Globus-TV. They never use a provider or network. */
object GlobusAmbient {
    const val GROUP = "Успокоение"
    const val FAVORITES_ID = "ambient-favorites"
    const val CUSTOM_ID_BASE = 20_000
    val items = listOf(
        GlobusAmbientItem(10008, "Камин", "Тёплый огонь · треск поленьев · зациклено", "fireplace.mp4"),
        GlobusAmbientItem(10004, "Летний берег", "Лагуна, пальмы и прибой · зациклено", "summer_beach.mp4"),
        GlobusAmbientItem(10002, "Сияние", "Аврора над заливом Глейшер · зациклено", "aurora.mp4"),
        GlobusAmbientItem(10007, "Снегопад", "Тихий зимний парк под снегом · зациклено", "snow.mp4"),
        GlobusAmbientItem(10011, "Пшеница", "Зелёное поле под ласковым ветром · зациклено", "wheat.mp4"),
        GlobusAmbientItem(10009, "Часы", "Аналоговые стрелки · реальное время", "", "clock")
    )
    fun fromCustom(item: GlobusCustomAmbient) = GlobusAmbientItem(
        id = item.id, title = item.title, description = "Личный ролик · зациклено",
        fileName = "", kind = "local", path = item.path
    )
    fun uri(item: GlobusAmbientItem): String = when (item.kind) {
        "clock" -> "asset:///clock/analog"
        "local" -> Uri.fromFile(java.io.File(item.path)).toString()
        else -> "asset:///ambient/${item.fileName}"
    }
    fun byId(id: Int?): GlobusAmbientItem? = items.firstOrNull { it.id == id }
}

/** Credentials are AES-GCM encrypted with a non-exportable Android Keystore key. */
object GlobusSecret {
    private const val ALIAS = "globus_tv_source_credentials"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
        } catch (_: Exception) { "" }
    }
    fun decrypt(token: String): String {
        if (token.isEmpty()) return ""
        return try {
            val bytes = Base64.decode(token, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)))
        } catch (_: Exception) { "" }
    }
}

class GlobusStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("globus_tv", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun sources(): List<GlobusSource> {
        val raw = prefs.getString("sources", "[]") ?: "[]"
        return try { json.decodeFromString<List<GlobusSource>>(raw) } catch (_: Exception) { emptyList() }
            .map { it.copy(password = GlobusSecret.decrypt(it.encryptedPassword)) }
    }
    fun saveSources(items: List<GlobusSource>) { prefs.edit().putString("sources", json.encodeToString(items)).apply() }
    fun upsert(source: GlobusSource) { saveSources(sources().filterNot { it.id == source.id } + source) }
    fun remove(id: String) {
        saveSources(sources().filterNot { it.id == id })
        runCatching { cacheFile(id).delete() }
        if (selectedId() == id) prefs.edit().remove("selected").apply()
    }
    fun selectedId(): String? = prefs.getString("selected", null)
    fun select(id: String) { prefs.edit().putString("selected", id).apply() }
    fun adultEnabled(): Boolean = prefs.getBoolean("adult_enabled", false)
    fun setAdultEnabled(enabled: Boolean) { prefs.edit().putBoolean("adult_enabled", enabled).apply() }
    fun tableView(): Boolean = prefs.getBoolean("channels_table_view", false)
    fun setTableView(enabled: Boolean) { prefs.edit().putBoolean("channels_table_view", enabled).apply() }
    private fun pinHash(pin: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(("globus-tv-parental:$pin").toByteArray()).joinToString("") { "%02x".format(it) }
    /** Default parental PIN is 0000; only a salted hash is persisted. */
    fun checkPin(pin: String): Boolean {
        val saved = prefs.getString("pin_hash", null)
        return if (saved == null) pin == "0000" else saved == pinHash(pin)
    }
    fun setPin(pin: String) { prefs.edit().putString("pin_hash", pinHash(pin)).apply() }
    fun favoriteKey(url: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    fun favorites(sourceId: String): Set<String> =
        prefs.getStringSet("favorites_$sourceId", emptySet())?.toSet() ?: emptySet()
    /** Stable across reorder/refresh: keyed by hash of the stream URL, never exposed in UI. */
    fun toggleFavorite(sourceId: String, url: String): Set<String> {
        val key = favoriteKey(url)
        val updated = favorites(sourceId).toMutableSet()
        if (!updated.add(key)) updated.remove(key)
        prefs.edit().putStringSet("favorites_$sourceId", updated).apply()
        return updated.toSet()
    }
    fun customAmbients(): List<GlobusCustomAmbient> {
        val raw = prefs.getString("custom_ambient", "[]") ?: "[]"
        return try { json.decodeFromString<List<GlobusCustomAmbient>>(raw) } catch (_: Exception) { emptyList() }
    }
    private fun saveCustomAmbients(items: List<GlobusCustomAmbient>) {
        prefs.edit().putString("custom_ambient", json.encodeToString(items)).apply()
    }
    /** Adds a local video once. The stable id survives restarts and playlist refreshes. */
    fun addCustomAmbient(file: java.io.File): GlobusCustomAmbient {
        val path = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val existing = customAmbients()
        existing.firstOrNull { it.path == path }?.let { return it }
        val baseTitle = file.nameWithoutExtension.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
            .ifBlank { "Моё видео" }
        val taken = existing.map { it.title }.toSet()
        var title = baseTitle.take(28)
        var suffix = 2
        while (title in taken) {
            val tail = " ($suffix)"
            title = baseTitle.take((28 - tail.length).coerceAtLeast(1)) + tail
            suffix++
        }
        val id = maxOf(GlobusAmbient.CUSTOM_ID_BASE, (existing.maxOfOrNull { it.id } ?: 0) + 1)
        val added = GlobusCustomAmbient(id = id, title = title, path = path)
        saveCustomAmbients(existing + added)
        return added
    }
    fun removeCustomAmbient(id: Int) {
        saveCustomAmbients(customAmbients().filterNot { it.id == id })
    }
    private fun cacheFile(id: String) = java.io.File(app.filesDir, "globus_" + id.filter { it.isLetterOrDigit() || it == '-' } + ".json")
    fun entries(id: String): List<GlobusEntry> = try { json.decodeFromString<List<GlobusEntry>>(cacheFile(id).readText()) } catch (_: Exception) { emptyList() }
    fun cacheEntries(id: String, entries: List<GlobusEntry>) { cacheFile(id).writeText(json.encodeToString(entries)) }

    /**
     * Provider-independent startup: no playlist is bundled. Older builds installed
     * a personal "builtin-provider" source automatically; remove only that legacy
     * source/cache on update. User-added URL, file, Xtream and public sources stay.
     * With no sources the UI opens the «Источники» screen and waits for the user.
     */
    fun prepareSources(): List<GlobusSource> {
        val old = sources()
        val builtinIds = old.filter { it.kind == "builtin" || it.id == "builtin-provider" }.map { it.id }.toSet()
        if (builtinIds.isEmpty()) return old
        builtinIds.forEach { id ->
            runCatching { cacheFile(id).delete() }
            prefs.edit().remove("favorites_$id").apply()
        }
        val kept = old.filterNot { it.id in builtinIds }
        saveSources(kept)
        val editor = prefs.edit().remove("builtin_asset_sig")
        val current = selectedId()
        if (current == null || current in builtinIds || kept.none { it.id == current }) {
            val fallback = kept.firstOrNull()?.id
            if (fallback == null) editor.remove("selected") else editor.putString("selected", fallback)
        }
        editor.apply()
        return kept
    }
}

object GlobusPlaylist {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).build()
    private const val MAX_PLAYLIST = 32 * 1024 * 1024

    fun xtreamUrl(source: GlobusSource): String {
        var base = source.url.trim().trimEnd('/')
        if (!base.startsWith("http://", true) && !base.startsWith("https://", true)) base = "http://$base"
        val u = URLEncoder.encode(source.username, "UTF-8")
        val p = URLEncoder.encode(source.password, "UTF-8")
        return "$base/get.php?username=$u&password=$p&type=m3u_plus&output=ts"
    }
    fun xtreamEpgUrl(source: GlobusSource): String {
        var base = source.url.trim().trimEnd('/')
        if (!base.startsWith("http://", true) && !base.startsWith("https://", true)) base = "http://$base"
        return "$base/xmltv.php?username=${URLEncoder.encode(source.username, "UTF-8")}&password=${URLEncoder.encode(source.password, "UTF-8")}"
    }
    private fun clean(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").trim()
    private fun resolve(raw: String, base: String?): String? {
        val u = raw.trim()
        if (u.startsWith("http://", true) || u.startsWith("https://", true)) return u
        if (u.startsWith("//")) return "https:" + u
        if (u.startsWith("/") && base != null) return runCatching { URI(base).resolve(u).toString() }.getOrNull()
        return null
    }
    /** Parses EXTINF attributes, group-title, tvg-logo and optional EXTVLCOPT headers. */
    fun parse(text: String, baseUrl: String? = null): List<GlobusEntry> {
        val out = ArrayList<GlobusEntry>()
        var meta: String? = null
        var entryAgent: String? = null
        var entryReferer: String? = null
        val attr = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", true)) {
                meta = line
                entryAgent = null; entryReferer = null
                continue
            }
            if (line.startsWith("#EXTVLCOPT:", true)) {
                val opt = line.substringAfter(':').trim()
                when {
                    opt.startsWith("http-user-agent=", true) -> entryAgent = opt.substringAfter('=').trim()
                    opt.startsWith("http-referrer=", true) || opt.startsWith("http-referer=", true) -> entryReferer = opt.substringAfter('=').trim()
                }
                continue
            }
            if (line.startsWith("#")) continue
            val url = resolve(line, baseUrl) ?: continue
            val info = meta
            val attrs = HashMap<String, String>()
            if (info != null) attr.findAll(info).forEach { attrs[it.groupValues[1].lowercase()] = clean(it.groupValues[2]) }
            var name = info?.substringAfterLast(',', "")?.trim().orEmpty()
            if (name.isEmpty()) name = attrs["tvg-name"].orEmpty()
            if (name.isEmpty()) name = runCatching { URI(url).host }.getOrNull() ?: "Канал ${out.size + 1}"
            out.add(GlobusEntry(
                name = name, url = url,
                logo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() },
                group = attrs["group-title"]?.takeIf { it.isNotBlank() },
                userAgent = entryAgent, referer = entryReferer,
                adult = isAdultText(attrs["group-title"], name, attrs["tvg-name"]),
                tvgId = attrs["tvg-id"]?.trim()?.takeIf { it.isNotBlank() },
                catchupSource = (attrs["catchup-source"] ?: attrs["catchup_source"])?.trim()?.takeIf { it.isNotBlank() },
                catchupDays = attrs["catchup-days"]?.toIntOrNull()
            ))
            meta = null; entryAgent = null; entryReferer = null
        }
        return out
    }
    private val ADULT_RX = Regex("(?i)(^|[^a-zа-яё0-9])(18\\+|18\\s*плюс|xxx|adult|porn|porno|sex|sexy|erotic|erotica|brazzers|playboy|hustler|penthouse|взросл(?:ые|ый|ая)?|эрот(?:ика|ический)?|порн(?:о|ография)?|секс)([^a-zа-яё0-9]|$)")
    fun isAdultText(vararg parts: String?): Boolean = ADULT_RX.containsMatchIn(parts.filterNotNull().joinToString(" ").lowercase())
    suspend fun fetchText(url: String, userAgent: String = "", referer: String = ""): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent.ifBlank { "Globus-TV/1.0 (Android TV)" })
        if (referer.isNotBlank()) builder.header("Referer", referer)
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body?.bytes() ?: throw IOException("Пустой ответ")
            if (body.size > MAX_PLAYLIST) throw IOException("Плейлист больше 32 МБ")
            body.toString(Charsets.UTF_8)
        }
    }
    suspend fun load(source: GlobusSource): List<GlobusEntry> = withContext(Dispatchers.IO) {
        when (source.kind) {
            "file" -> throw IOException("Локальный файл уже сохранён в приложении")
            "iptvportal" -> {
                IptvPortalClient.load(
                    source.url, source.portalMac, source.username, source.password
                ).entries
            }
            "xtream" -> {
                if (source.url.isBlank() || source.username.isBlank() || source.password.isBlank()) throw IOException("Заполните адрес, логин и пароль Xtream")
                val text = fetchText(xtreamUrl(source), source.userAgent, source.referer)
                parse(text, xtreamUrl(source))
            }
            else -> {
                if (!source.url.startsWith("http://", true) && !source.url.startsWith("https://", true)) throw IOException("Нужна ссылка http:// или https://")
                parse(fetchText(source.url, source.userAgent, source.referer), source.url)
            }
        }.also { if (it.isEmpty()) throw IOException("В плейлисте не найдено поддерживаемых HTTP(S) каналов") }
    }
    fun fromUri(context: Context, uri: Uri): Pair<String, List<GlobusEntry>> {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IOException("Не удалось открыть файл")
        if (text.length > MAX_PLAYLIST) throw IOException("Файл больше 32 МБ")
        val list = parse(text)
        if (list.isEmpty()) throw IOException("В файле не найдено каналов HTTP(S)")
        val raw = (uri.lastPathSegment ?: "playlist.m3u").substringAfterLast('/').substringAfterLast(':')
        return raw to list
    }
    /** Reads an M3U the user chose in Globus-TV's own browser (TV storage or mounted USB). */
    fun fromFile(file: java.io.File): Pair<String, List<GlobusEntry>> {
        if (!file.isFile || file.length() > MAX_PLAYLIST) throw IOException("Файл недоступен или больше 32 МБ")
        val list = parse(file.readText(Charsets.UTF_8))
        if (list.isEmpty()) throw IOException("В файле не найдено каналов HTTP(S)")
        return file.nameWithoutExtension.ifBlank { "Локальный плейлист" } to list
    }
}
