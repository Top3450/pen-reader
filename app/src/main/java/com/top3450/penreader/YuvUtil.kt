package com.top3450.penreader

/** ภาพหนึ่งเฟรมในรูป YUV แบบแยกระนาบ (U, V ครึ่งความละเอียด) + ความสว่างแบบ Int สำหรับตัวอ่านเต๋า */
class Yuv(val w: Int, val h: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray, val lum: IntArray)

object YuvUtil {
    /** แปลงพิกเซล ARGB (เช่นจาก Bitmap.getPixels) เป็น YUV; ตัดขนาดให้เป็นเลขคู่ */
    fun fromArgb(px: IntArray, srcW: Int, srcH: Int): Yuv {
        val w = srcW and 1.inv()
        val h = srcH and 1.inv()
        val cw = w / 2
        val ch = h / 2
        val y = ByteArray(w * h)
        val lum = IntArray(w * h)
        val u = ByteArray(cw * ch)
        val v = ByteArray(cw * ch)
        for (yy in 0 until h) {
            for (xx in 0 until w) {
                val c = px[yy * srcW + xx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val l = (r * 77 + g * 150 + b * 29) shr 8
                y[yy * w + xx] = l.toByte()
                lum[yy * w + xx] = l
            }
        }
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                var r = 0
                var g = 0
                var b = 0
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val c = px[(cy * 2 + dy) * srcW + cx * 2 + dx]
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                    }
                }
                r /= 4
                g /= 4
                b /= 4
                u[cy * cw + cx] = (((-43 * r - 85 * g + 128 * b) shr 8) + 128).coerceIn(0, 255).toByte()
                v[cy * cw + cx] = (((128 * r - 107 * g - 21 * b) shr 8) + 128).coerceIn(0, 255).toByte()
            }
        }
        return Yuv(w, h, y, u, v, lum)
    }
}
