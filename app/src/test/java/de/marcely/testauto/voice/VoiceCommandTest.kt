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
