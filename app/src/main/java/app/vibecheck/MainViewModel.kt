package app.vibecheck

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.vibecheck.data.Prefs
import app.vibecheck.spotify.NotLoggedInException
import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.SpotifyAuth
import app.vibecheck.spotify.SpotifyClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    private val client = SpotifyClient.get(app)

    var clientId by mutableStateOf(prefs.clientId)
        private set
    var loggedIn by mutableStateOf(prefs.isLoggedIn)
        private set
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var listenSeconds by mutableIntStateOf(prefs.listenSeconds)
        private set
    var startPercent by mutableIntStateOf(prefs.startPercent)
        private set

    /** A one-time message for the snackbar. */
    var message by mutableStateOf<String?>(null)

    private var myUserId: String? = null

    /** Playlists you can add songs to: your own and collaborative ones. */
    val editablePlaylists: List<Playlist>
        get() = playlists.filter { it.ownerId == myUserId || it.collaborative }

    fun saveClientId(id: String) {
        prefs.clientId = id
        clientId = id
    }

    fun changeClientId() {
        prefs.clearTokens()
        prefs.clientId = null
        clientId = null
        loggedIn = false
    }

    fun onLoginRedirect(uri: Uri) {
        viewModelScope.launch {
            val error = SpotifyAuth.finishLogin(getApplication<Application>(), uri)
            if (error == null) {
                loggedIn = true
                loadPlaylists()
            } else {
                message = error
            }
        }
    }

    fun logOut() {
        prefs.clearTokens()
        loggedIn = false
        playlists = emptyList()
        myUserId = null
    }

    fun loadPlaylists() {
        if (loading) return
        viewModelScope.launch {
            loading = true
            try {
                myUserId = client.currentUserId()
                playlists = client.playlists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotLoggedInException) {
                loggedIn = false
                message = e.message
            } catch (e: Exception) {
                message = e.message ?: "Couldn't load your playlists."
            } finally {
                loading = false
            }
        }
    }

    fun updateListenSeconds(seconds: Int) {
        listenSeconds = seconds
        prefs.listenSeconds = seconds
    }

    fun updateStartPercent(percent: Int) {
        startPercent = percent
        prefs.startPercent = percent
    }
}
