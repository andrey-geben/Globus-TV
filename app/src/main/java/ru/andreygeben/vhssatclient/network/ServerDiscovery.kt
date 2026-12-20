package ru.andreygeben.vhssatclient.network

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

const val DISCOVERY_UDP_PORT = 45678
private const val DISCOVERY_SERVICE = "vhs-sat-lite"
private const val DISCOVERY_PROTOCOL = 1
private const val TAG = "VhsDiscovery"

@Serializable
private data class DiscoveryPacket(
    val service: String = "",
    val protocol: Int = 0,
    val name: String = "",
    val version: String = "",
    val url: String = "",
)

data class DiscoveredServer(
    val url: String,
    val name: String,
    val version: String,
)

/**
 * Normalize a manually entered address or a URL from a discovery beacon.
 * A scheme is optional for manual input; trailing slashes/query/fragment are
 * removed because API paths are appended to the base URL.
 */
fun normalizeServerUrl(raw: String): String? {
    var value = raw.trim()
    if (value.isEmpty()) return null
    if (!value.startsWith("http://", ignoreCase = true) &&
        !value.startsWith("https://", ignoreCase = true)
    ) {
        value = "http://$value"
    }
    val parsed = value.toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    return parsed.newBuilder()
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()
        .trimEnd('/')
}

/**
 * Listens for the VHS-Sat-Lite UDP beacon in the local IPv4 network.
 *
 * The server periodically broadcasts a small JSON packet to port 45678.
 * We only trust packets with our service/protocol marker, then let the caller
 * confirm the candidate via the normal `/api/channels` HTTP request.
 */
class ServerDiscovery(
    context: Context? = null,
    private val port: Int = DISCOVERY_UDP_PORT,
) {
    private val appContext = context?.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    /** Last socket/parse error, exposed for on-screen diagnostics if needed. */
    @Volatile
    var lastError: String? = null
        private set

    private fun acquireMulticastLock(): WifiManager.MulticastLock? {
        val context = appContext ?: return null
        return try {
            val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return null
            wifi.createMulticastLock("vhs-sat-lite-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            // Ethernet / restricted WiFi: normal UDP receive may still work.
            Log.w(TAG, "multicast lock unavailable: ${e.message}")
            null
        }
    }

    suspend fun discoverOnce(timeoutMs: Long = 4_000): DiscoveredServer? =
        withContext(Dispatchers.IO) {
            lastError = null
            val lock = acquireMulticastLock()
            var socket: DatagramSocket? = null
            try {
                // Capture the constructor port: inside apply{} unqualified `port`
                // would resolve to DatagramSocket.getPort() (still -1 before bind).
                val listenPort = port
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(listenPort))
                    soTimeout = 300
                }
                val deadline = System.nanoTime() + timeoutMs * 1_000_000L
                val buffer = ByteArray(2048)
                while (isActive && System.nanoTime() < deadline) {
                    val datagram = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(datagram)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val text = String(
                        datagram.data, datagram.offset, datagram.length, Charsets.UTF_8,
                    )
                    val packet = try {
                        json.decodeFromString<DiscoveryPacket>(text)
                    } catch (_: Exception) {
                        continue
                    }
                    if (packet.service != DISCOVERY_SERVICE ||
                        packet.protocol != DISCOVERY_PROTOCOL
                    ) {
                        continue
                    }
                    val url = normalizeServerUrl(packet.url) ?: continue
                    Log.i(TAG, "discovered ${packet.name} ${packet.version} at $url")
                    return@withContext DiscoveredServer(
                        url = url,
                        name = packet.name.ifBlank { "VHS-Sat" },
                        version = packet.version,
                    )
                }
                null
            } catch (e: Exception) {
                lastError = e.toString()
                Log.w(TAG, "UDP discovery failed: ${e.message}")
                null
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                try {
                    if (lock?.isHeld == true) lock.release()
                } catch (_: Exception) {
                }
            }
        }
}
