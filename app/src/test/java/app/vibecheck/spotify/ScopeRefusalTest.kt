package app.vibecheck.spotify

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which refusals are worth another try, because Spotify sometimes says a permission is missing when it isn't. */
class ScopeRefusalTest {
    @Test fun aMissingPermissionIsRecognized() {
        assertTrue(isScopeRefusal(403, "Insufficient client scope"))
    }

    @Test fun otherRefusalsAreLeftAlone() {
        assertFalse(isScopeRefusal(403, "Player command failed: Restriction violated"))
        assertFalse(isScopeRefusal(403, null))
        assertFalse(isScopeRefusal(401, "Insufficient client scope"))
    }
}
