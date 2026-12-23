package app.vibecheck.session

import android.content.Context
import android.os.Build
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig

/**
 * Turns a few seconds of speech into English text, entirely on the phone. This is sherpa-onnx with
 * a small Zipformer model, both free and packed into the app (see app/build.gradle.kts).
 *
 * Making one loads the model, which takes a moment, so keep it off the main thread. Use it from one
 * thread at a time.
 */
class SpeechEngine(context: Context) {
    private val recognizer = OfflineRecognizer(
        assetManager = context.assets,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "voice/encoder.onnx",
                    decoder = "voice/decoder.onnx",
                    joiner = "voice/joiner.onnx",
                ),
                tokens = "voice/tokens.txt",
                numThreads = 2,
            ),
        ),
    )

    /** [samples] are between -1 and 1, [RATE] of them a second. */
    fun write(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()

    companion object {
        const val RATE = 16_000

        /** The app only carries the engine for 64-bit ARM, which every phone from the last years is. */
        val fitsThisPhone: Boolean get() = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }
    }
}
