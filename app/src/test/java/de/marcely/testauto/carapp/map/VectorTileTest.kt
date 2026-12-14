package de.marcely.testauto.carapp.map

import de.marcely.testauto.carapp.map.VectorTile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class VectorTileTest {

    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var rest = value
        while (rest >= 0x80) {
            out.write((rest and 0x7f).toInt() or 0x80)
            rest = rest ushr 7
        }
        out.write(rest.toInt())
        return out.toByteArray()
    }

    private fun number(field: Int, value: Long) = varint((field shl 3).toLong()) + varint(value)
    private fun bytes(field: Int, value: ByteArray) = varint((field shl 3 or 2).toLong()) + varint(value.size.toLong()) + value
    private fun text(field: Int, value: String) = bytes(field, value.toByteArray())
    private fun packed(field: Int, vararg values: Long) =
        bytes(field, values.fold(ByteArray(0)) { all, v -> all + varint(v) })

    private fun zigzag(n: Int) = ((n shl 1) xor (n shr 31)).toLong()
    private fun command(id: Int, count: Int) = (count shl 3 or id).toLong()

    @Test
    fun readsShapesAndTheirTags() {
        // A triangle, closed, followed by a second ring that moves on from where it ended.
        val geometry = longArrayOf(
            command(1, 1), zigzag(2), zigzag(2),
            command(2, 2), zigzag(8), zigzag(0), zigzag(0), zigzag(8),
            command(7, 1),
            command(1, 1), zigzag(-10), zigzag(-10),
            command(2, 1), zigzag(5), zigzag(0),
        )
        val feature = packed(2, 0, 0, 1, 1) + number(3, 3) + packed(4, *geometry)
        val layer = text(1, "land") + bytes(2, feature) + text(3, "kind") + text(3, "population") +
            bytes(4, text(1, "forest")) + bytes(4, number(4, 1200)) + number(5, 512) + number(15, 2)
        val tile = bytes(3, text(1, "pois") + number(15, 2)) + bytes(3, layer)

        val layers = VectorTile.decode(tile, setOf("land"))

        assertEquals(setOf("land"), layers.keys)
        val land = layers.getValue("land")
        assertEquals(512, land.extent)
        val read = land.features.single()
        assertEquals(VectorTile.POLYGON, read.type)
        assertEquals("forest", read.tags["kind"])
        assertEquals(1200L, read.tags["population"])
        assertEquals(2, read.parts.size)
        assertArrayEquals(floatArrayOf(2f, 2f, 10f, 2f, 10f, 10f, 2f, 2f), read.parts[0], 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 5f, 0f), read.parts[1], 0f)
    }

    @Test
    fun anEmptyTileHasNoLayers() {
        assertTrue(VectorTile.decode(ByteArray(0), setOf("land")).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesACutOffTile() {
        val whole = bytes(3, text(1, "land") + number(15, 2))
        VectorTile.decode(whole.copyOf(whole.size - 3), setOf("land"))
    }
}
