package ru.andreygeben.vhssatclient.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import ru.andreygeben.vhssatclient.R

/**
 * Tiny original startup chime. SoundPool keeps it short and low-latency; the
 * pending flag covers the first launch where decoding finishes just after the
 * search screen appears. The pool is released with the composition.
 */
class SearchChime(context: Context) {
    private val lock = Any()
    private var loaded = false
    private var pending = false
    private var released = false
    private val pool: SoundPool = SoundPool.Builder()
        .setMaxStreams(2)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val soundId: Int = pool.load(context, R.raw.search_satellite, 1)

    init {
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (sampleId != soundId) return@setOnLoadCompleteListener
            synchronized(lock) {
                if (released) return@synchronized
                loaded = status == 0
                if (loaded && pending) playNowLocked()
            }
        }
    }

    fun play() {
        synchronized(lock) {
            if (released) return
            pending = true
            if (loaded) playNowLocked()
        }
    }

    private fun playNowLocked() {
        pending = false
        // Gentle -10 dB-ish UI level; media/TV volume stays under user's control.
        pool.play(soundId, 0.34f, 0.34f, 1, 0, 1f)
    }

    fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            pending = false
            pool.release()
        }
    }
}

@Composable
fun rememberSearchChime(): SearchChime {
    val appContext = LocalContext.current.applicationContext
    val chime = remember(appContext) { SearchChime(appContext) }
    DisposableEffect(chime) {
        onDispose { chime.release() }
    }
    return chime
}
