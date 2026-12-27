package com.top3450.penreader

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Size
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.hypot

/** จุดหนึ่งของเส้น (หน่วย = ความสูงภาพ), t = เวลา ms */
data class P(val x: Float, val y: Float, val t: Long)

class MainActivity : ComponentActivity() {

    companion object {
        const val PEN_UP_MS = 400L      // นิ่งเท่านี้ = ยกปากกา จบเส้น
        const val WORD_END_MS = 1500L   // นิ่งเท่านี้ = จบคำ ส่งไปอ่าน
        const val LETTER_END_MS = 700L  // โหมดทีละตัว: นิ่งเท่านี้ = จบตัวอักษร
        const val LOST_UP_MS = 250L     // จับไม่เจอเท่านี้ = ถือว่ายกปากกา
        const val MOVE_R = 0.01f        // ขยับเกินระยะนี้ = กำลังเขียน
        const val RECENT_MS = 2000L
        const val C_BG = 0xFF0D1320.toInt()
        const val C_PANEL = 0xFF161F33.toInt()
        const val C_BTN = 0xFF22304A.toInt()
        const val C_BTN_ON = 0xFF1F4FD8.toInt()
        const val C_ACCENT = 0xFF5FD4B0.toInt()
        const val C_MUTED = 0xFF9FB0C8.toInt()
    }

    private val main = Handler(Looper.getMainLooper())
    private val analysisExec: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var prefs: SharedPreferences
    private lateinit var tracker: ColorTracker
    private lateinit var reader: InkReader
    private var provider: ProcessCameraProvider? = null

    private lateinit var previewView: PreviewView
    private lateinit var camOverlay: CamOverlay
    private lateinit var recentView: TraceView
    private lateinit var wordView: TraceView
    private lateinit var textView: TextView
    private lateinit var candRow: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var flipXBtn: Button
    private lateinit var flipYBtn: Button
    private lateinit var rotBtn: Button
    private lateinit var camBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var modeBtn: Button
    private var lockMode = 0
    private lateinit var updater: Updater
    private var updateFile: File? = null
    private var updateBuild = 0

    // ตั้งค่า
    private var front = true
    private var flipX = false
    private var flipY = false
    private var rot = 0

    // สถานะการเขียน
    private val recent = ArrayDeque<P>()
    private val strokes = mutableListOf<MutableList<P>>()
    private var cur: MutableList<P>? = null
    private var anchor: P? = null
    private var lastMove = 0L
    private var lastSeen = 0L
    private var wordId = 0
    private val words = mutableListOf<String>()
    private var lastCands: List<String> = emptyList()
    private var live = ""
    private var letterMode = false
    private lateinit var writeModeBtn: Button
    private var modelStatus = "เตรียมโมเดล…"
    private var frames = 0
    private var fpsT = 0L
    private var fps = 0

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else {
                camOverlay.msg = "ต้องอนุญาตกล้องก่อน"
                camOverlay.invalidate()
            }
        }

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = C_BG
        window.navigationBarColor = C_BG

        prefs = getSharedPreferences("pen", MODE_PRIVATE)
        front = prefs.getBoolean("front", true)
        flipX = prefs.getBoolean("flipX", false)
        flipY = prefs.getBoolean("flipY", false)
        rot = prefs.getInt("rot", 0)
        val tol = prefs.getInt("tol", 30)
        letterMode = prefs.getBoolean("letterMode", false)

        tracker = ColorTracker { r -> main.post { onTrack(r) } }
        tracker.tolerance = tol
        lockMode = prefs.getInt("lockMode", 0)
        tracker.mode = lockMode
        // ใช้สีฝาปากกาที่เลือกไว้ครั้งก่อน: เปิดแอพแล้วล็อคได้ทันที (เฉพาะล็อคด้วยสี)
        if (lockMode != 2 && prefs.getBoolean("hasColor", false)) {
            tracker.setTargetColor(prefs.getInt("cy", 128), prefs.getInt("cu", 128), prefs.getInt("cv", 128))
        }
        reader = InkReader { s -> main.post { modelStatus = s; refreshStatus() } }
        updater = Updater(this, main)

        buildUi(tol)
        updateLabels()
        updateWriteModeLabel()
        refreshText()
        refreshStatus()
        reader.init()
        autoCheckUpdate()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) startCamera() else permLauncher.launch(Manifest.permission.CAMERA)
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExec.shutdown()
        reader.close()
    }

    // ---------------- UI ----------------

    private fun buildUi(tol: Int) {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
        }

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        camOverlay = CamOverlay(this) { dx, dy -> onPickTap(dx, dy) }
        val cam = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(previewView, FrameLayout.LayoutParams(match, match))
            addView(camOverlay, FrameLayout.LayoutParams(match, match))
        }
        root.addView(cam, LinearLayout.LayoutParams(match, 0, 5f))

        recentView = TraceView(this, "การเคลื่อนไหว 2 วิล่าสุด").apply {
            fadeMs = RECENT_MS
            minSpan = 0.08f
            hint = "รอจับปากกา…"
        }
        wordView = TraceView(this, "เส้นของคำนี้").apply {
            minSpan = 0.03f
            hint = "เขียนได้เลย"
        }
        val traceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(recentView, LinearLayout.LayoutParams(0, match, 1f).apply { marginEnd = dpi(8) })
            addView(wordView, LinearLayout.LayoutParams(0, match, 1f))
        }
        root.addView(traceRow, LinearLayout.LayoutParams(match, 0, 3f).apply { topMargin = dpi(8) })

        textView = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
            minLines = 2
            maxLines = 3
            setPadding(dpi(12), dpi(8), dpi(12), dpi(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f)
                setColor(C_PANEL)
            }
        }
        root.addView(textView, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dpi(8) })

        candRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(candRow)
        }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dpi(6) })

        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(C_MUTED)
            setPadding(dpi(2), dpi(4), dpi(2), dpi(4))
            setOnClickListener { reader.download() }
        }
        root.addView(statusView, LinearLayout.LayoutParams(match, wrap))

        camBtn = btn("") { switchCamera() }
        updateBtn = btn("อัปเดต") { onUpdateClick() }
        modeBtn = btn("") {
            lockMode = (lockMode + 1) % 3
            tracker.mode = lockMode
            tracker.clearTarget()
            prefs.edit().putInt("lockMode", lockMode).putBoolean("hasColor", false).apply()
            updateLabels()
            camOverlay.hasTarget = false
            camOverlay.msg = "แตะที่ปากกาบนภาพกล้องอีกครั้ง"
            camOverlay.invalidate()
            resetWord()
        }
        flipXBtn = btn("") {
            flipX = !flipX
            saveSettings()
            updateLabels()
            resetWord()
        }
        flipYBtn = btn("") {
            flipY = !flipY
            saveSettings()
            updateLabels()
            resetWord()
        }
        rotBtn = btn("") {
            rot = (rot + 1) % 4
            saveSettings()
            updateLabels()
            resetWord()
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(camBtn)
            addView(modeBtn)
            addView(btn("เว้นวรรค") { onSpace() })
            writeModeBtn = btn("") { toggleWriteMode() }
            addView(writeModeBtn)
            addView(btn("ลบคำ") { deleteWord() })
            addView(btn("ล้างหมด") { clearAll() })
            addView(btn("เลือกสีใหม่") {
                tracker.clearTarget()
                prefs.edit().putBoolean("hasColor", false).apply()
                camOverlay.hasTarget = false
                camOverlay.msg = "แตะที่ปากกาบนภาพกล้อง"
                camOverlay.invalidate()
                resetWord()
            })
            addView(flipXBtn)
            addView(flipYBtn)
            addView(rotBtn)
            addView(updateBtn)
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dpi(4) })

        val tolLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(C_MUTED)
            text = "ความไวสี $tol"
        }
        val seek = SeekBar(this).apply {
            max = 82
            progress = (tol - 8).coerceIn(0, 82)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + 8
                    tracker.tolerance = v
                    tolLabel.text = "ความไวสี $v"
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    saveSettings()
                }
            })
        }
        val tolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tolLabel, LinearLayout.LayoutParams(dpi(96), wrap))
            addView(seek, LinearLayout.LayoutParams(0, dpi(44), 1f))
        }
        root.addView(tolRow, LinearLayout.LayoutParams(match, wrap))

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
            setColor(C_BTN)
        }
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dpi(44)
        ).apply { marginEnd = dpi(6) }
    }

    private fun setOn(b: Button, on: Boolean) {
        (b.background as? GradientDrawable)?.setColor(if (on) C_BTN_ON else C_BTN)
    }

    private fun updateLabels() {
        camBtn.text = if (front) "กล้องหน้า ⇄" else "กล้องหลัง ⇄"
        flipXBtn.text = if (flipX) "ซ้าย-ขวา: กลับ" else "ซ้าย-ขวา: ปกติ"
        flipYBtn.text = if (flipY) "บน-ล่าง: กลับ" else "บน-ล่าง: ปกติ"
        rotBtn.text = "หมุน ${rot * 90}°"
        modeBtn.text = when (lockMode) {
            1 -> "ล็อคด้วย: สี"
            2 -> "ล็อคด้วย: รูปทรง"
            else -> "ล็อคด้วย: อัตโนมัติ"
        }
        setOn(flipXBtn, flipX)
        setOn(flipYBtn, flipY)
        setOn(rotBtn, rot != 0)
    }

    private fun saveSettings() {
        prefs.edit()
            .putBoolean("front", front)
            .putBoolean("flipX", flipX)
            .putBoolean("flipY", flipY)
            .putInt("rot", rot)
            .putInt("tol", tracker.tolerance)
            .apply()
    }

    private fun refreshStatus() {
        statusView.text = "$modelStatus · นิ่ง 0.4 วิ = ยกปากกา · นิ่ง 1.5 วิ = จบคำ"
    }

    private fun sep() = if (letterMode) "" else " "

    private fun refreshText() {
        val sb = SpannableStringBuilder()
        sb.append(words.joinToString(sep()))
        if (live.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(sep())
            val st = sb.length
            sb.append(live)
            sb.setSpan(ForegroundColorSpan(C_ACCENT), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (sb.isEmpty()) {
            textView.setTextColor(C_MUTED)
            textView.text = "ข้อความที่อ่านได้จะขึ้นตรงนี้"
        } else {
            textView.setTextColor(Color.WHITE)
            textView.text = sb
        }

        candRow.removeAllViews()
        val last = words.lastOrNull()
        val alts = if (last == null) emptyList() else lastCands.filter { it != last }
        if (alts.isNotEmpty()) {
            candRow.addView(TextView(this).apply {
                text = if (letterMode) "แก้ตัวล่าสุด:" else "แก้คำล่าสุด:"
                textSize = 13f
                setTextColor(C_MUTED)
                setPadding(0, 0, dpi(8), 0)
            })
            for (alt in alts) {
                candRow.addView(btn(alt) {
                    if (words.isNotEmpty()) {
                        words[words.size - 1] = alt
                        refreshText()
                    }
                })
            }
        }
    }

    // ---------------- กล้อง ----------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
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
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(analysisExec) { img ->
            try {
                tracker.process(img)
            } catch (e: Exception) {
                // เฟรมเสียข้ามไป
            } finally {
                img.close()
            }
        }

        try {
            p.unbindAll()
            p.bindToLifecycle(this, selector, preview, analysis)
        } catch (e: Exception) {
            camOverlay.msg = "เปิดกล้องไม่ได้"
            camOverlay.invalidate()
            modelStatus = "เปิดกล้องไม่ได้: ${e.message}"
            refreshStatus()
        }
    }

    private fun switchCamera() {
        front = !front
        saveSettings()
        updateLabels()
        tracker.resetTracking()
        resetWord()
        bindCamera()
    }

    private fun onPickTap(dx: Float, dy: Float) {
        // ภาพกล้องหน้าบนจอถูกกลับเหมือนกระจก ต้องกลับคืนก่อนส่งให้ตัวจับ
        val ux = if (front) 1f - dx else dx
        tracker.requestPick(ux, dy)
        camOverlay.msg = ""
        camOverlay.invalidate()
        resetWord()
    }

    // ---------------- จับปากกา -> เส้น -> คำ ----------------

    private fun toWriting(r: TrackResult): P {
        var x = (if (front) 1f - r.ux else r.ux) * r.aspect
        var y = r.uy
        repeat(rot) {
            val nx = -y
            val ny = x
            x = nx
            y = ny
        }
        if (flipX) x = -x
        if (flipY) y = -y
        return P(x, y, r.t)
    }

    private fun onTrack(r: TrackResult) {
        val now = r.t
        frames++
        if (now - fpsT >= 1000L) {
            fps = frames
            frames = 0
            fpsT = now
        }

        val ok = r.pickOk
        if (ok != null) {
            camOverlay.msg = when {
                ok -> ""
                r.shape -> "ตรงนี้เรียบเกินไป แตะที่ปลายปากกา"
                else -> "สีนี้ไม่เด่น ลองแตะใหม่"
            }
            if (ok && !r.shape) {
                prefs.edit()
                    .putBoolean("hasColor", true)
                    .putInt("cy", r.ty)
                    .putInt("cu", r.tu)
                    .putInt("cv", r.tv)
                    .apply()
            } else {
                prefs.edit().putBoolean("hasColor", false).apply()
            }
        }
        if (r.hasTarget) camOverlay.swatch = if (r.shape) 0xFF8A8F99.toInt() else yuvToColor(r.ty, r.tu, r.tv)
        camOverlay.aspect = r.aspect
        camOverlay.hasTarget = r.hasTarget
        camOverlay.found = r.found
        if (r.found) {
            camOverlay.px = if (front) 1f - r.ux else r.ux
            camOverlay.py = r.uy
        }
        camOverlay.info = if (r.hasTarget) "$fps fps · ${if (r.found) "ล็อคแล้ว" else "กำลังหา…"} · ${if (r.shape) "รูปทรง" else "สี"}" else "$fps fps"
        if (!r.hasTarget && camOverlay.msg.isEmpty()) camOverlay.msg = "แตะที่ปากกาบนภาพกล้อง"
        camOverlay.invalidate()

        while (recent.isNotEmpty() && now - recent.first().t > RECENT_MS) recent.removeFirst()

        var head: P? = null
        if (r.found && r.hasTarget) {
            lastSeen = now
            val p = toWriting(r)
            recent.addLast(p)
            head = p
            val a = anchor
            if (a == null || hypot(p.x - a.x, p.y - a.y) > MOVE_R) {
                val s = cur ?: mutableListOf<P>().also { cur = it }
                s.add(p)
                anchor = p
                lastMove = now
            } else if (cur != null && now - lastMove >= PEN_UP_MS) {
                endStroke()
            }
        } else if (cur != null && now - lastSeen >= LOST_UP_MS) {
            endStroke()
        }

        if (cur == null && strokes.isNotEmpty() && now - lastMove >= (if (letterMode) LETTER_END_MS else WORD_END_MS)) commitWord()

        recentView.strokes = listOf(recent.toList())
        recentView.now = now
        recentView.marker = head
        recentView.invalidate()

        val all = ArrayList<List<P>>(strokes)
        val c = cur
        if (c != null) all.add(c)
        wordView.strokes = all
        wordView.marker = c?.lastOrNull()
        wordView.invalidate()
    }

    private fun endStroke() {
        val s = cur ?: return
        cur = null
        if (s.isEmpty()) return
        strokes.add(s)
        val id = wordId
        val snap = strokes.map { it.toList() }
        reader.recognize(snap, words.joinToString(" ")) { cands ->
            if (id == wordId) {
                val top = cands.firstOrNull()?.trim().orEmpty()
                live = if (letterMode) top.take(1) else top
                refreshText()
            }
        }
    }

    private fun commitWord() {
        val c = cur
        if (c != null && c.isNotEmpty()) strokes.add(c)
        cur = null
        anchor = null
        if (strokes.isEmpty()) return

        val snap = strokes.map { it.toList() }
        strokes.clear()
        wordId++
        val id = wordId
        live = if (reader.ready) "…" else ""
        val pre = words.joinToString(sep())
        reader.recognize(snap, pre) { cands ->
            val base = cands.map { it.trim() }.filter { it.isNotEmpty() }
            val clean = (if (letterMode) base.map { it.take(1) }.filter { it.isNotBlank() } else base).distinct()
            val w = clean.firstOrNull()
            if (w != null) {
                words.add(w)
                lastCands = clean.take(5)
            }
            if (id == wordId) live = ""
            refreshText()
        }
        refreshText()
    }

    private fun onSpace() {
        if (letterMode) { words.add(" "); refreshText() } else commitWord()
    }

    private fun toggleWriteMode() {
        letterMode = !letterMode
        prefs.edit().putBoolean("letterMode", letterMode).apply()
        resetWord()
        updateWriteModeLabel()
        refreshText()
    }

    private fun updateWriteModeLabel() {
        writeModeBtn.text = if (letterMode) "โหมด: ทีละตัว" else "โหมด: ทั้งคำ"
        setOn(writeModeBtn, letterMode)
    }

    private fun deleteWord() {
        if (words.isNotEmpty()) words.removeAt(words.size - 1)
        lastCands = emptyList()
        refreshText()
    }

    private fun resetWord() {
        strokes.clear()
        cur = null
        anchor = null
        recent.clear()
        wordId++
        live = ""
        refreshText()
    }

    private fun clearAll() {
        words.clear()
        lastCands = emptyList()
        resetWord()
    }

    // ---------------- อัปเดตแอพ ----------------

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun autoCheckUpdate() {
        updater.check { rel, _ ->
            if (rel != null && rel.build > updater.currentBuild) {
                updateBtn.text = "มีอัปเดต build-${rel.build}"
                setOn(updateBtn, true)
            }
        }
    }

    private fun onUpdateClick() {
        val f = updateFile
        if (f != null && f.exists()) {
            if (!updater.install(f)) toast("เปิด \"อนุญาตจากแหล่งนี้\" ให้ Pen Reader แล้วกดติดตั้งอีกครั้ง")
            return
        }
        if (updater.busy) return
        updateBtn.text = "กำลังเช็ก…"
        updater.check { rel, err ->
            if (err != null) {
                updateBtn.text = "อัปเดต"
                toast(err)
                return@check
            }
            if (rel == null || rel.build <= updater.currentBuild) {
                updateBtn.text = "ล่าสุดแล้ว"
                setOn(updateBtn, false)
                return@check
            }
            updater.download(rel, { pct -> updateBtn.text = "โหลด $pct%" }) { file, e ->
                if (file == null) {
                    updateBtn.text = "อัปเดต"
                    toast(e ?: "ดาวน์โหลดไม่สำเร็จ")
                } else {
                    updateFile = file
                    updateBuild = rel.build
                    updateBtn.text = "ติดตั้ง build-${rel.build}"
                    setOn(updateBtn, true)
                    if (!updater.install(file)) {
                        toast("เปิด \"อนุญาตจากแหล่งนี้\" ให้ Pen Reader แล้วกดติดตั้งอีกครั้ง")
                    }
                }
            }
        }
    }

    private fun yuvToColor(y: Int, u: Int, v: Int): Int {
        val r = (y + 1.402f * (v - 128)).toInt().coerceIn(0, 255)
        val g = (y - 0.344f * (u - 128) - 0.714f * (v - 128)).toInt().coerceIn(0, 255)
        val b = (y + 1.772f * (u - 128)).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
