package app.vibecheck.spotify

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import app.vibecheck.data.Prefs
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Spotify login using the Authorization Code flow with PKCE.
 * No client secret is needed, so nothing private is built into the app.
 */
object SpotifyAuth {
    const val REDIRECT_URI = "vibecheck://callback"

    /**
     * The permissions to see which artists you follow, for New music, and to follow artists for you.
     * Connections made before these were added don't have them.
     */
    val FOLLOWED_ARTISTS = listOf("user-follow-read", "user-follow-modify")

    private val SCOPES = listOf(
        "playlist-read-private",
        "playlist-read-collaborative",
        "playlist-modify-public",
        "playlist-modify-private",
        "user-library-read",
        "user-library-modify",
        "user-read-playback-state",
        "user-modify-playback-state",
    ).plus(FOLLOWED_ARTISTS).joinToString(" ")

    /** Opens Spotify's login page in a browser tab. */
    fun startLogin(context: Context) {
        val prefs = Prefs(context)
        val clientId = prefs.clientId ?: return
        val verifier = randomUrlSafe(64)
        val state = randomUrlSafe(16)
        prefs.pendingVerifier = verifier
        prefs.pendingState = state

        val challenge = base64Url(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        )
        val uri = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("state", state)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .build()
        CustomTabsIntent.Builder().build().launchUrl(context, uri)
    }

    /** Handles vibecheck://callback. Returns null if login worked, or a message to show if it didn't. */
    suspend fun finishLogin(context: Context, redirect: Uri): String? {
        val prefs = Prefs(context)
        redirect.getQueryParameter("error")?.let {
            return if (it == "access_denied") "Spotify login was cancelled." else "Spotify login failed: $it"
        }
        val code = redirect.getQueryParameter("code") ?: return "Spotify didn't send a login code. Please try again."
        val verifier = prefs.pendingVerifier
        if (verifier == null || redirect.getQueryParameter("state") != prefs.pendingState) {
            return "That login link expired. Please tap Connect Spotify again."
        }
        prefs.pendingVerifier = null
        prefs.pendingState = null
        return try {
            SpotifyClient.get(context).exchangeCode(code, verifier)
            null
        } catch (e: Exception) {
            e.message ?: "Spotify login failed."
        }
    }

    private fun randomUrlSafe(bytes: Int): String {
        val buffer = ByteArray(bytes)
        SecureRandom().nextBytes(buffer)
        return base64Url(buffer)
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
