package ru.andreygeben.vhssatclient.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class CameraAlert(
    val cameraId: String,
    val cameraNumber: Int,
    val cameraName: String,
    val message: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

internal object CameraRuntime {
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    /** Raw snapshot URI, with Xiongmai-style empty user/password query slots filled in. */
    fun snapshotRequestUrl(cam: CameraConfig): String? {
        val raw = cam.snapshotUrl?.takeIf { it.isNotBlank() } ?: return null
        val uri = android.net.Uri.parse(raw)
        val names = uri.queryParameterNames
        if (names.none { it.equals("user", true) || it.equals("password", true) }) return raw
        val builder = uri.buildUpon().clearQuery()
        for (name in names) {
            if (name.equals("user", true) || name.equals("password", true)) continue
            uri.getQueryParameters(name).forEach { builder.appendQueryParameter(name, it) }
        }
        builder.appendQueryParameter("user", cam.username)
        builder.appendQueryParameter("password", cam.password)
        return builder.build().toString()
    }

    /** RTSP URI with credentials inserted from the encrypted credential store. */
    fun playbackRtspUrl(cam: CameraConfig): String? {
        val raw = cam.rtspUrl?.takeIf { it.isNotBlank() } ?: return null
        val uri = android.net.Uri.parse(raw)
        if (!uri.userInfo.isNullOrBlank()) return raw
        val host = uri.host ?: cam.host
        val port = if (uri.port > 0) uri.port else 554
        val authority = if (cam.username.isNotBlank()) {
            "${android.net.Uri.encode(cam.username)}:${android.net.Uri.encode(cam.password)}@$host:$port"
        } else {
            "$host:$port"
        }
        return uri.buildUpon().encodedAuthority(authority).build().toString()
    }

    suspend fun fetchSnapshot(cam: CameraConfig): Bitmap? = withContext(Dispatchers.IO) {
        val url = snapshotRequestUrl(cam) ?: return@withContext null
        runCatching {
            var request = Request.Builder().url(url).header("User-Agent", "Globus-TV/1.0").build()
            var response = http.newCall(request).execute()
            if (response.code == 401 && cam.username.isNotBlank()) {
                response.close()
                request = request.newBuilder()
                    .header("Authorization", Credentials.basic(cam.username, cam.password))
                    .build()
                response = http.newCall(request).execute()
            }
            response.use { r ->
                if (!r.isSuccessful) return@use null
                val bytes = r.body?.bytes() ?: return@use null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }.getOrNull()
    }

    /**
     * Long-lived PullPoint loop for one camera. Motion notifications arrive as
     * CameraAlert events; they are deliberately NOT opening a camera window.
     */
    suspend fun pollCameraEvents(cam: CameraConfig, onAlert: (CameraAlert) -> Unit) {
        if (!cam.eventsEnabled) return
        var eventsUrl = cam.eventsUrl
        var subscriptionUrl: String? = null
        var subscriptionAt = 0L
        var lastMotionAlertAt = 0L
        while (currentCoroutineContext().isActive) {
            try {
                if (eventsUrl.isNullOrBlank()) {
                    eventsUrl = OnvifClient.getEventsUrl(cam)
                    if (eventsUrl.isNullOrBlank()) {
                        delay(30_000)
                        continue
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (subscriptionUrl == null || now - subscriptionAt > 8 * 60_000L) {
                    subscriptionUrl = OnvifClient.createPullPointSubscription(eventsUrl, cam, 10)
                    subscriptionAt = now
                    if (subscriptionUrl == null) {
                        delay(5_000)
                        continue
                    }
                }
                val events = OnvifClient.pullMessages(subscriptionUrl, cam, 5)
                if (events == null) {
                    subscriptionUrl = null
                    delay(1_500)
                    continue
                }
                for (event in events) {
                    if (!event.motionActive) continue
                    val ts = SystemClock.elapsedRealtime()
                    if (ts - lastMotionAlertAt < 8_000L) continue
                    lastMotionAlertAt = ts
                    onAlert(
                        CameraAlert(
                            cameraId = cam.id,
                            cameraNumber = cam.number,
                            cameraName = cam.name,
                            message = "Движение"
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                subscriptionUrl = null
                delay(3_000)
            }
        }
    }
}
