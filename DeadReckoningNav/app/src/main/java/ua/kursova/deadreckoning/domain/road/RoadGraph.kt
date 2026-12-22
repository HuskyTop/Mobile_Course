package ua.kursova.deadreckoning.domain.road

import ua.kursova.deadreckoning.domain.geo.GeoMath
import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.geo.LocalProjection
import ua.kursova.deadreckoning.domain.geo.Xy
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Прямий відрізок дороги між двома сусідніми вузлами OSM. oneway: 0 — двосторонній, 1 — від A до B, -1 — від B до A. */
class RoadSegment(
    val id: Int, val nodeA: Long, val nodeB: Long,
    val a: Xy, val b: Xy,
    val name: String?, val highway: String, val oneway: Int
) {
    val length: Double = hypot(b.x - a.x, b.y - a.y)
    val bearingAb: Double = GeoMath.normalize(Math.toDegrees(atan2(b.x - a.x, b.y - a.y)))
}

/** Відрізок із напрямком руху. */
class DirectedSegment(val seg: RoadSegment, val forward: Boolean) {
    val start: Xy get() = if (forward) seg.a else seg.b
    val end: Xy get() = if (forward) seg.b else seg.a
    val startNode: Long get() = if (forward) seg.nodeA else seg.nodeB
    val endNode: Long get() = if (forward) seg.nodeB else seg.nodeA
    val bearing: Double get() = if (forward) seg.bearingAb else GeoMath.normalize(seg.bearingAb + 180.0)
    val length: Double get() = seg.length
    val allowed: Boolean get() = seg.oneway == 0 || (seg.oneway == 1 && forward) || (seg.oneway == -1 && !forward)

    fun reversed() = DirectedSegment(seg, !forward)
    fun sameAs(o: DirectedSegment) = seg.id == o.seg.id && forward == o.forward

    fun pointAt(offset: Double): Xy {
        val f = if (length == 0.0) 0.0 else (offset / length).coerceIn(0.0, 1.0)
        return Xy(start.x + (end.x - start.x) * f, start.y + (end.y - start.y) * f)
    }
}

data class OsmWay(val id: Long, val nodeIds: List<Long>, val name: String?, val highway: String, val oneway: Int)
data class OsmData(val nodes: Map<Long, LatLon>, val ways: List<OsmWay>) {
    companion object {
        /** Об'єднує дані кількох комірок; дороги, що перетинають межу, зустрічаються двічі — лишаємо одну. */
        fun merge(parts: List<OsmData>): OsmData {
            val nodes = HashMap<Long, LatLon>()
            val seen = HashSet<Long>()
            val ways = ArrayList<OsmWay>()
            for (d in parts) {
                nodes.putAll(d.nodes)
                for (w in d.ways) if (seen.add(w.id)) ways.add(w)
            }
            return OsmData(nodes, ways)
        }
    }
}

class RoadGraph(val projection: LocalProjection, val segments: List<RoadSegment>) {
    private val outAll = HashMap<Long, MutableList<DirectedSegment>>()
    private val grid = HashMap<Long, MutableList<RoadSegment>>()
    private val nodeXy = HashMap<Long, Xy>()

    init {
        for (s in segments) {
            nodeXy[s.nodeA] = s.a
            nodeXy[s.nodeB] = s.b
            outAll.getOrPut(s.nodeA) { ArrayList() }.add(DirectedSegment(s, true))
            outAll.getOrPut(s.nodeB) { ArrayList() }.add(DirectedSegment(s, false))
            val x0 = cell(min(s.a.x, s.b.x)); val x1 = cell(max(s.a.x, s.b.x))
            val y0 = cell(min(s.a.y, s.b.y)); val y1 = cell(max(s.a.y, s.b.y))
            for (ix in x0..x1) for (iy in y0..y1) grid.getOrPut(key(ix, iy)) { ArrayList() }.add(s)
        }
    }

    /** Відрізки, що виходять з вузла. Із respectOneway=true — лише ті, якими можна рухатись. */
    fun outgoing(node: Long, respectOneway: Boolean = true): List<DirectedSegment> {
        val all = outAll[node] ?: return emptyList()
        return if (respectOneway) all.filter { it.allowed } else all
    }

    fun nodePos(id: Long): Xy? = nodeXy[id]

    fun nearestNode(p: Xy, radius: Double): Long? {
        var best: Long? = null
        var bestD = Double.MAX_VALUE
        for (s in near(p, radius)) {
            for ((id, xy) in listOf(s.nodeA to s.a, s.nodeB to s.b)) {
                val d = hypot(xy.x - p.x, xy.y - p.y)
                if (d < bestD && d <= radius) { bestD = d; best = id }
            }
        }
        return best
    }

    fun near(p: Xy, radius: Double): List<RoadSegment> {
        val result = LinkedHashSet<RoadSegment>()
        for (ix in cell(p.x - radius)..cell(p.x + radius))
            for (iy in cell(p.y - radius)..cell(p.y + radius))
                grid[key(ix, iy)]?.let { result.addAll(it) }
        return result.toList()
    }

    private fun cell(v: Double) = floor(v / CELL).toInt()
    private fun key(ix: Int, iy: Int) = (ix.toLong() shl 32) xor (iy.toLong() and 0xffffffffL)

    companion object {
        private const val CELL = 100.0

        fun fromOsm(projection: LocalProjection, data: OsmData): RoadGraph {
            val segs = ArrayList<RoadSegment>()
            var id = 0
            for (w in data.ways) {
                for (i in 0 until w.nodeIds.size - 1) {
                    val a = data.nodes[w.nodeIds[i]] ?: continue
                    val b = data.nodes[w.nodeIds[i + 1]] ?: continue
                    val pa = projection.toXy(a)
                    val pb = projection.toXy(b)
                    if (hypot(pb.x - pa.x, pb.y - pa.y) < 0.5) continue
                    segs.add(RoadSegment(id++, w.nodeIds[i], w.nodeIds[i + 1], pa, pb, w.name, w.highway, w.oneway))
                }
            }
            return RoadGraph(projection, segs)
        }
    }
}
