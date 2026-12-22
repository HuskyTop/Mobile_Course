package ua.kursova.deadreckoning.data

import com.google.gson.JsonParser
import ua.kursova.deadreckoning.domain.geo.LatLon

data class Place(val title: String, val subtitle: String, val pos: LatLon)

object GeocoderParser {
    fun parse(json: String): List<Place> {
        val out = ArrayList<Place>()
        for (el in JsonParser.parseString(json).asJsonArray) {
            val o = el.asJsonObject
            val lat = o.get("lat")?.asString?.toDoubleOrNull() ?: continue
            val lon = o.get("lon")?.asString?.toDoubleOrNull() ?: continue
            val parts = (o.get("display_name")?.asString ?: "").split(", ")
            val addr = o.getAsJsonObject("address")
            val road = addr?.get("road")?.asString
            val house = addr?.get("house_number")?.asString
            val name = o.get("name")?.asString?.takeIf { it.isNotBlank() }
            val title = name ?: if (road != null) (if (house != null) "$road, $house" else road) else parts.firstOrNull().orEmpty()
            val sub = parts.drop(1).take(3).joinToString(", ")
            out.add(Place(title.ifBlank { "Місце" }, sub, LatLon(lat, lon)))
        }
        return out
    }
}
