package de.marcely.testauto.media.quickbuttons

import de.marcely.testauto.media.quickbuttons.QuickButtons.Offered
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickButtonsTest {
    private fun offers(vararg ids: String) = ids.map { Offered(it, it, 0, null) }

    /** The ids as they'd be on screen. */
    private fun shown(arranged: QuickButtons.Arrangement, offers: List<Offered>) = arranged.offered.map { offers[it].id }

    /** The user's order after dragging the button at [from] to [to]. */
    private fun dragged(saved: List<QuickButtons.Button>, offers: List<Offered>, from: Int, to: Int): List<QuickButtons.Button> {
        val arranged = QuickButtons.arrange(saved, offers)
        return QuickButtons.move(arranged.buttons, arranged.places[from], arranged.places[to])
    }

    @Test
    fun appOrderWithoutSavedOrder() {
        val offers = offers("shuffle", "like", "repeat")
        val arranged = QuickButtons.arrange(emptyList(), offers)
        assertEquals(listOf("shuffle", "like", "repeat"), shown(arranged, offers))
        assertTrue(QuickButtons.isAppOrder(arranged.buttons))
    }

    @Test
    fun draggedOrderStays() {
        val offers = offers("shuffle", "like", "repeat")
        val saved = dragged(emptyList(), offers, 0, 2)
        assertFalse(QuickButtons.isAppOrder(saved))
        assertEquals(listOf("like", "repeat", "shuffle"), shown(QuickButtons.arrange(saved, offers), offers))
    }

    @Test
    fun draggingBackIsTheAppOrder() {
        val offers = offers("shuffle", "like", "repeat")
        val back = dragged(dragged(emptyList(), offers, 0, 2), offers, 2, 0)
        assertTrue(QuickButtons.isAppOrder(back))
    }

    @Test
    fun toggledButtonKeepsItsPlace() {
        val saved = dragged(emptyList(), offers("shuffle_off", "like", "repeat"), 0, 2)
        val on = offers("shuffle_on", "like", "repeat")
        val arranged = QuickButtons.arrange(saved, on)
        assertEquals(listOf("like", "repeat", "shuffle_on"), shown(arranged, on))
        assertEquals(3, arranged.buttons.size)
        val off = offers("shuffle_off", "like", "repeat")
        assertEquals(listOf("like", "repeat", "shuffle_off"), shown(QuickButtons.arrange(arranged.buttons, off), off))
    }

    @Test
    fun newButtonFollowsItsNeighbour() {
        val saved = dragged(emptyList(), offers("a", "b", "c"), 2, 0)
        val more = offers("a", "b", "c", "d")
        assertEquals(listOf("c", "d", "a", "b"), shown(QuickButtons.arrange(saved, more), more))
    }

    @Test
    fun missingButtonReturnsToItsPlace() {
        val all = offers("a", "b", "c")
        val saved = dragged(emptyList(), all, 2, 0)
        val fewer = offers("a", "b")
        val without = QuickButtons.arrange(saved, fewer)
        assertEquals(listOf("a", "b"), shown(without, fewer))
        assertEquals(listOf("c", "a", "b"), shown(QuickButtons.arrange(without.buttons, all), all))
    }

    @Test
    fun arrangingAgainChangesNothing() {
        val offers = offers("x", "b", "y", "d")
        val once = QuickButtons.arrange(dragged(emptyList(), offers("a", "b", "c"), 0, 1), offers)
        assertEquals(once.buttons, QuickButtons.arrange(once.buttons, offers).buttons)
    }

    @Test
    fun sameActionOfferedTwiceKeepsBothPlaces() {
        val arranged = QuickButtons.arrange(emptyList(), offers("a", "a", "b"))
        assertEquals(3, arranged.buttons.size)
        assertEquals(listOf(0, 1, 2), arranged.places.sorted())
    }

    @Test
    fun twoActionsOfOneButtonBecomeTwoButtons() {
        val first = QuickButtons.arrange(emptyList(), offers("on", "like"))
        // "off" is taken for "on" toggled, until both show up together.
        val second = QuickButtons.arrange(first.buttons, offers("off", "like"))
        val both = offers("off", "like", "on")
        val arranged = QuickButtons.arrange(second.buttons, both)
        assertEquals(3, arranged.buttons.size)
        assertEquals(3, shown(arranged, both).toSet().size)
    }
}
