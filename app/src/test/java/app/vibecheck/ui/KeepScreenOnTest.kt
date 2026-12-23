package app.vibecheck.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The screen may only stay on when the setting asks for it, and never while nothing plays. */
class KeepScreenOnTest {
    @Test fun offNeverKeepsItOn() {
        assertFalse(KeepScreenOn.OFF.applies(playing = true, pluggedIn = true))
    }

    @Test fun whileChargingNeedsTheCharger() {
        assertTrue(KeepScreenOn.CHARGING.applies(playing = true, pluggedIn = true))
        assertFalse(KeepScreenOn.CHARGING.applies(playing = true, pluggedIn = false))
    }

    @Test fun alwaysWorksOnBattery() {
        assertTrue(KeepScreenOn.ALWAYS.applies(playing = true, pluggedIn = false))
    }

    @Test fun pausingLetsItTurnOff() {
        KeepScreenOn.entries.forEach { assertFalse(it.applies(playing = false, pluggedIn = true)) }
    }

    @Test fun startsOff() {
        assertEquals(KeepScreenOn.OFF, KeepScreenOn.fromName(null))
        assertEquals(KeepScreenOn.OFF, KeepScreenOn.fromName("SOMETHING_ELSE"))
    }
}
