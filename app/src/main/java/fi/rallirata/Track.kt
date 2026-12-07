package fi.rallirata

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import java.util.Random
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class Ground(val grip: Float, val traction: Float, val drag: Float, val speedMul: Float, val dusty: Boolean) {
    ASPHALT(1.0f, 1.0f, 0.12f, 1.0f, false),
    GRAVEL(0.45f, 0.82f, 0.18f, 0.93f, true),
    SNOW(0.30f, 0.66f, 0.16f, 0.90f, true),
    GRASS(0.50f, 0.60f, 1.20f, 0.50f, true),
    SNOWBANK(0.35f, 0.45f, 1.60f, 0.42f, true)
}

/** Rata: ohjauspisteet "x,y,pinta" (A = asfaltti, G = sora, S = lumi). Ensimmäinen piste on lähtö/maali. */
class TrackDef(val name: String, val winter: Boolean, val seed: Long, val points: String)

object Tracks {
    val list = listOf(
        TrackDef(
            "SORAMETSÄ", false, 11L,
            "500,420,G 1200,330,G 1900,470,G 2500,360,G 2830,720,G 2620,1120,G 2120,1060,G " +
                    "1720,1320,A 2020,1720,A 2700,1820,A 2820,2320,G 2300,2620,G 1500,2500,G " +
                    "1000,2700,G 500,2500,G 360,1900,G 720,1500,G 420,1000,G"
        ),
        TrackDef(
            "SATAMARATA", false, 22L,
            "600,500,A 1500,450,A 2500,520,A 2760,850,A 2400,1130,G 1550,1020,G 1250,1320,G " +
                    "1600,1640,G 2550,1600,A 2820,2020,A 2500,2450,A 1600,2350,A 650,2450,A " +
                    "380,2000,G 820,1520,G 400,1000,A"
        ),
        TrackDef(
            "TALVIRALLI", true, 33L,
            "650,420,S 1500,620,S 2400,400,S 2900,900,S 2480,1500,S 2900,2100,S 2400,2700,S " +
                    "1500,2400,S 700,2700,S 320,2000,S 820,1500,S 330,900,S"
        ),
        TrackDef(
            "MUTKAMAA", false, 44L,
            "700,350,A 1400,350,A 1800,700,G 1500,1050,G 1900,1400,G 2400,1100,G 2300,600,G " +
                    "2800,400,G 2900,1300,G 2600,2000,A 2900,2600,A 2000,2700,G 1500,2200,G " +
                    "1000,2650,G 400,2500,G 600,1900,G 1000,1500,G 500,1100,G"
        )
    )
}

class Track(val def: TrackDef, val index: Int) {
    val worldW = 3200
    val worldH = 3000
    val width = 150f
    val halfW = width / 2f

    val px: FloatArray
    val py: FloatArray
    val ground: Array<Ground>
    val n: Int

    var treeCount = 0
    val tx = FloatArray(MAX_TREES)
    val ty = FloatArray(MAX_TREES)
    val tr = FloatArray(MAX_TREES)

    /** viimeisimmän nearest-haun etäisyys */
    var lastDist = 0f

    init {
        val cx = ArrayList<Float>()
        val cy = ArrayList<Float>()
        val cs = ArrayList<Char>()
        for (tok in def.points.trim().split(Regex("\\s+"))) {
            val p = tok.split(",")
            cx.add(p[0].toFloat()); cy.add(p[1].toFloat()); cs.add(p[2][0])
        }
        val m = cx.size

        // Catmull-Rom -käyrä suljettuna silmukkana
        val dX = ArrayList<Float>()
        val dY = ArrayList<Float>()
        val dS = ArrayList<Ground>()
        val steps = 24
        for (i in 0 until m) {
            val i0 = (i - 1 + m) % m
            val i2 = (i + 1) % m
            val i3 = (i + 2) % m
            val g = charToGround(cs[i])
            for (k in 0 until steps) {
                val t = k / steps.toFloat()
                dX.add(cr(cx[i0], cx[i], cx[i2], cx[i3], t))
                dY.add(cr(cy[i0], cy[i], cy[i2], cy[i3], t))
                dS.add(g)
            }
        }

        // tasavälinen uudelleennäytteistys
        val spacing = 30f
        val oX = ArrayList<Float>()
        val oY = ArrayList<Float>()
        val oS = ArrayList<Ground>()
        oX.add(dX[0]); oY.add(dY[0]); oS.add(dS[0])
        var curX = dX[0]
        var curY = dY[0]
        var need = spacing
        val dn = dX.size
        for (k in 1..dn) {
            val j = k % dn
            val tX = dX[j]
            val tY = dY[j]
            var segLen = hypot(tX - curX, tY - curY)
            while (segLen >= need) {
                val f = need / segLen
                curX += (tX - curX) * f
                curY += (tY - curY) * f
                oX.add(curX); oY.add(curY); oS.add(dS[k - 1])
                segLen -= need
                need = spacing
            }
            need -= segLen
            curX = tX; curY = tY
        }
        val last = oX.size - 1
        if (hypot(oX[last] - oX[0], oY[last] - oY[0]) < spacing * 0.5f) {
            oX.removeAt(last); oY.removeAt(last); oS.removeAt(last)
        }
        n = oX.size
        px = FloatArray(n) { oX[it] }
        py = FloatArray(n) { oY[it] }
        ground = Array(n) { oS[it] }

        placeTrees()
    }

    private fun cr(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * ((2f * p1) + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3)
    }

    private fun charToGround(c: Char): Ground = when (c) {
        'A' -> Ground.ASPHALT
        'S' -> Ground.SNOW
        else -> Ground.GRAVEL
    }

    fun angleAt(i: Int): Float {
        val a = ((i % n) + n) % n
        val b = (a + 1) % n
        return atan2(py[b] - py[a], px[b] - px[a])
    }

    fun nearestLocal(x: Float, y: Float, hint: Int, win: Int): Int {
        var best = hint
        var bd = Float.MAX_VALUE
        for (k in -win..win) {
            val i = ((hint + k) % n + n) % n
            val dx = px[i] - x
            val dy = py[i] - y
            val d = dx * dx + dy * dy
            if (d < bd) { bd = d; best = i }
        }
        lastDist = kotlin.math.sqrt(bd)
        return best
    }

    fun nearestGlobal(x: Float, y: Float): Int {
        var best = 0
        var bd = Float.MAX_VALUE
        for (i in 0 until n) {
            val dx = px[i] - x
            val dy = py[i] - y
            val d = dx * dx + dy * dy
            if (d < bd) { bd = d; best = i }
        }
        lastDist = kotlin.math.sqrt(bd)
        return best
    }

    fun groundAt(idx: Int, dist: Float): Ground =
        if (dist <= halfW) ground[idx] else if (def.winter) Ground.SNOWBANK else Ground.GRASS

    private fun placeTrees() {
        val rnd = Random(def.seed)
        var tries = 0
        val target = if (def.winter) 260 else 340
        while (treeCount < target && tries < 30000) {
            tries++
            // osa puista ryhmiin, osa satunnaisesti
            val x: Float
            val y: Float
            if (treeCount > 20 && rnd.nextFloat() < 0.55f) {
                val o = rnd.nextInt(treeCount)
                x = tx[o] + (rnd.nextFloat() - 0.5f) * 140f
                y = ty[o] + (rnd.nextFloat() - 0.5f) * 140f
            } else {
                x = 40f + rnd.nextFloat() * (worldW - 80)
                y = 40f + rnd.nextFloat() * (worldH - 80)
            }
            if (x < 30f || y < 30f || x > worldW - 30f || y > worldH - 30f) continue
            val r = 16f + rnd.nextFloat() * 14f
            nearestGlobal(x, y)
            if (lastDist < halfW + 45f + r) continue
            var overlap = false
            for (i in 0 until treeCount) {
                val dx = tx[i] - x
                val dy = ty[i] - y
                val rr = tr[i] + r - 6f
                if (dx * dx + dy * dy < rr * rr) { overlap = true; break }
            }
            if (overlap) continue
            tx[treeCount] = x; ty[treeCount] = y; tr[treeCount] = r
            treeCount++
        }
    }

    fun groundColor(g: Ground): Int = when (g) {
        Ground.ASPHALT -> C64.GREY
        Ground.GRAVEL -> 0xFFA0703C.toInt()
        Ground.SNOW -> 0xFFDDE4EC.toInt()
        Ground.GRASS -> C64.GREEN
        Ground.SNOWBANK -> C64.WHITE
    }

    fun buildPath(): Path {
        val p = Path()
        p.moveTo(px[0], py[0])
        for (i in 1 until n) p.lineTo(px[i], py[i])
        p.close()
        return p
    }

    /** Piirtää koko maailman yhteen bittikarttaan kerran. */
    fun buildBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(worldW, worldH, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        val p = Paint()
        p.isAntiAlias = false
        val rnd = Random(def.seed * 7 + 1)

        // maasto
        val base = if (def.winter) C64.WHITE else C64.GREEN
        c.drawColor(base)
        val tex = if (def.winter) intArrayOf(0xFFE6ECF2.toInt(), 0xFFD8E0EA.toInt(), C64.LGREY)
        else intArrayOf(0xFF4C9042.toInt(), 0xFF62AE55.toInt(), C64.LGREEN, 0xFF3F7A36.toInt())
        p.style = Paint.Style.FILL
        repeat(26000) {
            p.color = tex[rnd.nextInt(tex.size)]
            val x = rnd.nextFloat() * worldW
            val y = rnd.nextFloat() * worldH
            val s = 4f + rnd.nextInt(2) * 4f
            c.drawRect(x, y, x + s, y + s, p)
        }

        // pientareet
        val path = buildPath()
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeCap = Paint.Cap.ROUND
        p.isAntiAlias = true
        p.strokeWidth = width + 28f
        p.color = if (def.winter) 0xFFB8C4D4.toInt() else C64.BROWN
        c.drawPath(path, p)

        // tienpinta
        p.strokeWidth = width
        for (i in 0 until n) {
            val j = (i + 1) % n
            p.color = groundColor(ground[i])
            c.drawLine(px[i], py[i], px[j], py[j], p)
        }

        // pinnan rakeisuus
        p.style = Paint.Style.FILL
        p.isAntiAlias = false
        repeat(18000) {
            val i = rnd.nextInt(n)
            val a = angleAt(i)
            val off = (rnd.nextFloat() * 2f - 1f) * (halfW - 4f)
            val along = rnd.nextFloat() * 30f
            val x = px[i] + cos(a) * along - sin(a) * off
            val y = py[i] + sin(a) * along + cos(a) * off
            p.color = when (ground[i]) {
                Ground.ASPHALT -> if (rnd.nextBoolean()) C64.DGREY else C64.LGREY
                Ground.GRAVEL -> if (rnd.nextBoolean()) C64.ORANGE else 0xFFC0905A.toInt()
                else -> if (rnd.nextBoolean()) C64.LGREY else C64.WHITE
            }
            c.drawRect(x, y, x + 4f, y + 4f, p)
        }

        // asfaltin keskiviiva
        p.color = C64.WHITE
        for (i in 0 until n step 2) {
            if (ground[i] != Ground.ASPHALT) continue
            val j = (i + 1) % n
            c.drawRect(px[i] - 2f, py[i] - 2f, px[i] + 2f, py[i] + 2f, p)
            c.drawRect((px[i] + px[j]) / 2 - 2f, (py[i] + py[j]) / 2 - 2f, (px[i] + px[j]) / 2 + 2f, (py[i] + py[j]) / 2 + 2f, p)
        }

        // lähtöviiva (ruutulippu)
        run {
            val a = angleAt(0)
            val cells = 10
            val cs = width / cells
            c.save()
            c.translate(px[0], py[0])
            c.rotate(Math.toDegrees(a.toDouble()).toFloat())
            for (row in 0 until 2) for (k in 0 until cells) {
                p.color = if ((row + k) % 2 == 0) C64.WHITE else C64.BLACK
                val ox = row * cs - cs
                val oy = -halfW + k * cs
                c.drawRect(ox, oy, ox + cs, oy + cs, p)
            }
            c.restore()
        }

        // puut
        p.isAntiAlias = true
        for (i in 0 until treeCount) {
            val x = tx[i]; val y = ty[i]; val r = tr[i]
            p.color = 0x55000000
            c.drawCircle(x + 7f, y + 7f, r, p)
            p.color = if (def.winter) 0xFF2E5A3A.toInt() else 0xFF22501E.toInt()
            c.drawCircle(x, y, r, p)
            p.color = if (def.winter) 0xFF3E7050.toInt() else 0xFF2F6E28.toInt()
            c.drawCircle(x - r * 0.15f, y - r * 0.15f, r * 0.7f, p)
            p.color = if (def.winter) C64.WHITE else 0xFF4C9042.toInt()
            c.drawCircle(x - r * 0.3f, y - r * 0.3f, r * 0.35f, p)
        }
        return bmp
    }

    companion object {
        const val MAX_TREES = 400
    }
}
