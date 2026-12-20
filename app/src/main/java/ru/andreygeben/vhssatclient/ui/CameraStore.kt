package ru.andreygeben.vhssatclient.ui

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.andreygeben.vhssatclient.globus.GlobusSecret

/**
 * A local ONVIF camera. The password lives only in memory and in an
 * AES-GCM (Android Keystore) preference value; it is never serialized with
 * the camera list. No camera address or credential is compiled into the APK.
 */
@Serializable
data class CameraConfig(
    val id: String,
    val name: String,
    val number: Int,
    val host: String,
    val onvifPort: Int = 8899,
    val username: String = "",
    @Transient val password: String = "",
    val preferSubStream: Boolean = true,
    val profileToken: String? = null,
    val ptzProfileToken: String? = null,
    val profileName: String? = null,
    val rtspUrl: String? = null,
    val snapshotUrl: String? = null,
    val ptzUrl: String? = null,
    val eventsUrl: String? = null,
    val ptzSupported: Boolean = false,
    val eventsEnabled: Boolean = true,
    val resolvedAt: Long = 0L
) {
    val onvifEndpoint: String get() = "http://$host:$onvifPort/onvif/device_service"
}

class CameraStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("globus_cameras", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun loadAll(): List<CameraConfig> {
        val raw = prefs.getString(KEY_LIST, null) ?: return emptyList()
        val stored = runCatching { json.decodeFromString<List<CameraConfig>>(raw) }.getOrElse { emptyList() }
        return stored.map { cam ->
            cam.copy(password = GlobusSecret.decrypt(prefs.getString(passwordKey(cam.id), "").orEmpty()))
        }.sortedBy { it.number }
    }

    fun saveAll(cameras: List<CameraConfig>) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("pw_") }.forEach { editor.remove(it) }
        cameras.forEach { cam ->
            editor.putString(passwordKey(cam.id), GlobusSecret.encrypt(cam.password))
        }
        editor.putString(KEY_LIST, json.encodeToString(cameras.map { it.copy(password = "") }))
        editor.apply()
    }

    private fun passwordKey(id: String) = "pw_$id"

    companion object {
        private const val KEY_LIST = "cameras_v1"
    }
}
