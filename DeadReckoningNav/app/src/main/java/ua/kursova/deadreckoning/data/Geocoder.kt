package ua.kursova.deadreckoning.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import ua.kursova.deadreckoning.domain.geo.LatLon
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Пошук місць через Nominatim (OpenStreetMap). Не частіше одного запиту на секунду — лише за натисканням «Знайти». */
class Geocoder {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", "DeadReckoningNav/1.0 (coursework)").build()) }
        .build()

    suspend fun search(query: String, near: LatLon? = null): List<Place> = withContext(Dispatchers.IO) {
        val url = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("addressdetails", "1")
            .addQueryParameter("limit", "6")
            .addQueryParameter("accept-language", "uk")
            .apply {
                // лише пріоритет результатам поблизу (не обмеження): шукати можна будь-де
                if (near != null) addQueryParameter("viewbox", "%.3f,%.3f,%.3f,%.3f".format(java.util.Locale.US, near.lon - 0.5, near.lat + 0.5, near.lon + 0.5, near.lat - 0.5))
            }
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("пошук недоступний (HTTP ${r.code})")
            GeocoderParser.parse(r.body!!.string())
        }
    }
}
