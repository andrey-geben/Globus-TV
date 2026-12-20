package ru.andreygeben.vhssatclient.ui

import android.content.Context

/** One screen-wide frame profile. Deliberately not keyed by channel. */
data class FrameProfile(
    val mode: FrameMode = FrameMode.FIT,
    val manual: Quad? = null
)

/**
 * Stores the single shared frame profile on the TV. Uses the existing
 * "globus_tv" preferences file and migrates the 1.1.12 integer mode key.
 */
class FrameGeometryStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FrameProfile {
        if (!prefs.contains(KEY_MODE)) {
            val legacy = prefs.getInt(KEY_LEGACY_MODE, 0)
            val migrated = when (legacy) {
                1 -> FrameMode.ZOOM
                2 -> FrameMode.FILL
                else -> FrameMode.FIT
            }
            prefs.edit().putString(KEY_MODE, migrated.name).apply()
        }
        val mode = FrameMode.fromKey(prefs.getString(KEY_MODE, null))
        val manual = decodeQuad(prefs.getString(KEY_MANUAL, null))
        return FrameProfile(mode, manual)
    }

    fun saveMode(mode: FrameMode) {
        prefs.edit().putString(KEY_MODE, mode.name).apply()
    }

    /** Saving manual corners also selects the manual mode and saves it. */
    fun saveManual(quad: Quad) {
        prefs.edit()
            .putString(KEY_MODE, FrameMode.MANUAL.name)
            .putString(KEY_MANUAL, encodeQuad(quad))
            .apply()
    }

    /** Returns to "Вписать" and forgets the manual corners for every channel. */
    fun reset(): FrameProfile {
        prefs.edit()
            .putString(KEY_MODE, FrameMode.FIT.name)
            .remove(KEY_MANUAL)
            .apply()
        return FrameProfile(FrameMode.FIT, null)
    }

    companion object {
        const val PREFS_NAME = "globus_tv"
        private const val KEY_MODE = "video_frame_mode_v2"
        private const val KEY_MANUAL = "video_frame_manual_v2"
        private const val KEY_LEGACY_MODE = "video_frame_mode"
    }
}
