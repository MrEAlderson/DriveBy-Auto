package de.marcely.testauto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import de.marcely.testauto.ui.ArtLoader

/**
 * [ArtLoader.isStandIn]: what apps send while they have no cover yet, and covers that must not be
 * taken for it. The pictures of real stand-ins are in `androidTest/assets/standins`; the others
 * are drawn here.
 */
@RunWith(AndroidJUnit4::class)
class StandInTest {

    // ---------------------------------------------------------------- stand-ins

    @Test
    fun spotifyDisc() = assertStandIn(asset("standins/spotify_disc.png"))

    /** The same disc as the player may get it, scaled to the size of a cover. */
    @Test
    fun spotifyDiscScaled() =
        assertStandIn(Bitmap.createScaledBitmap(asset("standins/spotify_disc.png"), 300, 300, true))

    @Test
    fun noteOnDarkTile() = assertStandIn(picture(Color.rgb(40, 40, 40)) { sign(Color.rgb(127, 127, 127), 0.15f) })

    // ---------------------------------------------------------------- covers

    @Test
    fun colouredCover() = assertCover(picture(Color.rgb(30, 60, 200)) { sign(Color.rgb(250, 80, 150), 0.15f) })

    @Test
    fun colouredSignOnNothing() = assertCover(picture(Color.TRANSPARENT) { sign(Color.RED, 0.3f) })

    @Test
    fun plainBlackCover() = assertCover(picture(Color.BLACK) {})

    @Test
    fun lightGreyCover() = assertCover(picture(Color.rgb(220, 220, 220)) { sign(Color.BLACK, 0.15f) })

    /** A black-and-white photo: grey all over, up to the edges. */
    @Test
    fun blackAndWhiteCover() = assertCover(picture(Color.BLACK) {
        val shades = LinearGradient(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), Color.BLACK, Color.WHITE, Shader.TileMode.CLAMP)
        drawPaint(Paint().apply { shader = shades })
    })

    // ----------------------------------------------------------------

    private fun assertStandIn(bitmap: Bitmap) = assertTrue("taken for a cover", ArtLoader.isStandIn(bitmap))

    private fun assertCover(bitmap: Bitmap) = assertFalse("taken for a stand-in", ArtLoader.isStandIn(bitmap))

    /** A picture out of the test's own assets. */
    private fun asset(name: String): Bitmap {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val bitmap = assets.open(name).use { BitmapFactory.decodeStream(it) }
        assertNotNull("can't decode $name", bitmap)
        return bitmap!!
    }

    private fun picture(ground: Int, draw: Canvas.() -> Unit): Bitmap =
        Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(ground)
                draw()
            }
        }

    /** A round sign in the middle, [radius] as a share of the picture's width. */
    private fun Canvas.sign(colour: Int, radius: Float) =
        drawCircle(SIZE / 2f, SIZE / 2f, SIZE * radius, Paint().apply { color = colour })

    private companion object {
        const val SIZE = 300
    }
}
