package com.top3450.penreader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** กล่องวาดเส้น: ปรับขนาดให้พอดีกล่องอัตโนมัติ, fadeMs > 0 = เส้นเก่าจางลง */
class TraceView(context: Context, private val title: String) : View(context) {

    var strokes: List<List<P>> = emptyList()
    var marker: P? = null
    var fadeMs = 0L
    var now = 0L
    var minSpan = 0.05f
    var hint = ""

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF4F1EA.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF1F4FD8.toInt()
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1F4FD8.toInt() }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0E9C7E.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3A3F4A.toInt()
        textSize = dp(12f)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A8F99.toInt()
        textSize = dp(13f)
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRoundRect(0f, 0f, w, h, dp(10f), dp(10f), bg)
        c.drawText(title, dp(10f), dp(18f), label)

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var any = false
        for (s in strokes) {
            for (p in s) {
                any = true
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
        }
        if (!any) {
            c.drawText(hint, w / 2f, h / 2f + dp(8f), hintPaint)
            return
        }

        val top = dp(26f)
        val pad = dp(14f)
        val aw = max(1f, w - 2 * pad)
        val ah = max(1f, h - top - pad)
        val spanX = max(maxX - minX, minSpan)
        val spanY = max(maxY - minY, minSpan)
        val sc = min(aw / spanX, ah / spanY)
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val ox = pad + aw / 2f
        val oy = top + ah / 2f

        for (s in strokes) {
            if (s.size == 1) {
                val p = s[0]
                c.drawCircle(ox + (p.x - cx) * sc, oy + (p.y - cy) * sc, dp(2.5f), dot)
                continue
            }
            for (i in 1 until s.size) {
                val a = s[i - 1]
                val b = s[i]
                line.alpha = if (fadeMs > 0) {
                    val age = (now - b.t).coerceIn(0L, fadeMs)
                    (255f * (1f - age.toFloat() / fadeMs)).toInt().coerceIn(35, 255)
                } else {
                    255
                }
                c.drawLine(
                    ox + (a.x - cx) * sc, oy + (a.y - cy) * sc,
                    ox + (b.x - cx) * sc, oy + (b.y - cy) * sc,
                    line
                )
            }
        }
        val m = marker
        if (m != null) {
            c.drawCircle(ox + (m.x - cx) * sc, oy + (m.y - cy) * sc, dp(6f), head)
        }
    }
}

/** ชั้นบนภาพกล้อง: เป้าเล็ง, สีที่เลือก, ข้อความแนะนำ, แตะเพื่อเลือกสี */
class CamOverlay(context: Context, private val onPick: (Float, Float) -> Unit) : View(context) {

    var aspect = 0.75f
    var px = -1f
    var py = -1f
    var found = false
    var hasTarget = false
    var swatch = 0
    var msg = ""
    var info = ""

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        color = 0xFF5FD4B0.toInt()
    }
    private val ringLost = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = 0xFFFF6B6B.toInt()
    }
    private val lockDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5FD4B0.toInt() }
    private val lockText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5FD4B0.toInt()
        textSize = dp(13f)
        isFakeBoldText = true
    }
    private val lostText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF6B6B.toInt()
        textSize = dp(12f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = 0xFFFFFFFF.toInt()
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC0D1320.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = dp(14f)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCFE3FF.toInt()
        textSize = dp(11f)
    }

    private fun content(): RectF {
        val w = width.toFloat()
        val h = height.toFloat()
        return if (h > 0f && w / h > aspect) {
            val cw = h * aspect
            RectF((w - cw) / 2f, 0f, (w + cw) / 2f, h)
        } else {
            val ch = w / aspect
            RectF(0f, (h - ch) / 2f, w, (h + ch) / 2f)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val r = content()
            val nx = (e.x - r.left) / r.width()
            val ny = (e.y - r.top) / r.height()
            if (nx in 0f..1f && ny in 0f..1f) onPick(nx, ny)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(c: Canvas) {
        val r = content()

        if (hasTarget && px >= 0f) {
            val x = r.left + px * r.width()
            val y = r.top + py * r.height()
            if (found) {
                // ล็อคแล้ว: วงกลม + มุมกรอบสี่มุม ติดไปกับฝาปากกา
                c.drawCircle(x, y, dp(14f), ring)
                c.drawCircle(x, y, dp(3f), lockDot)
                val s = dp(24f)
                val l = dp(9f)
                for (sx in intArrayOf(-1, 1)) {
                    for (sy in intArrayOf(-1, 1)) {
                        val cx = x + sx * s
                        val cy = y + sy * s
                        c.drawLine(cx, cy, cx - sx * l, cy, ring)
                        c.drawLine(cx, cy, cx, cy - sy * l, ring)
                    }
                }
                c.drawText("ล็อค", x + s + dp(5f), y - s + dp(10f), lockText)
            } else {
                c.drawCircle(x, y, dp(22f), ringLost)
                c.drawText("กำลังหา…", x + dp(26f), y + dp(5f), lostText)
            }
        }

        if (hasTarget) {
            val s = dp(26f)
            val left = width - s - dp(10f)
            fill.color = swatch
            c.drawRoundRect(left, dp(10f), left + s, dp(10f) + s, dp(6f), dp(6f), fill)
            c.drawRoundRect(left, dp(10f), left + s, dp(10f) + s, dp(6f), dp(6f), border)
        }

        if (info.isNotEmpty()) {
            val tw = small.measureText(info)
            c.drawRoundRect(dp(8f), dp(8f), dp(20f) + tw, dp(30f), dp(8f), dp(8f), chip)
            c.drawText(info, dp(14f), dp(24f), small)
        }

        if (msg.isNotEmpty()) {
            val tw = text.measureText(msg)
            val bx = (width - tw) / 2f
            val by = height - dp(18f)
            c.drawRoundRect(bx - dp(12f), by - dp(22f), bx + tw + dp(12f), by + dp(10f), dp(12f), dp(12f), chip)
            c.drawText(msg, bx, by, text)
        }
    }
}
