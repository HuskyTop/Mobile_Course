package ua.kursova.deadreckoning

import org.junit.Assert.*
import org.junit.Test
import ua.kursova.deadreckoning.data.OverpassParser
import ua.kursova.deadreckoning.domain.geo.*
import ua.kursova.deadreckoning.domain.road.*

private fun straightGraph(): RoadGraph {
    val p = LocalProjection(LatLon(50.0, 30.0))
    // дорога на північ із трьох відрізків по 100 м + бічна вулиця на схід у вузлі 2
    val segs = listOf(
        RoadSegment(0, 1, 2, Xy(0.0, 0.0), Xy(0.0, 100.0), "Головна", "primary", 0),
        RoadSegment(1, 2, 3, Xy(0.0, 100.0), Xy(0.0, 200.0), "Головна", "primary", 0),
        RoadSegment(2, 3, 4, Xy(0.0, 200.0), Xy(0.0, 300.0), "Головна", "primary", 0),
        RoadSegment(3, 2, 5, Xy(0.0, 100.0), Xy(100.0, 100.0), "Бічна", "residential", 0)
    )
    return RoadGraph(p, segs)
}

class CoreTest {
    @Test fun `distance of one degree of latitude`() =
        assertEquals(111195.0, GeoMath.distance(LatLon(50.0, 30.0), LatLon(51.0, 30.0)), 50.0)

    @Test fun `angle difference wraps around north`() {
        assertEquals(20.0, GeoMath.angleDiff(350.0, 10.0), 1e-9)
        assertEquals(-20.0, GeoMath.angleDiff(10.0, 350.0), 1e-9)
    }

    @Test fun `projection round trip`() {
        val p = LocalProjection(LatLon(50.45, 30.52))
        val q = p.toLatLon(p.toXy(LatLon(50.46, 30.54)))
        assertEquals(50.46, q.lat, 1e-9)
        assertEquals(30.54, q.lon, 1e-9)
    }

    @Test fun `snap uses heading to pick direction`() {
        val m = MapMatcher(straightGraph())
        val north = m.snap(Xy(5.0, 150.0), 0.0, null)!!
        assertEquals(true, north.dir.forward)
        assertEquals(50.0, north.offset, 1e-6)
        assertEquals(5.0, north.lateral, 1e-6)
        val south = m.snap(Xy(5.0, 150.0), 180.0, null)!!
        assertEquals(false, south.dir.forward)
    }

    @Test fun `snap rejects points far from any road`() =
        assertNull(MapMatcher(straightGraph()).snap(Xy(500.0, 500.0), 0.0, null))

    @Test fun `advance continues straight through intersection`() {
        val m = MapMatcher(straightGraph())
        val start = m.snap(Xy(0.0, 50.0), 0.0, null)!!
        val r = m.advance(start, 120.0, 0.0)
        assertEquals(170.0, r.match.xy.y, 1e-6)
        assertEquals(0.0, r.leftover, 1e-9)
    }

    @Test fun `advance turns onto side street by heading`() {
        val m = MapMatcher(straightGraph())
        val start = m.snap(Xy(0.0, 50.0), 0.0, null)!!
        val r = m.advance(start, 80.0, 90.0)
        assertEquals("Бічна", r.match.dir.seg.name)
        assertEquals(30.0, r.match.xy.x, 1e-6)
    }

    @Test fun `advance reports leftover at dead end`() {
        val m = MapMatcher(straightGraph())
        val start = m.snap(Xy(0.0, 250.0), 0.0, null)!!
        assertEquals(20.0, m.advance(start, 70.0, 0.0).leftover, 1e-6)
    }

    @Test fun `retreat moves back along the road`() {
        val m = MapMatcher(straightGraph())
        val start = m.snap(Xy(0.0, 150.0), 0.0, null)!!
        assertEquals(120.0, m.retreat(start, 30.0, 0.0).xy.y, 1e-6)
        assertEquals(80.0, m.retreat(start, 70.0, 0.0).xy.y, 1e-6)
    }

    @Test fun `oneway segment cannot be entered against direction`() {
        val p = LocalProjection(LatLon(50.0, 30.0))
        val g = RoadGraph(p, listOf(RoadSegment(0, 1, 2, Xy(0.0, 0.0), Xy(0.0, 100.0), "O", "primary", 1)))
        assertNull(MapMatcher(g).snap(Xy(0.0, 50.0), 180.0, null))
    }

    @Test fun `overpass json is parsed into graph`() {
        val json = """{"elements":[
          {"type":"node","id":1,"lat":50.0,"lon":30.0},
          {"type":"node","id":2,"lat":50.001,"lon":30.0},
          {"type":"node","id":3,"lat":50.002,"lon":30.0},
          {"type":"way","id":10,"nodes":[1,2,3],"tags":{"highway":"residential","name":"Тестова","oneway":"yes"}},
          {"type":"way","id":11,"nodes":[1,2],"tags":{"building":"yes"}}]}"""
        val data = OverpassParser.parse(json)
        assertEquals(3, data.nodes.size)
        assertEquals(1, data.ways.size)
        assertEquals(1, data.ways[0].oneway)
        val g = RoadGraph.fromOsm(LocalProjection(LatLon(50.0, 30.0)), data)
        assertEquals(2, g.segments.size)
        assertEquals(111.2, g.segments[0].length, 0.5)
    }
}
