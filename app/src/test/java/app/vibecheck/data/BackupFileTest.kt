package app.vibecheck.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A backup file has to give back exactly what went in, and say so when it can't. */
class BackupFileTest {
    private val skipped = HistoryItem(
        time = 1_700_000_000_000, trackUri = "spotify:track:a", trackName = "Slow \"Weather\"\nPart 2", artists = "The Low Tides, Ünïcode",
        imageUrl = "https://i.scdn.co/image/a", sourceId = "src", sourceName = "To Listen", kept = false, keepersName = null,
        removed = true, position = 0, restored = true, keepersId = null, explicit = false, keepAdded = null,
    )
    private val kept = HistoryItem(
        time = 1_700_000_050_000, trackUri = "spotify:track:b", trackName = "No Refunds", artists = "DJ Sable",
        imageUrl = null, sourceId = "src", sourceName = "To Listen", kept = true, keepersName = "Keepers",
        removed = false, position = null, keepersId = "keep", explicit = null, keepAdded = true,
        alsoKeptIn = """[{"id":"gym","name":"Gym","added":false}]""",
    )
    private val heardInFull = Listen(
        id = 7, startedAt = 1_700_000_000_000, endedAt = 1_700_000_020_000, sessionId = 1_699_999_999_000, trackUri = "spotify:track:a",
        trackName = "Slow Weather", artists = "The Low Tides", album = "Tides", releaseYear = 2019, durationMs = 201_000,
        addedAt = 1_600_000_000_000, playlistId = "src", playlistName = "To Listen", playedMs = 20_000, decidedMs = 20_000,
        outcome = "TIMER", undone = true, pauses = 2, addTimes = 1, songsLeft = 9412, fromHistory = false,
    )
    private val fromHistory = Listen(
        id = 8, startedAt = 5, endedAt = 5, sessionId = 0, trackUri = "spotify:track:b", trackName = "No Refunds", artists = "DJ Sable",
        album = null, releaseYear = null, durationMs = null, addedAt = null, playlistId = "src", playlistName = "To Listen",
        playedMs = null, decidedMs = null, outcome = "KEPT", fromHistory = true,
    )
    private val settings = BackupSettings(
        numbers = mapOf("listen_seconds" to 20, "start_percent" to 0),
        texts = mapOf("accent" to "ROSE", "default_playlist" to "src"),
        switches = mapOf("clean_up" to true, "show_button_labels" to false),
        lists = mapOf("hidden_stats" to setOf("STREAK", "GENRES")),
    )
    private val backup = BackupContents(
        savedAt = 1_700_000_100_000,
        appVersion = "0.2.31",
        history = listOf(kept, skipped),
        listens = listOf(heardInFull, fromHistory),
        genres = listOf(TrackGenres("spotify:track:a", "indie|dream pop", 123), TrackGenres("spotify:artist:x", "", 456)),
        heard = mapOf("src" to listOf("spotify:track:a", "spotify:track:b"), "other" to listOf("spotify:track:c")),
        settings = settings,
    )

    private fun written(contents: BackupContents = backup) = ByteArrayOutputStream().also { BackupFile.write(contents, it) }.toByteArray()

    private fun read(bytes: ByteArray) = BackupFile.read(ByteArrayInputStream(bytes))

    private fun compressed(text: String) =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()

    @Test fun everythingComesBackAsItWentIn() {
        val back = read(written())
        assertEquals(backup.savedAt, back.savedAt)
        assertEquals("0.2.31", back.appVersion)
        assertEquals(backup.history, back.history)
        assertEquals(backup.listens, back.listens)
        assertEquals(backup.genres, back.genres)
        assertEquals(backup.heard, back.heard)
        assertEquals(settings.numbers, back.settings.numbers)
        assertEquals(settings.texts, back.settings.texts)
        assertEquals(settings.switches, back.settings.switches)
        assertEquals(settings.lists, back.settings.lists)
    }

    @Test fun anEmptyBackupIsStillABackup() {
        val empty = BackupContents(1, "0.2.31", emptyList(), emptyList(), emptyList(), emptyMap(), BackupSettings())
        val back = read(written(empty))
        assertTrue(back.history.isEmpty() && back.listens.isEmpty() && back.heard.isEmpty())
        assertTrue(back.settings.numbers.isEmpty() && back.settings.lists.isEmpty())
    }

    @Test fun theSignInIsNowhereInTheFile() {
        // Nothing but the four kinds of setting has a place in the file, so a token has nowhere to go.
        val text = java.util.zip.GZIPInputStream(ByteArrayInputStream(written())).bufferedReader().readText()
        listOf("token", "client_id", "verifier", "widget_key").forEach { assertTrue(it !in text, "$it is in the backup") }
    }

    @Test fun aFileThatIsNotABackupIsTurnedAway() {
        assertEquals(BackupFile.NOT_A_BACKUP, assertFailsWith<BackupUnreadable> { read("just some text".toByteArray()) }.message)
        assertEquals(BackupFile.NOT_A_BACKUP, assertFailsWith<BackupUnreadable> { read(ByteArray(0)) }.message)
        assertEquals(BackupFile.NOT_A_BACKUP, assertFailsWith<BackupUnreadable> { read(compressed("hello\n")) }.message)
        assertEquals(BackupFile.NOT_A_BACKUP, assertFailsWith<BackupUnreadable> { read(compressed("{\"some\":\"json\"}\n")) }.message)
    }

    @Test fun aFileCutShortIsTurnedAway() {
        val whole = written()
        assertEquals(BackupFile.CUT_SHORT, assertFailsWith<BackupUnreadable> { read(whole.copyOf(whole.size / 2)) }.message)
        // Whole lines missing from the end: still readable as a file, but not complete.
        val lines = java.util.zip.GZIPInputStream(ByteArrayInputStream(whole)).bufferedReader().readLines()
        assertEquals(BackupFile.CUT_SHORT, assertFailsWith<BackupUnreadable> { read(compressed(lines.dropLast(1).joinToString("\n"))) }.message)
        assertEquals(BackupFile.CUT_SHORT, assertFailsWith<BackupUnreadable> { read(compressed((lines.take(2) + lines.drop(3)).joinToString("\n"))) }.message)
    }

    @Test fun aBackupFromANewerVersionSaysToUpdate() {
        val newer = compressed("{\"vibecheckBackup\":${BackupFile.FORMAT + 1},\"history\":0,\"listens\":0}\n{\"t\":\"end\"}\n")
        assertEquals(BackupFile.TOO_NEW, assertFailsWith<BackupUnreadable> { read(newer) }.message)
    }

    @Test fun linesFromALaterVersionAreLeftOut() {
        val lines = java.util.zip.GZIPInputStream(ByteArrayInputStream(written())).bufferedReader().readLines()
        val withExtra = lines.take(1) + "{\"t\":\"something-new\",\"x\":1}" + lines.drop(1)
        assertEquals(backup.history, read(compressed(withExtra.joinToString("\n"))).history)
    }
}
