package ua.kursova.deadreckoning.data

import com.google.gson.JsonParser
import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.road.OsmData
import ua.kursova.deadreckoning.domain.road.OsmWay

object OverpassParser {
    private const val CLASSES = "motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|" +
        "motorway_link|trunk_link|primary_link|secondary_link|tertiary_link"

    /** Дороги всередині прямокутника (для комірок кешу). */
    fun queryBox(south: Double, west: Double, north: Double, east: Double): String =
        "[out:json][timeout:60];way[\"highway\"~\"^($CLASSES)$\"]" +
            "(${"%.5f,%.5f,%.5f,%.5f".format(java.util.Locale.US, south, west, north, east)});(._;>;);out body qt;"

    fun query(center: LatLon, radiusM: Int): String =
        "[out:json][timeout:25];" +
            "way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|" +
            "motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$\"]" +
            "(around:$radiusM,${"%.5f".format(java.util.Locale.US, center.lat)},${"%.5f".format(java.util.Locale.US, center.lon)});" +
            "(._;>;);out body qt;"

    fun parse(json: String): OsmData {
        val root = JsonParser.parseString(json).asJsonObject
        val els = root.getAsJsonArray("elements")
        // сервер перевантажений: відповідь 200, але з помилкою в remark і без даних
        check(!(root.has("remark") && (els == null || els.size() == 0))) { "Overpass: ${root.get("remark").asString.take(80)}" }
        val nodes = HashMap<Long, LatLon>()
        val ways = ArrayList<OsmWay>()
        for (el in root.getAsJsonArray("elements")) {
            val o = el.asJsonObject
            when (o.get("type").asString) {
                "node" -> nodes[o.get("id").asLong] = LatLon(o.get("lat").asDouble, o.get("lon").asDouble)
                "way" -> {
                    val tags = o.getAsJsonObject("tags") ?: continue
                    val hw = tags.get("highway")?.asString ?: continue
                    val ids = o.getAsJsonArray("nodes").map { it.asLong }
                    val ow = tags.get("oneway")?.asString
                    val oneway = when {
                        ow == "yes" || ow == "true" || ow == "1" -> 1
                        ow == "-1" || ow == "reverse" -> -1
                        ow == "no" -> 0
                        tags.get("junction")?.asString == "roundabout" -> 1
                        hw == "motorway" || hw == "motorway_link" -> 1
                        else -> 0
                    }
                    ways.add(OsmWay(o.get("id").asLong, ids, tags.get("name")?.asString, hw, oneway))
                }
            }
        }
        return OsmData(nodes, ways)
    }
}
