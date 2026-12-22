package de.marcely.testauto.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapsToHoldTest {
    @Test fun theOneOnShow() {
        assertEquals("maps", mapsToHold(wanted = true, shown = "maps", bound = null, guiding = false))
        assertEquals("other", mapsToHold(wanted = true, shown = "other", bound = "maps", guiding = true))
    }

    @Test fun offTheScreenOnlyWhileGuiding() {
        assertEquals("maps", mapsToHold(wanted = true, shown = null, bound = "maps", guiding = true))
        assertNull(mapsToHold(wanted = true, shown = null, bound = "maps", guiding = false))
    }

    @Test fun noneWithoutAnybodyToTell() {
        assertNull(mapsToHold(wanted = false, shown = "maps", bound = "maps", guiding = true))
    }
}
