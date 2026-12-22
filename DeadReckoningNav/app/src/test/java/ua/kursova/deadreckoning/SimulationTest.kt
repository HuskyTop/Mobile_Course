package ua.kursova.deadreckoning

import org.junit.Assert.*
import org.junit.Test
import ua.kursova.deadreckoning.domain.geo.*
import ua.kursova.deadreckoning.domain.nav.*
import ua.kursova.deadreckoning.domain.road.*
import java.util.Random
import kotlin.math.*

/** Імітація поїздки: поворот праворуч і ліворуч, GPS зникає на 25-й секунді; телефон закріплено під довільним кутом. */
class SimulationTest {
    private val R_TURN = 12.0 / Math.toRadians(22.5)
    private val proj = LocalProjection(LatLon(50.0, 30.0))

    private fun graph(): RoadGraph {
        val pts = listOf(
            Triple(1L, 0.0, 0.0), Triple(2L, 0.0, 100.0), Triple(3L, 0.0, 200.0), Triple(4L, 0.0, 300.0),
            Triple(5L, 0.0, 400.0), Triple(6L, 0.0, 500.0), Triple(7L, 100.0, 500.0), Triple(8L, 200.0, 500.0),
            Triple(9L, 300.0, 500.0), Triple(10L, 400.0, 500.0), Triple(11L, 400.0, 600.0), Triple(12L, 400.0, 700.0),
            Triple(13L, 400.0, 800.0), Triple(14L, 400.0, 900.0),
            // відгалуження-пастки
            Triple(20L, -300.0, 500.0), Triple(21L, 700.0, 500.0), Triple(22L, 400.0, 300.0)
        ).associate { it.first to Xy(it.second, it.third) }
        val links = listOf(1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 7, 7 to 8, 8 to 9, 9 to 10, 10 to 11, 11 to 12, 12 to 13, 13 to 14,
            6 to 20, 10 to 21, 10 to 22)
        return RoadGraph(proj, links.mapIndexed { i, (a, b) ->
            RoadSegment(i, a.toLong(), b.toLong(), pts[a.toLong()]!!, pts[b.toLong()]!!, "R$i", "residential", 0)
        })
    }

    private fun rotX(v: Vec3, a: Double) = Vec3(v.x, v.y * cos(a) - v.z * sin(a), v.y * sin(a) + v.z * cos(a))
    private fun rotZ(v: Vec3, a: Double) = Vec3(v.x * cos(a) - v.y * sin(a), v.x * sin(a) + v.y * cos(a), v.z)
    private fun toDevice(v: Vec3) = rotZ(rotX(v, Math.toRadians(70.0)), Math.toRadians(35.0)) // довільне кріплення

    class Result(val finalErr: Double, val finalOnRoad: Boolean, val finalRoad: String?, val calibrated: Boolean)

    private fun simulate(withRoads: Boolean, gpsUntil: Double = 25.0): Result {
        val rnd = Random(7)
        val engine = NavigationEngine(proj, proj.toLatLon(0.0, 0.0))
        if (withRoads) engine.setRoads(graph())
        var x = 0.0; var y = 0.0; var hdg = 0.0; var v = 0.0
        var turnLeft = 0.0; var phase = 0
        val dt = 0.02
        val rate = Math.toRadians(22.5) // 90° за 4 с
        var t = 0.0
        var nextFix = 1.0
        val gBias = Vec3(0.001, -0.0012, 0.0013)
        val aBias = Vec3(0.01, -0.012, 0.01)
        while (t < 100.0) {
            val vOld = v
            val acc = if (v < 12.0) 1.5 else 0.0
            v = min(12.0, v + acc * dt)
            var omega = 0.0 // dψ/dt, за годинниковою
            if (turnLeft > 0) { omega = if (phase == 1) rate else -rate; turnLeft -= dt }
            else if (phase == 0 && y >= 500.0 - R_TURN) { phase = 1; turnLeft = 4.0; omega = rate }
            else if (phase == 1 && x >= 400.0 - R_TURN) { phase = 2; turnLeft = 4.0; omega = -rate }
            hdg += omega * dt
            x += v * sin(hdg) * dt; y += v * cos(hdg) * dt
            val a = (v - vOld) / dt
            t += dt
            // система координат автомобіля: x — праворуч, y — вперед, z — вгору; телефон жорстко закріплено в авто
            val lin = toDevice(Vec3(v * omega, a, 0.0)) + aBias + Vec3(rnd.nextGaussian() * 0.03, rnd.nextGaussian() * 0.03, rnd.nextGaussian() * 0.03)
            val gyro = toDevice(Vec3(0.0, 0.0, -omega)) + gBias + Vec3(rnd.nextGaussian() * 0.002, rnd.nextGaussian() * 0.002, rnd.nextGaussian() * 0.002)
            val grav = toDevice(Vec3(0.0, 0.0, 9.81))
            if (t >= nextFix) {
                nextFix += 1.0
                if (t <= gpsUntil) {
                    val ll = proj.toLatLon(x + rnd.nextGaussian() * 2.0, y + rnd.nextGaussian() * 2.0)
                    engine.onGpsFix(GpsFix(t, ll.lat, ll.lon, 5.0, max(0.0, v + rnd.nextGaussian() * 0.1),
                        if (v > 1.0) GeoMath.normalize(Math.toDegrees(hdg)) else null))
                }
            }
            engine.onImu(ImuSample(t, lin, gyro, grav))
            if (System.getenv("SIMDBG") != null && withRoads && abs(t % 5.0) < dt / 2) { val st = engine.state.value; val e0 = proj.toXy(st.position); println("t=%.0f truth=(%.0f,%.0f) v=%.1f | est=(%.0f,%.0f) v=%.1f hdg=%.0f road=%s".format(t, x, y, v, e0.x, e0.y, st.speedKmh / 3.6, st.headingDeg, st.roadName)) }
        }
        val s = engine.state.value
        val e = proj.toXy(s.position)
        println("  roads=$withRoads truth=(%.0f,%.0f) est=(%.0f,%.0f) v=%.1f hdg=%.0f".format(x, y, e.x, e.y, s.speedKmh / 3.6, s.headingDeg) +
            " calibrated=${s.calibrated} onRoad=${s.onRoad} road=${s.roadName} mode=${s.mode} sigma=%.0f".format(s.uncertaintyM))
        return Result(hypot(e.x - x, e.y - y), s.onRoad, s.roadName, s.calibrated)
    }

    @Test fun `forward axis is calibrated from gps`() = assertTrue(simulate(true).calibrated)

    @Test fun `position stays close to truth after 75 s without gps`() {
        val r = simulate(true)
        assertTrue("err=${r.finalErr}", r.finalErr < 40.0)
        assertTrue(r.finalOnRoad)
    }

    @Test fun `road matching reduces error versus free dead reckoning`() {
        val with = simulate(true).finalErr
        val without = simulate(false).finalErr
        println("  err with roads=%.1f m, without=%.1f m".format(with, without))
        assertTrue(with < without)
    }

    @Test fun `nudge moves position along heading`() {
        val engine = NavigationEngine(proj, proj.toLatLon(0.0, 0.0))
        val before = proj.toXy(engine.state.value.position)
        engine.nudgeAlong(10.0) // курс 0° — на північ
        val after = proj.toXy(engine.state.value.position)
        assertEquals(10.0, after.y - before.y, 1e-6)
    }

    @Test fun `speed correction never goes below zero`() {
        val engine = NavigationEngine(proj, proj.toLatLon(0.0, 0.0))
        engine.adjustSpeed(5.0)
        assertEquals(5.0, engine.state.value.speedKmh, 1e-6)
        engine.adjustSpeed(-20.0)
        assertEquals(0.0, engine.state.value.speedKmh, 1e-6)
    }

    @Test fun `jamming switches engine to inertial mode`() {
        val engine = NavigationEngine(proj, proj.toLatLon(0.0, 0.0))
        val ll = proj.toLatLon(0.0, 0.0)
        engine.onGpsFix(GpsFix(1.0, ll.lat, ll.lon, 5.0, 0.0, null))
        assertEquals(NavMode.GPS, engine.state.value.mode)
        engine.setGpsJammed(true)
        assertEquals(NavMode.INERTIAL, engine.state.value.mode)
    }
}
