package ua.kursova.deadreckoning.domain.sim

import ua.kursova.deadreckoning.domain.geo.GeoMath
import ua.kursova.deadreckoning.domain.geo.LocalProjection
import ua.kursova.deadreckoning.domain.geo.Vec3
import ua.kursova.deadreckoning.domain.geo.Xy
import ua.kursova.deadreckoning.domain.nav.GpsFix
import ua.kursova.deadreckoning.domain.nav.ImuSample
import java.util.Random
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class SimStep(
    val t: Double,
    val truth: Xy,
    val truthHeadingDeg: Double,
    val speed: Double,
    val imu: ImuSample,
    val fix: GpsFix?,
    val progress: Double,
    val noGps: Boolean,
    val finished: Boolean
)

/**
 * Імітація поїздки авто уздовж маршруту: розгін, гальмування перед поворотами, зупинка на фініші.
 * Генерує показання датчиків телефона, закріпленого в авто під довільним кутом, зі зміщенням нуля та шумом,
 * і GPS-фікси раз на секунду (крім «тунелю» — ділянки без GPS).
 */
class TripSimulator(
    private val projection: LocalProjection,
    private val route: PlannedRoute,
    seed: Long = 7,
    tunnelFrom: Double = 0.30,
    tunnelTo: Double = 0.65
) {
    private val rnd = Random(seed)
    val tunnelStartS = route.length * tunnelFrom
    val tunnelEndS = route.length * tunnelTo

    private var s = 0.0
    private var v = 0.0
    private var t = 0.0
    private var nextFix = 1.0
    private var omegaLp = 0.0
    private var prevHdg: Double
    private var finished = false
    private val turns = ArrayList<Pair<Double, Double>>() // (відстань від початку, модуль кута повороту)
    private val gBias = Vec3(0.001, -0.0012, 0.0013)
    private val aBias = Vec3(0.01, -0.012, 0.01)

    init {
        for (i in 1 until route.points.size - 1) {
            val a = bearing(route.points[i - 1], route.points[i])
            val b = bearing(route.points[i], route.points[i + 1])
            val ang = abs(GeoMath.angleDiff(a, b))
            if (ang > 25.0) turns.add(route.cum[i] to ang)
        }
        prevHdg = headingAt(0.0, 0.0)
    }

    private fun bearing(a: Xy, b: Xy) = GeoMath.normalize(Math.toDegrees(atan2(b.x - a.x, b.y - a.y)))

    private fun headingAt(sPos: Double, fallback: Double): Double {
        val a = route.pointAt(max(0.0, sPos - 6.0))
        val b = route.pointAt(min(route.length, sPos + 6.0))
        return if (hypot(b.x - a.x, b.y - a.y) < 0.5) fallback else bearing(a, b)
    }

    private fun targetSpeed(): Double {
        var target = V_CRUISE
        for ((sv, ang) in turns) {
            val vt = if (ang > 60.0) 4.0 else 6.0
            target = min(target, vt + (V_CRUISE - vt) * min(1.0, abs(s - sv) / 25.0))
        }
        val remain = route.length - s
        val stop = sqrt(2.0 * 2.0 * max(0.0, remain))
        return min(target, if (remain > 1.0) max(stop, 1.0) else stop)
    }

    // телефон під довільним кутом відносно авто
    private fun rotX(v: Vec3, a: Double) = Vec3(v.x, v.y * cos(a) - v.z * sin(a), v.y * sin(a) + v.z * cos(a))
    private fun rotZ(v: Vec3, a: Double) = Vec3(v.x * cos(a) - v.y * sin(a), v.x * sin(a) + v.y * cos(a), v.z)
    private fun toDevice(v: Vec3) = rotZ(rotX(v, Math.toRadians(70.0)), Math.toRadians(35.0))
    private fun noise(sigma: Double) = Vec3(rnd.nextGaussian() * sigma, rnd.nextGaussian() * sigma, rnd.nextGaussian() * sigma)

    fun step(dt: Double = 0.02): SimStep {
        val vOld = v
        if (!finished) {
            v = targetSpeed().coerceIn(v - BRAKE * dt, v + ACCEL * dt).coerceAtLeast(0.0)
            s = min(route.length, s + (vOld + v) / 2.0 * dt)
            if (route.length - s < 0.5 && v < 0.5) { finished = true; v = 0.0; s = route.length }
        } else v = 0.0
        val hdg = headingAt(s, prevHdg)
        val omegaRaw = Math.toRadians(GeoMath.angleDiff(prevHdg, hdg)) / dt // за годинниковою — «+»
        omegaLp += 0.15 * (omegaRaw - omegaLp)
        prevHdg = hdg
        val a = (v - vOld) / dt
        t += dt

        val lin = toDevice(Vec3(v * omegaLp, a, 0.0)) + aBias + noise(0.03)
        val gyro = toDevice(Vec3(0.0, 0.0, -omegaLp)) + gBias + noise(0.002)
        val grav = toDevice(Vec3(0.0, 0.0, 9.81))
        val truth = route.pointAt(s)
        val noGps = s in tunnelStartS..tunnelEndS
        var fix: GpsFix? = null
        if (t >= nextFix) {
            nextFix += 1.0
            if (!noGps) {
                val ll = projection.toLatLon(truth.x + rnd.nextGaussian() * 2.5, truth.y + rnd.nextGaussian() * 2.5)
                fix = GpsFix(t, ll.lat, ll.lon, 5.0, max(0.0, v + rnd.nextGaussian() * 0.1), if (v > 1.0) hdg else null)
            }
        }
        return SimStep(t, truth, hdg, v, ImuSample(t, lin, gyro, grav), fix, s / route.length, noGps, finished)
    }

    private companion object {
        const val V_CRUISE = 11.0 // ≈ 40 км/год
        const val ACCEL = 1.5
        const val BRAKE = 2.5
    }
}
