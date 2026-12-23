package app.vibecheck.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The places a kept song went, as saved with it in History. */
class KeptPlacesTest {
    private val item = HistoryItem(
        time = 1, trackUri = "spotify:track:a", trackName = "A", artists = "B", imageUrl = null,
        sourceId = "src", sourceName = "Source", kept = true, keepersName = "Keepers", removed = false,
        position = null, keepersId = "keep", keepAdded = true,
    )

    @Test fun anItemFromAnOlderVersionHasOnePlace() {
        assertEquals(listOf(KeptPlace("keep", "Keepers", true)), item.keptPlaces)
        assertEquals(listOf(KeptPlace(null, "Keepers", null)), item.copy(keepersId = null, keepAdded = null).keptPlaces)
        assertEquals(emptyList(), item.copy(keepersName = null).keptPlaces)
    }

    @Test fun everyPlaceComesBackAsItWentIn() {
        val places = listOf(
            KeptPlace("keep", "Keepers", false),
            KeptPlace("gym", "Gym “loud” & \"fast\"", true),
            KeptPlace("liked-songs", "Liked Songs", null),
        )
        assertEquals(places, item.withKeptPlaces(places).keptPlaces)
    }

    @Test fun goingBackToOnePlaceOrNoneLeavesNothingBehind() {
        val two = item.withKeptPlaces(listOf(KeptPlace("a", "A", true), KeptPlace("b", "B", true)))
        assertNull(two.withKeptPlaces(listOf(KeptPlace("b", "B", true))).alsoKeptIn)
        assertEquals(emptyList(), two.withKeptPlaces(emptyList()).keptPlaces)
    }

    @Test fun namesReadLikeASentence() {
        assertEquals("", emptyList<String>().inWords())
        assertEquals("A", listOf("A").inWords())
        assertEquals("A and B", listOf("A", "B").inWords())
        assertEquals("A, B and C", listOf("A", "B", "C").inWords())
    }
}
