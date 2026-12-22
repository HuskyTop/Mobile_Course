package ua.kursova.deadreckoning.domain.sim

import ua.kursova.deadreckoning.domain.geo.GeoMath
import ua.kursova.deadreckoning.domain.geo.Xy
import ua.kursova.deadreckoning.domain.road.DirectedSegment
import ua.kursova.deadreckoning.domain.road.RoadGraph
import java.util.PriorityQueue
import kotlin.math.abs

class PlannedRoute(val points: List<Xy>) {
    /** cum[i] — довжина шляху від початку до точки i. */
    val cum: DoubleArray = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) c[i] = c[i - 1] + kotlin.math.hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
    }
    val length: Double get() = cum.last()

    /** Точки маршруту між відстанями from..to від початку (для малювання ділянки). */
    fun slice(from: Double, to: Double): List<Xy> {
        val out = ArrayList<Xy>()
        out.add(pointAt(from))
        for (i in points.indices) if (cum[i] > from && cum[i] < to) out.add(points[i])
        out.add(pointAt(to))
        return out
    }

    /** Проєкція точки на маршрут: (відстань до маршруту, відстань уздовж маршруту від початку). */
    fun project(p: Xy): Pair<Double, Double> {
        var bestD = Double.MAX_VALUE
        var bestS = 0.0
        for (i in 1 until points.size) {
            val a = points[i - 1]; val b = points[i]
            val dx = b.x - a.x; val dy = b.y - a.y
            val l2 = dx * dx + dy * dy
            val f = if (l2 == 0.0) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
            val d = kotlin.math.hypot(p.x - (a.x + dx * f), p.y - (a.y + dy * f))
            if (d < bestD) { bestD = d; bestS = cum[i - 1] + (cum[i] - cum[i - 1]) * f }
        }
        return bestD to bestS
    }

    fun pointAt(s: Double): Xy {
        if (s <= 0.0) return points.first()
        if (s >= length) return points.last()
        var lo = 0
        var hi = cum.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (cum[mid] <= s) lo = mid else hi = mid }
        val seg = cum[hi] - cum[lo]
        val f = if (seg == 0.0) 0.0 else (s - cum[lo]) / seg
        return Xy(points[lo].x + (points[hi].x - points[lo].x) * f, points[lo].y + (points[hi].y - points[lo].y) * f)
    }
}

/** Будує демонстраційний маршрут: Дейкстра від найближчого до старту вузла; кінець — вузол на відстані ≈ target із кількома поворотами. */
object RoutePlanner {
    fun plan(graph: RoadGraph, start: Xy, targetM: Double = 2000.0): PlannedRoute? {
        val startNode = graph.nearestNode(start, 300.0) ?: return null
        val dist = HashMap<Long, Double>()
        val prev = HashMap<Long, DirectedSegment>()
        val pq = PriorityQueue<Pair<Double, Long>>(compareBy { it.first })
        dist[startNode] = 0.0
        pq.add(0.0 to startNode)
        while (pq.isNotEmpty()) {
            val (d, n) = pq.poll()!!
            if (d > (dist[n] ?: Double.MAX_VALUE)) continue
            if (d > targetM * 1.3) continue
            for (e in graph.outgoing(n)) {
                val nd = d + e.length
                if (nd < (dist[e.endNode] ?: Double.MAX_VALUE)) {
                    dist[e.endNode] = nd
                    prev[e.endNode] = e
                    pq.add(nd to e.endNode)
                }
            }
        }
        fun path(end: Long): List<DirectedSegment> {
            val r = ArrayList<DirectedSegment>()
            var n = end
            while (n != startNode) { val e = prev[n] ?: break; r.add(e); n = e.startNode }
            r.reverse()
            return r
        }
        fun turns(p: List<DirectedSegment>) = (1 until p.size).count { abs(GeoMath.angleDiff(p[it - 1].bearing, p[it].bearing)) > 35.0 }

        val candidates = dist.filter { it.key != startNode && it.value in targetM * 0.85..targetM * 1.15 }.keys
        val best = candidates.minByOrNull { n ->
            val p = path(n)
            abs(turns(p) - 4) * 1000.0 + abs(dist[n]!! - targetM)
        } ?: dist.filter { it.key != startNode }.maxByOrNull { it.value }?.key ?: return null
        if ((dist[best] ?: 0.0) < 300.0) return null

        val segs = path(best)
        val pts = ArrayList<Xy>()
        pts.add(graph.nodePos(startNode)!!)
        segs.forEach { pts.add(it.end) }
        return PlannedRoute(pts)
    }

    /** Найкоротший шлях між двома точками (A*) з урахуванням односторонніх вулиць. null — шляху немає. */
    fun route(graph: RoadGraph, from: Xy, to: Xy): PlannedRoute? {
        val s = graph.nearestNode(from, 300.0) ?: return null
        val t = graph.nearestNode(to, 400.0) ?: return null
        if (s == t) return null
        val goal = graph.nodePos(t) ?: return null
        fun h(n: Long): Double { val p = graph.nodePos(n) ?: return 0.0; return kotlin.math.hypot(p.x - goal.x, p.y - goal.y) }
        val dist = HashMap<Long, Double>()
        val prev = HashMap<Long, DirectedSegment>()
        val pq = PriorityQueue<Pair<Double, Long>>(compareBy { it.first })
        dist[s] = 0.0
        pq.add(h(s) to s)
        var found = false
        while (pq.isNotEmpty()) {
            val (f, n) = pq.poll()!!
            if (n == t) { found = true; break }
            val d = dist[n] ?: continue
            if (f > d + h(n) + 1e-6) continue
            for (e in graph.outgoing(n)) {
                val nd = d + e.length
                if (nd < (dist[e.endNode] ?: Double.MAX_VALUE)) {
                    dist[e.endNode] = nd
                    prev[e.endNode] = e
                    pq.add(nd + h(e.endNode) to e.endNode)
                }
            }
        }
        if (!found) return null
        val segs = ArrayList<DirectedSegment>()
        var n = t
        while (n != s) { val e = prev[n] ?: return null; segs.add(e); n = e.startNode }
        segs.reverse()
        val pts = ArrayList<Xy>()
        pts.add(graph.nodePos(s)!!)
        segs.forEach { pts.add(it.end) }
        return PlannedRoute(pts)
    }
}
