package ua.kursova.deadreckoning.domain.nav

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ua.kursova.deadreckoning.domain.geo.GeoMath
import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.geo.LocalProjection
import ua.kursova.deadreckoning.domain.geo.Xy
import ua.kursova.deadreckoning.domain.road.MapMatcher
import ua.kursova.deadreckoning.domain.road.Match
import ua.kursova.deadreckoning.domain.road.RoadGraph
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Інерційна навігація (dead reckoning) з прив'язкою до дороги.
 *  - курс: інтегрування гіроскопа навколо вертикалі (вертикаль — з датчика гравітації, тож орієнтація телефона неважлива);
 *  - швидкість: інтегрування поздовжнього прискорення, початкові значення та зміщення нуля — з GPS;
 *  - позиція: рух уздовж дороги (map matching), на перехрестях вибір гілки за курсом;
 *  - GPS (коли є) виправляє позицію, швидкість і курс.
 * Усі виклики мають надходити з одного потоку.
 */
class NavigationEngine(val projection: LocalProjection, start: LatLon) {
    private var pos: Xy = projection.toXy(start)
    private var heading = 0.0
    private var headingKnown = false
    private var speed = 0.0
    private var match: Match? = null
    private var matcher: MapMatcher? = null

    private var jammed = false
    private var lastFixT = NEVER
    private var lastAccuracy = 30.0
    private var lastFixSpeed: Double? = null
    private var nowT = 0.0
    private var lastImuT = Double.NaN
    private var distSinceFix = 0.0
    private var bias = 0.0
    private var accAlongSum = 0.0
    private var accN = 0
    private var yawAbsSum = 0.0
    private var lastPublishT = -1.0
    private var lastSnapT = -1.0
    private val calibrator = OrientationCalibrator()
    private var junctionNode: Long? = null
    private var junctionIncoming = -1
    private class Junction(val node: Long, val incoming: Int, val odo: Double)
    private val recent = ArrayList<Junction>()
    private var odo = 0.0
    private var mismatchT = 0.0

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<NavState> = _state.asStateFlow()

    /** Поточна оцінка позиції без затримки публікації стану. */
    val position: LatLon get() = projection.toLatLon(pos)

    fun setRoads(graph: RoadGraph?) {
        require(graph == null || graph.projection === projection) { "Граф має бути побудований у проєкції рушія" }
        matcher = graph?.let { MapMatcher(it) }
        match = null
        recent.clear()
        if (headingKnown && speed > 1.5) trySnap(false)
        publish()
    }

    /** Імітація глушіння: фікси GPS ігноруються. */
    fun setGpsJammed(value: Boolean) {
        jammed = value
        publish()
    }

    fun onGpsFix(fix: GpsFix) {
        if (jammed) return
        nowT = max(nowT, fix.t)
        if (fix.accuracy > MAX_ACCURACY) return

        val dtFix = fix.t - lastFixT
        val prevSpeed = lastFixSpeed
        val straight = accN > 0 && yawAbsSum / accN < CAL_MAX_YAW // у повороті відцентрове прискорення спотворює калібрування
        if (lastFixT > NEVER / 2 && dtFix in 0.3..3.0 && fix.speed != null && prevSpeed != null && accN > 0 && straight) {
            val dvdt = (fix.speed - prevSpeed) / dtFix
            calibrator.finishInterval(dvdt)
            if (calibrator.ready && abs(dvdt) < 6.0) {
                bias += 0.2 * ((accAlongSum / accN - dvdt) - bias)
            }
        } else {
            calibrator.discardInterval()
        }
        accAlongSum = 0.0
        accN = 0
        yawAbsSum = 0.0

        lastFixT = fix.t
        lastAccuracy = fix.accuracy
        lastFixSpeed = fix.speed
        distSinceFix = 0.0
        pos = projection.toXy(LatLon(fix.lat, fix.lon))
        fix.speed?.let { speed = it }
        if (fix.bearing != null && (fix.speed ?: 0.0) > 2.5) {
            heading = GeoMath.normalize(fix.bearing)
            headingKnown = true
        }
        val mt = matcher
        if (mt != null) {
            val m = mt.snap(pos, if (headingKnown) heading else null, match)
            if (m != null && m.lateral <= SNAP_MAX) { match = m; pos = m.xy } else match = null
        }
        recent.clear()
        mismatchT = 0.0
        publish()
    }

    fun onImu(s: ImuSample) {
        nowT = s.t
        val dt = if (lastImuT.isNaN()) 0.0 else s.t - lastImuT
        lastImuT = s.t
        if (dt <= 0.0 || dt > 0.5 || s.gravity.norm() < 1.0) return

        val up = s.gravity.normalized()
        val yawRateDeg = Math.toDegrees(s.gyro.dot(up)) // проти годинникової — «+»
        val aH = s.linear - up * s.linear.dot(up)
        val f = calibrator.forward
        val aLongRaw = if (f != null) s.linear.dot(f) else 0.0
        calibrator.accumulate(aH)
        accAlongSum += aLongRaw
        yawAbsSum += abs(yawRateDeg)
        accN++

        heading = GeoMath.normalize(heading - yawRateDeg * dt) // курс росте за годинниковою
        var a = aLongRaw - bias
        if (abs(a) < ACCEL_DEADBAND) a = 0.0
        val vOld = speed
        speed = max(0.0, speed + a * dt)
        val step = (vOld + speed) / 2.0 * dt
        if (step > 0.0) {
            odo += step
            move(step)
            distSinceFix += step
        }
        val mt = match
        if (mt != null && abs(yawRateDeg) < 4.0 && speed > 2.0) {
            val dh = GeoMath.angleDiff(heading, mt.dir.bearing)
            if (abs(dh) < 30.0) { // на прямій ділянці дорога виправляє дрейф гіроскопа
                heading = GeoMath.normalize(heading + dh * minOf(1.0, 0.6 * dt))
                mismatchT = 0.0
            } else if (abs(dh) > 45.0) { // курс стабільно не збігається з дорогою — повертали, а гілку обрано хибно
                mismatchT += dt
                if (mismatchT > 1.5) { retroSnap(); mismatchT = 0.0 }
            }
        } else mismatchT = 0.0
        if (nowT - lastPublishT >= 0.2) publish()
    }

    // ---- ручні корекції користувача ----

    fun nudgeAlong(meters: Double) {
        val mt = match
        val m = matcher
        if (mt != null && m != null) {
            val nm = if (meters >= 0) m.advance(mt, meters, heading).match else m.retreat(mt, -meters, heading)
            match = nm
            pos = nm.xy
        } else {
            pos = Xy(pos.x + meters * sin(Math.toRadians(heading)), pos.y + meters * cos(Math.toRadians(heading)))
        }
        publish()
    }

    fun adjustSpeed(deltaKmh: Double) {
        speed = max(0.0, speed + deltaKmh / 3.6)
        publish()
    }

    /** Повторна прив'язка до найближчої дороги (напрямок — за курсом, якщо він відомий). */
    fun snapToRoad(): Boolean {
        val ok = trySnap(true)
        publish()
        return ok
    }

    // ---- внутрішнє ----

    private fun move(step: Double) {
        val mt = match
        val m = matcher
        if (mt != null && m != null) {
            val r = m.advance(mt, step, heading)
            pos = r.match.xy
            if (r.leftover > 0.0) { // дорога скінчилась або немає відповідної гілки
                match = null
                junctionNode = null
                pos = Xy(pos.x + r.leftover * sin(Math.toRadians(heading)), pos.y + r.leftover * cos(Math.toRadians(heading)))
            } else {
                match = r.match
                if (!r.match.dir.sameAs(mt.dir)) { // щойно проїхали вузол
                    junctionNode = r.match.dir.startNode
                    junctionIncoming = mt.dir.seg.id
                    recent.add(Junction(junctionNode!!, junctionIncoming, odo - r.match.offset))
                    recent.removeAll { it.odo < odo - 300.0 }
                }
                reconsiderJunction()
            }
        } else {
            pos = Xy(pos.x + step * sin(Math.toRadians(heading)), pos.y + step * cos(Math.toRadians(heading)))
            if (m != null && headingKnown && speed > 1.5 && nowT - lastSnapT > 0.5) {
                lastSnapT = nowT
                trySnap(false)
            }
        }
    }

    /**
     * Курс на самому перехресті ще не відображає поворот, тому вибір гілки уточнюється,
     * поки авто не від'їхало від вузла на JUNCTION_WINDOW метрів.
     */
    private fun reconsiderJunction() {
        val node = junctionNode ?: return
        val mt = match ?: return
        val m = matcher ?: return
        if (mt.dir.startNode != node || mt.offset > JUNCTION_WINDOW) { junctionNode = null; return }
        val best = m.bestBranch(node, junctionIncoming, heading) ?: return
        if (best.sameAs(mt.dir)) return
        val cur = abs(GeoMath.angleDiff(heading, mt.dir.bearing))
        val cand = abs(GeoMath.angleDiff(heading, best.bearing))
        if (cand + 10.0 < cur) {
            match = Match(best, minOf(mt.offset, best.length), 0.0)
            pos = match!!.xy
        }
    }

    /**
     * Курс не збігається з дорогою. Можливі дві причини: ми вже проїхали вузол і обрали хибну гілку
     * (оцінка попереду) або ще не доїхали до вузла повороту (оцінка позаду). Обираємо ближче виправлення.
     */
    private fun retroSnap() {
        val m = matcher ?: return
        val mt = match ?: return
        var best: Match? = null
        var bestCost = Double.MAX_VALUE
        fun consider(node: Long, incoming: Int, cost: Double, offset: Double) {
            val br = m.bestBranch(node, incoming, heading) ?: return
            if (abs(GeoMath.angleDiff(heading, br.bearing)) > 30.0 || br.sameAs(mt.dir)) return
            if (cost < bestCost) { bestCost = cost; best = Match(br, minOf(offset, br.length), 0.0) }
        }
        val remaining = mt.dir.length - mt.offset
        if (remaining <= UPCOMING_WINDOW) consider(mt.dir.endNode, mt.dir.seg.id, remaining, 0.0)
        for (rec in recent) {
            val since = odo - rec.odo
            if (since in 0.0..PASSED_WINDOW) consider(rec.node, rec.incoming, since, since)
        }
        val found = best
        if (found != null) {
            match = found
            pos = found.xy
            junctionNode = null
        } else match = null // нічого не підійшло: вільний рух і повторна прив'язка
    }

    private fun trySnap(force: Boolean): Boolean {
        val mt = matcher ?: return false
        val m = mt.snap(pos, if (headingKnown) heading else null, match) ?: return false
        if (m.lateral > SNAP_MAX) return false
        match = m
        pos = m.xy
        if (force && !headingKnown) { heading = m.dir.bearing; headingKnown = true }
        return true
    }

    private fun mode() = if (!jammed && nowT - lastFixT < GPS_TIMEOUT) NavMode.GPS else NavMode.INERTIAL

    private fun publish() {
        lastPublishT = nowT
        _state.value = snapshot()
    }

    private fun snapshot(): NavState {
        val md = mode()
        val mt = match
        return NavState(
            position = projection.toLatLon(pos),
            headingDeg = heading,
            speedKmh = speed * 3.6,
            mode = md,
            onRoad = mt != null,
            roadName = mt?.dir?.seg?.name,
            roadSegment = mt?.let { listOf(projection.toLatLon(it.dir.start), projection.toLatLon(it.dir.end)) } ?: emptyList(),
            uncertaintyM = if (md == NavMode.GPS) lastAccuracy else lastAccuracy + 0.03 * distSinceFix,
            secondsWithoutGps = if (md == NavMode.GPS) 0.0 else if (lastFixT < NEVER / 2) 0.0 else nowT - lastFixT,
            calibrated = calibrator.ready
        )
    }

    private companion object {
        const val NEVER = -1e9
        const val GPS_TIMEOUT = 3.0
        const val MAX_ACCURACY = 30.0
        const val SNAP_MAX = 25.0
        const val ACCEL_DEADBAND = 0.08
        const val JUNCTION_WINDOW = 35.0
        const val CAL_MAX_YAW = 3.0
        const val UPCOMING_WINDOW = 45.0
        const val PASSED_WINDOW = 60.0
    }
}
