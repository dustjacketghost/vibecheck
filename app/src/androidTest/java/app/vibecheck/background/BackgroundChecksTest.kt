package app.vibecheck.background

import android.app.NotificationManager
import android.app.job.JobScheduler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.vibecheck.data.MissingSong
import app.vibecheck.spotify.PlaylistEntry
import app.vibecheck.spotify.Track
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The checks while VibeCheck is closed: that Android takes them, and that the notification shows. */
@RunWith(AndroidJUnit4::class)
class BackgroundChecksTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @After fun tidyUp() {
        BackgroundChecks.cancel(context)
        MissingSongsCheck.clearNotification(context)
    }

    @Test fun androidTakesTheChecks() {
        BackgroundChecks.cancel(context)
        BackgroundChecks.schedule(context)
        val job = scheduler.allPendingJobs.single()
        assertEquals(6 * 60 * 60 * 1000L, job.intervalMillis)
        assertEquals(true, job.isPersisted)
        BackgroundChecks.cancel(context)
        assertNull(scheduler.allPendingJobs.firstOrNull())
    }

    /** Nobody is logged in on the test phone, so there's nothing to check and nothing to say. */
    @Test fun nothingHappensWithoutALogin() = runBlocking {
        MissingSongsCheck.runAndNotify(context)
        assertEquals(0, notifications.activeNotifications.size)
    }

    @Test fun theNotificationCanBeShown() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        val entry = PlaylistEntry(Track("a", "spotify:track:a", "Song", "Artist", 200_000), 0, "", "", "")
        MissingSongsCheck.notify(context, listOf(MissingSong("p", "Road Trip", entry, 0, 0L, 0L)))
        assertNotNull(notifications.getNotificationChannel("missing"))
        val end = System.currentTimeMillis() + 5_000
        while (notifications.activeNotifications.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
        assertEquals("1 song left Road Trip", notifications.activeNotifications.single().notification.extras.getString("android.title"))
    }
}
