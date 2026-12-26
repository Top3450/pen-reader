package com.top3450.penreader

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * จับถ้วยจากการเคลื่อนไหว แบบเกาะนิ่งตามถ้วย
 * - เริ่มจากจุดที่ผู้ใช้แตะ (seed) ซึ่งอยู่บนถ้วย
 * - แต่ละเฟรมหาจุดที่ขยับ "ใกล้ตำแหน่งเดิม" เท่านั้น (มือหรือของที่ขอบภาพจึงไม่ดึงเป้าออก)
 * - ปรับตำแหน่งแบบนุ่ม (low-pass) เป้าเลยไม่กระโดด และคงอยู่กับที่ตอนถ้วยหยุด
 * ใช้ได้กับถ้วยสีอะไรก็ได้ รวมถึงสีกลืนพื้นและภาพเบลอ ที่การจับด้วยสีไม่ติด
 */
class CupTracker {
    var x = 0.5f
        private set
    var y = 0.5f
        private set
    var seeded = false
        private set
    /** จำนวนเฟรมติดกันที่จับการเคลื่อนไหวได้ (ใช้ดูว่ากำลังเขย่าอยู่ไหม) */
    var movingStreak = 0
        private set

    private var prev: IntArray? = null
    private var pw = 0
    private var ph = 0

    fun seed(ux: Float, uy: Float) {
        x = ux.coerceIn(0f, 1f)
        y = uy.coerceIn(0f, 1f)
        seeded = true
        prev = null
        movingStreak = 0
    }

    /** ป้อนภาพความสว่างที่ตั้งตรงแล้ว (w×h). คืน true ถ้าขยับในเฟรมนี้ */
    fun update(lum: IntArray, w: Int, h: Int): Boolean {
        if (!seeded) { x = 0.5f; y = 0.5f; seeded = true }
        val p = prev
        var moved = false
        if (p != null && pw == w && ph == h) {
            val cxp = x * w
            val cyp = y * h
            val rad = (0.30f * max(w, h)).toInt().coerceAtLeast(16)
            val x0 = max(0, (cxp - rad).toInt())
            val x1 = min(w - 1, (cxp + rad).toInt())
            val y0 = max(0, (cyp - rad).toInt())
            val y1 = min(h - 1, (cyp + rad).toInt())
            var sx = 0.0
            var sy = 0.0
            var sw = 0.0
            var cnt = 0
            for (yy in y0..y1) {
                var idx = yy * w + x0
                for (xx in x0..x1) {
                    val d = abs(lum[idx] - p[idx])
                    if (d > 16) { sx += xx * d; sy += yy * d; sw += d; cnt++ }
                    idx++
                }
            }
            val area = (x1 - x0 + 1) * (y1 - y0 + 1)
            if (sw > 0 && cnt > area / 120) {
                val mx = (sx / sw).toFloat() / w
                val my = (sy / sw).toFloat() / h
                x += 0.35f * (mx - x)   // ปรับแบบนุ่ม เป้าไม่กระโดด
                y += 0.35f * (my - y)
                x = x.coerceIn(0f, 1f)
                y = y.coerceIn(0f, 1f)
                moved = true
            }
        }
        prev = lum
        pw = w
        ph = h
        movingStreak = if (moved) movingStreak + 1 else 0
        return moved
    }
}
