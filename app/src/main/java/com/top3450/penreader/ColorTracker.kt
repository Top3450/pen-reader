package com.top3450.penreader

import android.os.SystemClock
import androidx.camera.core.ImageProxy
import kotlin.math.abs
import kotlin.math.max

/** ผลการจับในแต่ละเฟรม: ux, uy = ตำแหน่ง 0..1 ในภาพที่ตั้งตรงแล้ว (ยังไม่กลับซ้าย-ขวา) */
data class TrackResult(
    val found: Boolean,
    val ux: Float,
    val uy: Float,
    val aspect: Float,
    val t: Long,
    val hasTarget: Boolean,
    val tu: Int,
    val tv: Int,
    val ty: Int,
    val pickOk: Boolean?
)

/**
 * ล็อคเป้าที่ฝาปากกาจากสี (ค่า U/V ของภาพ YUV จากกล้อง)
 * - แบ่งพิกเซลที่สีตรงเป็นก้อน แล้วเลือกก้อนที่อยู่ใกล้ตำแหน่งที่คาดไว้ที่สุด
 *   ของสีเดียวกันที่อยู่ไกล (เช่นเสื้อ) จะไม่ดึงเป้าออกจากปากกา
 * - เดาตำแหน่งถัดไปจากความเร็ว และค่อย ๆ ขยายวงค้นหาเมื่อหลุด
 * - ปรับสีเป้าตามแสงทีละนิด แต่ไม่ให้ห่างจากสีที่เลือกไว้
 */
class ColorTracker(private val onResult: (TrackResult) -> Unit) {

    @Volatile var tolerance = 30
    @Volatile private var pickReq: FloatArray? = null
    @Volatile private var colorReq: IntArray? = null
    @Volatile private var clearReq = false
    @Volatile private var resetReq = false

    private var hasTarget = false
    private var baseY = 128
    private var baseU = 128
    private var baseV = 128
    private var tY = 128f
    private var tU = 128f
    private var tV = 128f
    private var lastCx = -1f
    private var lastCy = -1f
    private var velX = 0f
    private var velY = 0f
    private var lostFrames = 99
    private var smValid = false
    private var smX = 0f
    private var smY = 0f

    private var mask = ByteArray(0)
    private var labels = IntArray(0)
    private var queue = IntArray(0)

    fun requestPick(ux: Float, uy: Float) {
        pickReq = floatArrayOf(ux, uy)
    }

    /** ใช้สีที่บันทึกไว้ (Y, U, V) เพื่อล็อคทันทีตอนเปิดแอพ */
    fun setTargetColor(y: Int, u: Int, v: Int) {
        colorReq = intArrayOf(y, u, v)
    }

    fun clearTarget() {
        clearReq = true
    }

    fun resetTracking() {
        resetReq = true
    }

    private fun forget() {
        lastCx = -1f
        lastCy = -1f
        velX = 0f
        velY = 0f
        lostFrames = 99
        smValid = false
    }

    fun process(image: ImageProxy) {
        val now = SystemClock.uptimeMillis()
        val w = image.width
        val h = image.height
        val rot = image.imageInfo.rotationDegrees
        val aspect = if (rot % 180 != 0) h.toFloat() / w else w.toFloat() / h

        if (clearReq) {
            clearReq = false
            hasTarget = false
            forget()
        }
        if (resetReq) {
            resetReq = false
            forget()
        }
        val cr = colorReq
        if (cr != null) {
            colorReq = null
            baseY = cr[0]
            baseU = cr[1]
            baseV = cr[2]
            tY = baseY.toFloat()
            tU = baseU.toFloat()
            tV = baseV.toFloat()
            hasTarget = true
            forget()
        }

        val planes = image.planes
        val yB = planes[0].buffer
        val uB = planes[1].buffer
        val vB = planes[2].buffer
        val yRow = planes[0].rowStride
        val yPix = planes[0].pixelStride
        val uvRow = planes[1].rowStride
        val uvPix = planes[1].pixelStride
        val cw = w / 2
        val ch = h / 2
        val tol = tolerance

        fun uAt(x: Int, y: Int): Int = uB.get(y * uvRow + x * uvPix).toInt() and 0xFF
        fun vAt(x: Int, y: Int): Int = vB.get(y * uvRow + x * uvPix).toInt() and 0xFF
        fun yAt(x: Int, y: Int): Int = yB.get((y * 2) * yRow + (x * 2) * yPix).toInt() and 0xFF

        // ---------- แตะเลือกสี: ขยายพื้นที่จากจุดที่แตะ เอาสีเฉลี่ยของทั้งฝาปากกา ----------
        var pickOk: Boolean? = null
        val pr = pickReq
        if (pr != null) {
            pickReq = null
            val n0 = toRaw(pr[0], pr[1], rot)
            val cx = (n0[0] * cw).toInt().coerceIn(1, cw - 2)
            val cy = (n0[1] * ch).toInt().coerceIn(1, ch - 2)
            var su = 0
            var sv = 0
            for (dy in -1..1) {
                for (dx in -1..1) {
                    su += uAt(cx + dx, cy + dy)
                    sv += vAt(cx + dx, cy + dy)
                }
            }
            val seedU = su / 9
            val seedV = sv / 9
            val r = 24
            val side = 2 * r + 1
            val seen = BooleanArray(side * side)
            val q = IntArray(side * side)
            var head = 0
            var tail = 0
            val first = r * side + r
            q[tail++] = first
            seen[first] = true
            var cnt = 0
            var au = 0L
            var av = 0L
            var ay = 0L
            while (head < tail) {
                val k = q[head++]
                val lx = k % side
                val ly = k / side
                val x = cx + lx - r
                val y = cy + ly - r
                cnt++
                au += uAt(x, y)
                av += vAt(x, y)
                ay += yAt(x, y)
                for (dir in 0 until 4) {
                    val nx = lx + when (dir) { 0 -> -1; 1 -> 1; else -> 0 }
                    val ny = ly + when (dir) { 2 -> -1; 3 -> 1; else -> 0 }
                    if (nx < 0 || ny < 0 || nx >= side || ny >= side) continue
                    val gx = cx + nx - r
                    val gy = cy + ny - r
                    if (gx < 0 || gy < 0 || gx >= cw || gy >= ch) continue
                    val kk = ny * side + nx
                    if (seen[kk]) continue
                    seen[kk] = true
                    if (abs(uAt(gx, gy) - seedU) + abs(vAt(gx, gy) - seedV) <= 16) q[tail++] = kk
                }
            }
            baseU = (au / cnt).toInt()
            baseV = (av / cnt).toInt()
            baseY = (ay / cnt).toInt()
            tU = baseU.toFloat()
            tV = baseV.toFloat()
            tY = baseY.toFloat()
            pickOk = abs(baseU - 128) + abs(baseV - 128) >= 14
            hasTarget = true
            forget()
            lastCx = cx.toFloat()
            lastCy = cy.toFloat()
            lostFrames = 0
        }

        if (!hasTarget) {
            onResult(TrackResult(false, 0f, 0f, aspect, now, false, baseU, baseV, baseY, pickOk))
            return
        }

        // ---------- หาก้อนสีในกรอบ คืน [cx, cy, จำนวน, U เฉลี่ย, V เฉลี่ย, Y เฉลี่ย] ----------
        fun findBlob(px: Float, py: Float, rad: Int, step: Int, near: Boolean): FloatArray? {
            val x0 = (px.toInt() - rad).coerceIn(0, cw - 1)
            val x1 = (px.toInt() + rad).coerceIn(0, cw - 1)
            val y0 = (py.toInt() - rad).coerceIn(0, ch - 1)
            val y1 = (py.toInt() + rad).coerceIn(0, ch - 1)
            val gw = (x1 - x0) / step + 1
            val gh = (y1 - y0) / step + 1
            val n = gw * gh
            if (mask.size < n) {
                mask = ByteArray(n)
                labels = IntArray(n)
                queue = IntArray(n)
            }
            val tu = tU
            val tv = tV
            val ty = tY
            for (gy in 0 until gh) {
                val y = y0 + gy * step
                for (gx in 0 until gw) {
                    val x = x0 + gx * step
                    val i = gy * gw + gx
                    labels[i] = 0
                    val d = abs(uAt(x, y) - tu) + abs(vAt(x, y) - tv)
                    mask[i] = if (d <= tol && abs(yAt(x, y) - ty) <= 110f) 1 else 0
                }
            }

            val minCnt = if (step == 1) 4 else 2
            var best: FloatArray? = null
            var bestScore = 0f
            var label = 0
            for (start in 0 until n) {
                if (mask[start].toInt() != 1 || labels[start] != 0) continue
                label++
                var head = 0
                var tail = 0
                queue[tail++] = start
                labels[start] = label
                var cnt = 0
                var sx = 0f
                var sy = 0f
                var su = 0f
                var sv = 0f
                var syy = 0f
                while (head < tail) {
                    val i = queue[head++]
                    val gx = i % gw
                    val gy = i / gw
                    val x = x0 + gx * step
                    val y = y0 + gy * step
                    cnt++
                    sx += gx
                    sy += gy
                    su += uAt(x, y)
                    sv += vAt(x, y)
                    syy += yAt(x, y)
                    if (gx > 0) {
                        val j = i - 1
                        if (mask[j].toInt() == 1 && labels[j] == 0) { labels[j] = label; queue[tail++] = j }
                    }
                    if (gx < gw - 1) {
                        val j = i + 1
                        if (mask[j].toInt() == 1 && labels[j] == 0) { labels[j] = label; queue[tail++] = j }
                    }
                    if (gy > 0) {
                        val j = i - gw
                        if (mask[j].toInt() == 1 && labels[j] == 0) { labels[j] = label; queue[tail++] = j }
                    }
                    if (gy < gh - 1) {
                        val j = i + gw
                        if (mask[j].toInt() == 1 && labels[j] == 0) { labels[j] = label; queue[tail++] = j }
                    }
                }
                if (cnt < minCnt) continue
                val bx = x0 + (sx / cnt) * step
                val by = y0 + (sy / cnt) * step
                val score = if (near) {
                    val dx = (bx - px) / rad
                    val dy = (by - py) / rad
                    cnt / (1f + 6f * (dx * dx + dy * dy))
                } else {
                    cnt.toFloat()
                }
                if (score > bestScore) {
                    bestScore = score
                    best = floatArrayOf(bx, by, cnt.toFloat(), su / cnt, sv / cnt, syy / cnt)
                }
            }
            return best
        }

        val full = max(cw, ch)
        val baseRad = (full * 0.12f).toInt().coerceAtLeast(12)
        var res: FloatArray? = null
        if (lastCx >= 0f && lostFrames < 40) {
            val k = (lostFrames + 1).toFloat()
            val px = (lastCx + velX * k).coerceIn(0f, cw - 1f)
            val py = (lastCy + velY * k).coerceIn(0f, ch - 1f)
            val rad = (baseRad * (1f + lostFrames * 0.35f)).toInt().coerceAtMost(full)
            res = findBlob(px, py, rad, if (rad > baseRad * 2) 2 else 1, true)
        }
        if (res == null && (lastCx < 0f || lostFrames >= 40)) {
            res = findBlob(cw / 2f, ch / 2f, full, 2, false)
        }

        if (res != null) {
            val bx = res[0]
            val by = res[1]
            if (lostFrames == 0 && lastCx >= 0f) {
                velX = (0.5f * velX + 0.5f * (bx - lastCx)).coerceIn(-20f, 20f)
                velY = (0.5f * velY + 0.5f * (by - lastCy)).coerceIn(-20f, 20f)
            } else {
                velX = 0f
                velY = 0f
            }
            lastCx = bx
            lastCy = by
            lostFrames = 0
            tU = (tU + 0.06f * (res[3] - tU)).coerceIn(baseU - 14f, baseU + 14f)
            tV = (tV + 0.06f * (res[4] - tV)).coerceIn(baseV - 14f, baseV + 14f)
            tY = (tY + 0.10f * (res[5] - tY)).coerceIn(baseY - 70f, baseY + 70f)

            val u = toUpright((bx + 0.5f) / cw, (by + 0.5f) / ch, rot)
            if (smValid && abs(u[0] - smX) + abs(u[1] - smY) < 0.25f) {
                smX += 0.65f * (u[0] - smX)
                smY += 0.65f * (u[1] - smY)
            } else {
                smX = u[0]
                smY = u[1]
                smValid = true
            }
            onResult(TrackResult(true, smX, smY, aspect, now, true, baseU, baseV, baseY, pickOk))
        } else {
            lostFrames++
            velX *= 0.7f
            velY *= 0.7f
            if (lostFrames > 3) smValid = false
            onResult(TrackResult(false, smX, smY, aspect, now, true, baseU, baseV, baseY, pickOk))
        }
    }

    companion object {
        /** พิกัดภาพดิบจากเซนเซอร์ (0..1) -> พิกัดภาพตั้งตรง */
        fun toUpright(nx: Float, ny: Float, rot: Int): FloatArray = when (rot) {
            90 -> floatArrayOf(1f - ny, nx)
            180 -> floatArrayOf(1f - nx, 1f - ny)
            270 -> floatArrayOf(ny, 1f - nx)
            else -> floatArrayOf(nx, ny)
        }

        /** พิกัดภาพตั้งตรง -> พิกัดภาพดิบจากเซนเซอร์ */
        fun toRaw(ux: Float, uy: Float, rot: Int): FloatArray = when (rot) {
            90 -> floatArrayOf(uy, 1f - ux)
            180 -> floatArrayOf(1f - ux, 1f - uy)
            270 -> floatArrayOf(1f - uy, ux)
            else -> floatArrayOf(ux, uy)
        }
    }
}
