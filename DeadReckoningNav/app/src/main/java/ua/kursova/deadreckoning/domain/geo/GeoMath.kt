package ua.kursova.deadreckoning.domain.geo

import kotlin.math.*

data class LatLon(val lat: Double, val lon: Double)
data class Xy(val x: Double, val y: Double)

object GeoMath {
    private const val R = 6_371_000.0

    fun distance(a: LatLon, b: LatLon): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dp = p2 - p1
        val dl = Math.toRadians(b.lon - a.lon)
        val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(h)))
    }

    fun normalize(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

    /** Знаковий кут від from до to, у межах (-180; 180]. */
    fun angleDiff(from: Double, to: Double): Double {
        var d = normalize(to - from)
        if (d > 180.0) d -= 360.0
        return d
    }
}

/** Локальна плоска проєкція (x — схід, y — північ, метри). Для відстаней до десятків км похибка < 1 %. */
class LocalProjection(val origin: LatLon) {
    private val kLat = Math.PI / 180.0 * 6_371_000.0
    private val kLon = kLat * cos(Math.toRadians(origin.lat))

    fun toXy(p: LatLon) = Xy((p.lon - origin.lon) * kLon, (p.lat - origin.lat) * kLat)
    fun toLatLon(x: Double, y: Double) = LatLon(origin.lat + y / kLat, origin.lon + x / kLon)
    fun toLatLon(p: Xy) = toLatLon(p.x, p.y)
}
