package de.marcely.testauto.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AppCopiesTest {
    private val music = "com.google.android.apps.youtube.music"
    private val youtube = "com.google.android.youtube"

    @Test
    fun prefersMorpheThenOtherCopiesThenTheOriginal() {
        val morphe = "app.morphe.android.apps.youtube.music"
        val revanced = "app.revanced.android.apps.youtube.music"
        assertEquals(morphe, AppCopies.preferred(music, listOf(music, revanced, morphe)))
        assertEquals(revanced, AppCopies.preferred(music, listOf(music, revanced)))
        assertEquals("$music.morphe", AppCopies.preferred(music, listOf(music, "$music.morphe")))
        assertEquals(music, AppCopies.preferred(music, listOf(music, "com.spotify.music")))
    }

    @Test
    fun takesNoOtherAppForACopy() {
        assertFalse(AppCopies.isCopy("com.google.android.youtube.tv", youtube))
        assertFalse(AppCopies.isCopy(music, youtube))
        assertFalse(AppCopies.isCopy("app.morphe.android.apps.youtube.music", youtube))
        assertFalse(AppCopies.isCopy("com.spotify.music.morphe", "com.spotify.music"))
    }
}
