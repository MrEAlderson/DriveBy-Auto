package de.marcely.testauto.carapp.map

import de.marcely.testauto.carapp.map.MapCamera
import de.marcely.testauto.carapp.map.WorldPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class MapCameraTest {

    @Test
    fun projectsOntoTheTiles() {
        val middle = WorldPoint.of(0.0, 0.0)
        assertEquals(0.5, middle.x, 1e-9)
        assertEquals(0.5, middle.y, 1e-9)
        // OpenStreetMap's tile for central London at level 10 is 511/340.
        val london = WorldPoint.of(51.5074, -0.1278)
        assertEquals(511, (london.x * 1024).toInt())
        assertEquals(340, (london.y * 1024).toInt())
        assertEquals(51.5074, london.latitude, 1e-6)
        assertEquals(-0.1278, london.longitude, 1e-6)
    }

    @Test
    fun fitsEveryPlaceIntoTheUncoveredPart() {
        val places = listOf(WorldPoint.of(52.92, 9.01), WorldPoint.of(52.87, 9.07), WorldPoint.of(52.90, 9.10))
        val camera = MapCamera.fit(places, 1920, 1080, left = 1000f, top = 200f, right = 1820f, bottom = 1000f, world = 420.0)!!
        val size = 420.0 * 2.0.pow(camera.zoom)
        for (place in places) {
            val x = 960 + (place.x - camera.center.x) * size
            val y = 540 + (place.y - camera.center.y) * size
            assertTrue("x $x", x in 999.9..1820.1)
            assertTrue("y $y", y in 199.9..1000.1)
        }
    }

    @Test
    fun showsASinglePlaceInTheUncoveredPartsMiddle() {
        val place = WorldPoint.of(52.92, 9.01)
        val camera = MapCamera.fit(listOf(place), 1000, 600, left = 400f, top = 0f, right = 1000f, bottom = 600f, world = 256.0)!!
        val size = 256.0 * 2.0.pow(camera.zoom)
        assertEquals(700.0, 500 + (place.x - camera.center.x) * size, 1e-6)
        assertEquals(15.0, camera.zoom, 1e-9)
    }

    @Test
    fun zoomsOutWithPlacesGlidingStraight() {
        val from = MapCamera(WorldPoint(0.50, 0.30), 15.0)
        val to = MapCamera(WorldPoint(0.52, 0.31), 9.0)
        assertEquals(from, from.toward(to, 0.0))
        assertEquals(to.zoom, from.toward(to, 1.0).zoom, 1e-9)
        assertEquals(to.center.x, from.toward(to, 1.0).center.x, 1e-9)
        // Where a place appears on the way lies on the line from where it was to where it ends up.
        val place = WorldPoint(0.505, 0.302)
        fun seen(camera: MapCamera) = (place.x - camera.center.x) * 2.0.pow(camera.zoom) to
            (place.y - camera.center.y) * 2.0.pow(camera.zoom)
        val start = seen(from)
        val end = seen(to)
        for (t in listOf(0.2, 0.5, 0.8)) {
            val now = seen(from.toward(to, t))
            val cross = (end.first - start.first) * (now.second - start.second) -
                (end.second - start.second) * (now.first - start.first)
            assertEquals(0.0, cross, 1e-6 * 2.0.pow(30.0))
        }
    }

    @Test
    fun needsPlacesAndRoom() {
        assertNull(MapCamera.fit(emptyList(), 100, 100, 0f, 0f, 100f, 100f, 256.0))
        assertNull(MapCamera.fit(listOf(WorldPoint(0.5, 0.5)), 100, 100, 80f, 0f, 40f, 100f, 256.0))
    }
}
