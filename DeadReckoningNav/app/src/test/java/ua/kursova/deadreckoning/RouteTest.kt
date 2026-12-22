package ua.kursova.deadreckoning

import org.junit.Assert.*
import org.junit.Test
import ua.kursova.deadreckoning.data.GeocoderParser
import ua.kursova.deadreckoning.domain.geo.*
import ua.kursova.deadreckoning.domain.road.*
import ua.kursova.deadreckoning.domain.sim.RoutePlanner

class RouteTest {
    private val proj = LocalProjection(LatLon(50.4501, 30.5234))

    private fun grid(oneway: Int = 0): RoadGraph {
        val segs = ArrayList<RoadSegment>()
        var id = 0
        for (i in 0..7) for (j in 0..7) {
            if (i < 7) segs.add(RoadSegment(id++, (i * 100 + j).toLong(), ((i + 1) * 100 + j).toLong(), Xy(i * 120.0, j * 120.0), Xy((i + 1) * 120.0, j * 120.0), "S$id", "residential", 0))
            if (j < 7) segs.add(RoadSegment(id++, (i * 100 + j).toLong(), (i * 100 + j + 1).toLong(), Xy(i * 120.0, j * 120.0), Xy(i * 120.0, (j + 1) * 120.0), "S$id", "residential", oneway))
        }
        return RoadGraph(proj, segs)
    }

    @Test fun `route between two points is shortest manhattan path`() {
        val r = RoutePlanner.route(grid(), Xy(2.0, 3.0), Xy(600.0, 480.0))!!
        assertEquals((5 + 4) * 120.0, r.length, 1e-6)
        assertEquals(0.0, r.points.first().x, 1e-9)
        assertEquals(600.0 - 600.0 + 720.0 - 120.0, r.points.last().x, 1e-9)
    }

    @Test fun `route is null when target has no road`() =
        assertNull(RoutePlanner.route(grid(), Xy(0.0, 0.0), Xy(9000.0, 9000.0)))

    @Test fun `route respects oneway streets`() {
        // усі вулиці вздовж j односторонні в бік зростання j: назад по j їхати не можна, але маршрут існує в бік зростання
        val g = grid(oneway = 1)
        assertTrue(RoutePlanner.route(g, Xy(0.0, 0.0), Xy(0.0, 480.0)) != null)
        val back = RoutePlanner.route(g, Xy(0.0, 480.0), Xy(0.0, 0.0))
        // назад можна лише об'їздом, якщо він існує; у цій сітці поперечні вулиці вздовж i двосторонні, а вздовж j — тільки вперед → шляху немає
        assertNull(back)
    }

    @Test fun `project gives distance and progress`() {
        val r = RoutePlanner.route(grid(), Xy(0.0, 0.0), Xy(360.0, 0.0))!!
        val (d, s) = r.project(Xy(200.0, 30.0))
        assertEquals(30.0, d, 1e-6)
        assertEquals(200.0, s, 1e-6)
    }

    @Test fun `osm merge removes duplicate ways`() {
        val n = mapOf(1L to LatLon(50.0, 30.0), 2L to LatLon(50.001, 30.0), 3L to LatLon(50.002, 30.0))
        val a = OsmData(n, listOf(OsmWay(10, listOf(1, 2), "A", "residential", 0)))
        val b = OsmData(n, listOf(OsmWay(10, listOf(1, 2), "A", "residential", 0), OsmWay(11, listOf(2, 3), "B", "residential", 0)))
        val m = OsmData.merge(listOf(a, b))
        assertEquals(2, m.ways.size)
        assertEquals(3, m.nodes.size)
    }

    @Test fun `geocoder parser reads nominatim answer`() {
        val json = """[{"lat":"50.4474","lon":"30.5225","name":"","display_name":"1, вулиця Хрещатик, Шевченківський район, Київ, 01001, Україна","address":{"road":"вулиця Хрещатик","house_number":"1"}},
            {"lat":"50.45","lon":"30.52","name":"Майдан Незалежності","display_name":"Майдан Незалежності, Київ, Україна"}]"""
        val r = ua.kursova.deadreckoning.data.GeocoderParser.parse(json)
        assertEquals(2, r.size)
        assertEquals("вулиця Хрещатик, 1", r[0].title)
        assertEquals("Майдан Незалежності", r[1].title)
        assertEquals(50.4474, r[0].pos.lat, 1e-9)
    }
}
