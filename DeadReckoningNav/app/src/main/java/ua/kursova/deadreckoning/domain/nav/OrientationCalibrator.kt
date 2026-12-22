package ua.kursova.deadreckoning.domain.nav

import ua.kursova.deadreckoning.domain.geo.Vec3
import kotlin.math.abs

/**
 * Телефон закріплено довільно, тому вісь «вперед» автомобіля невідома.
 * Поки є GPS, накопичуємо кореляцію горизонтального прискорення з зміною швидкості за GPS:
 * S += mean(a_гор) · dv/dt. Поперечні складові (повороти) усереднюються до нуля, знак «вперед» дає саме dv/dt.
 */
class OrientationCalibrator {
    private var sum = Vec3.ZERO
    private var n = 0
    private var s = Vec3.ZERO

    var forward: Vec3? = null
        private set
    val ready: Boolean get() = forward != null

    fun accumulate(horizontalAccel: Vec3) {
        sum += horizontalAccel
        n++
    }

    fun discardInterval() {
        sum = Vec3.ZERO
        n = 0
    }

    fun finishInterval(dvdt: Double) {
        if (n > 0 && abs(dvdt) > 0.5) {
            s = s * 0.97 + (sum * (1.0 / n)) * dvdt
            if (s.norm() > 3.0) forward = s.normalized()
        }
        discardInterval()
    }
}
