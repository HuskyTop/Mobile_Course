package ua.kursova.deadreckoning.ui

import android.app.Application
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import ua.kursova.deadreckoning.data.Geocoder
import ua.kursova.deadreckoning.data.GpsSource
import ua.kursova.deadreckoning.data.Place
import ua.kursova.deadreckoning.data.ImuSource
import ua.kursova.deadreckoning.data.RoadRepository
import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.geo.LocalProjection
import ua.kursova.deadreckoning.domain.geo.Xy
import ua.kursova.deadreckoning.domain.nav.GpsFix
import ua.kursova.deadreckoning.domain.nav.NavState
import ua.kursova.deadreckoning.domain.nav.NavigationEngine
import ua.kursova.deadreckoning.domain.road.RoadGraph
import ua.kursova.deadreckoning.domain.sim.PlannedRoute
import ua.kursova.deadreckoning.domain.sim.RoutePlanner
import ua.kursova.deadreckoning.domain.sim.TripSimulator
import kotlin.math.hypot

enum class Screen { HOME, DRIVE, DEMO }
enum class RoadsStatus { NONE, LOADING, READY, ERROR }

/** Дані маршруту для малювання; звичайний клас, щоб StateFlow не порівнював тисячі точок. */
class DemoRoute(val route: List<LatLon>, val tunnel: List<LatLon>, val lengthM: Double, val tunnelM: Double)
class RouteDraw(val points: List<LatLon>)

data class DemoUi(
    val route: DemoRoute,
    val truth: LatLon,
    val truthHeading: Double,
    val progress: Double,
    val errorM: Double,
    val maxErrorM: Double,
    val meanErrorM: Double,
    val exitErrorM: Double?,
    val noGps: Boolean,
    val playing: Boolean,
    val multiplier: Int,
    val finished: Boolean
)

/** Маршрут до обраного місця під час реальної поїздки. */
data class TripInfo(val destName: String, val route: RouteDraw, val remainingM: Double, val arrived: Boolean = false)

data class SearchUi(val loading: Boolean = false, val results: List<Place> = emptyList(), val message: String? = null)

data class UiState(
    val screen: Screen = Screen.HOME,
    val nav: NavState? = null,
    val jammed: Boolean = false,
    val headingUp: Boolean = true,
    val roads: RoadsStatus = RoadsStatus.NONE,
    val segments: Int = 0,
    val imuAvailable: Boolean = true,
    val hint: String? = null,
    val demo: DemoUi? = null,
    val trip: TripInfo? = null,
    val search: SearchUi = SearchUi(),
    val busy: String? = null,
    val myLoc: LatLon? = null,
    val plan: PlanUi? = null,
    val recenter: Int = 0
)

/** Планування маршруту на головній мапі: ціль, власний старт (null = моє місце), маршрут-попередній перегляд. */
data class PlanUi(
    val dest: Place,
    val start: LatLon? = null,
    val pickingStart: Boolean = false,
    val route: RouteDraw? = null,
    val lengthM: Double = 0.0,
    val warning: String? = null
)

private class UserMessage(msg: String) : Exception(msg)
private class Prepared(val graph: RoadGraph, val proj: LocalProjection, val route: PlannedRoute, val origin: LatLon, val missing: Int = 0)

class NavViewModel(app: Application) : AndroidViewModel(app) {
    private val imu = ImuSource(app.getSystemService(SensorManager::class.java))
    private val gps = GpsSource(app.getSystemService(LocationManager::class.java))
    private val repo = RoadRepository(app.cacheDir)
    private val geocoder = Geocoder()

    private val jobs = mutableListOf<Job>()
    private var searchJob: Job? = null
    private var engine: NavigationEngine? = null
    private var loadedCells: List<Pair<Int, Int>>? = null
    private var loading = false
    private var retryAt = 0L

    private var demoPlaying = true
    private var demoMult = 2
    private var demoCache: Prepared? = null
    private var lastSim: Prepared? = null

    // поточний маршрут реальної поїздки
    private var tripRoute: PlannedRoute? = null
    private var tripGraph: RoadGraph? = null
    private var tripProj: LocalProjection? = null
    private var tripDest: LatLon? = null
    private var lastTrack = 0L
    private var lastReroute = 0L
    private var offCount = 0
    private var rerouting = false

    private val _ui = MutableStateFlow(UiState(imuAvailable = imu.available))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private fun stopAll() {
        locJob?.cancel()
        jobs.forEach { it.cancel() }
        jobs.clear()
        engine = null
        loadedCells = null
        loading = false
        retryAt = 0L
        tripRoute = null; tripGraph = null; tripProj = null; tripDest = null
        offCount = 0; rerouting = false
    }

    private fun reset(screen: Screen) {
        val o = _ui.value
        _ui.value = UiState(screen = screen, headingUp = o.headingUp, imuAvailable = imu.available, search = o.search, myLoc = o.myLoc, recenter = o.recenter)
    }

    fun openHome() {
        stopAll()
        previewP = null
        reset(Screen.HOME)
        startLocating()
    }

    // ---------------- моє місце на головній мапі ----------------

    private var locPermitted = false
    private var locJob: Job? = null
    private var previewP: Prepared? = null

    fun onPermission(granted: Boolean) {
        locPermitted = granted
        if (granted && _ui.value.screen == Screen.HOME) startLocating()
    }

    private fun startLocating() {
        if (!locPermitted) return
        locJob?.cancel()
        locJob = gps.fixes().onEach { f -> _ui.update { it.copy(myLoc = LatLon(f.lat, f.lon)) } }.launchIn(viewModelScope)
    }

    fun recenter() = _ui.update { it.copy(recenter = it.recenter + 1) }

    private fun fail(prefix: String, ex: Exception) {
        _ui.update { it.copy(screen = Screen.HOME, busy = null, hint = "$prefix${ex.message}") }
        startLocating()
    }

    // ---------------- пошук місця ----------------

    fun search(query: String) {
        val q = query.trim()
        if (q.length < 2) return
        searchJob?.cancel()
        _ui.update { it.copy(search = SearchUi(loading = true)) }
        searchJob = viewModelScope.launch {
            try {
                val r = geocoder.search(q, _ui.value.myLoc)
                _ui.update { it.copy(search = SearchUi(results = r, message = if (r.isEmpty()) "Нічого не знайдено" else null)) }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                _ui.update { it.copy(search = SearchUi(message = "Пошук не вдався: ${ex.message}")) }
            }
        }
    }

    fun pick(p: Place) {
        previewP = null
        _ui.update { it.copy(plan = PlanUi(dest = p), search = SearchUi(), hint = null) }
    }

    fun cancelPlan() {
        previewP = null
        _ui.update { it.copy(plan = null) }
    }

    fun beginPickStart() = _ui.update { it.copy(plan = it.plan?.copy(pickingStart = true)) }
    fun startFromMyLocation() {
        previewP = null
        _ui.update { it.copy(plan = it.plan?.copy(start = null, pickingStart = false, route = null, warning = null)) }
    }

    /** Торкання мапи: якщо обирається старт — ставимо його. */
    fun mapTap(p: LatLon) {
        val pl = _ui.value.plan ?: return
        if (!pl.pickingStart) return
        previewP = null
        _ui.update { it.copy(plan = pl.copy(start = p, pickingStart = false, route = null, warning = null)) }
    }

    /** Довге натискання: ставить старт (під час вибору старту) або нову ціль. */
    fun mapLongPress(p: LatLon) {
        val pl = _ui.value.plan
        if (pl?.pickingStart == true) return mapTap(p)
        previewP = null
        val place = Place("Точка на мапі", "%.5f, %.5f".format(java.util.Locale.US, p.lat, p.lon), p)
        _ui.update { it.copy(plan = PlanUi(dest = place, start = pl?.start), search = SearchUi(), hint = null) }
    }

    /** Будує маршрут від старту до цілі й показує його на мапі. */
    fun buildRoute() {
        val pl = _ui.value.plan ?: return
        val origin = pl.start ?: _ui.value.myLoc
        if (origin == null) {
            _ui.update { it.copy(hint = "Ваше місце невідоме. Дозвольте геолокацію або поставте старт на мапі.") }
            return
        }
        _ui.update { it.copy(busy = "Готуємо маршрут…", hint = null) }
        jobs += viewModelScope.launch {
            try {
                val p = prepare(origin, pl.dest.pos)
                previewP = p
                val warn = if (p.missing > 0) "Частину доріг не завантажено (${p.missing}) — маршрут може бути неточним. Повторіть пізніше." else null
                _ui.update {
                    it.copy(busy = null, plan = it.plan?.copy(route = RouteDraw(p.route.points.map { q -> p.proj.toLatLon(q) }), lengthM = p.route.length, warning = warn))
                }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                _ui.update { it.copy(busy = null, hint = ex.message) }
            }
        }
    }

    /** Реальна поїздка за побудованим маршрутом. */
    fun go() {
        val p = previewP ?: return
        val dest = _ui.value.plan?.dest ?: return
        val start = _ui.value.plan?.start
        val my = _ui.value.myLoc
        if (start != null && (my == null || ua.kursova.deadreckoning.domain.geo.GeoMath.distance(my, start) > 500.0)) {
            _ui.update { it.copy(hint = "Ви не на місці старту. Оберіть «Моє місце» як старт або скористайтесь симуляцією.") }
            return
        }
        stopAll()
        beginRouteDrive(p, dest)
    }

    /** Симуляція поїздки за побудованим маршрутом. */
    fun simulatePlan() {
        val p = previewP ?: return
        stopAll()
        reset(Screen.DEMO)
        demoPlaying = true
        demoMult = 4
        jobs += viewModelScope.launch { runSim(p) }
    }

    fun cancelBusy() {
        stopAll()
        _ui.update { it.copy(busy = null) }
    }

    // ---------------- підготовка маршруту ----------------

    private suspend fun prepare(origin: LatLon, dest: LatLon): Prepared {
        val proj = LocalProjection(origin)
        val pad = 0.01 // запас, щоб об'їзди теж були в графі
        val cells = repo.cellsFor(minOf(origin.lat, dest.lat) - pad, minOf(origin.lon, dest.lon) - pad, maxOf(origin.lat, dest.lat) + pad, maxOf(origin.lon, dest.lon) + pad)
        if (cells.size > 90) throw UserMessage("Місце задалеко. Оберіть ціль ближче (до ≈ 20 км).")
        val loaded = repo.loadAll(cells) { done, total -> _ui.update { it.copy(busy = "Завантаження доріг: $done з $total") } }
        val data = loaded.data
        _ui.update { it.copy(busy = "Прокладаємо маршрут…") }
        val graph = withContext(Dispatchers.Default) { RoadGraph.fromOsm(proj, data) }
        val route = withContext(Dispatchers.Default) { RoutePlanner.route(graph, proj.toXy(origin), proj.toXy(dest)) }
            ?: throw UserMessage(
                if (loaded.missing > 0) "Не вдалося завантажити ${loaded.missing} з ${cells.size} ділянок доріг (${repo.lastError ?: "помилка сервера"}). Спробуйте ще раз: уже завантажене збережено."
                else "Маршрут не знайдено: поруч немає дороги або вона не з'єднана з метою."
            )
        return Prepared(graph, proj, route, origin, loaded.missing)
    }

    // ---------------- реальна поїздка за маршрутом ----------------

    private fun beginRouteDrive(p: Prepared, dest: Place) {
        val e = NavigationEngine(p.proj, p.origin)
        e.setRoads(p.graph)
        engine = e
        tripRoute = p.route; tripGraph = p.graph; tripProj = p.proj; tripDest = dest.pos
        lastTrack = 0L; lastReroute = SystemClock.elapsedRealtime(); offCount = 0
        reset(Screen.DRIVE)
        _ui.update {
            it.copy(
                roads = RoadsStatus.READY, segments = p.graph.segments.size,
                trip = TripInfo(dest.title, RouteDraw(p.route.points.map { q -> p.proj.toLatLon(q) }), p.route.length)
            )
        }
        e.setGpsJammed(false)
        jobs += e.state.onEach { s -> _ui.update { it.copy(nav = s) }; trackRoute(s) }.launchIn(viewModelScope)
        jobs += gps.fixes().onEach { e.onGpsFix(it) }.launchIn(viewModelScope)
        jobs += imu.samples().onEach { e.onImu(it) }.launchIn(viewModelScope)
    }

    private fun trackRoute(s: NavState) {
        val route = tripRoute ?: return
        val proj = tripProj ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrack < 500) return
        lastTrack = now
        val (d, along) = route.project(proj.toXy(s.position))
        val remaining = (route.length - along).coerceAtLeast(0.0)
        offCount = if (d > 60.0) offCount + 1 else 0
        if (offCount >= 4 && !rerouting && now - lastReroute > 10_000) reroute(s.position)
        _ui.update { it.copy(trip = it.trip?.copy(remainingM = remaining, arrived = remaining < 30.0)) }
    }

    private fun reroute(from: LatLon) {
        val g = tripGraph ?: return
        val proj = tripProj ?: return
        val dest = tripDest ?: return
        rerouting = true
        lastReroute = SystemClock.elapsedRealtime()
        jobs += viewModelScope.launch {
            val r = withContext(Dispatchers.Default) { RoutePlanner.route(g, proj.toXy(from), proj.toXy(dest)) }
            rerouting = false
            offCount = 0
            if (r != null) {
                tripRoute = r
                _ui.update { it.copy(trip = it.trip?.copy(route = RouteDraw(r.points.map { q -> proj.toLatLon(q) }), remainingM = r.length, arrived = false)) }
            }
        }
    }

    // ---------------- вільна їзда без маршруту ----------------

    fun startDrive() {
        stopAll()
        reset(Screen.DRIVE)
        jobs += gps.fixes().onEach { onFix(it) }.launchIn(viewModelScope)
        jobs += imu.samples().onEach { engine?.onImu(it) }.launchIn(viewModelScope)
    }

    private fun onFix(f: GpsFix) {
        if (engine == null) {
            if (f.accuracy > 50.0) return
            // стартова точка = перше надійне положення GPS
            val origin = LatLon(f.lat, f.lon)
            val e = NavigationEngine(LocalProjection(origin), origin)
            engine = e
            jobs += e.state.onEach { s -> _ui.update { it.copy(nav = s) } }.launchIn(viewModelScope)
            e.setGpsJammed(_ui.value.jammed)
        }
        engine?.onGpsFix(f)
        maybeLoadRoads(LatLon(f.lat, f.lon))
    }

    private fun maybeLoadRoads(p: LatLon) {
        val e = engine ?: return
        val cells = repo.cellsAround(p, 0.006)
        if (cells == loadedCells || loading || SystemClock.elapsedRealtime() < retryAt) return
        loading = true
        _ui.update { it.copy(roads = RoadsStatus.LOADING) }
        jobs += viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.IO) { repo.loadAll(cells) { _, _ -> }.data }
                val graph = withContext(Dispatchers.Default) { RoadGraph.fromOsm(e.projection, data) }
                e.setRoads(graph)
                loadedCells = cells
                _ui.update { it.copy(roads = RoadsStatus.READY, segments = graph.segments.size) }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                retryAt = SystemClock.elapsedRealtime() + 30_000
                _ui.update { it.copy(roads = RoadsStatus.ERROR) }
            } finally {
                loading = false
            }
        }
    }

    // ---------------- симуляція поїздки ----------------

    /** Готова симуляція: старт у вашому місці (якщо невідоме — Київ), маршрут ≈ 2 км. */
    fun startDemo() {
        val origin = _ui.value.myLoc ?: KYIV_START
        stopAll()
        previewP = null
        reset(Screen.DEMO)
        demoPlaying = true
        demoMult = 2
        _ui.update { it.copy(busy = "Готуємо симуляцію…") }
        jobs += viewModelScope.launch {
            try {
                val o = origin
                var c = demoCache?.takeIf { ua.kursova.deadreckoning.domain.geo.GeoMath.distance(it.origin, o) < 300.0 }
                if (c == null) {
                    val proj = LocalProjection(o)
                    val cells = repo.cellsAround(o, 0.02)
                    val data = repo.loadAll(cells) { d, t -> _ui.update { it.copy(busy = "Завантаження доріг: $d з $t") } }.data
                    val graph = withContext(Dispatchers.Default) { RoadGraph.fromOsm(proj, data) }
                    val route = RoutePlanner.plan(graph, proj.toXy(o), 2000.0)
                        ?: throw UserMessage("маршрут не знайдено")
                    c = Prepared(graph, proj, route, o)
                    demoCache = c
                }
                runSim(c)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                fail("Не вдалося підготувати симуляцію: ", ex)
            }
        }
    }

    private suspend fun runSim(p: Prepared) = coroutineScope {
        lastSim = p
        val graph = p.graph; val proj = p.proj; val route = p.route
        val e = NavigationEngine(proj, proj.toLatLon(route.points.first()))
        e.setRoads(graph)
        engine = e
        // ділянка без GPS: починається на 30 % шляху і триває не більше 700 м
        val from = 0.30
        val to = from + minOf(0.35, 700.0 / route.length)
        val sim = TripSimulator(proj, route, tunnelFrom = from, tunnelTo = to)
        val drawRoute = DemoRoute(
            route.points.map { proj.toLatLon(it) },
            route.slice(sim.tunnelStartS, sim.tunnelEndS).map { proj.toLatLon(it) },
            route.length, sim.tunnelEndS - sim.tunnelStartS
        )
        _ui.update { it.copy(busy = null, roads = RoadsStatus.READY, segments = graph.segments.size) }
        launch { e.state.collect { s -> _ui.update { it.copy(nav = s) } } }

        var errSum = 0.0
        var errN = 0
        var errMax = 0.0
        var exitErr: Double? = null
        var sawNoGps = false
        var finished = false
        var last: ua.kursova.deadreckoning.domain.sim.SimStep? = null

        while (isActive) {
            if (demoPlaying && !finished) {
                repeat(5 * demoMult) {
                    val st = sim.step()
                    val est = proj.toXy(e.position)
                    val err = hypot(est.x - st.truth.x, est.y - st.truth.y)
                    if (st.noGps || _ui.value.jammed) { errSum += err; errN++; errMax = maxOf(errMax, err) }
                    if (st.noGps) sawNoGps = true
                    if (st.fix != null && sawNoGps && !st.noGps) { exitErr = err; sawNoGps = false }
                    st.fix?.let { e.onGpsFix(it) }
                    e.onImu(st.imu)
                    last = st
                    if (st.finished) finished = true
                }
            }
            val st = last
            if (st != null) {
                val est = proj.toXy(e.position)
                val err = hypot(est.x - st.truth.x, est.y - st.truth.y)
                _ui.update {
                    it.copy(demo = DemoUi(
                        route = drawRoute, truth = proj.toLatLon(st.truth), truthHeading = st.truthHeadingDeg,
                        progress = st.progress, errorM = err, maxErrorM = errMax,
                        meanErrorM = if (errN > 0) errSum / errN else 0.0, exitErrorM = exitErr,
                        noGps = st.noGps || it.jammed, playing = demoPlaying, multiplier = demoMult, finished = finished
                    ))
                }
            }
            delay(100)
        }
    }

    fun demoTogglePlay() { demoPlaying = !demoPlaying; _ui.update { s -> s.copy(demo = s.demo?.copy(playing = demoPlaying)) } }
    fun demoSpeed(m: Int) { demoMult = m; _ui.update { s -> s.copy(demo = s.demo?.copy(multiplier = m)) } }

    /** Той самий маршрут ще раз — без повторного завантаження доріг. */
    fun demoRestart() {
        val p = lastSim ?: return startDemo()
        stopAll()
        reset(Screen.DEMO)
        demoPlaying = true
        jobs += viewModelScope.launch { runSim(p) }
    }

    // ---------------- спільні дії водія ----------------

    fun speed(deltaKmh: Double) { engine?.adjustSpeed(deltaKmh) }
    fun nudge(meters: Double) { engine?.nudgeAlong(meters) }

    fun snap() {
        val ok = engine?.snapToRoad() ?: false
        _ui.update { it.copy(hint = if (ok) null else "Дорогу поруч не знайдено") }
    }

    fun setJammed(v: Boolean) {
        engine?.setGpsJammed(v)
        _ui.update { it.copy(jammed = v) }
    }

    fun setHeadingUp(v: Boolean) = _ui.update { it.copy(headingUp = v) }
    fun dismissHint() = _ui.update { it.copy(hint = null) }

    private companion object {
        /** Запасний старт симуляції, якщо місце невідоме. */
        val KYIV_START = LatLon(50.4501, 30.5234)
    }
}
