package ua.kursova.deadreckoning

import org.junit.Assert.*
import org.junit.Test
import ua.kursova.deadreckoning.domain.geo.*
import ua.kursova.deadreckoning.domain.nav.NavigationEngine
import ua.kursova.deadreckoning.domain.road.RoadGraph
import ua.kursova.deadreckoning.domain.road.RoadSegment
import ua.kursova.deadreckoning.domain.sim.RoutePlanner
import ua.kursova.deadreckoning.domain.sim.TripSimulator
import kotlin.math.hypot

class DemoTest {
    private val proj = LocalProjection(LatLon(50.4501, 30.5234)) // Майдан Незалежності, Київ

    /** Сітка 8×8 кварталів по 120 м; вузол (i,j) має id i*100+j. */
    private fun grid(): RoadGraph {
        val segs = ArrayList<RoadSegment>()
        var id = 0
        for (i in 0..7) for (j in 0..7) {
            if (i < 7) segs.add(RoadSegment(id++, (i * 100 + j).toLong(), ((i + 1) * 100 + j).toLong(), Xy(i * 120.0, j * 120.0), Xy((i + 1) * 120.0, j * 120.0), "S$id", "residential", 0))
            if (j < 7) segs.add(RoadSegment(id++, (i * 100 + j).toLong(), (i * 100 + j + 1).toLong(), Xy(i * 120.0, j * 120.0), Xy(i * 120.0, (j + 1) * 120.0), "S$id", "residential", 0))
        }
        return RoadGraph(proj, segs)
    }

    @Test fun `planner builds a route of requested length with turns`() {
        val g = grid()
        val r = RoutePlanner.plan(g, Xy(2.0, 3.0), 1000.0)!!
        assertTrue("len=${r.length}", r.length in 850.0..1150.0)
        assertEquals(0.0, hypot(r.points[0].x, r.points[0].y), 1e-9)
        // кожна точка маршруту — вузол графа
        assertTrue(r.points.all { p -> g.nearestNode(p, 0.1) != null })
    }

    @Test fun `planner returns null without roads nearby`() =
        assertNull(RoutePlanner.plan(grid(), Xy(5000.0, 5000.0), 1000.0))

    private fun runTrip(seed: Long, targetM: Double): Double {
        val g = grid()
        val route = RoutePlanner.plan(g, Xy(0.0, 0.0), targetM)!!
        val sim = TripSimulator(proj, route, seed)
        val e = NavigationEngine(proj, proj.toLatLon(route.points.first()))
        e.setRoads(g)
        var exitErr = -1.0
        var sawTunnel = false
        var maxErr = 0.0
        var steps = 0
        var finished = false
        while (!finished && steps++ < 200_000) {
            val st = sim.step()
            val est = proj.toXy(e.position)
            val err = hypot(est.x - st.truth.x, est.y - st.truth.y)
            if (st.noGps) maxErr = maxOf(maxErr, err)
            if (st.noGps) sawTunnel = true
            if (st.fix != null && sawTunnel && !st.noGps) { exitErr = err; sawTunnel = false }
            if (System.getenv("SIMDBG") == seed.toString() && steps % 100 == 0) println("t=%.0f s=%.0f%% truth=(%.0f,%.0f) v=%.1f hdg=%.0f | est=(%.0f,%.0f) err=%.0f noGps=%s cal=%s vEst=%.1f".format(st.t, st.progress * 100, st.truth.x, st.truth.y, st.speed, st.truthHeadingDeg, est.x, est.y, err, st.noGps, e.state.value.calibrated, e.state.value.speedKmh / 3.6))
            st.fix?.let { e.onGpsFix(it) }
            e.onImu(st.imu)
            finished = st.finished
        }
        println("  route=%.0f m tunnel=%.0f m exitErr=%.1f maxErr=%.1f time=%.0f s".format(route.length, sim.tunnelEndS - sim.tunnelStartS, exitErr, maxErr, steps * 0.02))
        assertTrue("trip did not finish", finished)
        assertTrue("no tunnel exit observed", exitErr >= 0)
        return exitErr
    }

    @Test fun `simulated trip with a tunnel ends with small error`() =
        assertTrue(runTrip(7, 1200.0) < 40.0)

    @Test fun `exit error stays small for different noise seeds`() {
        for (seed in 1L..10L) {
            val e = runTrip(seed, 1500.0)
            println("  seed=$seed exitErr=%.1f".format(e))
            assertTrue("seed $seed err $e", e < 45.0)
        }
    }

    @Test fun `simulator produces gps only outside the tunnel`() {
        val route = RoutePlanner.plan(grid(), Xy(0.0, 0.0), 1200.0)!!
        val sim = TripSimulator(proj, route)
        var inTunnelFixes = 0
        var outFixes = 0
        repeat(40_000) {
            val st = sim.step()
            if (st.fix != null) { if (st.noGps) inTunnelFixes++ else outFixes++ }
        }
        assertEquals(0, inTunnelFixes)
        assertTrue(outFixes > 10)
    }
}
