package app.vibecheck.session

import android.content.ComponentName
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.vibecheck.data.Prefs
import app.vibecheck.spotify.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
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

    @After fun disconnect() = instrumentation.runOnMainSync {
        CarService.inCar = false
        Session.update { SessionUi() }
        MediaCard.get(context).run {
            send = Session::send
            ended(problem = null)
        }
        browser.disconnect()
    }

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

    private val song = SessionUi(
        running = true,
        track = Track("a", "spotify:track:a", "Song", "Artist", 200_000),
        secondsLeft = 12,
        undoLabel = "Undo skip: Another song",
    )

    /** Shows [ui] on the card, and waits until a connected car would see it. Returns its buttons in order. */
    private fun buttonsInOrder(inCar: Boolean, ui: SessionUi = song): List<String> {
        lateinit var controller: MediaControllerCompat
        instrumentation.runOnMainSync {
            CarService.inCar = inCar
            Session.update { ui }
            MediaCard.get(context).update(ui) {}
            controller = MediaControllerCompat(context, browser.sessionToken)
        }
        val end = System.currentTimeMillis() + 5_000
        while (controller.playbackState?.state != PlaybackStateCompat.STATE_PLAYING && System.currentTimeMillis() < end) Thread.sleep(50)
        return controller.playbackState.customActions.map { it.name.toString() }
    }

    @Test fun addTimeSitsBetweenKeepAndSkipInTheCar() = assertEquals(
        listOf("Keep", "Add 10 seconds", "Add 45 seconds", "Skip", "Undo skip: Another song", "Stop"),
        buttonsInOrder(inCar = true),
    )

    @Test fun theLongButtonCanPlayToTheEndInTheCar() {
        val prefs = Prefs(context)
        val before = prefs.longExtraSeconds
        try {
            prefs.longExtraSeconds = PLAY_TO_END
            assertEquals("Play to the end", buttonsInOrder(inCar = true)[2])
            val toEnd = song.copy(secondsLeft = null, toEnd = true, songSeconds = 90, songLength = 200)
            assertEquals("Bring back the countdown", buttonsInOrder(inCar = true, toEnd)[2])
        } finally {
            prefs.longExtraSeconds = before
        }
    }

    @Test fun inHandsOnModeUndoOrStopSitsBetweenKeepAndSkipInTheCar() {
        val handsOn = song.copy(handsOn = true, secondsLeft = null, songSeconds = 90, songLength = 200)
        assertEquals(listOf("Keep", "Undo skip: Another song", "Skip", "Stop"), buttonsInOrder(inCar = true, handsOn))
        assertEquals(listOf("Keep", "Stop", "Skip"), buttonsInOrder(inCar = true, handsOn.copy(undoLabel = null)))
    }

    @Test fun thePhonesCardKeepsItsOrder() =
        assertEquals(listOf("Keep", "Skip", "Stop", "Undo skip: Another song"), buttonsInOrder(inCar = false))

    @Test fun theCarsForwardAndBackButtonsSkipAndKeep() {
        val sent = LinkedBlockingQueue<Command>()
        buttonsInOrder(inCar = true)
        instrumentation.runOnMainSync {
            MediaCard.get(context).send = { sent.add(it) }
            val controller = MediaControllerCompat(context, browser.sessionToken)
            for (key in listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
        }
        assertEquals(Command.SkipNow, sent.poll(20, TimeUnit.SECONDS))
        assertEquals(Command.Keep, sent.poll(20, TimeUnit.SECONDS))
        assertNull("Letting go of a button counted as a press", sent.poll(500, TimeUnit.MILLISECONDS))
    }
}
