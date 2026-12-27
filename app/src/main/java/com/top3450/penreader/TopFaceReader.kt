package com.top3450.penreader

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * อ่าน "หน้าบน" ของเต๋าสีอ่อนจากภาพสีที่ตั้งตรงแล้ว
 * 1) หาตัวเต๋า = ก้อนสีกลาง (ขาว/เทา) ทรงเกือบจัตุรัส ที่สีต่างจากพื้น
 * 2) หาแต้ม = จุดเข้มหรือจุดแดงที่ล้อมด้วยเนื้อเต๋า
 * 3) คำนวณว่าหน้าบนของลูกบาศก์อยู่ตรงไหนของก้อน แล้วเทียบลายแต้มเฉพาะหน้าบน ไม่นับด้านข้าง
 */
object TopFaceReader {

    private class Blob(
        val x0: Int, val y0: Int, val x1: Int, val y1: Int, val n: Int, val cx: Float, val cy: Float
    ) {
        val w get() = x1 - x0 + 1
        val h get() = y1 - y0 + 1
    }

    private fun blobs(m: BooleanArray, w: Int, h: Int): List<Blob> {
        val seen = BooleanArray(w * h)
        val q = IntArray(w * h)
        val out = ArrayList<Blob>()
        for (s in 0 until w * h) {
            if (!m[s] || seen[s]) continue
            var a = 0
            var b = 0
            q[b++] = s
            seen[s] = true
            var x0 = w
            var y0 = h
            var x1 = 0
            var y1 = 0
            var sx = 0L
            var sy = 0L
            while (a < b) {
                val i = q[a++]
                val x = i % w
                val y = i / w
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                sx += x
                sy += y
                if (x > 0 && m[i - 1] && !seen[i - 1]) { seen[i - 1] = true; q[b++] = i - 1 }
                if (x < w - 1 && m[i + 1] && !seen[i + 1]) { seen[i + 1] = true; q[b++] = i + 1 }
                if (y > 0 && m[i - w] && !seen[i - w]) { seen[i - w] = true; q[b++] = i - w }
                if (y < h - 1 && m[i + w] && !seen[i + w]) { seen[i + w] = true; q[b++] = i + w }
            }
            out.add(Blob(x0, y0, x1, y1, b, sx.toFloat() / b, sy.toFloat() / b))
        }
        return out
    }

    /** เต๋าเป็นก้อนทึบขอบเรียบ: สัดส่วนเนื้อ+แต้ม ต่อพื้นที่ระหว่างขอบซ้ายขวาและบนล่าง (ลายพื้นจะได้ค่าต่ำ) */
    private fun solidity(body: BooleanArray, pm: BooleanArray, b: Blob, w: Int): Float {
        fun on(x: Int, y: Int) = body[(y + b.y0) * w + x + b.x0]
        var fill = 0
        var spanR = 0
        var spanC = 0
        val rough = IntArray(2)
        var pl = -1
        for (y in 0 until b.h) {
            var l = -1
            var r = -1
            for (x in 0 until b.w) if (on(x, y)) { if (l < 0) l = x; r = x }
            if (l < 0) continue
            spanR += r - l + 1
            for (x in l..r) if (on(x, y) || pm[y * b.w + x]) fill++
            if (pl >= 0) rough[0] += abs(l - pl)
            pl = l
        }
        for (x in 0 until b.w) {
            var t = -1
            var d = -1
            for (y in 0 until b.h) if (on(x, y)) { if (t < 0) t = y; d = y }
            if (t >= 0) spanC += d - t + 1
        }
        if (spanR == 0 || spanC == 0) return 0f
        if (rough[0] > b.w * 2.2f) return 0f
        return fill.toFloat() / max(spanR, spanC)
    }

    private const val G = 15            // ตารางสุ่มอ่านหน้าบน G x G จุด
    private const val MIN_SCORE = 0.60f // ลายต้องตรงอย่างน้อยเท่านี้ ไม่งั้นถือว่าไม่ใช่เต๋า

    private const val MIN_FLAT = 0.42f  // เห็นแค่หน้าบน: คะแนนต่ำกว่า จึงต้องโหวตหลายเฟรม

    private class Tpl(val value: Int, val m: FloatArray)

    /** ลายแต้มมาตรฐานของแต่ละหน้า (หน้า 2, 3, 6 มีสองแนว) ระยะแต้มสองแบบ */
    private val templates: List<Tpl> by lazy {
        val c4 = listOf(-1f to -1f, 1f to -1f, -1f to 1f, 1f to 1f)
        val pats = listOf(
            1 to listOf(0f to 0f),
            2 to listOf(-1f to -1f, 1f to 1f), 2 to listOf(1f to -1f, -1f to 1f),
            3 to listOf(-1f to -1f, 0f to 0f, 1f to 1f), 3 to listOf(1f to -1f, 0f to 0f, -1f to 1f),
            4 to c4, 5 to c4 + (0f to 0f),
            6 to c4 + listOf(-1f to 0f, 1f to 0f), 6 to c4 + listOf(0f to -1f, 0f to 1f)
        )
        val out = ArrayList<Tpl>()
        for ((v, pts) in pats) for (spread in floatArrayOf(0.42f, 0.52f)) for (rad in floatArrayOf(0.17f, 0.25f)) {
            val r = if (v == 1) rad * 1.35f else rad
            val m = FloatArray(G * G)
            for (j in 0 until G) for (i in 0 until G) {
                val u = (i + 0.5f) / G * 2f - 1f
                val t = (j + 0.5f) / G * 2f - 1f
                if (pts.any { (a, b) -> (u - a * spread) * (u - a * spread) + (t - b * spread) * (t - b * spread) <= r * r }) m[j * G + i] = 1f
            }
            val mean = m.average().toFloat()
            var sq = 0f
            for (k in m.indices) { m[k] -= mean; sq += m[k] * m[k] }
            val inv = 1f / sqrt(sq)
            for (k in m.indices) m[k] *= inv
            out.add(Tpl(v, m))
        }
        out
    }

    private fun close(m: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        fun pass(src: BooleanArray, grow: Boolean): BooleanArray {
            val t = BooleanArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var hit = !grow
                for (d in -r..r) {
                    val v = src[y * w + (x + d).coerceIn(0, w - 1)]
                    if (grow && v) { hit = true; break }
                    if (!grow && !v) { hit = false; break }
                }
                t[y * w + x] = hit
            }
            val o = BooleanArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var hit = !grow
                for (d in -r..r) {
                    val v = t[(y + d).coerceIn(0, h - 1) * w + x]
                    if (grow && v) { hit = true; break }
                    if (!grow && !v) { hit = false; break }
                }
                o[y * w + x] = hit
            }
            return o
        }
        return pass(pass(m, true), false)
    }

    /** ขอบซ้าย/ขวาของก้อนในแต่ละแถว */
    private fun edges(body: BooleanArray, b: Blob, w: Int): IntArray {
        val e = IntArray(b.h * 2) { -1 }
        for (y in 0 until b.h) for (x in 0 until b.w) if (body[(y + b.y0) * w + x + b.x0]) {
            if (e[y * 2] < 0) e[y * 2] = x
            e[y * 2 + 1] = x
        }
        return e
    }

    /** ขอบก้อนที่เห็นต่างจากโครงลูกบาศก์ที่คาดไว้เฉลี่ยเท่าไร (สัดส่วนต่อความกว้าง) */
    private fun outlineError(e: IntArray, bw: Int, bh: Int, half: Float, c: Float, s: Float, sp: Float, cp: Float, needH: Float): Float {
        val a = half * c
        val b = half * s
        val topC = -(needH - bh) / 2f + (a + b) * sp
        // มุมหน้าบน: บน, ขวา, ล่าง, ซ้าย (yaw 0..90 องศา)
        val vx = floatArrayOf(-a + b, a + b, a - b, -a - b)
        val vy = floatArrayOf((-b - a) * sp, (b - a) * sp, (b + a) * sp, (-b + a) * sp)
        val drop = 2f * half * cp
        fun lerp(y: Float, x0: Float, y0: Float, x1: Float, y1: Float) =
            if (y1 - y0 < 1e-3f) x1 else x0 + (x1 - x0) * ((y - y0) / (y1 - y0)).coerceIn(0f, 1f)
        var sum = 0f
        var n = 0
        val stepY = max(1, bh / 24)
        var y = 0
        while (y < bh) {
            if (e[y * 2] >= 0) {
                val r = y + 0.5f - topC
                val lx = when {
                    r <= vy[3] -> lerp(r, vx[0], vy[0], vx[3], vy[3])
                    r <= vy[3] + drop -> vx[3]
                    else -> lerp(r, vx[3], vy[3] + drop, vx[2], vy[2] + drop)
                }
                val rx = when {
                    r <= vy[1] -> lerp(r, vx[0], vy[0], vx[1], vy[1])
                    r <= vy[1] + drop -> vx[1]
                    else -> lerp(r, vx[1], vy[1] + drop, vx[2], vy[2] + drop)
                }
                sum += abs(bw / 2f + lx - e[y * 2]) + abs(bw / 2f + rx - e[y * 2 + 1])
                n += 2
            }
            y += stepY
        }
        return if (n == 0) 1f else sum / n / bw
    }

    /**
     * ไล่มุมหมุน/มุมก้มที่ทำให้ลูกบาศก์มีขนาดเท่าก้อนที่เห็น แล้วเทียบลายแต้มบนหน้าบน
     * คืน (แต้ม, คะแนนความตรง) หรือ null
     */
    private fun fitTop(dark: BooleanArray, edge: IntArray, bw: Int, bh: Int, flat: Boolean): Pair<Int, Float>? {
        var bestV = 0
        var best = if (flat) MIN_FLAT else MIN_SCORE
        val smp = FloatArray(G * G)

        // ประเมินท่าหนึ่ง (yaw=yi*5°, grow=gi, pitch=25+pi*5°) กวาดเลื่อนศูนย์กลาง ±offs
        // อัปเดต best/bestV ทั่วทั้งฟังก์ชัน และคืนคะแนนดีสุดของท่านี้ (ไว้เลือกท่าหยาบ)
        fun eval(yi: Int, gi: Int, pi: Int, offs: Int): Float {
            val yaw = yi * 5.0 * PI / 180
            val c = cos(yaw).toFloat()
            val s = sin(yaw).toFloat()
            val grow = if (gi == 0) 1f else 1.08f
            val half = bw * grow / (2f * (c + s))
            val pit = (25 + pi * 5) * PI / 180
            val sp = sin(pit).toFloat()
            val cp = cos(pit).toFloat()
            val needH = bw * grow * sp + if (flat) 0f else 2f * half * cp
            if (needH < bh * 0.90f || needH > bh * 1.16f) return -1f
            val err = outlineError(edge, bw, bh, half, c, s, sp, if (flat) 0f else cp, needH)
            if (err > 0.10f) return -1f
            val topY = -(needH - bh) / 2f + bw * grow * sp / 2f
            var local = -1f
            val oyLo = if (flat) -offs - 2 else -offs
            for (oy in oyLo..offs) for (ox in -offs..offs) {
                val cx = bw / 2f + ox * bw * 0.04f
                val cy = topY + oy * bh * 0.04f
                var sum = 0f
                for (j in 0 until G) for (i in 0 until G) {
                    val u = ((i + 0.5f) / G * 2f - 1f) * half
                    val t = ((j + 0.5f) / G * 2f - 1f) * half
                    val x = (cx + u * c - t * s).toInt()
                    val y = (cy + (u * s + t * c) * sp).toInt()
                    val ed = i == 0 || j == 0 || i == G - 1 || j == G - 1
                    val v = if (!ed && x in 0 until bw && y in 0 until bh && dark[y * bw + x]) 1f else 0f
                    smp[j * G + i] = v
                    sum += v
                }
                if (sum < 3f || sum > G * G * 0.6f) continue
                val norm = sqrt(sum - sum * sum / (G * G))
                for (tp in templates) {
                    var dot = 0f
                    for (k in smp.indices) if (smp[k] > 0f) dot += tp.m[k]
                    val sc = dot / norm - err * 2f
                    if (sc > local) local = sc
                    if (sc > best) { best = sc; bestV = tp.value }
                }
            }
            return local
        }

        // หยาบ: กวาดมุมห่าง ๆ หาท่าที่ใกล้ที่สุด
        var byi = -1
        var bpi = 0
        var cb = -2f
        var yi = 0
        while (yi < 18) {
            var pi = 0
            while (pi < 12) {
                val sc = eval(yi, 0, pi, 0)
                if (sc > cb) { cb = sc; byi = yi; bpi = pi }
                pi += 2
            }
            yi += 2
        }
        if (byi < 0) return if (bestV > 0) bestV to best else null
        // ละเอียด: กวาดรอบท่าที่ดีสุด ครบมุมเลื่อนและทั้งสองขนาด
        for (yy in byi - 1..byi + 1) {
            if (yy < 0 || yy >= 18) continue
            for (pp in bpi - 1..bpi + 1) {
                if (pp < 0 || pp >= 12) continue
                eval(yy, 0, pp, if (flat) 2 else 1)
                eval(yy, 1, pp, if (flat) 2 else 1)
            }
        }
        return if (bestV > 0) bestV to best else null
    }

    /** คืนเต๋าที่มั่นใจสุดไม่เกิน limit ลูก เรียงซ้ายไปขวา; ว่าง = ไม่เห็นเต๋า */
    fun read(px: IntArray, w: Int, h: Int, limit: Int): List<Die> = readScored(px, w, h, limit).map { it.first }

    /** เหมือน read แต่คืนคะแนนความตรงของแต่ละลูกด้วย (ใช้ถ่วงน้ำหนักตอนโหวตหลายเฟรม) */
    fun readScored(px: IntArray, w: Int, h: Int, limit: Int): List<Pair<Die, Float>> {
        val n = w * h
        val lum = IntArray(n)
        val chr = IntArray(n)
        val red = BooleanArray(n)
        val hc = IntArray(256)
        val hl = IntArray(256)
        var valid = 0
        for (i in 0 until n) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            lum[i] = (r * 77 + g * 150 + b * 29) shr 8
            val mx = max(r, max(g, b))
            chr[i] = (mx - min(r, min(g, b))) * 255 / max(1, mx)   // ความอิ่มสี
            red[i] = r - max(g, b) > 45 && r * 10 > g * 15
            if (lum[i] > 25) { hc[chr[i]]++; hl[lum[i]]++; valid++ }   // ไม่นับขอบดำรอบคลิป
        }
        if (valid == 0) return emptyList()
        fun pct(hist: IntArray, p: Float): Int {
            var s = 0
            for (i in 0..255) { s += hist[i]; if (s >= valid * p) return i }
            return 255
        }
        val bgC = pct(hc, 0.5f)
        val bgL = pct(hl, 0.5f)
        val colored = bgC >= 38
        // พื้นมีสี: เต๋า = สีจืดกว่าพื้น / พื้นไม่มีสี: เต๋า = สว่างกว่าพื้น

        class Cand(val die: Die, val score: Float)
        val cands = ArrayList<Cand>()
        // แสงแต่ละที่ต่างกัน: ลองหลายระดับ แล้วให้คะแนนลายเป็นตัวตัดสิน
        // รอบแรกหาเต๋าทั้งลูก รอบหลังหาเฉพาะแผ่นหน้าบนที่สว่าง (ด้านข้างอยู่ในเงาจนกลืนกับพื้น)
        val passes = ArrayList<Pair<Float, Boolean>>()
        for (v in if (colored) floatArrayOf(0.45f, 0.58f, 0.70f, 0.80f) else floatArrayOf(18f, 35f, 60f)) passes.add(v to false)
        for (v in floatArrayOf(10f, 20f, 32f)) passes.add(v to true)
        for ((lv, flat) in passes) {
        val raw = BooleanArray(n) {
            if (flat) lum[it] > bgL + lv && (!colored || chr[it] < bgC * 0.97f)
            else if (colored) chr[it] < bgC * lv && lum[it] > bgL * 0.55f else lum[it] > bgL + lv && chr[it] < 70
        }
        val body = if (flat) close(raw, w, h, 2) else raw   // ปิดขอบฟุ้งรอบแต้มจากการบีบอัดวิดีโอ
        for (bl in blobs(body, w, h)) {
            val side = max(bl.w, bl.h)
            if (side < 22 || side > max(w, h) * 0.3f) continue
            if (side > (if (flat) 2.3f else 1.6f) * min(bl.w, bl.h)) continue
            if (bl.n < 0.38f * bl.w * bl.h) continue
            val hist = IntArray(256)
            for (y in bl.y0..bl.y1) for (x in bl.x0..bl.x1) if (body[y * w + x]) hist[lum[y * w + x]]++
            var s = 0
            var bright = 255
            for (i in 0..255) { s += hist[i]; if (s >= bl.n * 0.7f) { bright = i; break } }
            val pm = BooleanArray(bl.w * bl.h)
            for (y in 0 until bl.h) for (x in 0 until bl.w) {
                val i = (y + bl.y0) * w + x + bl.x0
                pm[y * bl.w + x] = red[i] || lum[i] < bright * 0.56f
            }
            if (pm.none { it }) continue
            if (solidity(body, pm, bl, w) < (if (flat) 0.80f else 0.86f)) continue
            val fit = fitTop(pm, edges(body, bl, w), bl.w, bl.h, flat) ?: continue
            cands.add(Cand(
                Die((bl.x0 + bl.x1 + 1) / 2f / w, (bl.y0 + bl.y1 + 1) / 2f / h, bl.w.toFloat() / w, bl.h.toFloat() / h, fit.first),
                fit.second
            ))
        }
        }
        val keep = ArrayList<Pair<Die, Float>>()
        for (c in cands.sortedByDescending { it.score }) {
            if (keep.size >= limit) break
            if (keep.any { (it, _) -> abs(it.cx - c.die.cx) < (it.w + c.die.w) * 0.4f && abs(it.cy - c.die.cy) < (it.h + c.die.h) * 0.4f }) continue
            keep.add(c.die to c.score)
        }
        return keep.sortedBy { it.first.cx }
    }
}
