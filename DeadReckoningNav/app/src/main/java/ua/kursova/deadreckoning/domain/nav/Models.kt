package ua.kursova.deadreckoning.domain.nav

import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.geo.Vec3

/** t — секунди в єдиній часовій шкалі (elapsedRealtime). */
class ImuSample(val t: Double, val linear: Vec3, val gyro: Vec3, val gravity: Vec3)

class GpsFix(val t: Double, val lat: Double, val lon: Double, val accuracy: Double, val speed: Double?, val bearing: Double?)

enum class NavMode { GPS, INERTIAL }

data class NavState(
    val position: LatLon,
    val headingDeg: Double,
    val speedKmh: Double,
    val mode: NavMode,
    val onRoad: Boolean,
    val roadName: String?,
    val roadSegment: List<LatLon>,
    val uncertaintyM: Double,
    val secondsWithoutGps: Double,
    val calibrated: Boolean
)
