package app.vibecheck.data

import android.content.Context
import android.util.Log
import app.vibecheck.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small log kept on the phone, so a stuck or failed session can be looked at afterwards.
 * It records what VibeCheck asked Spotify and what came back, never login tokens.
 * The file is trimmed so it never grows past about 256 KB.
 */
object DebugLog {
    private const val TAG = "VibeCheck"
    private const val MAX_BYTES = 256 * 1024L
    private const val KEEP_BYTES = 128 * 1024

    @Volatile
    private var file: File? = null
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        if (file != null) return
        file = File(context.applicationContext.filesDir, "debug.log")
        i("App started, version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
    }

    fun i(message: String) = write("I", message, null)

    fun e(message: String, error: Throwable? = null) = write("E", message, error)

    /** The log's text, newest last. */
    fun read(): String = synchronized(this) {
        file?.takeIf { it.exists() }?.readText().orEmpty()
    }

    private fun write(level: String, message: String, error: Throwable?) {
        if (level == "E") Log.e(TAG, message, error) else Log.i(TAG, message)
        val f = file ?: return
        val line = buildString {
            append(synchronized(time) { time.format(Date()) }).append(' ').append(level).append(' ').append(message)
            if (error != null) append(" | ").append(error.javaClass.simpleName).append(": ").append(error.message)
            append('\n')
        }
        synchronized(this) {
            try {
                f.appendText(line)
                if (f.length() > MAX_BYTES) {
                    val text = f.readText()
                    val tail = text.substring(text.length - KEEP_BYTES)
                    f.writeText(tail.substring(tail.indexOf('\n') + 1))
                }
            } catch (_: Exception) {
                // Logging must never break the app.
            }
        }
    }
}
