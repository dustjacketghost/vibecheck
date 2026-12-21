package app.vibecheck.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Locks short pieces of text, such as the Spotify login tokens, before they're saved on the phone.
 * The key lives in Android's Keystore, which keeps it out of the app's files, so a copy of those
 * files can't be read without this phone.
 */
internal object SecretBox {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_NAME = "vibecheck-tokens"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    /** Marks text this object locked, so text saved by older versions can be told apart. */
    private const val PREFIX = "v1:"

    fun isSealed(text: String) = text.startsWith(PREFIX)

    /** The locked form of [plain], or null if this phone's Keystore wouldn't do it. */
    fun seal(plain: String): String? = try {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val locked = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        PREFIX + encode(cipher.iv) + ":" + encode(locked)
    } catch (e: Exception) {
        DebugLog.e("Couldn't lock a login token; saving it as before", e)
        null
    }

    /** The text inside [sealed], or null if it can't be unlocked, for example after the key was lost. */
    fun open(sealed: String): String? {
        // The Keystore now and then fails once for no lasting reason, so it gets a second try.
        repeat(2) { attempt ->
            try {
                val parts = sealed.removePrefix(PREFIX).split(":")
                if (parts.size != 2) return null
                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, decode(parts[0])))
                return String(cipher.doFinal(decode(parts[1])), Charsets.UTF_8)
            } catch (e: Exception) {
                if (attempt == 1) DebugLog.e("Couldn't unlock a saved login token", e)
            }
        }
        return null
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_NAME, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY_NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)
}
