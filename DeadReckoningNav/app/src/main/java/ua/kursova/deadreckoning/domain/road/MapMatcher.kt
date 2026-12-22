package ua.kursova.deadreckoning.domain.road

import ua.kursova.deadreckoning.domain.geo.GeoMath
import ua.kursova.deadreckoning.domain.geo.Xy
import kotlin.math.abs
import kotlin.math.hypot

/** Положення на дорозі: напрямлений відрізок, відстань від його початку, відстань до GPS-точки (lateral). */
class Match(val dir: DirectedSegment, val offset: Double, val lateral: Double) {
    val xy: Xy get() = dir.pointAt(offset)
}

class AdvanceResult(val match: Match, val leftover: Double)

class MapMatcher(val graph: RoadGraph, private val radius: Double = 35.0) {

    /**
     * Прив'язка точки до найкращого напрямленого відрізка.
     * Вартість = відстань до дороги + 0.25 · різниця курсу (°) − бонус за неперервність з попереднім збігом.
     */
    fun snap(p: Xy, headingDeg: Double?, prev: Match?): Match? {
        var best: Match? = null
        var bestCost = Double.MAX_VALUE
        for (seg in graph.near(p, radius)) {
            val dx = seg.b.x - seg.a.x
            val dy = seg.b.y - seg.a.y
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (((p.x - seg.a.x) * dx + (p.y - seg.a.y) * dy) / len2).coerceIn(0.0, 1.0)
            val dist = hypot(p.x - (seg.a.x + t * dx), p.y - (seg.a.y + t * dy))
            if (dist > radius) continue
            for (forward in booleanArrayOf(true, false)) {
                val d = DirectedSegment(seg, forward)
                if (!d.allowed) continue
                var cost = dist
                if (headingDeg != null) {
                    val hd = abs(GeoMath.angleDiff(headingDeg, d.bearing))
                    if (hd > 90.0) continue
                    cost += 0.25 * hd
                }
                if (prev != null) {
                    if (prev.dir.sameAs(d)) cost -= 6.0 else if (prev.dir.endNode == d.startNode) cost -= 3.0
                }
                if (cost < bestCost) {
                    bestCost = cost
                    best = Match(d, if (forward) t * seg.length else (1 - t) * seg.length, dist)
                }
            }
        }
        return best
    }

    /** Рух уздовж дороги на dist метрів; на перехрестях обирає відрізок, найближчий до курсу. */
    fun advance(m: Match, dist: Double, headingDeg: Double, respectOneway: Boolean = true): AdvanceResult {
        var cur = m.dir
        var off = m.offset + dist
        var guard = 0
        while (off > cur.length && guard++ < 10_000) {
            val excess = off - cur.length
            val next = chooseNext(cur, headingDeg, respectOneway) ?: return AdvanceResult(Match(cur, cur.length, 0.0), excess)
            cur = next
            off = excess
        }
        return AdvanceResult(Match(cur, off.coerceAtMost(cur.length), 0.0), 0.0)
    }

    /** Рух назад: те саме, але в зворотному напрямку (односторонність не враховується). */
    fun retreat(m: Match, dist: Double, headingDeg: Double): Match {
        val flipped = Match(m.dir.reversed(), m.dir.length - m.offset, 0.0)
        val r = advance(flipped, dist, GeoMath.normalize(headingDeg + 180.0), respectOneway = false).match
        return Match(r.dir.reversed(), r.dir.length - r.offset, 0.0)
    }

    /** Найкраща гілка з вузла за поточним курсом (без повернення на вхідний відрізок). */
    fun bestBranch(node: Long, incomingSegId: Int, headingDeg: Double): DirectedSegment? =
        graph.outgoing(node).filter { it.seg.id != incomingSegId }
            .minByOrNull { abs(GeoMath.angleDiff(headingDeg, it.bearing)) }
            ?.takeIf { abs(GeoMath.angleDiff(headingDeg, it.bearing)) <= 100.0 }

    private fun chooseNext(cur: DirectedSegment, heading: Double, respectOneway: Boolean): DirectedSegment? {
        var best: DirectedSegment? = null
        var bestCost = Double.MAX_VALUE
        for (c in graph.outgoing(cur.endNode, respectOneway)) {
            if (c.seg.id == cur.seg.id) continue // без розвороту
            val dh = abs(GeoMath.angleDiff(heading, c.bearing))
            if (dh > 80.0) continue
            val cost = dh + 0.25 * abs(GeoMath.angleDiff(cur.bearing, c.bearing))
            if (cost < bestCost) { bestCost = cost; best = c }
        }
        return best
    }
}
