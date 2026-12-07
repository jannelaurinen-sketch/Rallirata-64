package fi.rallirata

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** Commodore 64 -väripaletti */
object C64 {
    val BLACK = 0xFF000000.toInt()
    val WHITE = 0xFFFFFFFF.toInt()
    val RED = 0xFF883932.toInt()
    val CYAN = 0xFF67B6BD.toInt()
    val PURPLE = 0xFF8B3F96.toInt()
    val GREEN = 0xFF55A049.toInt()
    val BLUE = 0xFF40318D.toInt()
    val YELLOW = 0xFFBFCE72.toInt()
    val ORANGE = 0xFF8B5429.toInt()
    val BROWN = 0xFF574200.toInt()
    val LRED = 0xFFB86962.toInt()
    val DGREY = 0xFF505050.toInt()
    val GREY = 0xFF787878.toInt()
    val LGREEN = 0xFF94E089.toInt()
    val LBLUE = 0xFF7869C4.toInt()
    val LGREY = 0xFF9F9F9F.toInt()
}

class Car(val color: Int, val roofColor: Int, val isAI: Boolean) {
    var x = 0f
    var y = 0f
    var angle = 0f
    var vx = 0f
    var vy = 0f
    var fwd = 0f          // nopeus auton suuntaan
    var speed = 0f
    var slip = 0f         // sivuluisun määrä

    var steerTarget = 0f
    var steer = 0f
    var throttle = 0f
    var brake = 0f
    var maxMul = 1f

    var ground = Ground.ASPHALT

    // rata-asema ja kierrokset
    var nearestIdx = 0
    var lastIdx = 0
    var progress = 0
    var trackDist = 0f
    var lapsDone = -1
    var lapStart = 0f
    var bestLap = 0f
    var lastLap = 0f
    var finished = false
    var finishTime = 0f

    // tekoäly
    var stuckTime = 0f
    var reverseTime = 0f

    // jarrutusjäljet
    var skidPrev = false
    val skidLX = FloatArray(2)
    val skidLY = FloatArray(2)

    fun reset(px: Float, py: Float, a: Float, idx: Int, n: Int) {
        x = px; y = py; angle = a
        vx = 0f; vy = 0f; fwd = 0f; speed = 0f; slip = 0f
        steer = 0f; steerTarget = 0f; throttle = 0f; brake = 0f
        nearestIdx = idx; lastIdx = idx
        progress = idx - n
        lapsDone = -1
        lapStart = 0f; bestLap = 0f; lastLap = 0f
        finished = false; finishTime = 0f
        stuckTime = 0f; reverseTime = 0f
        skidPrev = false
    }

    fun physics(dt: Float, g: Ground) {
        steer += (steerTarget - steer) * min(1f, dt * 9f)

        val fx = cos(angle)
        val fy = sin(angle)
        var f = vx * fx + vy * fy
        var lat = -vx * fy + vy * fx

        val maxSp = MAX_SPEED * g.speedMul * maxMul
        if (throttle > 0f && f < maxSp) {
            val k = 1f - 0.55f * (f / maxSp).coerceIn(0f, 1f)
            f += ACCEL * g.traction * throttle * k * dt
        }
        if (brake > 0f) {
            if (f > 10f) f -= BRAKE * (0.45f + 0.55f * g.traction) * brake * dt
            else if (f > -REV_MAX) f -= REV_ACC * brake * dt
        }
        if (f > maxSp) f -= (f - maxSp) * min(1f, dt * 2.5f)   // nurmella hidastuu
        f -= f * g.drag * dt
        if (throttle == 0f && brake == 0f) {
            val r = 70f * dt
            f = if (abs(f) < r) 0f else f - sign(f) * r
        }

        slip = abs(lat)
        lat -= lat * min(1f, GRIP * g.grip * dt)

        val sf = (abs(f) / 170f).coerceAtMost(1f)
        val dir = if (f >= 0f) 1f else -1f
        // liukkaalla kaasu kääntää perää enemmän (sladi)
        val oversteer = 1f + (1f - g.grip) * 0.5f * throttle
        angle += steer * TURN * sf * dir * oversteer * dt

        vx = f * fx - lat * fy
        vy = f * fy + lat * fx
        x += vx * dt
        y += vy * dt
        fwd = f
        speed = sqrt(vx * vx + vy * vy)
    }

    companion object {
        const val MAX_SPEED = 480f
        const val ACCEL = 330f
        const val BRAKE = 520f
        const val REV_ACC = 220f
        const val REV_MAX = 130f
        const val GRIP = 10f
        const val TURN = 3.1f
    }
}
