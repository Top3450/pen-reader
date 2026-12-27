package com.top3450.penreader

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** อ่านแต้มเต๋าที่มองเห็น: จากกล้องสด หรือจากคลิป/รูปที่เลือก */
class DiceReaderActivity : ComponentActivity() {

    private class FrameResult(val bmp: Bitmap, var dice: List<Die>, val timeMs: Long)

    private val main = Handler(Looper.getMainLooper())
    private val exec: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var prefs: SharedPreferences
    private var provider: ProcessCameraProvider? = null

    private lateinit var previewView: PreviewView
    private lateinit var imageView: ImageView
    private lateinit var diceOverlay: DiceOverlay
    private lateinit var resultView: TextView
    private lateinit var subView: TextView
    private lateinit var clipRow: LinearLayout
    private lateinit var clipSeek: SeekBar
    private lateinit var clipLabel: TextView
    private lateinit var liveBtn: Button
    private lateinit var pickBtn: Button
    private lateinit var polarityBtn: Button

    @Volatile private var darkPips = true
    @Volatile private var sens = 18
    @Volatile private var liveMode = true
    @Volatile private var clipJob = 0
    private val history = ArrayDeque<String>()
    private val frames = ArrayList<FrameResult>()

    private val camPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else {
                resultView.text = "–"
                subView.text = "ต้องอนุญาตกล้องก่อน หรือกด เลือกคลิป/รูป"
            }
        }

    private val picker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) openMedia(uri)
        }

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = MainActivity.C_BG
        window.navigationBarColor = MainActivity.C_BG
        prefs = getSharedPreferences("dice", Context.MODE_PRIVATE)
        darkPips = prefs.getBoolean("darkPips", true)
        sens = prefs.getInt("sens", 18)
        buildUi()
        updateLabels()
        showResult(emptyList(), "ส่องกล้องให้เห็นหน้าเต๋าชัด ๆ")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else camPerm.launch(Manifest.permission.CAMERA)
    }

    override fun onDestroy() {
        super.onDestroy()
        clipJob++
        exec.shutdown()
    }

    // ---------------- หน้าจอ ----------------

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(MainActivity.C_BG)
            setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
        }

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        imageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        diceOverlay = DiceOverlay(this)
        val stage = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(previewView, FrameLayout.LayoutParams(match, match))
            addView(imageView, FrameLayout.LayoutParams(match, match))
            addView(diceOverlay, FrameLayout.LayoutParams(match, match))
        }
        root.addView(stage, LinearLayout.LayoutParams(match, 0, 1f))

        resultView = TextView(this).apply {
            textSize = 34f
            setTextColor(MainActivity.C_ACCENT)
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
        }
        root.addView(resultView, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dpi(8) })
        subView = TextView(this).apply {
            textSize = 14f
            setTextColor(MainActivity.C_MUTED)
            gravity = Gravity.CENTER
        }
        root.addView(subView, LinearLayout.LayoutParams(match, wrap))

        clipSeek = SeekBar(this).apply {
            max = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) showFrame(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        clipLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(MainActivity.C_MUTED)
        }
        clipRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(clipSeek, LinearLayout.LayoutParams(match, dpi(40)))
            addView(clipLabel, LinearLayout.LayoutParams(match, wrap))
        }
        root.addView(clipRow, LinearLayout.LayoutParams(match, wrap))

        liveBtn = btn("กล้องสด") { goLive() }
        pickBtn = btn("เลือกคลิป/รูป") { picker.launch(arrayOf("video/*", "image/*")) }
        polarityBtn = btn("") {
            darkPips = !darkPips
            prefs.edit().putBoolean("darkPips", darkPips).apply()
            updateLabels()
            history.clear()
            reanalyze()
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(liveBtn)
            addView(pickBtn)
            addView(polarityBtn)
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dpi(6) })

        val sensLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(MainActivity.C_MUTED)
            text = "ความไวแต้ม"
        }
        val seek = SeekBar(this).apply {
            max = 35
            progress = (45 - sens).coerceIn(0, 35)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    sens = 45 - p
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    prefs.edit().putInt("sens", sens).apply()
                    history.clear()
                    reanalyze()
                }
            })
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sensLabel, LinearLayout.LayoutParams(dpi(96), wrap))
            addView(seek, LinearLayout.LayoutParams(0, dpi(44), 1f))
        }, LinearLayout.LayoutParams(match, wrap))

        setContentView(root)
    }

    private fun btn(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(Color.WHITE)
        minWidth = 0
        minimumWidth = 0
        setPadding(dpi(14), 0, dpi(14), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(10f)
            setColor(MainActivity.C_BTN)
        }
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dpi(44))
            .apply { marginEnd = dpi(6) }
    }

    private fun setOn(b: Button, on: Boolean) {
        (b.background as? GradientDrawable)?.setColor(if (on) MainActivity.C_BTN_ON else MainActivity.C_BTN)
    }

    private fun updateLabels() {
        polarityBtn.text = if (darkPips) "เต๋าขาว แต้มดำ" else "เต๋าดำ แต้มขาว"
        setOn(liveBtn, liveMode)
        setOn(pickBtn, !liveMode)
    }

    private fun format(values: List<Int>): String = when {
        values.isEmpty() -> "–"
        values.size == 1 -> values[0].toString()
        else -> values.joinToString(" + ") + " = " + values.sum()
    }

    private fun showResult(values: List<Int>, sub: String) {
        resultView.text = format(values)
        subView.text = sub
    }

    // ---------------- กล้องสด ----------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            if (liveMode) bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build()
        preview.setSurfaceProvider(previewView.surfaceProvider)
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    )
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(exec) { img ->
            try {
                if (liveMode) analyzeLive(img)
            } catch (e: Exception) {
                // เฟรมเสียข้ามไป
            } finally {
                img.close()
            }
        }
        try {
            p.unbindAll()
            p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (e: Exception) {
            showResult(emptyList(), "เปิดกล้องไม่ได้: ${e.message}")
        }
    }

    private fun analyzeLive(img: ImageProxy) {
        val rot = img.imageInfo.rotationDegrees
        val plane = img.planes[0]
        val buf = plane.buffer
        val row = plane.rowStride
        val pix = plane.pixelStride
        val uBuf = img.planes[1].buffer
        val vBuf = img.planes[2].buffer
        val uvRow = img.planes[1].rowStride
        val uvPix = img.planes[1].pixelStride
        val f = max(2, img.width / 320)
        val w = img.width / f
        val h = img.height / f
        val lum = IntArray(w * h)
        val px = IntArray(w * h)
        for (y in 0 until h) {
            val yy = y * f
            for (x in 0 until w) {
                val xx = x * f
                val yv = ((buf.get(yy * row + xx * pix).toInt() and 0xFF) + (buf.get(yy * row + (xx + 1) * pix).toInt() and 0xFF) +
                    (buf.get((yy + 1) * row + xx * pix).toInt() and 0xFF) + (buf.get((yy + 1) * row + (xx + 1) * pix).toInt() and 0xFF)) shr 2
                lum[y * w + x] = yv
                val uvI = (yy / 2) * uvRow + (xx / 2) * uvPix
                val u = (uBuf.get(uvI).toInt() and 0xFF) - 128
                val v = (vBuf.get(uvI).toInt() and 0xFF) - 128
                val r = (yv + ((91881 * v) shr 16)).coerceIn(0, 255)
                val g = (yv - ((22554 * u + 46802 * v) shr 16)).coerceIn(0, 255)
                val b = (yv + ((116130 * u) shr 16)).coerceIn(0, 255)
                px[y * w + x] = (r shl 16) or (g shl 8) or b
            }
        }
        // ตัวอ่านหน้าบนแบบ 3 มิติก่อน (แม่นกว่า) ถ้าไม่เจอค่อยใช้ตัวนับแต้มเดิม
        var raw = TopFaceReader.read(px, w, h, 6)
        if (raw.isEmpty()) raw = DiceDetector.detect(lum, w, h, darkPips, sens)
        val swap = rot % 180 != 0
        val up = raw.map {
            val u = ColorTracker.toUpright(it.cx, it.cy, rot)
            Die(u[0], u[1], if (swap) it.h else it.w, if (swap) it.w else it.h, it.value)
        }.sortedBy { it.cx }
        val aspect = if (swap) img.height.toFloat() / img.width else img.width.toFloat() / img.height
        main.post { onLive(up, aspect) }
    }

    private fun onLive(dice: List<Die>, aspect: Float) {
        if (!liveMode) return
        diceOverlay.aspect = aspect
        diceOverlay.dice = dice
        diceOverlay.invalidate()
        val key = dice.map { it.value }.sorted().joinToString(",")
        history.addLast(key)
        while (history.size > 8) history.removeFirst()
        val best = history.groupingBy { it }.eachCount().maxByOrNull { it.value }
        if (dice.isNotEmpty() && best != null && best.key == key && best.value >= 4) {
            showResult(dice.map { it.value }, "เต๋า ${dice.size} ลูก · อ่านจากกล้องสด")
        } else if (dice.isEmpty() && (best == null || best.key.isEmpty())) {
            showResult(emptyList(), "ส่องกล้องให้เห็นหน้าเต๋าชัด ๆ")
        } else {
            subView.text = "กำลังอ่าน… ถือกล้องให้นิ่ง"
        }
    }

    private fun goLive() {
        clipJob++
        liveMode = true
        frames.clear()
        clipRow.visibility = View.GONE
        imageView.setImageDrawable(null)
        imageView.visibility = View.GONE
        previewView.visibility = View.VISIBLE
        diceOverlay.dice = emptyList()
        diceOverlay.invalidate()
        history.clear()
        updateLabels()
        showResult(emptyList(), "ส่องกล้องให้เห็นหน้าเต๋าชัด ๆ")
        if (provider != null) bindCamera() else if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) startCamera() else camPerm.launch(Manifest.permission.CAMERA)
    }

    // ---------------- คลิป / รูป ----------------

    private fun detectBitmap(bmp: Bitmap): List<Die> {
        val sw = 320
        val sh = max(1, (bmp.height * sw.toFloat() / bmp.width).toInt())
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== bmp) small.recycle()
        // ตัวอ่านหน้าบนแบบ 3 มิติก่อน (แม่นกับเต๋าสีอ่อนบนพื้นสว่าง) ถ้าไม่เจอค่อยใช้ตัวนับแต้มเดิม
        val top = TopFaceReader.read(px, sw, sh, 6)
        if (top.isNotEmpty()) return top
        val lum = IntArray(sw * sh)
        for (i in px.indices) {
            val c = px[i]
            lum[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }
        return DiceDetector.detect(lum, sw, sh, darkPips, sens)
    }

    private fun decodeImage(uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val s = info.size
                val scale = min(1f, 900f / max(s.width, s.height))
                decoder.setTargetSize(max(1, (s.width * scale).toInt()), max(1, (s.height * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (max(o.outWidth, o.outHeight) / (sample * 2) >= 900) sample *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
        }
    } catch (e: Exception) {
        null
    }

    private fun scaleDown(b: Bitmap, maxSide: Int): Bitmap {
        val m = max(b.width, b.height)
        if (m <= maxSide) return b
        val s = maxSide.toFloat() / m
        return Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
    }

    private fun openMedia(uri: Uri) {
        clipJob++
        val job = clipJob
        liveMode = false
        provider?.unbindAll()
        frames.clear()
        previewView.visibility = View.GONE
        imageView.visibility = View.VISIBLE
        imageView.setImageDrawable(null)
        diceOverlay.dice = emptyList()
        diceOverlay.invalidate()
        updateLabels()
        val type = contentResolver.getType(uri) ?: ""
        if (type.startsWith("image")) {
            clipRow.visibility = View.GONE
            showResult(emptyList(), "กำลังอ่านรูป…")
            Thread {
                val bmp = decodeImage(uri)
                val dice = if (bmp != null) detectBitmap(bmp) else emptyList()
                main.post {
                    if (job != clipJob) return@post
                    if (bmp == null) {
                        showResult(emptyList(), "เปิดรูปนี้ไม่ได้")
                    } else {
                        frames.add(FrameResult(bmp, dice, 0))
                        showFrame(0)
                        showResult(dice.map { it.value },
                            if (dice.isEmpty()) "ไม่เจอเต๋า ลองปรับความไวแต้ม หรือสีเต๋า" else "เต๋า ${dice.size} ลูก · อ่านจากรูป")
                    }
                }
            }.start()
            return
        }

        clipRow.visibility = View.VISIBLE
        clipSeek.max = 0
        clipSeek.progress = 0
        clipLabel.text = "กำลังเปิดคลิป…"
        showResult(emptyList(), "กำลังวิเคราะห์คลิป…")
        Thread {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(this, uri)
                val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val count = (dur / 150L).coerceIn(1L, 60L).toInt()
                for (i in 0 until count) {
                    if (job != clipJob) break
                    val tMs = if (count == 1) 0L else i * dur / count
                    val raw = if (Build.VERSION.SDK_INT >= 27) {
                        mmr.getScaledFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 480, 480)
                    } else {
                        mmr.getFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                    } ?: continue
                    val bmp = scaleDown(raw, 480)
                    val dice = detectBitmap(bmp)
                    val done = i + 1
                    main.post {
                        if (job != clipJob) return@post
                        frames.add(FrameResult(bmp, dice, tMs))
                        clipSeek.max = frames.size - 1
                        if (frames.size == 1) showFrame(0)
                        clipLabel.text = "วิเคราะห์แล้ว $done/$count เฟรม"
                    }
                }
            } catch (e: Exception) {
                main.post { if (job == clipJob) showResult(emptyList(), "เปิดคลิปนี้ไม่ได้: ${e.message}") }
            } finally {
                try { mmr.release() } catch (e: Exception) { }
            }
            main.post { if (job == clipJob) summarizeClip() }
        }.start()
    }

    private fun summarizeClip() {
        if (frames.isEmpty()) {
            showResult(emptyList(), "ไม่ได้ภาพจากคลิปนี้")
            return
        }
        val withDice = frames.indices.filter { frames[it].dice.isNotEmpty() }
        if (withDice.isEmpty()) {
            showResult(emptyList(), "ไม่เจอเต๋าในคลิป ลองปรับความไวแต้ม หรือสีเต๋า")
            showFrame(clipSeek.progress.coerceIn(0, frames.size - 1))
            return
        }
        val counts = withDice.groupingBy { frames[it].dice.map { d -> d.value }.sorted().joinToString(",") }.eachCount()
        val best = counts.maxByOrNull { it.value }!!
        val idx = withDice.first { frames[it].dice.map { d -> d.value }.sorted().joinToString(",") == best.key }
        clipSeek.progress = idx
        showFrame(idx)
        showResult(frames[idx].dice.map { it.value },
            "ผลที่เห็นบ่อยสุด ${best.value} จาก ${frames.size} เฟรม · เลื่อนดูทีละเฟรมได้")
    }

    private fun showFrame(i: Int) {
        if (i !in frames.indices) return
        val f = frames[i]
        imageView.setImageBitmap(f.bmp)
        diceOverlay.aspect = f.bmp.width.toFloat() / f.bmp.height
        diceOverlay.dice = f.dice
        diceOverlay.invalidate()
        if (frames.size > 1 || clipRow.visibility == View.VISIBLE) {
            val sec = f.timeMs / 1000f
            clipLabel.text = "เฟรม ${i + 1}/${frames.size} · %.1f วิ · %s".format(sec, format(f.dice.map { it.value }))
        }
    }

    /** เปลี่ยนสีเต๋าหรือความไว: อ่านเฟรมที่เก็บไว้ใหม่ */
    private fun reanalyze() {
        if (liveMode || frames.isEmpty()) return
        val job = clipJob
        val snap = ArrayList(frames)
        Thread {
            val res = snap.map { detectBitmap(it.bmp) }
            main.post {
                if (job != clipJob) return@post
                for (k in snap.indices) snap[k].dice = res[k]
                if (snap.size == 1) {
                    showFrame(0)
                    val v = snap[0].dice.map { it.value }
                    showResult(v, if (v.isEmpty()) "ไม่เจอเต๋า ลองปรับความไวแต้ม หรือสีเต๋า" else "เต๋า ${v.size} ลูก · อ่านจากรูป")
                } else {
                    summarizeClip()
                }
            }
        }.start()
    }
}

/** กรอบรอบเต๋าแต่ละลูกพร้อมแต้ม วาดทับภาพกล้อง/รูป (FIT_CENTER) */
class DiceOverlay(context: Context) : View(context) {
    var aspect = 0.75f
    var dice: List<Die> = emptyList()

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = 0xFF5FD4B0.toInt()
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5FD4B0.toInt() }
    private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0D1320.toInt()
        textSize = dp(18f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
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

    override fun onDraw(c: Canvas) {
        val r = content()
        for (d in dice) {
            val cx = r.left + d.cx * r.width()
            val cy = r.top + d.cy * r.height()
            val hw = d.w * r.width() / 2f
            val hh = d.h * r.height() / 2f
            c.drawRoundRect(cx - hw, cy - hh, cx + hw, cy + hh, dp(8f), dp(8f), box)
            val br = dp(14f)
            val bx = cx
            val by = cy - hh - br - dp(2f)
            c.drawCircle(bx, by, br, badge)
            c.drawText(d.value.toString(), bx, by + dp(6f), num)
        }
    }
}
