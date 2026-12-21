package app.vibecheck

import okhttp3.OkHttpClient

/**
 * The app's one HTTP client. Spotify, MusicBrainz and the updater each take a copy with their own
 * time limits ([OkHttpClient.newBuilder]); copies share one set of connections and threads.
 */
internal object Http {
    val shared: OkHttpClient by lazy { OkHttpClient() }
}
