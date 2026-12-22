package ua.kursova.deadreckoning.data

import android.annotation.SuppressLint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import ua.kursova.deadreckoning.domain.geo.Vec3
import ua.kursova.deadreckoning.domain.nav.GpsFix
import ua.kursova.deadreckoning.domain.nav.ImuSample

/** Лінійне прискорення + гравітація + гіроскоп. Вибірка видається на кожну подію гіроскопа (~50 Гц). */
class ImuSource(private val sm: SensorManager) {
    val available: Boolean
        get() = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null &&
            sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null &&
            sm.getDefaultSensor(Sensor.TYPE_GRAVITY) != null

    fun samples(): Flow<ImuSample> = callbackFlow {
        var lin = Vec3.ZERO
        var grav = Vec3(0.0, 0.0, 9.81)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val v = Vec3(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
                when (e.sensor.type) {
                    Sensor.TYPE_LINEAR_ACCELERATION -> lin = v
                    Sensor.TYPE_GRAVITY -> grav = v
                    Sensor.TYPE_GYROSCOPE -> trySend(ImuSample(e.timestamp / 1e9, lin, v, grav))
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        for (type in intArrayOf(Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY, Sensor.TYPE_GYROSCOPE)) {
            sm.getDefaultSensor(type)?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        }
        awaitClose { sm.unregisterListener(listener) }
    }
}

class GpsSource(private val lm: LocationManager) {
    @SuppressLint("MissingPermission")
    fun fixes(): Flow<GpsFix> = callbackFlow {
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                trySend(
                    GpsFix(
                        t = l.elapsedRealtimeNanos / 1e9,
                        lat = l.latitude, lon = l.longitude,
                        accuracy = if (l.hasAccuracy()) l.accuracy.toDouble() else 99.0,
                        speed = if (l.hasSpeed()) l.speed.toDouble() else null,
                        bearing = if (l.hasBearing() && l.hasSpeed()) l.bearing.toDouble() else null
                    )
                )
            }

            @Deprecated("Потрібен для API < 30")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener)
        }
        awaitClose { lm.removeUpdates(listener) }
    }
}
