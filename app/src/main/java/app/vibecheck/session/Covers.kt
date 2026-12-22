package app.vibecheck.session

import android.content.Context
import coil3.imageLoader
import coil3.request.ImageRequest
import java.io.File

/** Album art for the listening page's cards, loaded ahead of time so the next song's cover is ready. */
internal object Covers {
    /** Spotify's largest covers are 640 pixels wide. */
    private const val SIZE_PX = 640

    /** Every card asks for the same size, so a cover that's already loaded shows right away. */
    fun request(context: Context, url: String?): ImageRequest =
        ImageRequest.Builder(context).data(url).size(SIZE_PX).build()

    fun preload(context: Context, urls: List<String>) =
        urls.distinct().forEach { context.imageLoader.enqueue(request(context, it)) }

    /**
     * Deletes the covers saved by the image library VibeCheck used before 0.2.28. The current one
     * keeps its own in a different folder, so the old ones would only take up space.
     * Call it off the main thread.
     */
    fun deleteOldSavedCovers(context: Context) {
        File(context.cacheDir, "image_cache").takeIf { it.exists() }?.deleteRecursively()
    }
}
