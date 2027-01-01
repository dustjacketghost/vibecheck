package app.vibecheck.session

import android.Manifest
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import app.vibecheck.data.DebugLog
import app.vibecheck.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Listens for "next", "skip" and the other commands during a session.
 *
 * It uses the phone's own mic, never a Bluetooth headset's, because using that one drops the music
 * to phone-call quality. A [SoundGate] waits for someone to talk. Only then does the [SpeechEngine]
 * write down what was said. All of it happens on the phone, and no sound is saved.
 */
class VoiceListener(private val context: Context, private val scope: CoroutineScope) {

    /** Someone talking, from just before they started until it was quiet again. */
    private class Speech(val turn: Pair<Int, String?>) {
        val sound = ArrayList<ShortArray>()
        val ms get() = sound.size * FRAME_MS
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = Prefs(context)
    private val tones = VoiceTones(context, scope)
    private var job: Job? = null
    private var clearHeard: Job? = null

    // For the debug log.
    @Volatile private var micMs = 0L
    @Volatile private var longTalks = 0
    private var talks = 0
    private var engineMs = 0L
    private var commandsDone = 0

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start() {
        if (job != null) return
        DebugLog.i("Voice commands on")
        Voice.current.value = VoiceState(VoiceState.Mode.WAITING, "Getting voice commands ready…")
        val said = Channel<Speech>(capacity = 2, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        job = scope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            // This job is the only one that uses the engine, so it also puts it away, whether voice
            // commands were turned off while it was loading or in the middle of a sentence.
            var engine: SpeechEngine? = null
            try {
                withContext(Dispatchers.Default) { engine = SpeechEngine(context) }
                DebugLog.i("Speech engine ready in ${SystemClock.elapsedRealtime() - startedAt} ms")
                launch { keepListening(said) }
                for (speech in said) understand(speech, engine!!)
            } catch (e: UnsatisfiedLinkError) {
                giveUp("The speech engine doesn't work on this phone.", e)
            } catch (e: IllegalArgumentException) {
                giveUp("The speech engine couldn't start.", e)
            } finally {
                engine?.release()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        clearHeard?.cancel()
        tones.release()
        Voice.current.value = VoiceState()
        DebugLog.i("Voice commands off")
    }

    fun summary() = "Voice: mic on ${micMs / 60_000} min, short talks $talks, long ones left alone $longTalks, " +
        "engine ran ${engineMs / 1000} s, $commandsDone commands"

    private fun giveUp(why: String, error: Throwable) {
        DebugLog.e("Voice commands stopped: $why", error)
        Voice.current.value = VoiceState(VoiceState.Mode.PROBLEM, why)
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private suspend fun keepListening(said: Channel<Speech>) {
        while (currentCoroutineContext().isActive) {
            val why = reasonToWait()
            if (why == null) {
                Voice.current.value = VoiceState(VoiceState.Mode.LISTENING)
                withContext(Dispatchers.IO) { listen(said) }
            } else {
                Voice.current.value = VoiceState(VoiceState.Mode.WAITING, why)
            }
            delay(CHECK_MS)
        }
    }

    /** Turning the mic off at these times saves battery and keeps songs and calls from being taken for commands. */
    private fun reasonToWait(): String? = when {
        audio.mode != AudioManager.MODE_NORMAL -> "Voice waits until your call is over"
        audio.isMusicActive && !headphonesOn() -> "Voice waits for headphones"
        else -> null
    }

    private fun headphonesOn() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }

    /** Keeps the mic open until there's a reason to wait. Whatever is said goes to [said]. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private suspend fun listen(said: Channel<Speech>) {
        val smallest = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(smallest, RATE * 2),
        )
        var speech: Speech? = null
        var waitedFor: Pair<Int, String?>? = null
        try {
            if (mic.state != AudioRecord.STATE_INITIALIZED) {
                DebugLog.e("The mic couldn't be opened")
                delay(RETRY_MS)
                return
            }
            audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                ?.let { mic.preferredDevice = it }
            mic.startRecording()
            val gate = SoundGate(FRAME_MS)
            // The moment before someone is noticed, so the start of the word isn't cut off.
            val before = ArrayDeque<ShortArray>()
            var frames = 0
            while (currentCoroutineContext().isActive) {
                val frame = ShortArray(RATE * FRAME_MS / 1000)
                val read = mic.read(frame, 0, frame.size)
                if (read < 0) {
                    DebugLog.e("The mic stopped (error $read)")
                    delay(RETRY_MS)
                    return
                }
                micMs += FRAME_MS
                // The mic hears the phone vibrate, and the engine can take that for a word like "keep".
                if (speech == null && Haptics.audible()) continue
                val change = gate.next(frame, read)
                if (change == SoundGate.Change.OPENED) {
                    val turn = turnNow()
                    speech = Speech(turn).also { it.sound.addAll(before) }
                    // A song about to run out waits for the command, but only once, so talk in the
                    // room can't hold it up for good.
                    if (turn != waitedFor) {
                        waitedFor = turn
                        Session.send(Command.WaitForVoice)
                    }
                }
                speech?.sound?.add(frame)
                if (change == SoundGate.Change.CLOSED) {
                    // Commands are short. Longer talk isn't one, and isn't written down.
                    speech?.let { if (it.ms <= LONGEST_MS) said.trySend(it) else longTalks++ }
                    speech = null
                }
                before.addLast(frame)
                if (before.size > BEFORE_MS / FRAME_MS) before.removeFirst()
                if (++frames % (CHECK_MS / FRAME_MS).toInt() == 0 && speech == null && reasonToWait() != null) return
            }
        } catch (e: IllegalStateException) {
            // Another app can be holding the mic.
            DebugLog.e("The mic couldn't be used", e)
            delay(RETRY_MS)
        } finally {
            mic.release()
        }
    }

    private fun turnNow() = Session.ui.value.let { it.position to it.track?.id }

    // ---------- Understanding it ----------

    private suspend fun understand(speech: Speech, engine: SpeechEngine) {
        val startedAt = SystemClock.elapsedRealtime()
        val text = withContext(Dispatchers.Default) { engine.write(samples(speech)) }
        val tookMs = SystemClock.elapsedRealtime() - startedAt
        talks++
        engineMs += tookMs
        val heard = VoiceWords.hear(text)
        // Other people's words don't belong in the log, so only a command or something close to one
        // is noted.
        if (heard != null || VoiceWords.soundsClose(text)) {
            DebugLog.i("Voice: \"$text\" → ${heard?.words ?: "nothing"} (${speech.ms} ms of sound, took $tookMs ms)")
        }
        if (heard != null) carryOut(heard, speech.turn)
    }

    /** The engine takes numbers between -1 and 1, and does best when quiet speech is turned up. */
    private fun samples(speech: Speech): FloatArray {
        val loudest = speech.sound.maxOf { frame -> frame.maxOf { abs(it.toInt()) } }.coerceAtLeast(1)
        val scale = minOf(0.7f / loudest, MOST_BOOST / 32_768f)
        val out = FloatArray(speech.sound.sumOf { it.size })
        var i = 0
        for (frame in speech.sound) for (s in frame) out[i++] = s * scale
        return out
    }

    private fun carryOut(phrase: VoicePhrase, turn: Pair<Int, String?>) {
        val command = phrase.command
        val ui = Session.ui.value
        val aboutTheSong = command in ABOUT_THE_SONG
        // The words were about the song that was playing when they were said.
        if (aboutTheSong && (ui.starting || turn != turnNow())) {
            DebugLog.i("Voice: ${phrase.words} came too late, the song had changed")
            return show("Too late, the song had already changed")
        }
        val (send, tone) = when (command) {
            VoiceCommand.KEEP -> Command.Keep.takeIf { ui.track != null && !ui.kept } to VoiceTone.KEPT
            VoiceCommand.SKIP -> Command.SkipNow.takeIf { ui.track != null } to VoiceTone.DISCARDED
            VoiceCommand.PAUSE -> Command.TogglePause.takeIf { ui.track != null && !ui.paused && !ui.starting } to VoiceTone.HEARD
            VoiceCommand.PLAY -> Command.TogglePause.takeIf { ui.track != null && ui.paused } to VoiceTone.HEARD
            VoiceCommand.UNDO -> Command.Undo.takeIf { ui.undoLabel != null } to VoiceTone.HEARD
            // The same amounts as the two add-time buttons, and only while the countdown runs, like them.
            VoiceCommand.ADD_TIME -> addTime(prefs.extraSeconds, ui) to VoiceTone.HEARD
            VoiceCommand.ADD_LONG_TIME -> longTimeCommand(prefs.longExtraSeconds, ui).takeIf { !ui.toEnd } to VoiceTone.HEARD
        }
        show(
            when {
                ui.handsOn && (command == VoiceCommand.ADD_TIME || command == VoiceCommand.ADD_LONG_TIME) -> "Hands-on mode has no countdown to add to"
                ui.toEnd && (command == VoiceCommand.ADD_TIME || command == VoiceCommand.ADD_LONG_TIME) -> "Already playing to the end"
                send is Command.PlayToEnd -> "Playing to the end"
                send is Command.AddTime -> "Added ${send.seconds} seconds"
                command == VoiceCommand.ADD_LONG_TIME && prefs.longExtraSeconds == 0 -> "The long add-time button is off"
                else -> "Heard “${phrase.words}”"
            },
        )
        if (send == null) return
        commandsDone++
        Session.send(send)
        tone(tone)
    }

    private fun addTime(seconds: Int, ui: SessionUi) = Command.AddTime(seconds).takeIf { seconds > 0 && ui.secondsLeft != null }

    private fun tone(tone: VoiceTone) {
        if (prefs.voiceTones) tones.play(tone)
    }

    private fun show(text: String) {
        Voice.current.value = Voice.current.value.copy(heard = text)
        clearHeard?.cancel()
        clearHeard = scope.launch {
            delay(SHOW_MS)
            Voice.current.value = Voice.current.value.copy(heard = null)
        }
    }

    private companion object {
        const val RATE = SpeechEngine.RATE
        const val FRAME_MS = 50
        const val BEFORE_MS = 600
        /** The longest talk that can still be a command, with the quiet before and after it. */
        const val LONGEST_MS = 4_500
        const val MOST_BOOST = 20f
        const val CHECK_MS = 2_000L
        const val RETRY_MS = 5_000L
        const val SHOW_MS = 4_000L
        /** These are meant for the song that was playing when they were said. */
        val ABOUT_THE_SONG = setOf(VoiceCommand.KEEP, VoiceCommand.SKIP, VoiceCommand.ADD_TIME, VoiceCommand.ADD_LONG_TIME)
        val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}
