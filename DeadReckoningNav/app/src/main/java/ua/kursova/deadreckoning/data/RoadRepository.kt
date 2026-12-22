package ua.kursova.deadreckoning.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.Url
import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.road.OsmData
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.floor

interface OverpassApi {
    @GET
    suspend fun query(@Url url: String, @Query("data") data: String): ResponseBody
}

typealias Cell = Pair<Int, Int>

/**
 * Дороги завантажуються комірками 0.02° (≈ 2.2 × 1.4 км) з Overpass і кешуються у файлах:
 * вже відвідані райони працюють без інтернету. Якщо основний сервер перевантажений (HTTP 502/504),
 * запит повторюється на дзеркалах.
 */
class RoadRepository(private val cacheDir: File) {
    private val api: OverpassApi = Retrofit.Builder()
        .baseUrl("https://overpass-api.de/")
        .client(
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS).readTimeout(70, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().header("User-Agent", "DeadReckoningNav/1.0 (coursework)").build())
                }.build()
        )
        .build().create(OverpassApi::class.java)

    private var mirror = 0

    fun cellOf(p: LatLon): Cell = Pair(floor(p.lat / CELL).toInt(), floor(p.lon / CELL).toInt())

    /** Комірки, що перекривають прямокутник. */
    fun cellsFor(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): List<Cell> {
        val a = cellOf(LatLon(minLat, minLon))
        val b = cellOf(LatLon(maxLat, maxLon))
        val r = ArrayList<Cell>()
        for (i in a.first..b.first) for (j in a.second..b.second) r.add(Pair(i, j))
        return r
    }

    /** Комірки, яких торкається квадрат зі стороною 2·margin навколо точки (1–4 комірки). */
    fun cellsAround(p: LatLon, margin: Double): List<Cell> =
        cellsFor(p.lat - margin, p.lon - margin, p.lat + margin, p.lon + margin)

    private fun cached(cell: Cell) = File(cacheDir, "osmb_${cell.first}_${cell.second}.json")

    suspend fun load(cell: Cell): OsmData {
        val file = cached(cell)
        if (file.exists()) {
            try { return OverpassParser.parse(file.readText()) } catch (e: Exception) { file.delete() }
        }
        val q = OverpassParser.queryBox(cell.first * CELL - PAD, cell.second * CELL - PAD, (cell.first + 1) * CELL + PAD, (cell.second + 1) * CELL + PAD)
        var last: Exception? = null
        for (attempt in 0 until 4) {
            for (k in MIRRORS.indices) {
                val m = (mirror + k) % MIRRORS.size
                try {
                    val text = api.query(MIRRORS[m], q).use { it.string() }
                    val data = OverpassParser.parse(text) // перевірка перед записом у кеш
                    file.writeText(text)
                    mirror = m
                    return data
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    last = e
                }
            }
            // 429/504: сервер просить зачекати — даємо йому перепочити довше
            val busy = (last as? HttpException)?.code().let { it == 429 || it == 504 || it == 502 }
            delay(if (busy) 5000L * (attempt + 1) else 1000L * (attempt + 1))
        }
        val why = (last as? HttpException)?.let { "HTTP ${it.code()}" } ?: (last?.message ?: "невідома помилка")
        lastError = why
        throw IOException("сервери карт не відповідають ($why). Спробуйте за хвилину")
    }

    /** Остання причина збою — для повідомлення користувачу. */
    var lastError: String? = null
        private set

    /** Результат завантаження: дані та кількість комірок, які не вдалося отримати (вони не кешуються й будуть запитані знову). */
    class Loaded(val data: OsmData, val missing: Int)

    /** Завантажує комірки по черзі; збій однієї комірки не зупиняє решту. onProgress(готово, усього). */
    suspend fun loadAll(cells: List<Cell>, onProgress: (Int, Int) -> Unit): Loaded {
        val parts = ArrayList<OsmData>()
        var missing = 0
        cells.forEachIndexed { i, c ->
            onProgress(i, cells.size)
            val fromCache = cached(c).exists()
            try {
                parts.add(load(c))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                missing++
            }
            if (!fromCache) delay(600) // не навантажуємо публічний сервер
        }
        onProgress(cells.size, cells.size)
        if (parts.isEmpty()) throw IOException("сервери карт не відповідають (${lastError ?: "помилка"}). Спробуйте за хвилину")
        return Loaded(OsmData.merge(parts), missing)
    }

    private companion object {
        const val CELL = 0.02
        const val PAD = 0.002
        val MIRRORS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
        )
    }
}
