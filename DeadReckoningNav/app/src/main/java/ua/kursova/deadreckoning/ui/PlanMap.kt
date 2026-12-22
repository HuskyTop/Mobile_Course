package ua.kursova.deadreckoning.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Overlay
import ua.kursova.deadreckoning.domain.geo.LatLon
import java.io.File

/** Лише початковий вигляд мапи, поки місце ще невідоме. */
private val KYIV_CENTER = LatLon(50.4501, 30.5234)

/** Малює маршрут-попередній перегляд, «моє місце», старт (A) і ціль (B). */
private class PlanOverlay(private val d: Float) : Overlay() {
    var me: LatLon? = null
    var start: LatLon? = null
    var dest: LatLon? = null
    var route: List<LatLon>? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 3f * d }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.rgb(66, 133, 244) }
    private val casing = Paint(line).apply { strokeWidth = 12f * d; color = Color.WHITE }
    private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 13f * d; textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    private fun px(mv: MapView, p: LatLon) = mv.projection.toPixels(GeoPoint(p.lat, p.lon), Point())

    private fun badge(c: Canvas, mv: MapView, p: LatLon, color: Int, text: String) {
        val q = px(mv, p)
        fill.color = color
        c.drawCircle(q.x.toFloat(), q.y.toFloat(), 14f * d, fill)
        c.drawCircle(q.x.toFloat(), q.y.toFloat(), 14f * d, ring)
        c.drawText(text, q.x.toFloat(), q.y + 4.5f * d, letter)
    }

    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        route?.takeIf { it.size > 1 }?.let { pts ->
            val path = Path()
            pts.forEachIndexed { i, p -> val q = px(mv, p); if (i == 0) path.moveTo(q.x.toFloat(), q.y.toFloat()) else path.lineTo(q.x.toFloat(), q.y.toFloat()) }
            c.drawPath(path, casing)
            c.drawPath(path, line)
        }
        me?.let {
            val q = px(mv, it)
            fill.color = Color.argb(50, 0, 122, 255)
            c.drawCircle(q.x.toFloat(), q.y.toFloat(), 26f * d, fill)
            fill.color = Color.rgb(0, 122, 255)
            c.drawCircle(q.x.toFloat(), q.y.toFloat(), 9f * d, fill)
            c.drawCircle(q.x.toFloat(), q.y.toFloat(), 9f * d, ring)
        }
        start?.let { badge(c, mv, it, Color.rgb(30, 158, 74), "A") }
        dest?.let { badge(c, mv, it, Color.rgb(220, 40, 40), "B") }
    }
}

private class Camera {
    var initialised = false
    var lastDest: Any? = null
    var lastRoute: Any? = null
    var lastRecenter = 0
    var lastStart: LatLon? = null
}

@Composable
fun PlanMap(
    myLoc: LatLon?, plan: PlanUi?, recenter: Int,
    onTap: (LatLon) -> Unit, onLongPress: (LatLon) -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val overlay = remember { PlanOverlay(ctx.resources.displayMetrics.density) }
    val cam = remember { Camera() }
    val tap = remember { arrayOf<(LatLon) -> Unit>({}) }
    val long = remember { arrayOf<(LatLon) -> Unit>({}) }
    tap[0] = onTap
    long[0] = onLongPress
    val mapView = remember {
        Configuration.getInstance().apply {
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.filesDir, "osmdroid")
            osmdroidTileCache = File(ctx.cacheDir, "osmdroid_tiles")
        }
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            controller.setZoom(13.0)
            controller.setCenter(GeoPoint(KYIV_CENTER.lat, KYIV_CENTER.lon))
            overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean { p?.let { tap[0](LatLon(it.latitude, it.longitude)) }; return true }
                override fun longPressHelper(p: GeoPoint?): Boolean { p?.let { long[0](LatLon(it.latitude, it.longitude)) }; return true }
            }))
            overlays.add(overlay)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); mapView.onDetach() }
    }
    AndroidView(factory = { mapView }, modifier = modifier, update = { mv ->
        overlay.me = myLoc
        overlay.start = plan?.start
        overlay.dest = plan?.dest?.pos
        overlay.route = plan?.route?.points

        // перше визначення місця — центруємо мапу на ньому
        if (!cam.initialised && myLoc != null) {
            cam.initialised = true
            mv.controller.setZoom(16.0); mv.controller.setCenter(GeoPoint(myLoc.lat, myLoc.lon))
        }
        if (recenter != cam.lastRecenter) {
            cam.lastRecenter = recenter
            val t = myLoc ?: KYIV_CENTER
            mv.controller.animateTo(GeoPoint(t.lat, t.lon), 16.0, null)
        }
        val dest = plan?.dest
        if (dest !== cam.lastDest) {
            cam.lastDest = dest
            if (dest != null) mv.controller.animateTo(GeoPoint(dest.pos.lat, dest.pos.lon), 15.5, null)
        }
        val st = plan?.start
        if (st != cam.lastStart) {
            cam.lastStart = st
            if (st != null) mv.controller.animateTo(GeoPoint(st.lat, st.lon), 15.5, null)
        }
        val r = plan?.route
        if (r !== cam.lastRoute) {
            cam.lastRoute = r
            if (r != null && r.points.size > 1) {
                val box = BoundingBox.fromGeoPoints(r.points.map { GeoPoint(it.lat, it.lon) })
                mv.post { mv.zoomToBoundingBox(box, true, (80 * mv.resources.displayMetrics.density).toInt()) }
            }
        }
        mv.invalidate()
    })
}
