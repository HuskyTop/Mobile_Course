package ua.kursova.deadreckoning.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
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
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import ua.kursova.deadreckoning.domain.geo.GeoMath
import ua.kursova.deadreckoning.domain.geo.LatLon
import ua.kursova.deadreckoning.domain.nav.NavMode
import ua.kursova.deadreckoning.domain.nav.NavState
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Малює маршрут демо, позначку «справжнього» авто (зелена), оцінку застосунку (стрілка), коло похибки, слід і відрізок дороги.
 * Полотно вже повернуте MapView, тому стрілка повертається лише на курс.
 */
private class UserOverlay(private val d: Float) : Overlay() {
    var nav: NavState? = null
    var demo: DemoUi? = null
    var route: List<LatLon>? = null
    val trail = ArrayList<LatLon>()
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2.5f * d }
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * d; strokeCap = Paint.Cap.ROUND }
    private val road = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 9f * d; strokeCap = Paint.Cap.ROUND; color = Color.argb(90, 0, 150, 255) }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 7f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.argb(150, 90, 90, 90) }
    private val tunnelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 7f * d; strokeJoin = Paint.Join.ROUND; color = Color.argb(220, 200, 30, 30)
        pathEffect = DashPathEffect(floatArrayOf(16f * d, 10f * d), 0f)
    }
    private val tripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.rgb(66, 133, 244) }
    private val tripCasing = Paint(tripPaint).apply { strokeWidth = 12f * d; color = Color.WHITE }
    private val flag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 40, 40) }
    private val truthFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(52, 199, 89) }
    private val errLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = Color.rgb(220, 40, 40) }

    fun push(s: NavState) {
        nav = s
        val last = trail.lastOrNull()
        if (last != null && GeoMath.distance(last, s.position) > 150.0) trail.clear() // перезапуск демо
        if (last == null || GeoMath.distance(last, s.position) > 3.0) {
            trail.add(s.position)
            if (trail.size > 400) trail.removeAt(0)
        }
    }

    private fun px(mv: MapView, p: LatLon) = mv.projection.toPixels(GeoPoint(p.lat, p.lon), Point())

    private fun pathOf(mv: MapView, pts: List<LatLon>): Path {
        val path = Path()
        pts.forEachIndexed { i, p -> val q = px(mv, p); if (i == 0) path.moveTo(q.x.toFloat(), q.y.toFloat()) else path.lineTo(q.x.toFloat(), q.y.toFloat()) }
        return path
    }

    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        val s = nav ?: return
        val gps = s.mode == NavMode.GPS
        val color = if (gps) Color.rgb(0, 122, 255) else Color.rgb(255, 149, 0)

        demo?.let {
            c.drawPath(pathOf(mv, it.route.route), routePaint)
            c.drawPath(pathOf(mv, it.route.tunnel), tunnelPaint)
        }
        route?.takeIf { it.size > 1 }?.let { pts ->
            c.drawPath(pathOf(mv, pts), tripCasing)
            c.drawPath(pathOf(mv, pts), tripPaint)
            val e = px(mv, pts.last())
            c.drawCircle(e.x.toFloat(), e.y.toFloat(), 11f * d, flag)
            c.drawCircle(e.x.toFloat(), e.y.toFloat(), 11f * d, outline)
        }
        line.color = Color.argb(160, Color.red(color), Color.green(color), Color.blue(color))
        if (trail.size > 1) c.drawPath(pathOf(mv, trail), line)
        if (s.roadSegment.size == 2) {
            val a = px(mv, s.roadSegment[0]); val b = px(mv, s.roadSegment[1])
            c.drawLine(a.x.toFloat(), a.y.toFloat(), b.x.toFloat(), b.y.toFloat(), road)
        }

        val me = px(mv, s.position)
        val east = px(mv, LatLon(s.position.lat, s.position.lon + s.uncertaintyM / (111_320.0 * cos(Math.toRadians(s.position.lat)))))
        val r = hypot((east.x - me.x).toDouble(), (east.y - me.y).toDouble()).toFloat().coerceAtLeast(14f * d)
        circle.style = Paint.Style.FILL
        circle.color = Color.argb(40, Color.red(color), Color.green(color), Color.blue(color))
        c.drawCircle(me.x.toFloat(), me.y.toFloat(), r, circle)
        circle.style = Paint.Style.STROKE
        circle.strokeWidth = 1.5f * d
        circle.color = Color.argb(120, Color.red(color), Color.green(color), Color.blue(color))
        c.drawCircle(me.x.toFloat(), me.y.toFloat(), r, circle)

        demo?.let {
            val t = px(mv, it.truth)
            c.drawLine(me.x.toFloat(), me.y.toFloat(), t.x.toFloat(), t.y.toFloat(), errLine)
            c.drawCircle(t.x.toFloat(), t.y.toFloat(), 9f * d, truthFill)
            c.drawCircle(t.x.toFloat(), t.y.toFloat(), 9f * d, outline)
        }

        c.save()
        c.translate(me.x.toFloat(), me.y.toFloat())
        c.rotate(s.headingDeg.toFloat())
        val u = d
        val p = Path().apply {
            moveTo(0f, -17f * u); lineTo(12f * u, 13f * u); lineTo(0f, 7f * u); lineTo(-12f * u, 13f * u); close()
        }
        arrow.color = color
        c.drawPath(p, arrow)
        c.drawPath(p, outline)
        c.restore()
    }
}

@Composable
fun NavMap(nav: NavState?, headingUp: Boolean, demo: DemoUi?, route: List<LatLon>?, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val overlay = remember { UserOverlay(ctx.resources.displayMetrics.density) }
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
            controller.setZoom(17.5)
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
        overlay.demo = demo
        overlay.route = route
        if (nav != null) {
            overlay.push(nav)
            mv.controller.setCenter(GeoPoint(nav.position.lat, nav.position.lon))
            mv.mapOrientation = if (headingUp) (-nav.headingDeg).toFloat() else 0f
        }
        mv.invalidate()
    })
}
