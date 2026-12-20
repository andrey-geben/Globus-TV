package ru.andreygeben.vhssatclient.ui

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Base64
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class OnvifProfile(val token: String, val name: String)

internal data class OnvifResolved(
    val profiles: List<OnvifProfile>,
    val profileToken: String,
    val profileName: String,
    val ptzProfileToken: String,
    val rtspUrl: String,
    val snapshotUrl: String?,
    val ptzUrl: String?,
    val eventsUrl: String?,
    val ptzSupported: Boolean
)

internal data class OnvifDiscovered(
    val host: String,
    val port: Int,
    val endpoint: String,
    val name: String
)

internal data class OnvifEvent(
    val topic: String,
    val values: Map<String, String>,
    val motionActive: Boolean
)

/**
 * Small dependency-free ONVIF SOAP client (WS-Security UsernameToken digest,
 * PullPoint events, PTZ ContinuousMove/Stop, RTSP/snapshot URI discovery).
 */
internal object OnvifClient {
    private const val NS_SOAP = "http://www.w3.org/2003/05/soap-envelope"
    private const val NS_WSSE = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
    private const val NS_WSU = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
    private const val NS_TDS = "http://www.onvif.org/ver10/device/wsdl"
    private const val NS_TRT = "http://www.onvif.org/ver10/media/wsdl"
    private const val NS_TEV = "http://www.onvif.org/ver10/events/wsdl"
    private const val NS_PTZ = "http://www.onvif.org/ver20/ptz/wsdl"

    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val random = SecureRandom()

    data class Node(
        val name: String,
        val attrs: Map<String, String>,
        val text: String,
        val children: List<Node>
    ) {
        val local: String get() = name.substringAfterLast(':')
        fun childrenNamed(name: String): List<Node> = children.filter { it.local.equals(name, true) }
        fun first(name: String): Node? {
            if (local.equals(name, true)) return this
            for (child in children) child.first(name)?.let { return it }
            return null
        }
        fun all(name: String): List<Node> {
            val out = mutableListOf<Node>()
            if (local.equals(name, true)) out += this
            for (child in children) out += child.all(name)
            return out
        }
    }

    private class MutableNode(val name: String, val attrs: Map<String, String>) {
        val text = StringBuilder()
        val children = mutableListOf<MutableNode>()
    }

    private fun parse(xml: String): Node? = try {
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }.newPullParser()
        parser.setInput(StringReader(xml))
        val stack = ArrayDeque<MutableNode>()
        var root: MutableNode? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val attrs = HashMap<String, String>()
                    for (i in 0 until parser.attributeCount) {
                        val value = parser.getAttributeValue(i) ?: ""
                        val rawName = parser.getAttributeName(i) ?: ""
                        attrs[rawName] = value
                        attrs[rawName.substringAfterLast(':')] = value
                    }
                    val node = MutableNode(parser.name ?: "", attrs)
                    if (stack.isEmpty()) root = node else stack[stack.size - 1].children += node
                    stack.addLast(node)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (stack.isNotEmpty()) stack[stack.size - 1].text.append(parser.text ?: "")
                }
                XmlPullParser.END_TAG -> if (stack.isNotEmpty()) stack.removeLast()
            }
            event = parser.next()
        }
        root?.let { toNode(it) }
    } catch (_: Throwable) {
        null
    }

    private fun toNode(node: MutableNode): Node =
        Node(node.name, node.attrs, node.text.toString().trim(), node.children.map { toNode(it) })

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun wsSecurity(cam: CameraConfig): String {
        if (cam.username.isEmpty()) return ""
        val nonce = ByteArray(16).also(random::nextBytes)
        val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val digestInput = nonce + created.toByteArray(Charsets.UTF_8) + cam.password.toByteArray(Charsets.UTF_8)
        val digest = Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(digestInput), Base64.NO_WRAP)
        val nonceB64 = Base64.encodeToString(nonce, Base64.NO_WRAP)
        return "<wsse:Security s:mustUnderstand=\"1\" xmlns:wsse=\"$NS_WSSE\" xmlns:wsu=\"$NS_WSU\">" +
            "<wsse:UsernameToken><wsse:Username>${xmlEscape(cam.username)}</wsse:Username>" +
            "<wsse:Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">$digest</wsse:Password>" +
            "<wsse:Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">$nonceB64</wsse:Nonce>" +
            "<wsu:Created>$created</wsu:Created></wsse:UsernameToken></wsse:Security>"
    }

    private fun soapCall(
        url: String,
        action: String,
        body: String,
        cam: CameraConfig,
        readTimeoutMs: Long = 8_000L
    ): Node? {
        val envelope = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<s:Envelope xmlns:s=\"$NS_SOAP\" xmlns:tds=\"$NS_TDS\" xmlns:trt=\"$NS_TRT\" " +
            "xmlns:tptz=\"$NS_PTZ\" xmlns:tt=\"http://www.onvif.org/ver10/schema\" " +
            "xmlns:tev=\"$NS_TEV\" xmlns:wsnt=\"http://docs.oasis-open.org/wsn/b-2\" " +
            "xmlns:wsa5=\"http://www.w3.org/2005/08/addressing\">" +
            "<s:Header>${wsSecurity(cam)}</s:Header><s:Body>$body</s:Body></s:Envelope>"
        val client = http.newBuilder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build()
        val mediaType = "application/soap+xml; charset=utf-8".toMediaType()
        fun execute(authorization: String?): okhttp3.Response {
            val builder = Request.Builder().url(url)
                .header("Content-Type", "application/soap+xml; charset=utf-8; action=\"$action\"")
                .post(envelope.toRequestBody(mediaType))
            if (authorization != null) builder.header("Authorization", authorization)
            return client.newCall(builder.build()).execute()
        }
        return try {
            var response = execute(null)
            if (response.code == 401 && cam.username.isNotEmpty()) {
                response.close()
                response = execute(Credentials.basic(cam.username, cam.password))
            }
            response.use {
                if (!it.isSuccessful) return null
                val text = it.body?.string() ?: return null
                parse(text)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun origin(cam: CameraConfig): String = "http://${cam.host}:${cam.onvifPort}"

    private fun capabilities(cam: CameraConfig): Triple<String?, String?, String?> {
        val root = soapCall(
            cam.onvifEndpoint,
            "$NS_TDS/GetCapabilities",
            "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>",
            cam
        ) ?: return Triple(null, null, null)
        val caps = root.first("Capabilities")
            ?: return Triple(null, null, null)
        fun addr(section: String): String? =
            caps.childrenNamed(section).firstOrNull()?.first("XAddr")?.text?.trim()?.takeIf { it.isNotEmpty() }
        return Triple(addr("Media"), addr("Events"), addr("PTZ"))
    }

    private fun getProfiles(cam: CameraConfig, mediaUrl: String): List<OnvifProfile> {
        val root = soapCall(mediaUrl, "$NS_TRT/GetProfiles", "<trt:GetProfiles/>", cam) ?: return emptyList()
        return root.all("Profiles").mapNotNull { p ->
            val token = p.attrs["token"] ?: p.attrs["Token"] ?: return@mapNotNull null
            val name = p.first("Name")?.text?.takeIf { it.isNotBlank() } ?: token
            OnvifProfile(token, name)
        }
    }

    private fun getStreamUri(cam: CameraConfig, mediaUrl: String, token: String): String? {
        val body = "<trt:GetStreamUri><trt:StreamSetup><trt:Stream>RTP-Unicast</trt:Stream>" +
            "<trt:Transport><trt:Protocol>RTSP</trt:Protocol></trt:Transport></trt:StreamSetup>" +
            "<trt:ProfileToken>$token</trt:ProfileToken></trt:GetStreamUri>"
        val root = soapCall(mediaUrl, "$NS_TRT/GetStreamUri", body, cam) ?: return null
        return root.first("Uri")?.text?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun getSnapshotUri(cam: CameraConfig, mediaUrl: String, token: String): String? {
        val body = "<trt:GetSnapshotUri><trt:ProfileToken>$token</trt:ProfileToken></trt:GetSnapshotUri>"
        val root = soapCall(mediaUrl, "$NS_TRT/GetSnapshotUri", body, cam) ?: return null
        return root.first("Uri")?.text?.trim()?.takeIf { it.isNotBlank() }
    }

    fun resolve(cam: CameraConfig): Result<OnvifResolved> = runCatching {
        val caps = capabilities(cam)
        val mediaUrl = caps.first ?: "${origin(cam)}/onvif/media_service"
        val profiles = getProfiles(cam, mediaUrl)
        if (profiles.isEmpty()) error("ONVIF не вернул профили")
        val sub = profiles.firstOrNull { it.name.contains("sub", true) || it.name.contains("minor", true) }
        val main = profiles.firstOrNull { it.name.contains("main", true) }
        val chosen = if (cam.preferSubStream) (sub ?: main ?: profiles.last()) else (main ?: profiles.first())
        val rtsp = getStreamUri(cam, mediaUrl, chosen.token) ?: error("ONVIF не вернул RTSP-адрес")
        val snapshot = getSnapshotUri(cam, mediaUrl, chosen.token)
        val ptzProfile = main?.token ?: profiles.first().token
        OnvifResolved(
            profiles = profiles,
            profileToken = chosen.token,
            profileName = chosen.name,
            ptzProfileToken = ptzProfile,
            rtspUrl = rtsp,
            snapshotUrl = snapshot,
            ptzUrl = caps.third,
            eventsUrl = caps.second,
            ptzSupported = !caps.third.isNullOrBlank()
        )
    }

    fun getEventsUrl(cam: CameraConfig): String? = capabilities(cam).second

    fun createPullPointSubscription(eventsUrl: String, cam: CameraConfig, minutes: Int = 10): String? {
        val body = "<tev:CreatePullPointSubscription>" +
            "<tev:InitialTerminationTime>PT${minutes}M</tev:InitialTerminationTime>" +
            "</tev:CreatePullPointSubscription>"
        val root = soapCall(eventsUrl, "$NS_TEV/CreatePullPointSubscription", body, cam) ?: return null
        return root.all("Address").firstOrNull()?.text?.trim()?.takeIf { it.isNotBlank() }
    }

    fun pullMessages(subscriptionUrl: String, cam: CameraConfig, timeoutSec: Int = 5): List<OnvifEvent>? {
        val body = "<tev:PullMessages><tev:Timeout>PT${timeoutSec}S</tev:Timeout>" +
            "<tev:MessageLimit>30</tev:MessageLimit></tev:PullMessages>"
        val root = soapCall(
            subscriptionUrl,
            "$NS_TEV/PullMessages",
            body,
            cam,
            readTimeoutMs = (timeoutSec + 6) * 1000L
        ) ?: return null
        return root.all("NotificationMessage").mapNotNull { msg ->
            val topic = msg.first("Topic")?.text.orEmpty()
            if (!topic.contains("motion", true)) return@mapNotNull null
            val values = linkedMapOf<String, String>()
            msg.all("SimpleItem").forEach { item ->
                val name = item.attrs["Name"] ?: return@forEach
                values[name] = item.attrs["Value"] ?: ""
            }
            val activeValue = listOf("IsMotion", "State", "LogicalState", "Active", "Value")
                .firstNotNullOfOrNull { key ->
                    values[key]?.let { raw ->
                        when (raw.lowercase(Locale.US)) {
                            "true", "1", "yes", "on" -> true
                            "false", "0", "no", "off" -> false
                            else -> null
                        }
                    }
                }
            OnvifEvent(topic, values, activeValue ?: true)
        }
    }

    fun ptzMove(cam: CameraConfig, pan: Float, tilt: Float, zoom: Float = 0f): Boolean {
        val url = cam.ptzUrl ?: return false
        val token = cam.ptzProfileToken ?: cam.profileToken ?: return false
        val body = "<tptz:ContinuousMove><tptz:ProfileToken>$token</tptz:ProfileToken>" +
            "<tptz:Velocity><tt:PanTilt x=\"$pan\" y=\"$tilt\"/><tt:Zoom x=\"$zoom\"/></tptz:Velocity>" +
            "</tptz:ContinuousMove>"
        return soapCall(url, "$NS_PTZ/ContinuousMove", body, cam, 4_000L) != null
    }

    fun ptzStop(cam: CameraConfig): Boolean {
        val url = cam.ptzUrl ?: return false
        val token = cam.ptzProfileToken ?: cam.profileToken ?: return false
        val body = "<tptz:Stop><tptz:ProfileToken>$token</tptz:ProfileToken>" +
            "<tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>true</tptz:Zoom></tptz:Stop>"
        return soapCall(url, "$NS_PTZ/Stop", body, cam, 4_000L) != null
    }

    /** WS-Discovery on UDP 239.255.255.250:3702 (best effort). */
    fun discover(context: Context, timeoutMs: Int = 2_500): List<OnvifDiscovered> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching {
            wifi?.createMulticastLock("globus-onvif")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        var socket: DatagramSocket? = null
        try {
            val messageId = UUID.randomUUID().toString()
            val probe = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\" " +
                "xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" " +
                "xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" " +
                "xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\"><e:Header>" +
                "<w:MessageID>uuid:$messageId</w:MessageID>" +
                "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>" +
                "<w:Action e:mustUnderstand=\"true\">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>" +
                "</e:Header><e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>"
            val payload = probe.toByteArray(Charsets.UTF_8)
            socket = DatagramSocket().apply {
                soTimeout = 300
                broadcast = true
            }
            val target = InetAddress.getByName("239.255.255.250")
            socket.send(DatagramPacket(payload, payload.size, target, 3702))
            val deadline = System.currentTimeMillis() + timeoutMs
            val found = LinkedHashMap<String, OnvifDiscovered>()
            val buffer = ByteArray(16_384)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val root = parse(text) ?: continue
                    val xaddrs = root.first("XAddrs")?.text.orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() }
                    val scopesText = root.first("Scopes")?.text.orEmpty()
                    val scopeName = scopesText.split(Regex("\\s+"))
                        .firstOrNull { it.contains("/name/", true) }
                        ?.substringAfter("/name/", "")
                        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                        ?.takeIf { it.isNotBlank() }
                    for (xaddr in xaddrs) {
                        val uri = runCatching { URI(xaddr) }.getOrNull() ?: continue
                        val host = uri.host ?: continue
                        val port = if (uri.port > 0) uri.port else 80
                        val endpoint = if (uri.scheme.isNullOrBlank()) "http://$host:$port/onvif/device_service" else xaddr
                        val discovered = OnvifDiscovered(host, port, endpoint, scopeName ?: host)
                        found.putIfAbsent("$host:$port", discovered)
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    // keep collecting until the deadline
                } catch (_: Throwable) {
                    // ignore malformed datagrams
                }
            }
            return found.values.toList()
        } catch (_: Throwable) {
            return emptyList()
        } finally {
            runCatching { socket?.close() }
            runCatching { lock?.release() }
        }
    }
}
