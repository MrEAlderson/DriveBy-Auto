package de.marcely.testauto.carapp.map

import android.graphics.Path

/**
 * One tile's shapes, sorted by how they are drawn, in coordinates from 0 to [EXTENT]. The map is
 * a plain one, as Android Auto's behind a list: land, built-up and green areas, water, streets
 * and the names of places. The layers and kinds are those of the Shortbread schema.
 */
class MapTile private constructor(
    val areas: Map<Area, Path>,
    val streams: Path,
    val roads: Map<Road, Path>,
    val buildings: Path,
    val names: List<Name>,
) {
    /** In the order they are drawn. */
    enum class Area { BUILT_UP, GREEN, WATER }

    /** In the order they are drawn: the larger over the smaller. [widthDp] at the tiles' closest zoom. */
    enum class Road(val widthDp: Float) { SERVICE(0.8f), STREET(1.6f), LINK(2.6f), MAIN(3.4f), MOTORWAY(4.2f) }

    /** [rank]: the lower, the more important. [town]s are written large, parts of them small. */
    class Name(val text: String, val x: Float, val y: Float, val rank: Int, val town: Boolean)

    companion object {
        const val EXTENT = 4096f

        private val LAYERS = setOf("ocean", "water_polygons", "water_lines", "land", "buildings", "streets", "place_labels")

        private val BUILT_UP = setOf("residential", "industrial", "commercial", "retail", "garages", "farmyard",
            "brownfield", "construction", "railway")
        private val GREEN = setOf("forest", "wood", "scrub", "park", "grass", "meadow", "recreation_ground", "cemetery",
            "orchard", "vineyard", "allotments", "village_green", "garden", "golf_course", "heath", "playground")

        fun read(bytes: ByteArray): MapTile {
            val layers = VectorTile.decode(bytes, LAYERS)
            val areas = Area.entries.associateWith { Path() }
            val roads = Road.entries.associateWith { Path() }
            val streams = Path()
            val buildings = Path()
            val names = ArrayList<Name>()

            fun add(name: String, into: (VectorTile.Feature) -> Path?) {
                val layer = layers[name] ?: return
                val scale = EXTENT / layer.extent
                for (feature in layer.features) {
                    val path = into(feature) ?: continue
                    for (part in feature.parts) {
                        path.moveTo(part[0] * scale, part[1] * scale)
                        for (i in 2 until part.size step 2) path.lineTo(part[i] * scale, part[i + 1] * scale)
                        if (feature.type == VectorTile.POLYGON) path.close()
                    }
                }
            }
            add("land") { feature ->
                when (feature.tags["kind"]) {
                    in BUILT_UP -> areas[Area.BUILT_UP]
                    in GREEN -> areas[Area.GREEN]
                    else -> null
                }
            }
            add("ocean") { areas[Area.WATER] }
            add("water_polygons") { areas[Area.WATER] }
            add("water_lines") { if (it.tags["kind"] == "ditch") null else streams }
            add("buildings") { buildings }
            add("streets") { feature ->
                if (feature.type != VectorTile.LINE) null else road(feature.tags["kind"] as? String)?.let(roads::get)
            }
            layers["place_labels"]?.let { layer ->
                val scale = EXTENT / layer.extent
                for (feature in layer.features) {
                    val text = feature.tags["name"] as? String ?: continue
                    val rank = rank(feature.tags["kind"] as? String) ?: continue
                    val at = feature.parts.firstOrNull() ?: continue
                    // A neighbour's names reach into the tile's rim: each is read where it lies.
                    if (at[0] < 0 || at[1] < 0 || at[0] >= layer.extent || at[1] >= layer.extent) continue
                    names += Name(text, at[0] * scale, at[1] * scale, rank, town = rank <= 2)
                }
            }
            return MapTile(areas, streams, roads, buildings, names)
        }

        /** Paths, tracks and railways are left out: behind a list they only add noise. */
        private fun road(kind: String?): Road? = when (kind) {
            "motorway" -> Road.MOTORWAY
            "trunk", "primary" -> Road.MAIN
            "secondary", "tertiary" -> Road.LINK
            "unclassified", "residential", "living_street", "pedestrian", "busway" -> Road.STREET
            "service" -> Road.SERVICE
            else -> null
        }

        private fun rank(kind: String?): Int? = when (kind) {
            "capital", "state_capital", "city" -> 0
            "town" -> 1
            "village" -> 2
            "suburb" -> 3
            "hamlet", "quarter", "neighbourhood" -> 4
            else -> null
        }
    }
}
