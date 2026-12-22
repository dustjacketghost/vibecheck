package app.vibecheck.session

import android.content.ComponentName
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Connects to VibeCheck the way Android Auto does, on a freshly installed app that isn't signed in
 * to Spotify. It can't say how a real car draws the screen, or whether the car stays on VibeCheck
 * while Spotify plays.
 */
@RunWith(AndroidJUnit4::class)
class CarServiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var browser: MediaBrowserCompat

    @Before fun connect() {
        val connected = CompletableFuture<Boolean>()
        instrumentation.runOnMainSync {
            browser = MediaBrowserCompat(
                context,
                ComponentName(context, CarService::class.java),
                object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() { connected.complete(true) }
                    override fun onConnectionFailed() { connected.complete(false) }
                },
                null,
            )
            browser.connect()
        }
        assertTrue("VibeCheck turned the car away", connected.get(20, TimeUnit.SECONDS))
    }

    @After fun disconnect() = instrumentation.runOnMainSync { browser.disconnect() }

    private fun children(id: String): List<MediaBrowserCompat.MediaItem> {
        val loaded = CompletableFuture<List<MediaBrowserCompat.MediaItem>>()
        instrumentation.runOnMainSync {
            browser.subscribe(id, object : MediaBrowserCompat.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowserCompat.MediaItem>) {
                    loaded.complete(children.toList())
                }
            })
        }
        return loaded.get(20, TimeUnit.SECONDS)
    }

    @Test fun showsOneListenButtonThatSaysWhatsMissing() {
        val page = children(browser.root).single()
        assertTrue("Cars only show pages at the first level", page.isBrowsable)
        val button = children(page.mediaId!!).single()
        assertTrue(button.isPlayable)
        assertEquals(MediaCard.LISTEN, button.mediaId)
        assertEquals("Listen", button.description.title)
        assertEquals(ListenProblem.NOT_CONNECTED.carMessage, button.description.subtitle)
        assertNotNull(button.description.iconBitmap)
    }

    @Test fun pressingListenBeforeSettingUpExplainsItself() {
        val explained = CompletableFuture<PlaybackStateCompat>()
        lateinit var controller: MediaControllerCompat
        instrumentation.runOnMainSync {
            controller = MediaControllerCompat(context, browser.sessionToken)
            controller.registerCallback(object : MediaControllerCompat.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackStateCompat?) {
                    if (state?.state == PlaybackStateCompat.STATE_ERROR) explained.complete(state)
                }
            })
            // Play on its own must not start anything. Only the Listen button may.
            controller.transportControls.play()
            controller.transportControls.playFromMediaId(MediaCard.LISTEN, null)
        }
        assertEquals(ListenProblem.NOT_CONNECTED.carMessage, explained.get(20, TimeUnit.SECONDS).errorMessage)
    }
}
