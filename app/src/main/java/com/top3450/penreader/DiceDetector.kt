package com.top3450.penreader

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** เต๋าหนึ่งลูกที่อ่านได้: กรอบ (0..1 ของภาพ) และแต้ม */
data class Die(val cx: Float, val cy: Float, val w: Float, val h: Float, val value: Int)

/**
 * อ่านแต้มเต๋าที่มองเห็นจากภาพขาวดำ (ความสว่าง 0..255)
 * 1) หาแต้ม = จุดกลม ๆ ที่เข้มกว่ารอบข้าง
 * 2) หาหน้าเต๋า = ก้อนสว่าง (แบ่งด้วย Otsu)
 * 3) แต้มที่อยู่บนหน้าเดียวกัน = เต๋าลูกเดียวกัน
 * ถ้าแยกหน้าเต๋าไม่ได้ (เช่นเต๋าขาวบนโต๊ะขาว) จะจับกลุ่มแต้มจากระยะห่างแทน
 */
object DiceDetector {

    private class Comp(
        var area: Int = 0,
        var minX: Int = Int.MAX_VALUE, var maxX: Int = -1,
        var minY: Int = Int.MAX_VALUE, var maxY: Int = -1,
        var sx: Long = 0, var sy: Long = 0
    ) {
        val bw get() = maxX - minX + 1
        val bh get() = maxY - minY + 1
        val cx get() = sx.toFloat() / area
        val cy get() = sy.toFloat() / area
    }

    private class Pip(val x: Float, val y: Float, val area: Int, var face: Int = 0)

    /** ติดป้ายก้อนที่ติดกัน (4 ทิศ) คืนรายการก้อน; labels[i] = เลขก้อน (เริ่ม 1) หรือ 0 */
    private fun label(mask: ByteArray, w: Int, h: Int, labels: IntArray): ArrayList<Comp> {
        val comps = ArrayList<Comp>()
        comps.add(Comp()) // ช่อง 0 ว่างไว้
        java.util.Arrays.fill(labels, 0)
        val q = IntArray(w * h)
        for (start in 0 until w * h) {
            if (mask[start].toInt() == 0 || labels[start] != 0) continue
            val id = comps.size
            val c = Comp()
            var head = 0
            var tail = 0
            q[tail++] = start
            labels[start] = id
            while (head < tail) {
                val i = q[head++]
                val x = i % w
                val y = i / w
                c.area++
                c.sx += x
                c.sy += y
                if (x < c.minX) c.minX = x
                if (x > c.maxX) c.maxX = x
                if (y < c.minY) c.minY = y
                if (y > c.maxY) c.maxY = y
                if (x > 0 && mask[i - 1].toInt() != 0 && labels[i - 1] == 0) { labels[i - 1] = id; q[tail++] = i - 1 }
                if (x < w - 1 && mask[i + 1].toInt() != 0 && labels[i + 1] == 0) { labels[i + 1] = id; q[tail++] = i + 1 }
                if (y > 0 && mask[i - w].toInt() != 0 && labels[i - w] == 0) { labels[i - w] = id; q[tail++] = i - w }
                if (y < h - 1 && mask[i + w].toInt() != 0 && labels[i + w] == 0) { labels[i + w] = id; q[tail++] = i + w }
            }
            comps.add(c)
        }
        return comps
    }

    private fun otsu(v: IntArray): Int {
        val hist = IntArray(256)
        for (x in v) hist[x.coerceIn(0, 255)]++
        val total = v.size.toDouble()
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i].toDouble()
        var wB = 0.0
        var sumB = 0.0
        var best = 0.0
        var t = 128
        for (i in 0..255) {
            wB += hist[i]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += i * hist[i].toDouble()
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; t = i }
        }
        return t
    }

    /**
     * lum: ความสว่างขนาด w*h, darkPips = เต๋าสีอ่อนแต้มเข้ม (false = เต๋าสีเข้มแต้มสว่าง)
     * sens: ความต่างความสว่างขั้นต่ำของแต้ม (ยิ่งน้อยยิ่งไว)
     */
    fun detect(lum: IntArray, w: Int, h: Int, darkPips: Boolean, sens: Int): List<Die> {
        val n = w * h
        if (n == 0) return emptyList()
        // ทำให้เป็นแบบเดียวกันเสมอ: หน้าเต๋าสว่าง แต้มเข้ม
        val l = if (darkPips) lum else IntArray(n) { 255 - lum[it] }

        val w1 = w + 1
        val ii = IntArray(w1 * (h + 1))
        for (y in 0 until h) {
            var row = 0
            for (x in 0 until w) {
                row += l[y * w + x]
                ii[(y + 1) * w1 + x + 1] = ii[y * w1 + x + 1] + row
            }
        }
        fun boxMean(x: Int, y: Int, r: Int): Int {
            val x0 = max(0, x - r)
            val x1 = min(w - 1, x + r)
            val y0 = max(0, y - r)
            val y1 = min(h - 1, y + r)
            val s = ii[(y1 + 1) * w1 + x1 + 1] - ii[y0 * w1 + x1 + 1] - ii[(y1 + 1) * w1 + x0] + ii[y0 * w1 + x0]
            return s / ((x1 - x0 + 1) * (y1 - y0 + 1))
        }

        // ---------- 1) แต้ม ----------
        val br = max(4, w / 36)
        val pipMask = ByteArray(n)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (l[i] < boxMean(x, y, br) - sens) pipMask[i] = 1
            }
        }
        val labels = IntArray(n)
        val pc = label(pipMask, w, h, labels)
        val maxA = (w * 0.07f).let { (it * it).toInt() }
        val cand = ArrayList<Pip>()
        for (k in 1 until pc.size) {
            val c = pc[k]
            if (c.area < 5 || c.area > maxA) continue
            val bw = c.bw
            val bh = c.bh
            if (max(bw, bh) > 2.2f * min(bw, bh)) continue
            if (c.area.toFloat() / (bw * bh) < 0.42f) continue
            cand.add(Pip(c.cx, c.cy, c.area))
        }
        if (cand.isEmpty()) return emptyList()
        val sorted = cand.map { it.area }.sorted()
        val med = sorted[sorted.size / 2].toFloat()
        val pips = cand.filter { it.area >= med * 0.3f && it.area <= med * 3f }
        if (pips.isEmpty()) return emptyList()
        val r = sqrt(med / Math.PI.toFloat()).coerceAtLeast(1.2f)

        // ---------- 2) หน้าเต๋า ----------
        val t = otsu(l)
        val faceMask = ByteArray(n)
        for (i in 0 until n) if (l[i] > t) faceMask[i] = 1
        val faceLab = IntArray(n)
        val fc = label(faceMask, w, h, faceLab)
        val okFace = BooleanArray(fc.size)
        for (k in 1 until fc.size) {
            val c = fc[k]
            val sq = max(c.bw, c.bh) <= 2.6f * min(c.bw, c.bh)
            okFace[k] = c.area < n / 4 && c.area > med * 4 && sq
        }

        // ---------- 3) แต้มอยู่บนหน้าไหน ----------
        val d = r + max(2f, r * 0.8f)
        for (p in pips) {
            val votes = HashMap<Int, Int>()
            for (a in 0 until 8) {
                val ang = a * Math.PI / 4
                val x = (p.x + d * cos(ang)).roundToInt()
                val y = (p.y + d * sin(ang)).roundToInt()
                if (x < 0 || y < 0 || x >= w || y >= h) continue
                val lb = faceLab[y * w + x]
                if (lb > 0 && okFace[lb]) votes[lb] = (votes[lb] ?: 0) + 1
            }
            val best = votes.maxByOrNull { it.value }
            if (best != null && best.value >= 3) p.face = best.key
        }

        val out = ArrayList<Die>()
        val groups = pips.filter { it.face > 0 }.groupBy { it.face }
        val leftover = ArrayList<Pip>()
        for ((face, list) in groups) {
            if (list.size in 1..6) {
                val c = fc[face]
                out.add(Die((c.minX + c.maxX + 1) / 2f / w, (c.minY + c.maxY + 1) / 2f / h,
                    c.bw.toFloat() / w, c.bh.toFloat() / h, list.size))
            } else {
                leftover.addAll(list)
            }
        }
        // ถ้าหาหน้าเต๋าไม่ได้เลย ใช้แต้มทั้งหมดจับกลุ่มจากระยะห่าง
        if (groups.isEmpty()) leftover.addAll(pips)
        if (leftover.isNotEmpty()) out.addAll(cluster(leftover, r, w, h))
        return out.sortedBy { it.cx }
    }

    /** จับกลุ่มแต้มที่อยู่ใกล้กัน (แต้มติดกันบนหน้าเดียวห่างไม่เกิน ~4.6 รัศมี) */
    private fun cluster(pips: List<Pip>, r: Float, w: Int, h: Int): List<Die> {
        val m = pips.size
        val parent = IntArray(m) { it }
        fun find(a: Int): Int {
            var x = a
            while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }
            return x
        }
        val link = 4.6f * r
        for (i in 0 until m) for (j in i + 1 until m) {
            val dx = pips[i].x - pips[j].x
            val dy = pips[i].y - pips[j].y
            if (dx * dx + dy * dy <= link * link) parent[find(i)] = find(j)
        }
        val groups = (0 until m).groupBy { find(it) }.values.map { g -> g.map { pips[it] } }.toMutableList()

        // หน้า 2: แต้มสองจุดห่างกันแนวทแยง (~7.8 รัศมี) จับคู่ก้อนเดี่ยวที่ใกล้กันที่สุด
        val singles = groups.filter { it.size == 1 }.toMutableList()
        val used = HashSet<Int>()
        val merged = ArrayList<List<Pip>>()
        for (i in singles.indices) {
            if (i in used) continue
            var bestJ = -1
            var bestD = Float.MAX_VALUE
            for (j in singles.indices) {
                if (j == i || j in used) continue
                val dx = singles[i][0].x - singles[j][0].x
                val dy = singles[i][0].y - singles[j][0].y
                val dd = sqrt(dx * dx + dy * dy)
                if (dd < bestD) { bestD = dd; bestJ = j }
            }
            if (bestJ >= 0 && bestD <= 9f * r) {
                used.add(i)
                used.add(bestJ)
                merged.add(singles[i] + singles[bestJ])
            }
        }
        val finalGroups = groups.filter { it.size > 1 } + singles.filterIndexed { i, _ -> i !in used } + merged

        val out = ArrayList<Die>()
        for (g in finalGroups) {
            if (g.size > 6) continue
            var x0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (p in g) {
                x0 = min(x0, p.x); x1 = max(x1, p.x)
                y0 = min(y0, p.y); y1 = max(y1, p.y)
            }
            val pad = 3f * r
            val bw = (x1 - x0) + 2 * pad
            val bh = (y1 - y0) + 2 * pad
            val side = max(bw, bh)
            out.add(Die((x0 + x1) / 2f / w, (y0 + y1) / 2f / h, side / w, side / h, g.size))
        }
        return out
    }
}
