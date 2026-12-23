package app.vibecheck.session

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import app.vibecheck.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The sounds that say what a voice command did. */
enum class VoiceTone(val file: Int, val lengthMs: Long) {
    /** Two notes going up. */
    KEPT(R.raw.voice_kept, 450),
    /** Two lower notes going down. */
    DISCARDED(R.raw.voice_discarded, 480),
    /** One short note: heard you (pause, play, undo, or just the name). */
    HEARD(R.raw.voice_heard, 160),
}

/**
 * Plays the tones over the music, which Android turns down for a moment so they stand out. How far
 * down is up to Android and Spotify. The tones follow the music's volume, headphones included.
 */
class VoiceTones(context: Context, private val scope: CoroutineScope) {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build()
    private val audio = context.getSystemService(AudioManager::class.java)
    /** "May duck" asks other apps to turn down, not to pause. */
    private val quieterMusic = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { }
        .build()
    private var musicBack: Job? = null
    private val sounds = VoiceTone.entries.associateWith { pool.load(context, it.file, 1) }

    fun play(tone: VoiceTone) {
        musicBack?.cancel()
        audio.requestAudioFocus(quieterMusic)
        musicBack = scope.launch {
            // The music needs a moment to go down first.
            delay(DIP_MS)
            pool.play(sounds.getValue(tone), 1f, 1f, 1, 0, 1f)
            delay(tone.lengthMs)
            audio.abandonAudioFocusRequest(quieterMusic)
        }
    }

    fun release() {
        musicBack?.cancel()
        audio.abandonAudioFocusRequest(quieterMusic)
        pool.release()
    }

    private companion object {
        const val DIP_MS = 120L
    }
}
