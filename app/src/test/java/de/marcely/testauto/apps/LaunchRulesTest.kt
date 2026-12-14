package de.marcely.testauto.apps

import de.marcely.testauto.apps.LaunchRules.CarAppStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import de.marcely.testauto.session.Navigation

class LaunchRulesTest {
    private val app = "com.example.car"
    private val other = "com.example.other"
    private val view = "android.intent.action.VIEW"
    private val dial = "android.intent.action.DIAL"
    private val call = "android.intent.action.CALL"

    private fun start(action: String? = null, data: String? = null, component: String? = null, pkg: String? = null) =
        LaunchRules.carAppStart(action, data, component, pkg, app)

    @Test
    fun navigationNeedsADestination() {
        assertEquals(CarAppStart.NAVIGATE, start(Navigation.ACTION_NAVIGATE, "geo:1,2"))
        assertEquals(CarAppStart.NAVIGATE, start(view, "google.navigation:q=home"))
        assertEquals(CarAppStart.NAVIGATE, start(Navigation.ACTION_NAVIGATE))
        assertEquals(CarAppStart.REFUSED, start(Navigation.ACTION_NAVIGATE, "content://sms/inbox"))
    }

    @Test
    fun dialingTakesOnlyPhoneNumbers() {
        assertEquals(CarAppStart.DIAL, start(dial, "tel:12345"))
        assertEquals(CarAppStart.DIAL, start(call, "TEL:12345"))
        assertEquals(CarAppStart.DIAL, start(dial))
        assertEquals(CarAppStart.REFUSED, start(call, "content://contacts/1"))
    }

    @Test
    fun ownScreensAreAllowed() {
        assertEquals(CarAppStart.OWN_APP, start(component = app))
        assertEquals(CarAppStart.OWN_APP, start(view, pkg = app))
    }

    @Test
    fun everythingElseIsRefused() {
        assertEquals(CarAppStart.REFUSED, start(component = other))
        assertEquals(CarAppStart.REFUSED, start(component = "de.marcely.testauto"))
        assertEquals(CarAppStart.REFUSED, start(view, "https://example.com"))
        assertEquals(CarAppStart.REFUSED, start("android.settings.SETTINGS"))
        // The component decides, not the package named besides.
        assertEquals(CarAppStart.REFUSED, start(component = other, pkg = app))
    }

    @Test
    fun rootStaysWithinThePendingIntentsMaker() {
        assertTrue(LaunchRules.rootMayStart(app, null, false, app))
        assertTrue(LaunchRules.rootMayStart(null, app, false, app))
        assertFalse(LaunchRules.rootMayStart(other, null, false, app))
        assertFalse(LaunchRules.rootMayStart(other, app, false, app))
        assertFalse(LaunchRules.rootMayStart(null, null, false, app))
        assertFalse(LaunchRules.rootMayStart(app, null, true, app))
        assertFalse(LaunchRules.rootMayStart(null, null, false, null))
    }
}
