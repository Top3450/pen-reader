package com.top3450.penreader

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

/** หน้าแรก: เลือกโหมด */
class HomeActivity : ComponentActivity() {

    private fun dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = MainActivity.C_BG
        window.navigationBarColor = MainActivity.C_BG

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(18), dpi(28), dpi(18), dpi(24))
        }
        list.addView(TextView(this).apply {
            text = "Pen Reader"
            textSize = 34f
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
        })
        list.addView(TextView(this).apply {
            text = "เลือกโหมด"
            textSize = 15f
            setTextColor(MainActivity.C_MUTED)
            setPadding(0, dpi(2), 0, dpi(16))
        })

        list.addView(card("✎", "อ่านลายมือจากปากกา",
            "ล็อคปากกาจากกล้อง วาดเส้นตาม แล้วแปลงเป็นข้อความอังกฤษ", 0xFF1F4FD8.toInt()) {
            startActivity(Intent(this, MainActivity::class.java))
        })
        list.addView(card("⚄", "ถ้วยเต๋าเสมือน",
            "เขย่ามือถือ เต๋า 3D กลิ้งในถ้วยด้วยฟิสิกส์จริง เสียงดังทำให้เต๋าเด้ง", 0xFF0E9C7E.toInt()) {
            startActivity(Intent(this, DiceCupActivity::class.java))
        })
        list.addView(card("◉", "อ่านแต้มเต๋า",
            "ส่องกล้องสด หรือเลือกคลิป/รูป แอพนับแต้มเต๋าที่มองเห็นให้", 0xFFB7791F.toInt()) {
            startActivity(Intent(this, DiceReaderActivity::class.java))
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(MainActivity.C_BG)
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    private fun card(icon: String, title: String, desc: String, color: Int, onClick: () -> Unit): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(16), dpi(16), dpi(16), dpi(16))
            background = GradientDrawable().apply {
                cornerRadius = dpi(16).toFloat()
                setColor(MainActivity.C_PANEL)
            }
            isClickable = true
            setOnClickListener { onClick() }
        }
        c.addView(TextView(this).apply {
            text = icon
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpi(14).toFloat()
                setColor(color)
            }
        }, LinearLayout.LayoutParams(dpi(56), dpi(56)))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(14), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
        })
        texts.addView(TextView(this).apply {
            text = desc
            textSize = 13f
            setTextColor(MainActivity.C_MUTED)
        })
        c.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dpi(12) }
        return c
    }
}
