package de.marcely.testauto.carapp.map

/**
 * Reads a Mapbox Vector Tile (github.com/mapbox/vector-tile-spec), a protocol buffer: as much of
 * it as drawing the map takes.
 */
object VectorTile {

    const val POINT = 1
    const val LINE = 2
    const val POLYGON = 3

    /** [parts]: lines, rings or points, each as x, y, x, y… in the layer's extent. */
    class Feature(val type: Int, val tags: Map<String, Any>, val parts: List<FloatArray>)

    class Layer(val extent: Int, val features: List<Feature>)

    /** The layers named in [wanted] that [bytes] holds. */
    fun decode(bytes: ByteArray, wanted: Set<String>): Map<String, Layer> {
        val layers = HashMap<String, Layer>()
        val tile = Reader(bytes, 0, bytes.size)
        while (tile.more()) {
            val key = tile.varint().toInt()
            if (key ushr 3 == 3 && key and 7 == 2) readLayer(tile.message(), wanted)?.let { layers[it.first] = it.second }
            else tile.skip(key and 7)
        }
        return layers
    }

    private fun readLayer(layer: Reader, wanted: Set<String>): Pair<String, Layer>? {
        var name = ""
        var extent = 4096
        val keys = ArrayList<String>()
        val values = ArrayList<Any>()
        // The features come before the names and values their tags point to.
        val features = ArrayList<Reader>()
        while (layer.more()) {
            val key = layer.varint().toInt()
            when (key ushr 3) {
                1 -> name = layer.message().string()
                2 -> features += layer.message()
                3 -> keys += layer.message().string()
                4 -> values += readValue(layer.message())
                5 -> extent = layer.varint().toInt()
                else -> layer.skip(key and 7)
            }
        }
        if (name !in wanted) return null
        return name to Layer(extent, features.map { readFeature(it, keys, values) })
    }

    private fun readValue(value: Reader): Any {
        var result: Any = ""
        while (value.more()) {
            val key = value.varint().toInt()
            result = when (key ushr 3) {
                1 -> value.message().string()
                2 -> Float.fromBits(value.fixed(4).toInt())
                3 -> Double.fromBits(value.fixed(8))
                4, 5 -> value.varint()
                6 -> zigzag(value.varint())
                7 -> value.varint() != 0L
                else -> { value.skip(key and 7); result }
            }
        }
        return result
    }

    private fun readFeature(feature: Reader, keys: List<String>, values: List<Any>): Feature {
        var type = 0
        val tags = HashMap<String, Any>()
        var parts: List<FloatArray> = emptyList()
        while (feature.more()) {
            val key = feature.varint().toInt()
            when (key ushr 3) {
                2 -> {
                    val packed = feature.message()
                    while (packed.more()) {
                        val k = packed.varint().toInt()
                        val v = packed.varint().toInt()
                        if (k in keys.indices && v in values.indices) tags[keys[k]] = values[v]
                    }
                }
                3 -> type = feature.varint().toInt()
                4 -> parts = readGeometry(feature.message())
                else -> feature.skip(key and 7)
            }
        }
        return Feature(type, tags, parts)
    }

    /** Commands (move, line, close) with how often each repeats; points relative to the last. */
    private fun readGeometry(geometry: Reader): List<FloatArray> {
        val parts = ArrayList<FloatArray>()
        var part = ArrayList<Float>()
        var x = 0L
        var y = 0L
        fun finish() {
            if (part.isNotEmpty()) parts += part.toFloatArray()
            part = ArrayList()
        }
        while (geometry.more()) {
            val command = geometry.varint().toInt()
            val id = command and 7
            if (id == 7) {
                // Closed: back to where the ring began.
                if (part.size >= 2) { part += part[0]; part += part[1] }
                continue
            }
            repeat(command ushr 3) {
                x += zigzag(geometry.varint())
                y += zigzag(geometry.varint())
                if (id == 1) finish()
                part += x.toFloat()
                part += y.toFloat()
            }
        }
        finish()
        return parts
    }

    private fun zigzag(n: Long) = (n ushr 1) xor -(n and 1)

    private class Reader(private val bytes: ByteArray, private var at: Int, private val end: Int) {
        fun more() = at < end

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val next = bytes[at++].toInt()
                result = result or ((next and 0x7f).toLong() shl shift)
                if (next and 0x80 == 0) return result
                shift += 7
            }
        }

        fun fixed(length: Int): Long {
            var result = 0L
            for (i in 0 until length) result = result or ((bytes[at++].toLong() and 0xff) shl (8 * i))
            return result
        }

        /** The length-delimited field that starts here. */
        fun message(): Reader {
            val length = varint().toInt()
            require(length >= 0 && at + length <= end) { "cut off" }
            return Reader(bytes, at, at + length).also { at += length }
        }

        fun string() = String(bytes, at, end - at, Charsets.UTF_8)

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> at += 8
                2 -> message()
                5 -> at += 4
                else -> throw IllegalArgumentException("wire type $wire")
            }
        }
    }
}
