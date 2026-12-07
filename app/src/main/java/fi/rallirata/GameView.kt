package fi.rallirata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.Random
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable,
    SensorEventListener {

    private enum class State { MENU, COUNTDOWN, RACE, FINISHED }

    @Volatile private var state = State.MENU
    @Volatile private var running = false
    @Volatile private var requestMenu = false
    private var thread: Thread? = null
    private val prefs = context.getSharedPreferences("rallirata", Context.MODE_PRIVATE)

    // asetukset
    private var trackIndex = prefs.getInt("track", 0).coerceIn(0, Tracks.list.size - 1)
    private var laps = prefs.getInt("laps", 3)
    @Volatile private var tilt = prefs.getBoolean("tilt", false)
    private var soundOn = prefs.getBoolean("sound", true)
    private var opponent = prefs.getBoolean("opponent", true)

    // peli
    private var track: Track? = null
    private var world: Bitmap? = null
    private var miniPath: Path? = null
    private val player = Car(C64.LRED, C64.RED, false)
    private val ai = Car(C64.CYAN, C64.LBLUE, true)
    private val cars = ArrayList<Car>()
    private var raceTime = 0f
    private var countdown = 0f
    private var lastBeep = 4
    private var finishTimer = 0f
    private var playerPlace = 1
    private var newRecord = false
    private var camX = 0f
    private var camY = 0f
    @Volatile private var viewW = 1
    @Volatile private var viewH = 1
    private var blink = 0f

    // syöte
    @Volatile private var leftDown = false
    @Volatile private var rightDown = false
    @Volatile private var gasDown = false
    @Volatile private var brakeDown = false
    @Volatile private var tiltSteer = 0f
    private val taps = ConcurrentLinkedQueue<PointF>()

    // käyttöliittymän alueet
    private val btnLeft = RectF()
    private val btnRight = RectF()
    private val btnGas = RectF()
    private val btnBrake = RectF()
    private val btnMenu = RectF()
    private val menuRows = Array(5) { RectF() }
    private val btnStart = RectF()

    // jarrutusjäljet (rengasmuisti)
    private val skid = FloatArray(MAX_SKID * 4)
    private var skidPos = 0
    private var skidCount = 0

    // pöly / lumipärske
    private val pX = FloatArray(MAX_P)
    private val pY = FloatArray(MAX_P)
    private val pVX = FloatArray(MAX_P)
    private val pVY = FloatArray(MAX_P)
    private val pLife = FloatArray(MAX_P)
    private val pCol = IntArray(MAX_P)
    private var pNext = 0
    private val rnd = Random()

    private val sound = Sound()
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    // maalit
    private val bmpPaint = Paint().apply { isFilterBitmap = false }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val skidPaint = Paint().apply {
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        color = Color.WHITE
    }
    private val tri = Path()

    init {
        holder.addCallback(this)
        isFocusable = true
    }

    // ---------------------------------------------------------------- elinkaari

    override fun surfaceCreated(holder: SurfaceHolder) {
        running = true
        thread = Thread(this, "game").also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewW = width
        viewH = height
        layoutUi()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        try { thread?.join(1000) } catch (_: InterruptedException) {}
        thread = null
    }

    fun onResumeView() {
        sound.enabled = soundOn
        sound.start()
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        if (state == State.RACE) {
            countdown = 3f
            lastBeep = 4
            state = State.COUNTDOWN
        }
    }

    fun onPauseView() {
        sound.stop()
        sensorManager.unregisterListener(this)
    }

    /** true = takaisin-painallus käsitelty (palataan valikkoon) */
    fun onBack(): Boolean {
        if (state == State.MENU) return false
        requestMenu = true
        return true
    }

    // ---------------------------------------------------------------- syöte

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val i = e.actionIndex
            taps.add(PointF(e.getX(i), e.getY(i)))
        }
        var l = false
        var r = false
        var g = false
        var b = false
        if (action != MotionEvent.ACTION_CANCEL) {
            val w = viewW.toFloat()
            val h = viewH.toFloat()
            for (i in 0 until e.pointerCount) {
                if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && i == e.actionIndex) continue
                val x = e.getX(i)
                val y = e.getY(i)
                if (y < h * 0.40f) continue
                if (tilt) {
                    if (x < w * 0.5f) b = true else g = true
                } else {
                    if (x < w * 0.42f) {
                        if (x < (btnLeft.right + btnRight.left) / 2f) l = true else r = true
                    } else if (x > w * 0.58f) {
                        if (x > (btnBrake.right + btnGas.left) / 2f) g = true else b = true
                    }
                }
            }
        }
        leftDown = l; rightDown = r; gasDown = g; brakeDown = b
        return true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val rot = display?.rotation ?: android.view.Surface.ROTATION_90
        var v = event.values[1]
        if (rot == android.view.Surface.ROTATION_270) v = -v
        var s = v / 4.5f
        if (abs(s) < 0.06f) s = 0f
        tiltSteer = s.coerceIn(-1f, 1f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun layoutUi() {
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        val s = h * 0.24f
        val pad = h * 0.04f
        if (!tilt) {
            btnLeft.set(pad, h - pad - s, pad + s, h - pad)
            btnRight.set(pad * 2 + s, h - pad - s, pad * 2 + s * 2, h - pad)
            btnGas.set(w - pad - s, h - pad - s, w - pad, h - pad)
            btnBrake.set(w - pad * 2 - s * 2, h - pad - s, w - pad * 2 - s, h - pad)
        } else {
            btnLeft.setEmpty(); btnRight.setEmpty()
            btnBrake.set(pad, h - pad - s, pad + s * 1.3f, h - pad)
            btnGas.set(w - pad - s * 1.3f, h - pad - s, w - pad, h - pad)
        }
        btnMenu.set(w / 2f - h * 0.13f, h * 0.015f, w / 2f + h * 0.13f, h * 0.09f)

        val rowH = h * 0.088f
        val top = h * 0.30f
        for (i in menuRows.indices) {
            menuRows[i].set(w * 0.2f, top + i * (rowH + h * 0.012f), w * 0.8f, top + i * (rowH + h * 0.012f) + rowH)
        }
        btnStart.set(w * 0.36f, h * 0.82f, w * 0.64f, h * 0.93f)
    }

    private fun handleTap(x: Float, y: Float) {
        when (state) {
            State.MENU -> {
                when {
                    menuRows[0].contains(x, y) -> trackIndex = (trackIndex + 1) % Tracks.list.size
                    menuRows[1].contains(x, y) -> laps = when (laps) { 1 -> 3; 3 -> 5; 5 -> 10; else -> 1 }
                    menuRows[2].contains(x, y) -> { tilt = !tilt; layoutUi() }
                    menuRows[3].contains(x, y) -> { soundOn = !soundOn; sound.enabled = soundOn }
                    menuRows[4].contains(x, y) -> opponent = !opponent
                    btnStart.contains(x, y) -> { startRace(); return }
                    else -> return
                }
                prefs.edit()
                    .putInt("track", trackIndex).putInt("laps", laps)
                    .putBoolean("tilt", tilt).putBoolean("sound", soundOn)
                    .putBoolean("opponent", opponent).apply()
                sound.beep(false)
            }
            State.COUNTDOWN, State.RACE -> if (btnMenu.contains(x, y)) state = State.MENU
            State.FINISHED -> if (finishTimer > 1.2f) state = State.MENU
        }
    }

    // ---------------------------------------------------------------- pelisilmukka

    override fun run() {
        var last = System.nanoTime()
        var acc = 0f
        while (running) {
            val now = System.nanoTime()
            var frame = (now - last) / 1e9f
            last = now
            if (frame > 0.1f) frame = 0.1f

            while (true) {
                val p = taps.poll() ?: break
                handleTap(p.x, p.y)
            }
            if (requestMenu) {
                requestMenu = false
                state = State.MENU
            }

            acc += frame
            while (acc >= DT) {
                update(DT)
                acc -= DT
            }
            blink += frame
            render()
        }
    }

    private fun startRace() {
        if (track == null || track!!.index != trackIndex) {
            drawLoading()
            world?.recycle()
            world = null
            track = null
            val t = Track(Tracks.list[trackIndex], trackIndex)
            world = t.buildBitmap()
            miniPath = t.buildPath()
            track = t
        }
        val t = track ?: return
        cars.clear()
        cars.add(player)
        if (opponent) cars.add(ai)
        val idx = t.n - 5
        val a = t.angleAt(idx)
        val nx = -sin(a)
        val ny = cos(a)
        player.reset(t.px[idx] - nx * 32f, t.py[idx] - ny * 32f, a, idx, t.n)
        ai.reset(t.px[idx] + nx * 32f, t.py[idx] + ny * 32f, a, idx, t.n)
        ai.maxMul = 0.93f
        skidCount = 0
        skidPos = 0
        for (i in 0 until MAX_P) pLife[i] = 0f
        skidPaint.color = if (t.def.winter) 0x70607890 else 0x58201408
        raceTime = 0f
        countdown = 3f
        lastBeep = 4
        finishTimer = 0f
        newRecord = false
        playerPlace = 1
        camX = player.x
        camY = player.y
        state = State.COUNTDOWN
    }

    private fun update(dt: Float) {
        when (state) {
            State.MENU -> {
                sound.engineVol = 0f
                sound.skid = 0f
            }
            State.COUNTDOWN -> {
                countdown -= dt
                val sec = kotlin.math.ceil(countdown).toInt()
                if (sec < lastBeep && sec >= 1) { sound.beep(false); lastBeep = sec }
                if (countdown <= 0f) {
                    sound.beep(true)
                    state = State.RACE
                }
                sound.engineVol = 1f
                sound.enginePitch = if (gasDown) 160f else 10f
                sound.skid = 0f
            }
            State.RACE -> {
                raceTime += dt
                step(dt)
            }
            State.FINISHED -> {
                raceTime += dt
                finishTimer += dt
                step(dt)
            }
        }
        if (state != State.MENU) {
            val tx = player.x + player.vx * 0.45f
            val ty = player.y + player.vy * 0.45f
            val k = min(1f, dt * 4f)
            camX += (tx - camX) * k
            camY += (ty - camY) * k
        }
        // hiukkaset
        for (i in 0 until MAX_P) {
            if (pLife[i] <= 0f) continue
            pLife[i] -= dt
            pX[i] += pVX[i] * dt
            pY[i] += pVY[i] * dt
            pVX[i] *= 0.96f
            pVY[i] *= 0.96f
        }
    }

    private fun step(dt: Float) {
        val t = track ?: return

        if (state == State.FINISHED) {
            player.steerTarget = 0f; player.throttle = 0f; player.brake = 0.6f
        } else {
            player.steerTarget = if (tilt) tiltSteer else (if (rightDown) 1f else 0f) - (if (leftDown) 1f else 0f)
            player.throttle = if (gasDown) 1f else 0f
            player.brake = if (brakeDown) 1f else 0f
        }

        for (car in cars) {
            if (car.isAI) aiControl(car, t, dt)
            car.ground = t.groundAt(car.nearestIdx, car.trackDist)
            car.physics(dt, car.ground)
            collideTrees(car, t)
            // maailman reunat
            if (car.x < 20f) { car.x = 20f; car.vx = abs(car.vx) * 0.3f }
            if (car.y < 20f) { car.y = 20f; car.vy = abs(car.vy) * 0.3f }
            if (car.x > t.worldW - 20f) { car.x = t.worldW - 20f; car.vx = -abs(car.vx) * 0.3f }
            if (car.y > t.worldH - 20f) { car.y = t.worldH - 20f; car.vy = -abs(car.vy) * 0.3f }
            updateProgress(car, t)
            addSkid(car)
            addDust(car)
        }
        if (cars.size == 2) collideCars(cars[0], cars[1])

        sound.engineVol = 1f
        sound.enginePitch = abs(player.fwd) * 0.34f + if (player.throttle > 0f) 25f else 0f
        val sk = ((player.slip - 60f) / 180f).coerceIn(0f, 1f)
        val brakeSkid = if (player.brake > 0f && player.fwd > 160f) 0.5f else 0f
        sound.skid = max(sk, brakeSkid)
    }

    private fun aiControl(car: Car, t: Track, dt: Float) {
        val look = 4 + (car.speed / 70f).toInt()
        val ti = (car.nearestIdx + look) % t.n
        val dx = t.px[ti] - car.x
        val dy = t.py[ti] - car.y
        val diff = normAngle(atan2(dy, dx) - car.angle)
        car.steerTarget = (diff * 2.4f).coerceIn(-1f, 1f)

        // kaarteen jyrkkyys edessä -> tavoitenopeus
        val a1 = t.angleAt(ti)
        val a2 = t.angleAt(ti + 9)
        val curve = abs(normAngle(a2 - a1))
        val grip = t.ground[ti].grip
        val target = (470f - curve * (520f - grip * 160f)).coerceAtLeast(170f)
        car.throttle = if (car.fwd < target) 1f else 0f
        car.brake = if (car.fwd > target + 70f) 1f else 0f

        // jumissa -> peruuta
        if (car.reverseTime > 0f) {
            car.reverseTime -= dt
            car.throttle = 0f
            car.brake = 1f
            car.steerTarget = -car.steerTarget
            return
        }
        if (car.speed < 25f && state == State.RACE) {
            car.stuckTime += dt
            if (car.stuckTime > 1.5f) { car.reverseTime = 1.1f; car.stuckTime = 0f }
        } else {
            car.stuckTime = 0f
        }
    }

    private fun normAngle(a: Float): Float {
        var x = a
        while (x > PI) x -= (2 * PI).toFloat()
        while (x < -PI) x += (2 * PI).toFloat()
        return x
    }

    private fun collideTrees(car: Car, t: Track) {
        for (i in 0 until t.treeCount) {
            val dx = car.x - t.tx[i]
            val dy = car.y - t.ty[i]
            val r = t.tr[i] * 0.8f + 13f
            val d2 = dx * dx + dy * dy
            if (d2 < r * r && d2 > 0.01f) {
                val d = sqrt(d2)
                val nx = dx / d
                val ny = dy / d
                car.x = t.tx[i] + nx * r
                car.y = t.ty[i] + ny * r
                val vn = car.vx * nx + car.vy * ny
                if (vn < 0f) {
                    car.vx -= 1.5f * vn * nx
                    car.vy -= 1.5f * vn * ny
                    car.vx *= 0.55f
                    car.vy *= 0.55f
                    if (!car.isAI && -vn > 70f) sound.crash()
                }
            }
        }
    }

    private fun collideCars(a: Car, b: Car) {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val r = 30f
        val d2 = dx * dx + dy * dy
        if (d2 >= r * r || d2 < 0.01f) return
        val d = sqrt(d2)
        val nx = dx / d
        val ny = dy / d
        val ov = (r - d) / 2f
        a.x -= nx * ov; a.y -= ny * ov
        b.x += nx * ov; b.y += ny * ov
        val rv = (b.vx - a.vx) * nx + (b.vy - a.vy) * ny
        if (rv < 0f) {
            val j = -rv * 0.75f
            a.vx -= j * nx; a.vy -= j * ny
            b.vx += j * nx; b.vy += j * ny
            if (-rv > 80f) sound.crash()
        }
    }

    private fun updateProgress(car: Car, t: Track) {
        val n = t.n
        var idx = t.nearestLocal(car.x, car.y, car.lastIdx, 14)
        if (t.lastDist > t.halfW * 3f) idx = t.nearestGlobal(car.x, car.y)
        car.trackDist = t.lastDist
        var delta = idx - car.lastIdx
        if (delta > n / 2) delta -= n
        if (delta < -n / 2) delta += n
        if (delta > 20) delta = 0          // oikaisu ei kelpaa
        car.progress += delta
        car.lastIdx = idx
        car.nearestIdx = idx

        val done = Math.floorDiv(car.progress, n)
        if (done > car.lapsDone) {
            if (car.lapsDone >= 0 && !car.finished) {
                val lap = raceTime - car.lapStart
                car.lastLap = lap
                car.lapStart = raceTime
                if (car.bestLap == 0f || lap < car.bestLap) car.bestLap = lap
                if (!car.isAI) {
                    val key = "best_$trackIndex"
                    val rec = prefs.getFloat(key, 0f)
                    if (rec == 0f || lap < rec) {
                        prefs.edit().putFloat(key, lap).apply()
                        newRecord = true
                    }
                    sound.beep(true)
                }
            }
            car.lapsDone = done
            if (done >= laps && !car.finished) {
                car.finished = true
                car.finishTime = raceTime
                if (!car.isAI && state == State.RACE) {
                    playerPlace = 1 + cars.count { it !== car && it.finished }
                    finishTimer = 0f
                    state = State.FINISHED
                }
            }
        }
    }

    private fun addSkid(car: Car) {
        val skidding = (car.slip > 75f && car.speed > 60f) ||
                (car.brake > 0f && car.fwd > 160f && car.ground == Ground.ASPHALT)
        if (!skidding) { car.skidPrev = false; return }
        val c = cos(car.angle)
        val s = sin(car.angle)
        for (w in 0..1) {
            val side = if (w == 0) -8f else 8f
            val wx = car.x + c * -11f - s * side
            val wy = car.y + s * -11f + c * side
            if (car.skidPrev) {
                val dx = wx - car.skidLX[w]
                val dy = wy - car.skidLY[w]
                if (dx * dx + dy * dy < 25f) continue
                val o = skidPos * 4
                skid[o] = car.skidLX[w]; skid[o + 1] = car.skidLY[w]
                skid[o + 2] = wx; skid[o + 3] = wy
                skidPos = (skidPos + 1) % MAX_SKID
                if (skidCount < MAX_SKID) skidCount++
            }
            car.skidLX[w] = wx
            car.skidLY[w] = wy
        }
        car.skidPrev = true
    }

    private fun addDust(car: Car) {
        if (!car.ground.dusty || car.speed < 110f) return
        if (rnd.nextFloat() > 0.35f + car.slip / 400f) return
        val i = pNext
        pNext = (pNext + 1) % MAX_P
        val c = cos(car.angle)
        val s = sin(car.angle)
        pX[i] = car.x - c * 16f + (rnd.nextFloat() - 0.5f) * 14f
        pY[i] = car.y - s * 16f + (rnd.nextFloat() - 0.5f) * 14f
        pVX[i] = -car.vx * 0.15f + (rnd.nextFloat() - 0.5f) * 50f
        pVY[i] = -car.vy * 0.15f + (rnd.nextFloat() - 0.5f) * 50f
        pLife[i] = 0.5f + rnd.nextFloat() * 0.5f
        pCol[i] = when (car.ground) {
            Ground.GRAVEL -> 0xC0B08058.toInt()
            Ground.GRASS -> 0xC0705A30.toInt()
            else -> 0xE0FFFFFF.toInt()
        }
    }

    // ---------------------------------------------------------------- piirto

    private fun render() {
        val h = holder
        if (!h.surface.isValid) return
        val c: Canvas = try {
            h.lockHardwareCanvas()
        } catch (e: Exception) {
            null
        } ?: return
        try {
            if (state == State.MENU) drawMenu(c) else drawRace(c)
        } finally {
            try { h.unlockCanvasAndPost(c) } catch (_: Exception) {}
        }
    }

    private fun drawLoading() {
        val h = holder
        if (!h.surface.isValid) return
        val c = try { h.lockHardwareCanvas() } catch (e: Exception) { null } ?: return
        try {
            c.drawColor(C64.LBLUE)
            val m = viewH * 0.06f
            paint.color = C64.BLUE
            c.drawRect(m, m, viewW - m, viewH - m, paint)
            text.textSize = viewH / 14f
            text.textAlign = Paint.Align.CENTER
            text.color = C64.LBLUE
            c.drawText("LADATAAN...", viewW / 2f, viewH / 2f, text)
        } finally {
            try { h.unlockCanvasAndPost(c) } catch (_: Exception) {}
        }
    }

    private fun drawMenu(c: Canvas) {
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        c.drawColor(C64.LBLUE)
        val m = h * 0.06f
        paint.color = C64.BLUE
        c.drawRect(m, m, w - m, h - m, paint)

        text.textAlign = Paint.Align.CENTER
        text.textSize = h / 9f
        text.color = C64.BLACK
        c.drawText("RALLIRATA 64", w / 2f + 5f, h * 0.19f + 5f, text)
        text.color = C64.WHITE
        c.drawText("RALLIRATA 64", w / 2f, h * 0.19f, text)

        text.textSize = h / 26f
        text.color = C64.LBLUE
        val rec = prefs.getFloat("best_$trackIndex", 0f)
        c.drawText("ENNÄTYSKIERROS: " + fmt(rec), w / 2f, h * 0.265f, text)

        val labels = arrayOf(
            "RATA:  " + Tracks.list[trackIndex].name,
            "KIERROKSIA:  $laps",
            "OHJAUS:  " + if (tilt) "KALLISTUS" else "NAPIT",
            "ÄÄNI:  " + if (soundOn) "PÄÄLLÄ" else "POIS",
            "VASTUSTAJA:  " + if (opponent) "KYLLÄ" else "EI"
        )
        text.textSize = h / 18f
        for (i in menuRows.indices) {
            val r = menuRows[i]
            paint.color = 0x30FFFFFF
            c.drawRect(r, paint)
            text.color = C64.LBLUE
            c.drawText(labels[i], r.centerX(), r.centerY() + text.textSize * 0.36f, text)
        }

        val on = (blink % 1f) < 0.6f
        paint.color = if (on) C64.LBLUE else C64.WHITE
        c.drawRect(btnStart, paint)
        text.color = C64.BLUE
        text.textSize = h / 12f
        c.drawText("AJA!", btnStart.centerX(), btnStart.centerY() + text.textSize * 0.36f, text)

        text.textSize = h / 34f
        text.color = C64.LBLUE
        c.drawText("KOSKETA RIVIÄ VAIHTAAKSESI", w / 2f, h * 0.975f - m * 0.3f, text)
    }

    private fun drawRace(c: Canvas) {
        val t = track ?: return
        val wb = world ?: return
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        val zoom = h / 720f

        // kamera ei näytä maailman ulkopuolta
        val hvw = w / 2f / zoom
        val hvh = h / 2f / zoom
        val cx = if (t.worldW > hvw * 2) camX.coerceIn(hvw, t.worldW - hvw) else t.worldW / 2f
        val cy = if (t.worldH > hvh * 2) camY.coerceIn(hvh, t.worldH - hvh) else t.worldH / 2f

        c.drawColor(if (t.def.winter) C64.WHITE else C64.GREEN)
        c.save()
        c.translate(w / 2f, h / 2f)
        c.scale(zoom, zoom)
        c.translate(-cx, -cy)
        c.drawBitmap(wb, 0f, 0f, bmpPaint)
        if (skidCount > 0) c.drawLines(skid, 0, skidCount * 4, skidPaint)

        paint.style = Paint.Style.FILL
        for (i in 0 until MAX_P) {
            if (pLife[i] <= 0f) continue
            val a = (pLife[i] * 255f).toInt().coerceIn(0, 255)
            paint.color = (pCol[i] and 0x00FFFFFF) or (min(a, pCol[i] ushr 24) shl 24)
            c.drawCircle(pX[i], pY[i], 4f + (1f - pLife[i]) * 9f, paint)
        }
        for (car in cars) drawCar(c, car)
        c.restore()

        drawMinimap(c, t)
        drawHud(c, t)
        if (state != State.FINISHED) drawControls(c)

        if (state == State.COUNTDOWN) drawLights(c, countdown)
        else if (state == State.RACE && raceTime < 1.2f) drawLights(c, 0f)
        if (state == State.FINISHED) drawFinish(c)
    }

    private fun drawCar(c: Canvas, car: Car) {
        c.save()
        c.translate(car.x, car.y)
        c.rotate(Math.toDegrees(car.angle.toDouble()).toFloat())
        paint.style = Paint.Style.FILL
        paint.color = 0x50000000
        c.drawRect(-15f, -7f, 21f, 13f, paint)
        // renkaat
        paint.color = C64.BLACK
        c.drawRect(-15f, -11f, -7f, -7f, paint)
        c.drawRect(-15f, 7f, -7f, 11f, paint)
        c.save()
        c.translate(10f, -9f); c.rotate(car.steer * 25f); c.drawRect(-4f, -2f, 4f, 2f, paint); c.restore()
        c.save()
        c.translate(10f, 9f); c.rotate(car.steer * 25f); c.drawRect(-4f, -2f, 4f, 2f, paint); c.restore()
        // kori
        paint.color = car.color
        c.drawRect(-17f, -9f, 17f, 9f, paint)
        paint.color = car.roofColor
        c.drawRect(-9f, -7f, 3f, 7f, paint)
        // tuulilasi ja takalasi
        paint.color = 0xFF2A2A3A.toInt()
        c.drawRect(3f, -7f, 8f, 7f, paint)
        c.drawRect(-12f, -6f, -9f, 6f, paint)
        // valot
        paint.color = C64.YELLOW
        c.drawRect(15f, -8f, 17f, -4f, paint)
        c.drawRect(15f, 4f, 17f, 8f, paint)
        if (car.brake > 0f && car.fwd > 0f) {
            paint.color = 0xFFFF2020.toInt()
            c.drawRect(-17f, -8f, -15f, -4f, paint)
            c.drawRect(-17f, 4f, -15f, 8f, paint)
        }
        c.restore()
    }

    private fun drawMinimap(c: Canvas, t: Track) {
        val p = miniPath ?: return
        val h = viewH.toFloat()
        val size = h * 0.30f
        val sc = size / max(t.worldW, t.worldH)
        val left = viewW - size - h * 0.03f
        val top = h * 0.03f
        paint.style = Paint.Style.FILL
        paint.color = 0x80000000.toInt()
        c.drawRect(left - 6f, top - 6f, left + t.worldW * sc + 6f, top + t.worldH * sc + 6f, paint)
        c.save()
        c.translate(left, top)
        c.scale(sc, sc)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 70f
        paint.color = C64.LGREY
        c.drawPath(p, paint)
        paint.style = Paint.Style.FILL
        paint.color = C64.WHITE
        c.drawCircle(t.px[0], t.py[0], 60f, paint)
        for (car in cars) {
            paint.color = car.color
            c.drawCircle(car.x, car.y, 110f, paint)
        }
        c.restore()
    }

    private fun shadowText(c: Canvas, s: String, x: Float, y: Float, col: Int) {
        val o = text.textSize * 0.08f
        text.color = C64.BLACK
        c.drawText(s, x + o, y + o, text)
        text.color = col
        c.drawText(s, x, y, text)
    }

    private fun drawHud(c: Canvas, t: Track) {
        val h = viewH.toFloat()
        val x = h * 0.04f
        text.textAlign = Paint.Align.LEFT
        text.textSize = h / 17f
        val lap = (player.lapsDone + 1).coerceIn(1, laps)
        shadowText(c, "KIERROS $lap/$laps", x, h * 0.09f, C64.YELLOW)
        text.textSize = h / 22f
        val total = if (player.finished) player.finishTime else raceTime
        shadowText(c, "AIKA   " + fmt(total), x, h * 0.16f, C64.WHITE)
        val cur = if (player.finished) player.lastLap else raceTime - player.lapStart
        shadowText(c, "KIERR. " + fmt(cur), x, h * 0.22f, C64.WHITE)
        shadowText(c, "PARAS  " + fmt(player.bestLap), x, h * 0.28f, C64.CYAN)
        if (cars.size > 1) {
            val place = if (state == State.FINISHED) playerPlace
            else if (ai.finished || ai.progress > player.progress) 2 else 1
            shadowText(c, "SIJA   $place/2", x, h * 0.34f, if (place == 1) C64.LGREEN else C64.LRED)
        }
        // nopeus
        text.textAlign = Paint.Align.CENTER
        text.textSize = h / 14f
        val kmh = (abs(player.fwd) * 0.38f).toInt()
        shadowText(c, "$kmh", viewW / 2f, h * 0.93f, C64.WHITE)
        text.textSize = h / 30f
        shadowText(c, "KM/H", viewW / 2f, h * 0.975f, C64.LGREY)
        if (player.ground == Ground.GRASS || player.ground == Ground.SNOWBANK) {
            text.textSize = h / 20f
            if ((blink % 0.6f) < 0.35f) shadowText(c, "RADAN ULKOPUOLELLA!", viewW / 2f, h * 0.22f, C64.LRED)
        }
        // valikkonappi
        if (state != State.FINISHED) {
            paint.style = Paint.Style.FILL
            paint.color = 0x50000000
            c.drawRoundRect(btnMenu, 12f, 12f, paint)
            text.textSize = h / 30f
            text.color = C64.WHITE
            c.drawText("VALIKKO", btnMenu.centerX(), btnMenu.centerY() + text.textSize * 0.36f, text)
        }
    }

    private fun drawControls(c: Canvas) {
        paint.style = Paint.Style.FILL
        val h = viewH.toFloat()
        if (!tilt) {
            drawButton(c, btnLeft, leftDown)
            drawButton(c, btnRight, rightDown)
            arrow(c, btnLeft, -1f)
            arrow(c, btnRight, 1f)
        }
        drawButton(c, btnBrake, brakeDown)
        drawButton(c, btnGas, gasDown)
        text.textAlign = Paint.Align.CENTER
        text.textSize = h / 22f
        text.color = 0xD0FFFFFF.toInt()
        c.drawText("JARRU", btnBrake.centerX(), btnBrake.centerY() + text.textSize * 0.36f, text)
        c.drawText("KAASU", btnGas.centerX(), btnGas.centerY() + text.textSize * 0.36f, text)
    }

    private fun drawButton(c: Canvas, r: RectF, down: Boolean) {
        paint.style = Paint.Style.FILL
        paint.color = if (down) 0x90FFFFFF.toInt() else 0x38FFFFFF
        c.drawRoundRect(r, r.width() * 0.18f, r.width() * 0.18f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = 0x80FFFFFF.toInt()
        c.drawRoundRect(r, r.width() * 0.18f, r.width() * 0.18f, paint)
        paint.style = Paint.Style.FILL
    }

    private fun arrow(c: Canvas, r: RectF, dir: Float) {
        val s = r.width() * 0.25f
        tri.reset()
        tri.moveTo(r.centerX() + dir * s, r.centerY())
        tri.lineTo(r.centerX() - dir * s * 0.7f, r.centerY() - s)
        tri.lineTo(r.centerX() - dir * s * 0.7f, r.centerY() + s)
        tri.close()
        paint.color = 0xD0FFFFFF.toInt()
        c.drawPath(tri, paint)
    }

    private fun drawLights(c: Canvas, cd: Float) {
        val h = viewH.toFloat()
        val r = h * 0.045f
        val cx = viewW / 2f
        val cy = h * 0.2f
        paint.style = Paint.Style.FILL
        paint.color = 0xC0000000.toInt()
        c.drawRoundRect(cx - r * 5f, cy - r * 1.6f, cx + r * 5f, cy + r * 1.6f, r, r, paint)
        val lit = when {
            cd > 2f -> 1
            cd > 1f -> 2
            cd > 0f -> 3
            else -> 0
        }
        for (i in 0 until 3) {
            val x = cx + (i - 1) * r * 3f
            paint.color = if (cd <= 0f) C64.LGREEN else if (i < lit) 0xFFFF3030.toInt() else C64.DGREY
            c.drawCircle(x, cy, r, paint)
        }
        if (cd <= 0f) {
            text.textAlign = Paint.Align.CENTER
            text.textSize = h / 8f
            shadowText(c, "AJA!", cx, cy + r * 4.5f, C64.LGREEN)
        }
    }

    private fun drawFinish(c: Canvas) {
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        paint.style = Paint.Style.FILL
        paint.color = 0xD040318D.toInt()
        c.drawRect(w * 0.22f, h * 0.2f, w * 0.78f, h * 0.84f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 6f
        paint.color = C64.LBLUE
        c.drawRect(w * 0.22f, h * 0.2f, w * 0.78f, h * 0.84f, paint)
        paint.style = Paint.Style.FILL

        text.textAlign = Paint.Align.CENTER
        text.textSize = h / 10f
        shadowText(c, "MAALI!", w / 2f, h * 0.32f, C64.WHITE)
        text.textSize = h / 18f
        var y = h * 0.42f
        if (cars.size > 1) {
            shadowText(c, if (playerPlace == 1) "VOITIT!  SIJA 1." else "SIJA 2.", w / 2f, y,
                if (playerPlace == 1) C64.LGREEN else C64.LRED)
            y += h * 0.08f
        }
        shadowText(c, "KOKONAISAIKA  " + fmt(player.finishTime), w / 2f, y, C64.WHITE)
        y += h * 0.08f
        shadowText(c, "PARAS KIERROS " + fmt(player.bestLap), w / 2f, y, C64.CYAN)
        y += h * 0.08f
        if (newRecord && (blink % 0.8f) < 0.5f) shadowText(c, "UUSI ENNÄTYS!", w / 2f, y, C64.YELLOW)
        if (finishTimer > 1.2f) {
            text.textSize = h / 28f
            shadowText(c, "KOSKETA JATKAAKSESI", w / 2f, h * 0.8f, C64.LBLUE)
        }
    }

    private fun fmt(t: Float): String {
        if (t <= 0f || t.isNaN() || t.isInfinite()) return "-:--.--"
        val cs = (t * 100f).toInt()
        return String.format("%d:%02d.%02d", cs / 6000, (cs / 100) % 60, cs % 100)
    }

    companion object {
        const val DT = 1f / 120f
        const val MAX_SKID = 5000
        const val MAX_P = 260
    }
}
