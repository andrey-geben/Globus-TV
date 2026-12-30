package ru.andreygeben.vhssatclient.globus

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Result of one IPTVPORTAL lookup. */
data class IptvPortalLoad(
    val providerName: String,
    val portalBase: String,
    val mac: String,
    val entries: List<GlobusEntry>,
)

/**
 * Client for the IPTVPORTAL operator portal.
 *
 * The operator is selected by the network: go.iptvportal.ru redirects to the
 * portal that belongs to that network. A terminal may either already exist
 * (login by MAC), be auto-registered anonymously when the operator allows it,
 * or be registered with the subscriber's IPTVPORTAL credentials. Channel
 * lists are already limited to the terminal/subscription by the portal.
 */
object IptvPortalClient {
    private const val START_URL = "http://go.iptvportal.ru/"
    private const val TERMINAL_TYPE = "beyondtv"
    private const val FIRMWARE_VERSION = "AndroidTV"
    private const val JSON_MEDIA = "application/json; charset=utf-8"
    private const val MAX_BODY = 8 * 1024 * 1024

    private val userAgent = "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; BeyondTV) " +
        "AppleWebKit/537.36 Chrome/120 Safari/537.36"
    private val jsonMedia = JSON_MEDIA.toMediaType()
    private val rpcIds = AtomicInteger(0)

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val ignoredTvPlaylists = setOf(
        "tv", "tv-favorites", "tv-promo", "tv-camera", "tv-3d", "tv-like", "tv-other"
    )

    /**
     * First connection from the sources screen. The network selects the portal.
     * Empty credentials use IPTVPORTAL's anonymous auto-registration when the
     * operator allows it; filled credentials bind the terminal to that account.
     */
    suspend fun connect(username: String, password: String): IptvPortalLoad =
        withContext(Dispatchers.IO) {
            val user = username.trim()
            if (user.isNotBlank() != password.isNotBlank()) {
                throw IOException("Укажите и логин, и пароль IPTVPORTAL или оставьте оба поля пустыми")
            }
            val base = discoverBase()
            fetch(
                base = base,
                mac = "",
                username = user,
                password = password,
                preferCredentials = user.isNotBlank(),
            )
        }

    /** Refresh an existing IPTVPORTAL source, reusing its registered terminal. */
    internal fun load(baseUrl: String, mac: String, username: String, password: String): IptvPortalLoad {
        if (baseUrl.isBlank()) throw IOException("Не указан адрес портала IPTVPORTAL")
        return fetch(
            base = normalizeBase(baseUrl),
            mac = mac.trim(),
            username = username.trim(),
            password = password,
            preferCredentials = false,
        )
    }

    private fun fetch(
        base: String,
        mac: String,
        username: String,
        password: String,
        preferCredentials: Boolean,
    ): IptvPortalLoad {
        val hasUser = username.isNotBlank()
        val hasPass = password.isNotBlank()
        if (hasUser != hasPass) {
            throw IOException("Укажите и логин, и пароль IPTVPORTAL или оставьте оба поля пустыми")
        }
        val credentials = hasUser

        val domain = rpc(
            base,
            "get_domain_config",
            JSONObject().apply {
                put("terminal_type", TERMINAL_TYPE)
                put("pprofile", "stb")
            },
        )
        val provider = domain.text("name")

        var session = ""
        var macOut = mac.trim()

        if (preferCredentials && credentials) {
            val signed = registerTerminal(base, username, password, macOut)
            session = signed.first
            macOut = signed.second.ifBlank { macOut }
        } else if (macOut.isNotBlank()) {
            try {
                val signed = loginTerminal(base, macOut, createIfMissing = false)
                session = signed.first
                macOut = signed.second.ifBlank { macOut }
            } catch (loginError: IOException) {
                if (credentials) {
                    val signed = registerTerminal(base, username, password, macOut)
                    session = signed.first
                    macOut = signed.second.ifBlank { macOut }
                } else {
                    throw loginError
                }
            }
        } else if (credentials) {
            val signed = registerTerminal(base, username, password, macOut)
            session = signed.first
            macOut = signed.second.ifBlank { macOut }
        } else {
            val signed = loginTerminal(base, macOut, createIfMissing = true)
            session = signed.first
            macOut = signed.second.ifBlank { macOut }
        }
        if (session.isBlank()) throw IOException("IPTVPORTAL не создал сессию терминала")

        val authorized = rpc(
            base,
            "authorize_terminal",
            JSONObject().apply {
                put("session_id", session)
                put("version", 2)
                put("require_media_tokens", true)
                put("require_media_keys", false)
                put("result_as", "csv")
            },
        )
        if (authorized.has("authorized") && !authorized.bool("authorized")) {
            throw IOException("Провайдер не авторизовал терминал")
        }
        val entries = parseChannels(authorized, base, session)
        if (entries.isEmpty()) throw IOException("Провайдер не вернул ТВ-каналы")
        return IptvPortalLoad(
            providerName = provider,
            portalBase = base,
            mac = macOut,
            entries = entries,
        )
    }

    private fun discoverBase(): String {
        val request = Request.Builder().url(START_URL).header("User-Agent", userAgent).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("IPTVPORTAL не отвечает (HTTP ${response.code})")
            val url = response.request.url
            val port = if ((url.scheme == "http" && url.port == 80) ||
                (url.scheme == "https" && url.port == 443)
            ) "" else ":${url.port}"
            val path = url.encodedPath.ifBlank { "/" }
            val dir = if (path.endsWith("/")) path else path.substringBeforeLast('/', "/") + "/"
            return "${url.scheme}://${url.host}$port$dir"
        }
    }

    private fun normalizeBase(raw: String): String {
        var base = raw.trim()
        if (!base.startsWith("http://", true) && !base.startsWith("https://", true)) base = "http://$base"
        if (!base.endsWith("/")) base += "/"
        return base
    }

    private fun loginTerminal(base: String, mac: String, createIfMissing: Boolean): Pair<String, String> {
        val params = JSONObject().apply {
            put("macaddr", if (mac.isBlank()) JSONObject.NULL else mac)
            if (mac.isBlank() && createIfMissing) put("create_macaddr", true)
            put("require_session", true)
            put("require_user_id", true)
            put("terminal_type", TERMINAL_TYPE)
            put("firmware_version", FIRMWARE_VERSION)
        }
        val result = rpc(base, "login", params)
        return result.text("session_id") to result.text("macaddr")
    }

    private fun registerTerminal(
        base: String,
        username: String,
        password: String,
        mac: String,
    ): Pair<String, String> {
        val params = JSONObject().apply {
            put("username", username)
            put("password", password)
            put("macaddr", if (mac.isBlank()) JSONObject.NULL else mac)
            if (mac.isBlank()) put("create_macaddr", true)
            put("require_session", true)
            put("require_user_id", true)
            put("terminal_type", TERMINAL_TYPE)
            put("firmware_version", FIRMWARE_VERSION)
        }
        val result = rpc(base, "register_terminal", params)
        return result.text("session_id") to result.text("macaddr")
    }

    private fun rpc(base: String, method: String, params: JSONObject): JSONObject {
        val payload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcIds.incrementAndGet())
            put("method", method)
            put("params", params)
        }
        val request = Request.Builder()
            .url(base + "jsonrpc/")
            .header("User-Agent", userAgent)
            .header("Referer", base)
            .header("Origin", base.trimEnd('/'))
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("IPTVPORTAL: HTTP ${response.code}")
            val bytes = response.body?.bytes() ?: throw IOException("IPTVPORTAL вернул пустой ответ")
            if (bytes.size > MAX_BODY) throw IOException("Слишком большой ответ портала")
            val text = bytes.toString(Charsets.UTF_8).trim()
            if (text.isEmpty()) throw IOException("IPTVPORTAL вернул пустой ответ")
            val root = JSONObject(text)
            root.optJSONObject("error")?.let { error ->
                val message = error.text("message")
                throw IOException(message.ifBlank { "IPTVPORTAL отклонил запрос" }.take(240))
            }
            val result = root.opt("result")
            if (result is JSONObject) return result
            if (result is Boolean && !result) throw IOException("Провайдер отклонил вход в IPTVPORTAL")
            return JSONObject()
        }
    }

    private fun parseChannels(result: JSONObject, base: String, session: String): List<GlobusEntry> {
        val medialist = result.optJSONArray("medialist") ?: return emptyList()
        if (medialist.length() == 0) return emptyList()
        val rows = ArrayList<JSONObject>(medialist.length())
        val header = (medialist.opt(0) as? JSONArray)?.let { h ->
            (0 until h.length()).map { h.optString(it) }
        }
        if (header != null) {
            for (i in 1 until medialist.length()) {
                val values = medialist.optJSONArray(i) ?: continue
                val row = JSONObject()
                for (j in header.indices) {
                    if (j < values.length()) row.put(header[j], values.opt(j) ?: JSONObject.NULL)
                }
                rows.add(row)
            }
        } else {
            for (i in 0 until medialist.length()) medialist.optJSONObject(i)?.let { rows.add(it) }
        }

        // The authorized media list contains the same channel once per menu
        // membership; keep one row per portal media id.
        val unique = LinkedHashMap<String, JSONObject>()
        for (row in rows) {
            if (!row.bool("is_tv")) continue
            val id = row.text("id")
            if (id.isBlank() || unique.containsKey(id)) continue
            unique[id] = row
        }
        if (unique.isEmpty()) return emptyList()

        val genreById = HashMap<String, String>()
        val playlists = result.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until playlists.length()) {
            val playlist = playlists.optJSONObject(i) ?: continue
            if (!playlist.bool("is_tv")) continue
            val name = playlist.text("name")
            if (name in ignoredTvPlaylists) continue
            val title = playlist.text("title").ifBlank { name }
            val items = playlist.optJSONArray("playitems") ?: continue
            for (j in 0 until items.length()) {
                val item = items.opt(j)
                val id = when (item) {
                    is JSONObject -> item.text("id").ifBlank { item.text("media_id") }
                    JSONObject.NULL, null -> ""
                    else -> item.toString()
                }
                if (id.isNotBlank() && unique.containsKey(id) && !genreById.containsKey(id)) {
                    genreById[id] = title
                }
            }
        }

        val tagged = ArrayList<Triple<Int, Int, GlobusEntry>>(unique.size)
        var order = 0
        for ((id, row) in unique) {
            val name = row.text("name").ifBlank { row.text("title") }
            if (name.isBlank()) continue
            val url = channelUrl(row, session) ?: continue
            val channelId = row.text("channel_id")
            val logo = row.text("logo_url").ifBlank {
                if (channelId.isBlank()) "" else
                    base.trimEnd('/') + "/resources/portal/images/logo84/" + channelId + ".png"
            }.takeIf { it.isNotBlank() }
            val group = genreById[id] ?: "Разное"
            val ageLimit = row.optInt("age_limit", 0)
            val entry = GlobusEntry(
                name = name,
                url = url,
                logo = logo,
                group = group,
                adult = ageLimit >= 18 || GlobusPlaylist.isAdultText(group, name),
                tvgId = id,
            )
            val index = row.optInt("index", Int.MAX_VALUE)
            tagged.add(Triple(if (index < 0) Int.MAX_VALUE else index, order++, entry))
        }
        tagged.sortWith(compareBy<Triple<Int, Int, GlobusEntry>> { it.first }.thenBy { it.second })
        return tagged.map { it.third }
    }

    private fun channelUrl(row: JSONObject, session: String): String? {
        val host = row.text("host")
        if (host.isBlank()) return null
        val protocol = row.text("protocol").ifBlank { "http" }
        val port = row.text("port").takeIf { it.isNotBlank() }
        val path = row.text("path").trimStart('/')
        val username = row.text("username")
        val password = row.text("password")
        val userInfo = if (username.isBlank()) "" else {
            val user = URLEncoder.encode(username, "UTF-8")
            val pass = if (password.isBlank()) "" else ":" + URLEncoder.encode(password, "UTF-8")
            "$user$pass@"
        }
        var url = "$protocol://$userInfo$host${port?.let { ":$it" }.orEmpty()}/$path"
        val backend = row.text("stream_backend").lowercase(Locale.ROOT)
        if (session.isNotBlank() && (backend.contains("iptvportal") || backend.contains("flussonic"))) {
            val separator = if (url.contains('?')) "&" else "?"
            url += separator + "token=" + URLEncoder.encode(session, "UTF-8")
        }
        return url
    }

    private fun JSONObject.text(name: String): String {
        if (!has(name) || isNull(name)) return ""
        return optString(name, "").trim().let { if (it.equals("null", true)) "" else it }
    }

    private fun JSONObject.bool(name: String): Boolean {
        if (!has(name) || isNull(name)) return false
        return when (val value = opt(name)) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            is String -> value.equals("true", true) || value == "1"
            else -> false
        }
    }
}
