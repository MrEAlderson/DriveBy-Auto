package de.marcely.testauto.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {

    @Test
    fun recognisesRequests() {
        assertTrue(Navigation.isRequest(Navigation.ACTION_NAVIGATE, "geo:1,2"))
        assertTrue(Navigation.isRequest("android.intent.action.VIEW", "google.navigation:q=1,2"))
        assertFalse(Navigation.isRequest("android.intent.action.DIAL", "tel:123"))
        assertFalse(Navigation.isRequest("android.intent.action.VIEW", "https://example.org"))
    }

    @Test
    fun mapsGetsThePoint() {
        assertEquals("google.navigation:q=52.5,13.4", Navigation.forMaps("geo:52.5,13.4"))
        assertEquals("google.navigation:q=52.5,13.4", Navigation.forMaps("geo:52.5,13.4?z=15"))
        assertEquals("google.navigation:q=52.5,-13.4", Navigation.forMaps("geo:0,0?q=52.5,-13.4(Station)"))
        assertEquals("google.navigation:q=52.5%2C13.4", Navigation.forMaps("geo:0,0?q=52.5%2C13.4%28Station%29"))
    }

    @Test
    fun mapsGetsAnAddress() {
        assertEquals("google.navigation:q=Main%20Street%20(North)%201",
            Navigation.forMaps("geo:0,0?q=Main%20Street%20(North)%201"))
    }

    @Test
    fun mapsKeepsWhatItAlreadyUnderstands() {
        assertEquals("google.navigation:q=1,2", Navigation.forMaps("google.navigation:q=1,2"))
        assertEquals("geo:0,0", Navigation.forMaps("geo:0,0"))
    }

    @Test
    fun carAppsGetAGeoAddress() {
        assertEquals("geo:52.5,13.4", Navigation.forCarApp("geo:52.5,13.4"))
        assertEquals("geo:0,0?q=1,2", Navigation.forCarApp("google.navigation:q=1,2&mode=d"))
    }
}
