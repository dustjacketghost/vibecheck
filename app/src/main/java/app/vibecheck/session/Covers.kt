package app.vibecheck.session

import android.content.Context
import coil.imageLoader
import coil.request.ImageRequest

/** Album art for the listening page's cards, loaded ahead of time so the next song's cover is ready. */
internal object Covers {
    /** Spotify's largest covers are 640 pixels wide. */
    private const val SIZE_PX = 640

    /** Every card asks for the same size, so a cover that's already loaded shows right away. */
    fun request(context: Context, url: String?): ImageRequest =
        ImageRequest.Builder(context).data(url).size(SIZE_PX).build()

    fun preload(context: Context, urls: List<String>) =
        urls.distinct().forEach { context.imageLoader.enqueue(request(context, it)) }
}
