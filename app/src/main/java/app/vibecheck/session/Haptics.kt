package app.vibecheck.session

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import app.vibecheck.data.Prefs

/** How strong VibeCheck's vibrations are. Off turns all of them off, the nudge included. */
enum class HapticStrength(val label: String, val scale: Float, val lengthScale: Float) {
    OFF("Off", 0f, 0f),
    LIGHT("Light", 0.45f, 0.7f),
    MEDIUM("Medium", 0.7f, 1f),
    STRONG("Strong", 1f, 1.5f);

    companion object {
        fun fromName(name: String?): HapticStrength = entries.firstOrNull { it.name == name } ?: MEDIUM
    }
}

/** One beat of a vibration: how strong (0 to 1), how long, and the quiet before it. */
class Pulse(val level: Float, val ms: Long, val gapMs: Long = 0)

private val softTick = Pulse(0.75f, 15)
private val firmTap = Pulse(1f, 28)

/** What each action feels like. Every action has its own pattern, so they can be told apart without looking. */
enum class Haptic(vararg val pulses: Pulse) {
    /** Two quick taps, soft then firm. */
    KEEP(softTick, Pulse(1f, 28, gapMs = 70)),
    /** One firm tap. */
    SKIP(firmTap),
    /** The card has been swiped far enough to let go. */
    SWIPE_FAR_ENOUGH(softTick),
    /** Two light ticks. */
    UNDO(softTick, Pulse(0.75f, 15, gapMs = 80)),
    /** Pause, play and add time. */
    TICK(softTick),
    /** Two slow buzzes shortly before a song is skipped. */
    NUDGE(Pulse(1f, 180), Pulse(1f, 180, gapMs = 140));

    /** The longest it can take, at the strength that buzzes for longest. */
    val longestMs = pulses.sumOf { it.gapMs + (it.ms * HapticStrength.STRONG.lengthScale).toLong() }
}

/** Plays vibrations at the strength picked in Settings. */
class Haptics(context: Context) {
    private val prefs = Prefs(context)
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }

    fun play(haptic: Haptic) {
        val strength = HapticStrength.fromName(prefs.hapticStrength)
        if (strength == HapticStrength.OFF) return
        val vibrator = vibrator?.takeIf { it.hasVibrator() } ?: return
        val effect = crisp(vibrator, haptic, strength) ?: buzz(vibrator, haptic, strength)
        // Android only lets an app that isn't on screen vibrate for alerts, so the nudge counts as one.
        // Everything else is touch feedback.
        val alert = haptic == Haptic.NUDGE
        quietAt = SystemClock.elapsedRealtime() + haptic.longestMs + SETTLE_MS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val usage = if (alert) VibrationAttributes.USAGE_NOTIFICATION else VibrationAttributes.USAGE_TOUCH
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(usage))
        } else {
            val usage = if (alert) AudioAttributes.USAGE_NOTIFICATION else AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(usage).build())
        }
    }

    /** The phone's own crisp clicks and ticks, or null if it doesn't have them. */
    private fun crisp(vibrator: Vibrator, haptic: Haptic, strength: HapticStrength): VibrationEffect? {
        if (haptic == Haptic.NUDGE || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val click = VibrationEffect.Composition.PRIMITIVE_CLICK
        val tick = VibrationEffect.Composition.PRIMITIVE_TICK
        if (!vibrator.areAllPrimitivesSupported(click, tick)) return null
        val composition = VibrationEffect.startComposition()
        haptic.pulses.forEach { pulse ->
            composition.addPrimitive(if (pulse.level == 1f) click else tick, pulse.level * strength.scale, pulse.gapMs.toInt())
        }
        return composition.compose()
    }

    /** Plain timed buzzes. If the motor only has one strength, stronger settings buzz for longer instead. */
    private fun buzz(vibrator: Vibrator, haptic: Haptic, strength: HapticStrength): VibrationEffect {
        val canVaryStrength = vibrator.hasAmplitudeControl()
        val timings = haptic.pulses.flatMap { pulse ->
            val ms = if (canVaryStrength) pulse.ms else (pulse.ms * strength.lengthScale).toLong()
            listOf(pulse.gapMs, ms)
        }
        val amplitudes = haptic.pulses.flatMap { pulse ->
            val level = if (canVaryStrength) (255 * pulse.level * strength.scale).toInt().coerceIn(1, 255) else 255
            listOf(0, level)
        }
        return VibrationEffect.createWaveform(timings.toLongArray(), amplitudes.toIntArray(), -1)
    }

    companion object {
        /** For the motor to stop, and for the mic to pass on the last of the sound. */
        private const val SETTLE_MS = 250L

        /** When VibeCheck's last vibration can't be heard anymore, on the clock that counts from when the phone started. */
        @Volatile private var quietAt = 0L

        /** True while the phone's mic can hear VibeCheck's own vibration. */
        fun audible() = SystemClock.elapsedRealtime() < quietAt
    }
}
