package de.marcely.testauto.voice

import de.marcely.testauto.voice.VoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {

    @Test
    fun encodesWhatDicioWritesAsSpoken() {
        assertEquals("geo:0,0?q=Main%20Street%201%20%26%202", VoiceCommand.destination("geo:0,0?q=Main Street 1 & 2"))
        assertEquals("geo:0,0?q=M%C3%BCnchen", VoiceCommand.destination("geo:0,0?q=München"))
    }

    @Test
    fun keepsWhatIsEncodedAlready() {
        assertEquals("google.navigation:q=Main+Street%201", VoiceCommand.destination("google.navigation:q=Main+Street%201&mode=d"))
        assertEquals("geo:52.5,13.4", VoiceCommand.destination("geo:52.5,13.4?z=10"))
    }

    @Test
    fun takesNothingThatSaysNoPlace() {
        assertNull(VoiceCommand.destination("geo:0,0"))
        assertNull(VoiceCommand.destination("google.navigation:/?free_nav=1"))
        assertNull(VoiceCommand.destination("https://example.com/?q=x"))
    }

    @Test
    fun readsGeminisNumberedMapsActions() {
        fun of(link: String) = VoiceCommand.of("android.intent.action.VIEW", link, null) { null }
        assertEquals(VoiceCommand.Control("geo.action:?act=exit_navigation", null), of("google.maps://maps.google.com/?act=9"))
        assertNull(of("google.maps://maps.google.com/?act=0"))
        assertNull(of("google.maps://maps.google.com/?q=9"))
    }

    @Test
    fun countsThePlacesOfAMapsLink() {
        val two = "ClMSURonCiUweDQ3YTg1MWJkZmJkZmU3N2I6MHg3YTNjNzgxNDk1YmNmY2FhGiYKJDB4NDdhODUxYmRmY2U2NzNmZjoweDZkMGEyOWRlYWVjZDEzZQ"
        assertEquals(2, VoiceCommand.placesIn("https://maps.google.com/?entry=sar&notts=1&q=Station&gmm=$two"))
        assertEquals(0, VoiceCommand.placesIn("https://maps.google.com/?q=Station"))
        assertEquals(0, VoiceCommand.placesIn("https://maps.google.com/?q=Station&gmm=%%%"))
    }

    @Test
    fun readsWhereAMapsLinkLeads() {
        fun of(link: String) = VoiceCommand.of("android.intent.action.VIEW", link, null) { null }
        fun to(place: String) = VoiceCommand.Navigate("google.navigation:q=$place", null)
        assertEquals(to("Main%20Street%201%20%26%202"), of("https://maps.google.com/?entry=sar&q=Main+Street%201+%26+2&notts=1"))
        assertEquals(to("M%C3%BCnchen"), of("https://maps.google.com?q=M%C3%BCnchen#top"))
        assertEquals(to("52.5%2C13.4"), of("https://maps.google.com/maps?saddr=home&daddr=52.5,13.4"))
        for (link in listOf("https://maps.google.com/", "https://maps.google.com/?q=", "https://maps.google.com/?q=%zz",
            "https://maps.google.com.evil.example/?q=x", "https://example.com/?q=x")) assertNull(link, of(link))
    }

    @Test
    fun showsSeveralPlacesToChooseFrom() {
        val two = "ClMSURonCiUweDQ3YTg1MWJkZmJkZmU3N2I6MHg3YTNjNzgxNDk1YmNmY2FhGiYKJDB4NDdhODUxYmRmY2U2NzNmZjoweDZkMGEyOWRlYWVjZDEzZQ"
        val link = "https://maps.google.com/?entry=sar&notts=1&q=Station&gmm=$two"
        assertEquals(VoiceCommand.Show(link, null), VoiceCommand.of("android.intent.action.VIEW", link, null) { null })
    }

    @Test
    fun leavesTheTalkingToTheAssistant() {
        assertEquals("geo.action:?act=exit_navigation&notts=1", VoiceCommand.quietly("geo.action:?act=exit_navigation"))
        for (link in listOf("geo.action:?act=eta", "geo.action:?act=time_to_next_turn", "geo.action:?act=mute&notts=0", "geo.action:")) {
            assertEquals(link, VoiceCommand.quietly(link))
        }
    }

    @Test
    fun readsPlayRequests() {
        val command = VoiceCommand.of("android.media.action.MEDIA_PLAY_FROM_SEARCH", null, "com.spotify.music") {
            mapOf("query" to " some song ", "android.intent.extra.artist" to "someone", "other" to "x")[it]
        }
        assertEquals(
            VoiceCommand.Play("some song", mapOf("android.intent.extra.artist" to "someone"), "com.spotify.music"),
            command,
        )
        assertNull(VoiceCommand.of("android.intent.action.MAIN", null, "com.spotify.music") { null })
    }

    @Test fun navigationActionIsAControlNotADestination() {
        val link = "geo.action:?act=exit_navigation"
        assertEquals(
            VoiceCommand.Control(link, "com.google.android.apps.maps"),
            VoiceCommand.of("android.intent.action.VIEW", link, "com.google.android.apps.maps") { null },
        )
    }
}
