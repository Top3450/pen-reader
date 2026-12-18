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
 * จับวัตถุจากสี โดยเทียบค่าสี U/V ของภาพ YUV จากกล้องโดยตรง
 * (ทนแสงเปลี่ยนได้ดีกว่า RGB) ทำงานบนเธรดวิเคราะห์ภาพของ CameraX
 */
class ColorTracker(private val onResult: (TrackResult) -> Unit) {

    @Volatile var tolerance = 30
    @Volatile private var pickReq: FloatArray? = null
    @Volatile private var clearReq = false
    @Volatile private var resetReq = false

    private var hasTarget = false
    private var tu = 128
    private var tv = 128
    private var ty = 128
    private var lastCx = -1f
    private var lastCy = -1f
    private var lostFrames = 99
    private var smValid = false
    private var smX = 0f
    private var smY = 0f

    fun requestPick(ux: Float, uy: Float) {
        pickReq = floatArrayOf(ux, uy)
    }

    fun clearTarget() {
        clearReq = true
    }

    fun resetTracking() {
        resetReq = true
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
            lostFrames = 99
            smValid = false
        }
        if (resetReq) {
            resetReq = false
            lostFrames = 99
            lastCx = -1f
            smValid = false
        }

        val planes = image.planes
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRow = planes[0].rowStride
        val yPix = planes[0].pixelStride
        val uvRow = planes[1].rowStride
        val uvPix = planes[1].pixelStride
        val cw = w / 2
        val ch = h / 2

        var pickOk: Boolean? = null
        val pr = pickReq
        if (pr != null) {
            pickReq = null
            val n = toRaw(pr[0], pr[1], rot)
            val cx = (n[0] * cw).toInt().coerceIn(2, cw - 3)
            val cy = (n[1] * ch).toInt().coerceIn(2, ch - 3)
            var su = 0
            var sv = 0
            var sy = 0
            var c = 0
            for (dy in -2..2) {
                for (dx in -2..2) {
                    val x = cx + dx
                    val y = cy + dy
                    val i = y * uvRow + x * uvPix
                    su += uBuf.get(i).toInt() and 0xFF
                    sv += vBuf.get(i).toInt() and 0xFF
                    sy += yBuf.get((y * 2) * yRow + (x * 2) * yPix).toInt() and 0xFF
                    c++
                }
            }
            tu = su / c
            tv = sv / c
            ty = sy / c
            pickOk = abs(tu - 128) + abs(tv - 128) >= 14
            hasTarget = true
            lastCx = cx.toFloat()
            lastCy = cy.toFloat()
            lostFrames = 0
            smValid = false
        }

        if (!hasTarget) {
            onResult(TrackResult(false, 0f, 0f, aspect, now, false, tu, tv, ty, pickOk))
            return
        }

        val tol = tolerance
        val targetU = tu
        val targetV = tv
        val targetY = ty

        // น้ำหนักของพิกเซล (สีใกล้มาก = น้ำหนักมาก), 0 = ไม่ตรงสี
        fun weightAt(x: Int, y: Int): Float {
            val i = y * uvRow + x * uvPix
            val u = uBuf.get(i).toInt() and 0xFF
            val v = vBuf.get(i).toInt() and 0xFF
            val d = abs(u - targetU) + abs(v - targetV)
            if (d > tol) return 0f
            val yy = yBuf.get((y * 2) * yRow + (x * 2) * yPix).toInt() and 0xFF
            if (abs(yy - targetY) > 110) return 0f
            return (tol - d + 1).toFloat()
        }

        // ค้นในกรอบเล็ก ๆ คืน [sumX, sumY, sumW, count]
        fun scanWindow(cxIn: Float, cyIn: Float, rad: Int): FloatArray {
            val x0 = (cxIn.toInt() - rad).coerceAtLeast(0)
            val x1 = (cxIn.toInt() + rad).coerceAtMost(cw - 1)
            val y0 = (cyIn.toInt() - rad).coerceAtLeast(0)
            val y1 = (cyIn.toInt() + rad).coerceAtMost(ch - 1)
            var sx = 0f
            var sy = 0f
            var sw = 0f
            var n = 0
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val wt = weightAt(x, y)
                    if (wt > 0f) {
                        sx += x * wt
                        sy += y * wt
                        sw += wt
                        n++
                    }
                }
            }
            return floatArrayOf(sx, sy, sw, n.toFloat())
        }

        val rad = (max(cw, ch) * 0.14f).toInt().coerceAtLeast(12)
        var found = false
        var cxF = 0f
        var cyF = 0f

        // 1) ค้นรอบตำแหน่งเดิมก่อน (เร็วและไม่หลงไปจับของสีเดียวกันที่อื่น)
        if (lostFrames < 8 && lastCx >= 0f) {
            val r = scanWindow(lastCx, lastCy, rad)
            if (r[3] >= 4f) {
                found = true
                cxF = r[0] / r[2]
                cyF = r[1] / r[2]
            }
        }

        // 2) หลุด: ค้นทั้งภาพแบบหยาบ แบ่งเป็นช่อง เลือกช่องที่สีตรงมากที่สุด แล้วค้นละเอียดรอบช่องนั้น
        if (!found) {
            val bs = rad
            val bw = cw / bs + 1
            val bh = ch / bs + 1
            val bx = FloatArray(bw * bh)
            val by = FloatArray(bw * bh)
            val bwt = FloatArray(bw * bh)
            val bn = IntArray(bw * bh)
            var y = 0
            while (y < ch) {
                var x = 0
                while (x < cw) {
                    val wt = weightAt(x, y)
                    if (wt > 0f) {
                        val b = (y / bs) * bw + (x / bs)
                        bx[b] += x * wt
                        by[b] += y * wt
                        bwt[b] += wt
                        bn[b]++
                    }
                    x += 2
                }
                y += 2
            }
            var best = -1
            var bestW = 0f
            for (b in bwt.indices) {
                if (bn[b] >= 3 && bwt[b] > bestW) {
                    bestW = bwt[b]
                    best = b
                }
            }
            if (best >= 0) {
                val r = scanWindow(bx[best] / bwt[best], by[best] / bwt[best], rad)
                if (r[3] >= 4f) {
                    found = true
                    cxF = r[0] / r[2]
                    cyF = r[1] / r[2]
                }
            }
        }

        if (found) {
            lastCx = cxF
            lastCy = cyF
            lostFrames = 0
            val nx = (cxF + 0.5f) / cw
            val ny = (cyF + 0.5f) / ch
            val u = toUpright(nx, ny, rot)
            if (smValid) {
                smX += 0.55f * (u[0] - smX)
                smY += 0.55f * (u[1] - smY)
            } else {
                smX = u[0]
                smY = u[1]
                smValid = true
            }
            onResult(TrackResult(true, smX, smY, aspect, now, true, tu, tv, ty, pickOk))
        } else {
            lostFrames++
            if (lostFrames > 3) smValid = false
            onResult(TrackResult(false, smX, smY, aspect, now, true, tu, tv, ty, pickOk))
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
