package com.top3450.penreader

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * ถ้วยเต๋าเสมือน: หน้า 3D ใน WebView
 * - โหมดปกติ: ขยับมือถือ (เซนเซอร์) + ความดังเสียง (ไมค์) ขับเต๋า
 * - โหมดวิจัย: กล้องจับการขยับของถ้วยจริง + เสียงกระทบจากไมค์ ขับการจำลอง
 *   แล้วเทียบผลคาดการณ์กับผลจริงหลังเปิดถ้วย เก็บสถิติเทียบกับการสุ่มเดา
 */
class DiceCupActivity : ComponentActivity(), SensorEventListener {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private lateinit var sensors: SensorManager
    private var linear: Sensor? = null
    private var useGravityFilter = false
    private val gravity = FloatArray(3)
    private var lastSend = 0L

    @Volatile private var micRunning = false
    private var micThread: Thread? = null

    // ---- โหมดวิจัย ----
    @Volatile private var research = false
    private lateinit var prefs: SharedPreferences
    private lateinit var camFrame: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var camOverlay: CamOverlay
    private lateinit var panel: LinearLayout
    private lateinit var predView: TextView
    private lateinit var actualView: TextView
    private lateinit var statsView: TextView
    private lateinit var physView: TextView
    private lateinit var entryRow: LinearLayout
    private val exec: ExecutorService = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private lateinit var tracker: ColorTracker
    @Volatile private var readTruthFrames = 0
    private val truthVotes = ArrayList<List<Int>>()
    private var diceCount = 2
    private var lastPred: List<Int>? = null
    private var actual: List<Int>? = null
    private val entry = ArrayList<Int>()
    private var entering = false
    private var pX = Float.NaN
    private var pY = 0f
    private var vX = 0f
    private var vY = 0f
    private var tPrev = 0L
    private var aXs = 0f
    private var aYs = 0f
    private val chanceCache = HashMap<Int, DoubleArray>()

    // ---- วิเคราะห์จากคลิป ----
    private class VFrame(
        val tMs: Long, val bmp: Bitmap?, val aspect: Float, val found: Boolean,
        val ux: Float, val uy: Float, val ax: Float, val ay: Float
    )
    private lateinit var frameView: ImageView
    private var pendingVideo: Uri? = null
    private var lastVideoUri: Uri? = null
    private var videoTruth: List<Int>? = null
    @Volatile private var analyzing = false

    // ---- เทรนแบบจำลอง: ค่าที่วัดได้ต่อรอบ ----
    private var rollStartReal = 0L
    private var realHits = 0
    private var lastRealMotion = 0L
    private var lastRealOnset = 0L
    private var simStats: JSONObject? = null
    private var videoReal: DoubleArray? = null
    private var trialFeatures: JSONObject? = null

    // ---- หน้าเริ่ม + ไมค์ ----
    private var micEnabled = true
    @Volatile private var readStartFrames = 0
    private val startVotes = ArrayList<List<Int>>()
    private var startFaces: List<Int>? = null
    private lateinit var startView: TextView
    private lateinit var ensView: TextView
    private var lastConf: Double? = null
    private val replayToken = Any()
    private var lastFrames: List<VFrame> = emptyList()
    private val videoPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) prepareVideo(uri)
        }

    private val micPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startMic()
        }
    private val camPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else {
                Toast.makeText(this, "โหมดวิจัยต้องใช้กล้อง", Toast.LENGTH_LONG).show()
                setResearch(false)
            }
        }

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = 0xFF0B1224.toInt()
        window.navigationBarColor = 0xFF0B1224.toInt()
        prefs = getSharedPreferences("dicecup", Context.MODE_PRIVATE)
        micEnabled = prefs.getBoolean("mic", true)
        tracker = ColorTracker { r -> main.post { onTrack(r) } }

        web = WebView(this)
        web.setBackgroundColor(0xFF0B1224.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val pj = prefs.getString("params", null)
                if (pj != null) web.evaluateJavascript("window.diceSetParams&&diceSetParams($pj)", null)
                web.evaluateJavascript("window.diceMicState&&diceMicState($micEnabled)", null)
            }
        }
        web.loadUrl("file:///android_asset/dice/index.html")

        buildUi()

        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        linear = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        if (linear == null) {
            linear = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            useGravityFilter = true
        }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        if (!research) linear?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (micEnabled) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) startMic() else micPerm.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onPause() {
        super.onPause()
        sensors.unregisterListener(this)
        stopMic()
        web.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        exec.shutdown()
        super.onDestroy()
    }

    // ---------------- หน้าจอ ----------------

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B1224.toInt())
        }

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        camOverlay = CamOverlay(this) { dx, dy ->
            if (pendingVideo != null) {
                startVideoAnalysis(dx, dy)
            } else if (frameView.visibility != View.VISIBLE) {
                tracker.requestPick(dx, dy)
                camOverlay.msg = ""
                camOverlay.invalidate()
            }
        }
        frameView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        camFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            addView(previewView, FrameLayout.LayoutParams(match, match))
            addView(frameView, FrameLayout.LayoutParams(match, match))
            addView(camOverlay, FrameLayout.LayoutParams(match, match))
        }
        root.addView(camFrame, LinearLayout.LayoutParams(match, 0, 0.85f))
        root.addView(web, LinearLayout.LayoutParams(match, 0, 1.6f))

        startView = TextView(this).apply {
            textSize = 14f
            setTextColor(MainActivity.C_MUTED)
        }
        predView = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        ensView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFFCFE3FF.toInt())
            visibility = View.GONE
        }
        actualView = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        physView = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFCFE3FF.toInt())
            visibility = View.GONE
        }
        statsView = TextView(this).apply {
            textSize = 12f
            setTextColor(MainActivity.C_MUTED)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn("อ่านหน้าเริ่มจากกล้อง") { startStartRead() })
            addView(btn("อัปโหลดคลิป") { if (!analyzing) videoPicker.launch(arrayOf("video/*")) })
            addView(btn("เริ่มวิเคราะห์ใหม่") { restartAnalysis() })
            addView(btn("กล้องสด") { goLiveCam() })
            addView(btn("ดูช้า ๆ") { watchSlow() })
            addView(btn("อ่านผลจริงจากกล้อง") { startTruthRead() })
            addView(btn("ใส่ผลจริงเอง") { toggleEntry() })
            addView(btn("บันทึกผล") { saveTrial() })
            addView(btn("เทรนแบบจำลอง") { trainModel() })
            addView(btn("ส่งออก CSV") { exportCsv() })
            addView(btn("ล้างสถิติ") { clearStats() })
        }
        entryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            for (v in 1..6) addView(btn(v.toString()) { addEntry(v) })
            addView(btn("ลบ") { if (entry.isNotEmpty()) { entry.removeAt(entry.size - 1); refreshPanel() } })
        }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dpi(10), dpi(6), dpi(10), dpi(8))
            setBackgroundColor(MainActivity.C_PANEL)
            addView(startView)
            addView(predView)
            addView(ensView)
            addView(physView)
            addView(actualView)
            addView(HorizontalScrollView(this@DiceCupActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(entryRow)
            })
            addView(HorizontalScrollView(this@DiceCupActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(actions)
            })
            addView(statsView)
        }
        root.addView(panel, LinearLayout.LayoutParams(match, wrap))
        setContentView(root)
    }

    private fun btn(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        minWidth = 0
        minimumWidth = 0
        setPadding(dpi(12), 0, dpi(12), 0)
        background = GradientDrawable().apply {
            cornerRadius = dp(10f)
            setColor(MainActivity.C_BTN)
        }
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dpi(42))
            .apply { marginEnd = dpi(6); topMargin = dpi(4) }
    }

    private fun fmt(v: List<Int>?): String = when {
        v == null || v.isEmpty() -> "–"
        v.size == 1 -> v[0].toString()
        else -> v.joinToString(" + ") + " = " + v.sum()
    }

    private fun refreshPanel() {
        startView.text = "หน้าเริ่ม: " + (startFaces?.joinToString(" ") ?: "–") + "  (แตะเต๋าในตัวจำลองเพื่อเปลี่ยน)"
        predView.text = "คาดการณ์ (จำลองซ้ำหลายรอบ): " + fmt(lastPred)
        actualView.text = if (entering) {
            "ใส่ผลจริง ${entry.size}/$diceCount ลูก: " + (if (entry.isEmpty()) "แตะเลข 1–6" else entry.joinToString(" "))
        } else {
            "ผลจริง: " + fmt(actual)
        }
        statsView.text = statsText()
    }

    // ---------------- สลับโหมดวิจัย ----------------

    private fun setResearch(on: Boolean) {
        research = on
        camFrame.visibility = if (on) View.VISIBLE else View.GONE
        panel.visibility = if (on) View.VISIBLE else View.GONE
        web.evaluateJavascript("window.diceResearch&&diceResearch($on)", null)
        stopReplay()
        pendingVideo = null
        videoTruth = null
        frameView.visibility = View.GONE
        previewView.visibility = View.VISIBLE
        if (on) {
            sensors.unregisterListener(this)
            camOverlay.msg = "แตะที่ถ้วยจริงบนภาพกล้อง"
            camOverlay.invalidate()
            lastPred = null
            actual = null
            refreshPanel()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
            ) startCamera() else camPerm.launch(Manifest.permission.CAMERA)
        } else {
            provider?.unbindAll()
            linear?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    // ---------------- กล้อง: จับถ้วยจริง ----------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            if (research) bindCamera()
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
                if (research) {
                    tracker.process(img)
                    if (readStartFrames > 0) {
                        readStartFrames--
                        val v = readDice(img)
                        main.post { onStartFrame(v) }
                    }
                    if (readTruthFrames > 0) {
                        readTruthFrames--
                        val v = readDice(img)
                        main.post { onTruthFrame(v) }
                    }
                }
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
            Toast.makeText(this, "เปิดกล้องไม่ได้: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** ตำแหน่งถ้วยจากกล้อง -> ความเร่ง (m/s² โดยประมาณ) -> ส่งให้การจำลอง */
    private fun onTrack(r: TrackResult) {
        camOverlay.aspect = r.aspect
        camOverlay.hasTarget = r.hasTarget
        camOverlay.found = r.found
        if (r.found) {
            camOverlay.px = r.ux
            camOverlay.py = r.uy
        }
        if (r.hasTarget) camOverlay.swatch = if (r.shape) 0xFF8A8F99.toInt() else Color.rgb(
            (r.ty + 1.402f * (r.tv - 128)).toInt().coerceIn(0, 255),
            (r.ty - 0.344f * (r.tu - 128) - 0.714f * (r.tv - 128)).toInt().coerceIn(0, 255),
            (r.ty + 1.772f * (r.tu - 128)).toInt().coerceIn(0, 255)
        )
        val ok = r.pickOk
        if (ok != null) camOverlay.msg = if (ok) "" else "ตรงนี้จับยาก ลองแตะที่ขอบถ้วย"
        camOverlay.info = if (r.hasTarget) (if (r.found) "ล็อคถ้วยแล้ว" else "กำลังหาถ้วย…") else ""
        camOverlay.invalidate()

        if (!r.found) {
            pX = Float.NaN
            aXs = 0f
            aYs = 0f
            return
        }
        // สมมติภาพสูงราว 0.4 ม. ที่ระยะถ้วย
        val x = r.ux * r.aspect * 0.4f
        val y = r.uy * 0.4f
        web.evaluateJavascript(String.format(Locale.US, "window.diceCupPose&&diceCupPose(%.4f,%.4f)", x, y), null)
        if (!pX.isNaN()) {
            val dt = max(1L, r.t - tPrev) / 1000f
            val nvx = (x - pX) / dt
            val nvy = (y - pY) / dt
            val ax = (nvx - vX) / dt
            val ay = (nvy - vY) / dt
            aXs += 0.5f * (ax - aXs)
            aYs += 0.5f * (ay - aYs)
            vX = nvx
            vY = nvy
            val sx = aXs.coerceIn(-40f, 40f)
            val sy = (-aYs).coerceIn(-40f, 40f)   // ภาพแกน y ชี้ลง โลกแกน y ชี้ขึ้น
            if (hypot(sx, sy) > 1.6f) {
                if (rollStartReal == 0L) rollStartReal = r.t
                lastRealMotion = r.t
            }
        } else {
            vX = 0f
            vY = 0f
        }
        pX = x
        pY = y
        tPrev = r.t
    }

    // ---------------- ผลจริง ----------------

    /** อ่านหน้าบนของเต๋าจากภาพสี (แม่นกับเต๋าสีอ่อนบนพื้นสว่าง) ถ้าไม่ได้ค่อยใช้ตัวนับแต้มเดิม */
    private fun readTop(px: IntArray, w: Int, h: Int): List<Int> {
        val t = TopFaceReader.read(px, w, h, 6).map { it.value }
        if (t.isNotEmpty()) return t.sorted()
        val lum = IntArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            lum[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }
        var d = DiceDetector.detect(lum, w, h, true, 18)
        if (d.isEmpty()) d = DiceDetector.detect(lum, w, h, false, 18)
        return d.map { it.value }.sorted()
    }

    private fun readDice(img: ImageProxy): List<Int> {
        val plane = img.planes[0]
        val buf = plane.buffer
        val row = plane.rowStride
        val pix = plane.pixelStride
        val f = max(2, img.width / 320)
        val w = img.width / f
        val h = img.height / f
        val lum = IntArray(w * h)
        for (y in 0 until h) {
            val yy = y * f
            for (x in 0 until w) {
                val i = yy * row + (x * f) * pix
                lum[y * w + x] = ((buf.get(i).toInt() and 0xFF) + (buf.get(i + pix).toInt() and 0xFF) +
                    (buf.get(i + row).toInt() and 0xFF) + (buf.get(i + row + pix).toInt() and 0xFF)) shr 2
            }
        }
        var d = DiceDetector.detect(lum, w, h, true, 18)
        if (d.isEmpty()) d = DiceDetector.detect(lum, w, h, false, 18)
        return d.map { it.value }.sorted()
    }

    private fun startStartRead() {
        if (frameView.visibility == View.VISIBLE) {
            Toast.makeText(this, "กด กล้องสด ก่อน แล้วส่องเต๋าก่อนปิดฝา", Toast.LENGTH_SHORT).show()
            return
        }
        startVotes.clear()
        readStartFrames = 10
        startView.text = "หน้าเริ่ม: กำลังอ่านจากกล้อง… (ส่องเต๋าก่อนปิดฝา)"
    }

    private fun onStartFrame(v: List<Int>) {
        startVotes.add(v)
        if (startVotes.size < 10) return
        val best = majority(startVotes)
        if (best == null) {
            startView.text = "หน้าเริ่ม: อ่านไม่ได้ ลองใหม่ หรือแตะเต๋าในตัวจำลองเพื่อตั้งเอง"
            return
        }
        // อ่านหน้าเริ่มอย่างเดียว ไม่เปลี่ยนจำนวนเต๋าที่ผู้ใช้ตั้งไว้
        web.evaluateJavascript("window.diceApplyStartFaces&&diceApplyStartFaces(${JSONArray(best)})", null)
        Toast.makeText(this, "อ่านหน้าเริ่มตามกล้อง: ${best.joinToString(" ")} (จำนวนเต๋าคงเดิม)", Toast.LENGTH_SHORT).show()
    }

    private fun majority(votes: List<List<Int>>): List<Int>? = votes.filter { it.isNotEmpty() }
        .groupingBy { it.joinToString(",") }.eachCount()
        .maxByOrNull { it.value }?.key?.split(",")?.map { it.toInt() }

    private fun startTruthRead() {
        if (frameView.visibility == View.VISIBLE) {
            Toast.makeText(this, "กด กล้องสด ก่อน แล้วส่องเต๋าที่เปิดถ้วยแล้ว", Toast.LENGTH_SHORT).show()
            return
        }
        entering = false
        entryRow.visibility = View.GONE
        truthVotes.clear()
        readTruthFrames = 10
        actualView.text = "ผลจริง: กำลังอ่านจากกล้อง… (เปิดถ้วยให้เห็นเต๋า)"
    }

    private fun onTruthFrame(v: List<Int>) {
        truthVotes.add(v)
        if (truthVotes.size < 10) return
        val best = truthVotes.filter { it.isNotEmpty() }
            .groupingBy { it.joinToString(",") }.eachCount().maxByOrNull { it.value }
        if (best == null) {
            actual = null
            refreshPanel()
            actualView.text = "ผลจริง: อ่านไม่ได้ ลองใหม่ หรือกด ใส่ผลจริงเอง"
            return
        }
        actual = best.key.split(",").map { it.toInt() }
        refreshPanel()
        if (actual?.size != diceCount) {
            actualView.text = actualView.text.toString() + "  (เห็น ${actual?.size} จาก $diceCount ลูก)"
        }
    }

    private fun toggleEntry() {
        entering = !entering
        entry.clear()
        entryRow.visibility = if (entering) View.VISIBLE else View.GONE
        refreshPanel()
    }

    private fun addEntry(v: Int) {
        if (entry.size >= diceCount) return
        entry.add(v)
        if (entry.size == diceCount) {
            actual = entry.sorted()
            entering = false
            entryRow.visibility = View.GONE
        }
        refreshPanel()
    }

    // ---------------- บันทึก + สถิติ ----------------

    private fun loadTrials(): JSONArray = try {
        JSONArray(prefs.getString("trials", "[]"))
    } catch (e: Exception) {
        JSONArray()
    }

    private fun matches(a: List<Int>, b: List<Int>): Int {
        val ca = IntArray(7)
        val cb = IntArray(7)
        for (v in a) ca[v]++
        for (v in b) cb[v]++
        var m = 0
        for (v in 1..6) m += min(ca[v], cb[v])
        return m
    }

    /** ค่าที่ได้ถ้าเดาสุ่ม: [ตรงต่อลูก, ตรงทั้งชุด, ผลรวมคลาดเฉลี่ย] จากการสุ่ม 20000 ครั้ง */
    private fun chance(n: Int): DoubleArray = chanceCache.getOrPut(n) {
        val rnd = Random(7)
        var hit = 0.0
        var exact = 0.0
        var sumErr = 0.0
        val trials = 20000
        for (t in 0 until trials) {
            val a = List(n) { rnd.nextInt(6) + 1 }
            val b = List(n) { rnd.nextInt(6) + 1 }
            val m = matches(a, b)
            hit += m.toDouble() / n
            if (m == n) exact += 1.0
            sumErr += abs(a.sum() - b.sum())
        }
        doubleArrayOf(hit / trials, exact / trials, sumErr / trials)
    }

    private fun statsText(): String {
        val arr = loadTrials()
        if (arr.length() == 0) return "ยังไม่มีผลทดลอง: เขย่า → รอคาดการณ์ → เปิดถ้วย → ใส่ผลจริง → บันทึกผล"
        var hit = 0.0
        var exact = 0
        var sumErr = 0.0
        var chHit = 0.0
        var chExact = 0.0
        var chSum = 0.0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val p = o.getString("pred").split(" ").map { it.toInt() }
            val a = o.getString("actual").split(" ").map { it.toInt() }
            val n = p.size
            val m = matches(p, a)
            hit += m.toDouble() / n
            if (m == n) exact++
            sumErr += abs(p.sum() - a.sum())
            val c = chance(n)
            chHit += c[0]
            chExact += c[1]
            chSum += c[2]
        }
        val k = arr.length()
        val train = prefs.getString("lastTrain", null)
        val trainLine = if (train == null) "\nยังไม่ได้เทรนแบบจำลอง" else "\n$train"
        return trainLine.let { tl -> String.format(Locale.US,
            "ทดลอง %d ครั้ง · ตรงต่อลูก %.0f%% (สุ่มเดา %.0f%%) · ตรงทั้งชุด %.0f%% (สุ่ม %.0f%%) · ผลรวมคลาดเฉลี่ย %.1f (สุ่ม %.1f)",
            k, hit / k * 100, chHit / k * 100, exact * 100.0 / k, chExact / k * 100, sumErr / k, chSum / k) + tl }
    }

    private fun resetRealRoll() {
        rollStartReal = 0L
        realHits = 0
        lastRealMotion = 0L
        lastRealOnset = 0L
    }

    private fun defaultParams() = JSONObject().apply {
        put("gain", 9.0); put("hit", 1.0); put("rest", 0.35); put("fric", 0.28); put("damp", 0.08)
    }

    private fun loadParams(): JSONObject = try {
        prefs.getString("params", null)?.let { JSONObject(it) } ?: defaultParams()
    } catch (e: Exception) {
        defaultParams()
    }

    /**
     * เทรน: เทียบค่าที่วัดได้จากของจริงกับแบบจำลอง (เฉพาะรอบหลังเทรนครั้งก่อน)
     * แล้วปรับค่าเด้ง/แรง/หน่วง/เสียดทาน ให้จำนวนเสียงกระทบและเวลานิ่งใกล้ของจริง
     */
    private fun trainModel() {
        val since = prefs.getLong("trainedAt", 0L)
        val arr = loadTrials()
        var n = 0
        var rh = 0.0
        var sh = 0.0
        var rs = 0.0
        var ss = 0.0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optLong("time") <= since || !o.has("realHits") || !o.has("simHits")) continue
            n++
            rh += o.getDouble("realHits")
            sh += o.getDouble("simHits")
            rs += o.getDouble("realSettle")
            ss += o.getDouble("simSettle")
        }
        if (n < 5) {
            Toast.makeText(this, "ต้องมีผลทดลองที่บันทึกหลังเทรนครั้งก่อนอย่างน้อย 5 รอบ (ตอนนี้ $n)", Toast.LENGTH_LONG).show()
            return
        }
        rh /= n; sh /= n; rs /= n; ss /= n
        val p = loadParams()
        val hitRatio = (rh + 0.5) / (sh + 0.5)        // > 1 = ของจริงกระทบบ่อยกว่า
        val settleRatio = (ss + 0.05) / (rs + 0.05)   // > 1 = แบบจำลองนิ่งช้ากว่า
        p.put("rest", (p.getDouble("rest") * hitRatio.pow(0.35)).coerceIn(0.1, 0.75))
        p.put("gain", (p.getDouble("gain") * hitRatio.pow(0.25)).coerceIn(4.0, 20.0))
        p.put("damp", (p.getDouble("damp") * settleRatio.pow(0.6)).coerceIn(0.01, 0.6))
        p.put("fric", (p.getDouble("fric") * settleRatio.pow(0.3)).coerceIn(0.05, 0.8))
        prefs.edit()
            .putString("params", p.toString())
            .putLong("trainedAt", System.currentTimeMillis())
            .putString("lastTrain", String.format(Locale.US,
                "เทรนจาก %d รอบ: เสียงกระทบ จริง %.1f / จำลอง %.1f ต่อรอบ · เวลานิ่ง จริง %.2f / จำลอง %.2f วิ",
                n, rh, sh, rs, ss))
            .apply()
        web.evaluateJavascript("window.diceSetParams&&diceSetParams($p)", null)
        refreshPanel()
        Toast.makeText(this, "ปรับแบบจำลองแล้ว ทดลองต่ออีกสัก 5 รอบ แล้วกดเทรนอีกครั้ง", Toast.LENGTH_LONG).show()
    }

    /** แสดงค่าฟิสิกส์ของการเขย่าที่วัดได้ (จำนวนกระทบ+เวลา) และสรุปโอกาสทายจากจำนวนกระทบ */
    private fun showPhysics(impacts: Int, durSec: Float) {
        val d = durSec.coerceAtLeast(0.1f)
        val rate = impacts / d
        val verdict = when {
            impacts <= 3 -> "พอมีบ้าง (เขย่าเบา เต๋าแทบไม่พลิก)"
            impacts <= 8 -> "ต่ำ"
            else -> "เท่าการเดาสุ่ม (เขย่าจนสุ่มเต็มที่)"
        }
        physView.text = String.format(Locale.US,
            "ฟิสิกส์การเขย่า: กระทบ %d ครั้ง · นาน %.1f วิ · %.1f ครั้ง/วิ\nโอกาสทายหน้าได้: %s",
            impacts, d, rate, verdict)
        physView.visibility = View.VISIBLE
    }

    private fun saveTrial() {
        val p = lastPred
        val a = actual
        if (p == null || p.isEmpty()) {
            Toast.makeText(this, "ยังไม่มีผลคาดการณ์ เขย่าถ้วยก่อน", Toast.LENGTH_SHORT).show()
            return
        }
        if (a == null || a.size != p.size) {
            Toast.makeText(this, "ใส่ผลจริงให้ครบ ${p.size} ลูกก่อน", Toast.LENGTH_SHORT).show()
            return
        }
        val arr = loadTrials()
        arr.put(JSONObject().apply {
            put("time", System.currentTimeMillis())
            put("pred", p.sorted().joinToString(" "))
            put("actual", a.sorted().joinToString(" "))
            startFaces?.let { put("start", it.joinToString(" ")) }
            lastConf?.let { put("conf", it) }
            val f = trialFeatures
            if (f != null) {
                put("realHits", f.getDouble("realHits"))
                put("realSettle", f.getDouble("realSettle"))
                put("simHits", f.getDouble("simHits"))
                put("simSettle", f.getDouble("simSettle"))
                put("params", loadParams().toString())
            }
        })
        trialFeatures = null
        lastConf = null
        prefs.edit().putString("trials", arr.toString()).apply()
        lastPred = null
        actual = null
        refreshPanel()
        Toast.makeText(this, "บันทึกแล้ว (${arr.length()} ครั้ง)", Toast.LENGTH_SHORT).show()
    }

    private fun clearStats() {
        prefs.edit().putString("trials", "[]").apply()
        refreshPanel()
    }

    private fun exportCsv() {
        val arr = loadTrials()
        if (arr.length() == 0) {
            Toast.makeText(this, "ยังไม่มีผลทดลอง", Toast.LENGTH_SHORT).show()
            return
        }
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder("time,dice,start,predicted,confidence,actual,matched,sum_pred,sum_actual\n")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val p = o.getString("pred").split(" ").map { it.toInt() }
            val a = o.getString("actual").split(" ").map { it.toInt() }
            sb.append(df.format(Date(o.getLong("time")))).append(',')
                .append(p.size).append(',')
                .append(o.optString("start", "")).append(',')
                .append(p.joinToString(" ")).append(',')
                .append(if (o.has("conf")) String.format(Locale.US, "%.2f", o.getDouble("conf")) else "").append(',')
                .append(a.joinToString(" ")).append(',')
                .append(matches(p, a)).append(',')
                .append(p.sum()).append(',')
                .append(a.sum()).append('\n')
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "dice-research.csv")
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(send, "ส่งออกผลทดลอง"))
    }

    // ---------------- วิเคราะห์จากคลิป ----------------

    private fun frameAt(mmr: MediaMetadataRetriever, tMs: Long): Bitmap? {
        val raw = if (Build.VERSION.SDK_INT >= 27) {
            mmr.getScaledFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 320, 320)
        } else {
            mmr.getFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        } ?: return null
        val m = max(raw.width, raw.height)
        if (m <= 320) return raw
        val k = 320f / m
        return Bitmap.createScaledBitmap(raw, max(2, (raw.width * k).toInt()), max(2, (raw.height * k).toInt()), true)
    }

    private fun stopReplay() {
        main.removeCallbacksAndMessages(replayToken)
    }

    private fun goLiveCam() {
        stopReplay()
        videoReal = null
        resetRealRoll()
        pendingVideo = null
        videoTruth = null
        frameView.setImageDrawable(null)
        frameView.visibility = View.GONE
        previewView.visibility = View.VISIBLE
        camOverlay.hasTarget = false
        camOverlay.msg = "แตะที่ถ้วยจริงบนภาพกล้อง"
        camOverlay.invalidate()
        lastPred = null
        actual = null
        refreshPanel()
        if (provider != null) bindCamera() else startCamera()
    }

    /** เริ่มวิเคราะห์ใหม่: คลิป = กลับไปแตะถ้วยเพื่อรันซ้ำคลิปเดิม / กล้องสด = ล้างผลเริ่มรอบใหม่ */
    private fun restartAnalysis() {
        if (analyzing) {
            Toast.makeText(this, "กำลังวิเคราะห์อยู่ รอสักครู่", Toast.LENGTH_SHORT).show()
            return
        }
        stopReplay()
        lastPred = null
        actual = null
        startFaces = null
        ensView.visibility = View.GONE
        if (frameView.visibility == View.VISIBLE && lastVideoUri != null) {
            prepareVideo(lastVideoUri!!)   // คลิปเดิม: โชว์เฟรมแรก รอแตะถ้วยเพื่อรันใหม่
        } else {
            web.evaluateJavascript("window.diceResearch&&diceResearch(true)", null)
            camOverlay.msg = "แตะที่ถ้วยจริงบนภาพกล้องอีกครั้ง"
            camOverlay.invalidate()
            resetRealRoll()
            refreshPanel()
        }
    }

    private fun prepareVideo(uri: Uri) {
        stopReplay()
        provider?.unbindAll()
        previewView.visibility = View.GONE
        frameView.visibility = View.VISIBLE
        frameView.setImageDrawable(null)
        camOverlay.hasTarget = false
        camOverlay.msg = "กำลังเปิดคลิป…"
        camOverlay.invalidate()
        lastPred = null
        actual = null
        videoTruth = null
        refreshPanel()
        Thread {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(this, uri)
                val b = frameAt(mmr, 0L)
                main.post {
                    if (b == null) {
                        camOverlay.msg = "เปิดคลิปนี้ไม่ได้"
                    } else {
                        pendingVideo = uri
                        lastVideoUri = uri
                        frameView.setImageBitmap(b)
                        camOverlay.aspect = b.width.toFloat() / b.height
                        camOverlay.msg = "แตะที่ถ้วยในคลิป เพื่อเริ่มวิเคราะห์"
                        actualView.text = "แตะที่ถ้วยในภาพด้านบน"
                    }
                    camOverlay.invalidate()
                }
            } catch (e: Exception) {
                main.post {
                    camOverlay.msg = "เปิดคลิปนี้ไม่ได้"
                    camOverlay.invalidate()
                }
            } finally {
                try { mmr.release() } catch (e: Exception) { }
            }
        }.start()
    }

    /** อ่านทั้งคลิป: ตามรอยถ้วย -> ความเร่ง, ฟังเสียงกระทบ, อ่านแต้มเต๋าจากท้ายคลิป แล้วเล่นเข้าแบบจำลอง */
    private fun startVideoAnalysis(dx: Float, dy: Float) {
        val uri = pendingVideo ?: return
        pendingVideo = null
        analyzing = true
        camOverlay.msg = ""
        camOverlay.invalidate()
        actualView.text = "กำลังวิเคราะห์ภาพในคลิป…"
        Thread {
            val results = ArrayList<TrackResult>()
            val vt = ColorTracker { results.add(it) }
            val frames = ArrayList<VFrame>()
            val votes = ArrayList<List<Int>>()
            val sVotes = ArrayList<List<Int>>()
            var onsets: List<Pair<Long, Float>> = emptyList()
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(this, uri)
                val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                // อ่านทุกเฟรมจริงที่กล้องถ่ายมา: คลิปสโลว์โมชันมีเฟรมถี่ เลยได้วิเคราะห์ละเอียดจริง
                // (การเอาคลิปมาสโลว์ซ้ำด้วยซอฟต์แวร์ไม่ได้เพิ่มเฟรมจริง จำนวนนี้จึงเท่าเดิม)
                val CAP = 720
                val nativeCount = if (Build.VERSION.SDK_INT >= 28)
                    mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() else null
                val count = when {
                    nativeCount != null && nativeCount in 2..20000 -> nativeCount.coerceAtMost(CAP)
                    else -> (dur / 66L).coerceIn(1L, 300L).toInt()
                }
                val stepMs = if (count > 1) dur / count else 66L
                val keepEvery = max(1, (count + 239) / 240)   // เก็บภาพไว้เล่นย้อนราว 240 เฟรม กันหน่วยความจำล้น
                val dw0 = if (count > 300) 200 else 240
                vt.requestPick(dx, dy)
                var mpx = Float.NaN
                var mpy = 0f
                var mvx = 0f
                var mvy = 0f
                var mtp = 0L
                var sAx = 0f
                var sAy = 0f
                // จับถ้วยด้วยการเคลื่อนไหวแบบเกาะตามถ้วย เริ่มจากจุดที่ผู้ใช้แตะ (อยู่บนถ้วย)
                val cupT = CupTracker()
                cupT.seed(dx, dy)
                var motionFrames = 0
                for (i in 0 until count) {
                    val t = i * stepMs
                    val b = frameAt(mmr, t) ?: continue
                    val px = IntArray(b.width * b.height)
                    b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                    val yuv = YuvUtil.fromArgb(px, b.width, b.height)
                    val asp = b.width.toFloat() / b.height

                    val moved = cupT.update(yuv.lum, yuv.w, yuv.h)
                    if (moved) motionFrames++
                    // เป้าเกาะอยู่กับถ้วยเสมอหลังแตะครั้งแรก (ตอนหยุดก็คงตำแหน่งเดิม)
                    val posed = true
                    val pux = cupT.x
                    val puy = cupT.y

                    var ax = 0f
                    var ay = 0f
                    if (posed) {
                        val x = pux * asp * 0.4f
                        val y = puy * 0.4f
                        if (!mpx.isNaN()) {
                            val dt = max(1L, t - mtp) / 1000f
                            val nvx = (x - mpx) / dt
                            val nvy = (y - mpy) / dt
                            sAx += 0.5f * ((nvx - mvx) / dt - sAx)
                            sAy += 0.5f * ((nvy - mvy) / dt - sAy)
                            mvx = nvx
                            mvy = nvy
                            ax = sAx.coerceIn(-40f, 40f)
                            ay = (-sAy).coerceIn(-40f, 40f)
                        } else {
                            mvx = 0f
                            mvy = 0f
                        }
                        mpx = x
                        mpy = y
                        mtp = t
                    } else {
                        mpx = Float.NaN
                        sAx = 0f
                        sAy = 0f
                    }
                    if (t < 1000L) {   // หน้าเริ่ม: ช่วง ~1 วินาทีแรกก่อนปิดฝา
                        sVotes.add(readTop(px, b.width, b.height))
                    }
                    if (t > dur - 1200L) {   // ผลจริง: ช่วง ~1 วินาทีท้ายคลิปตอนเปิดฝา
                        votes.add(readTop(px, b.width, b.height))
                    }
                    // เก็บภาพไว้เล่นย้อนบางเฟรม (คุมหน่วยความจำ) แต่คำนวณการขยับจากทุกเฟรม
                    var disp: Bitmap? = null
                    if (i % keepEvery == 0) {
                        val dh = max(1, b.height * dw0 / b.width)
                        val small = Bitmap.createScaledBitmap(b, dw0, dh, true)
                        disp = small.copy(Bitmap.Config.RGB_565, false)
                        if (small !== b) small.recycle()
                    }
                    frames.add(VFrame(t, disp, asp, posed, pux, puy, ax, ay))
                    val done = i + 1
                    main.post { actualView.text = "กำลังวิเคราะห์ภาพในคลิป… $done/$count" }
                }
                main.post { actualView.text = "กำลังฟังเสียงในคลิป…" }
                onsets = try { audioOnsets(uri) } catch (e: Exception) { emptyList() }
            } catch (e: Exception) {
                main.post { actualView.text = "วิเคราะห์คลิปไม่ได้: ${e.message}" }
            } finally {
                try { mmr.release() } catch (e: Exception) { }
            }
            val truth = votes.filter { it.isNotEmpty() }
                .groupingBy { it.joinToString(",") }.eachCount()
                .maxByOrNull { it.value }?.key?.split(",")?.map { it.toInt() }
            val tracked = frames.count { it.found }
            val firstMove = frames.firstOrNull { hypot(it.ax, it.ay) > 1.6f }?.tMs ?: 0L
            val lastMove = frames.lastOrNull { hypot(it.ax, it.ay) > 1.6f }?.tMs ?: 0L
            val lastOn = onsets.lastOrNull()?.first ?: lastMove
            val vReal = doubleArrayOf(onsets.size.toDouble(), max(0L, lastOn - lastMove) / 1000.0)
            val shakeSec = max(0L, lastMove - firstMove) / 1000f
            main.post {
                analyzing = false
                if (frames.isEmpty()) return@post
                videoReal = vReal
                showPhysics(onsets.size, shakeSec)
                val sf = majority(sVotes)
                if (sf != null) web.evaluateJavascript("window.diceApplyStartFaces&&diceApplyStartFaces(${JSONArray(sf)})", null)
                startReplay(frames, onsets, truth, tracked)
            }
        }.start()
    }

    /** เล่นคลิปที่วิเคราะห์แล้วแบบสโลว์โมชัน พร้อมจุดจับถ้วย ให้เห็นการวิเคราะห์ชัด ๆ (ไม่ยุ่งกับการจำลอง) */
    private fun watchSlow() {
        if (analyzing) return
        if (lastFrames.isEmpty()) {
            Toast.makeText(this, "อัปโหลดและวิเคราะห์คลิปก่อน", Toast.LENGTH_SHORT).show()
            return
        }
        stopReplay()
        previewView.visibility = View.GONE
        frameView.visibility = View.VISIBLE
        camOverlay.hasTarget = true
        val slow = 4f   // ช้าลง 4 เท่า
        val t0 = SystemClock.uptimeMillis() + 300
        for (f in lastFrames) {
            main.postAtTime({
                if (f.bmp != null) frameView.setImageBitmap(f.bmp)
                camOverlay.aspect = f.aspect
                camOverlay.found = f.found
                if (f.found) { camOverlay.px = f.ux; camOverlay.py = f.uy }
                camOverlay.invalidate()
            }, replayToken, t0 + (f.tMs * slow).toLong())
        }
        val end = lastFrames.last().tMs
        main.postAtTime({ actualView.text = "ดูช้า ๆ จบแล้ว · กดอีกครั้งเพื่อดูซ้ำ" }, replayToken, t0 + (end * slow).toLong() + 200)
        actualView.text = "กำลังเล่นช้า 4 เท่า · ดูจุดจับถ้วยตามการเขย่า"
    }

    private fun startReplay(frames: List<VFrame>, onsets: List<Pair<Long, Float>>, truth: List<Int>?, tracked: Int) {
        stopReplay()
        lastFrames = frames
        videoTruth = truth
        lastPred = null
        actual = null
        refreshPanel()
        actualView.text = "กำลังเล่นคลิปเข้าแบบจำลอง… (จับถ้วยได้ $tracked/${frames.size} เฟรม, เสียงกระทบ ${onsets.size} ครั้ง)"
        web.evaluateJavascript("window.diceResearch&&diceResearch(true)", null)
        camOverlay.hasTarget = true
        val t0 = SystemClock.uptimeMillis() + 400
        for (f in frames) {
            main.postAtTime({
                if (f.bmp != null) frameView.setImageBitmap(f.bmp)
                camOverlay.aspect = f.aspect
                camOverlay.found = f.found
                if (f.found) {
                    camOverlay.px = f.ux
                    camOverlay.py = f.uy
                    web.evaluateJavascript(
                        String.format(Locale.US, "window.diceCupPose&&diceCupPose(%.4f,%.4f)", f.ux * f.aspect * 0.4f, f.uy * 0.4f), null
                    )
                }
                camOverlay.invalidate()
            }, replayToken, t0 + f.tMs)
        }
        for (o in onsets) {
            main.postAtTime({
                web.evaluateJavascript(String.format(Locale.US, "window.diceHit&&diceHit(%.3f)", o.second), null)
            }, replayToken, t0 + o.first)
        }
        val end = frames.last().tMs
        main.postAtTime({
            if (lastPred != null) actual = videoTruth
            refreshPanel()
            if (videoTruth == null) {
                actualView.text = "ผลจริง: อ่านจากท้ายคลิปไม่ได้ กด ใส่ผลจริงเอง"
            } else {
                actualView.text = "ผลจริง (อ่านจากท้ายคลิป): " + fmt(videoTruth) +
                    if (lastPred == null) "  · รอผลคาดการณ์…" else ""
            }
        }, replayToken, t0 + end + 300)
    }

    /** ถอดเสียงจากคลิปเป็น PCM แล้วหาเสียงกระทบ: คืน (เวลา ms, ความแรง 0..1) */
    private fun audioOnsets(uri: Uri): List<Pair<Long, Float>> {
        val ex = MediaExtractor()
        val out = ArrayList<Pair<Long, Float>>()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(this, uri, null)
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    ex.selectTrack(i)
                    fmt = f
                    break
                }
            }
            if (fmt == null) return out
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return out
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var chs = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var acc = 0.0
            var accN = 0
            var win = 0L
            var avg = 0.0
            var lastOn = -1000L
            var idle = 0
            while (!outDone && idle < 500) {
                if (!inDone) {
                    val ii = c.dequeueInputBuffer(10000)
                    if (ii >= 0) {
                        val b = c.getInputBuffer(ii)
                        val n = if (b != null) ex.readSampleData(b, 0) else -1
                        if (n < 0) {
                            c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            c.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = c.dequeueOutputBuffer(info, 10000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = c.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    chs = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (oi >= 0) {
                    idle = 0
                    val ob = c.getOutputBuffer(oi)
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val ch = max(1, chs)
                        val perWin = max(1, rate / 100)
                        val nFrames = sb.remaining() / ch
                        for (k in 0 until nFrames) {
                            var sv = 0.0
                            for (q in 0 until ch) sv += sb.get(k * ch + q)
                            sv /= ch
                            acc += sv * sv
                            accN++
                            if (accN >= perWin) {
                                val e = acc / accN
                                val rms = sqrt(e)
                                val tMs = win * 10
                                if (avg > 0 && e > avg * 5 && rms > 900 && tMs - lastOn > 45) {
                                    lastOn = tMs
                                    out.add(Pair(tMs, (rms / 8000.0).coerceIn(0.0, 1.0).toFloat()))
                                }
                                avg = if (avg == 0.0) e else avg * 0.97 + e * 0.03
                                acc = 0.0
                                accN = 0
                                win++
                            }
                        }
                    }
                    c.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else {
                    idle++
                }
            }
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            try { codec?.release() } catch (e: Exception) { }
            ex.release()
        }
        return out
    }

    // ---------------- เซนเซอร์การขยับ (โหมดปกติ) ----------------

    override fun onSensorChanged(e: SensorEvent) {
        if (research) return
        var x = e.values[0]
        var y = e.values[1]
        var z = e.values[2]
        if (useGravityFilter) {
            val a = 0.9f
            gravity[0] = a * gravity[0] + (1 - a) * x
            gravity[1] = a * gravity[1] + (1 - a) * y
            gravity[2] = a * gravity[2] + (1 - a) * z
            x -= gravity[0]
            y -= gravity[1]
            z -= gravity[2]
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastSend < 16) return
        lastSend = now
        web.evaluateJavascript(String.format(Locale.US, "window.diceMotion&&diceMotion(%.3f,%.3f,%.3f)", x, y, z), null)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------- ไมค์: ความดัง + จับเสียงกระทบ ----------------

    @SuppressLint("MissingPermission")
    private fun startMic() {
        if (micRunning) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val rate = 16000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 2, 4096))
        } catch (e: Exception) {
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }
        micRunning = true
        micThread = Thread {
            val buf = ShortArray(160)   // 10 ms
            var avg = 0.0
            var levelAcc = 0.0
            var chunks = 0
            var lastOnset = 0L
            try {
                rec.startRecording()
                while (micRunning) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = buf[i].toDouble()
                        sum += v * v
                    }
                    val e = sum / n
                    val rms = sqrt(e)
                    // เสียงกระทบ = พลังงานกระโดดขึ้นเร็วกว่าค่าเฉลี่ยมาก
                    val now = SystemClock.uptimeMillis()
                    if (research && avg > 0 && e > avg * 5 && rms > 900 && now - lastOnset > 45) {
                        lastOnset = now
                        val s = (rms / 8000.0).coerceIn(0.0, 1.0)
                        runOnUiThread {
                            if (frameView.visibility != View.VISIBLE) {
                                web.evaluateJavascript(String.format(Locale.US, "window.diceHit&&diceHit(%.3f)", s), null)
                                val t = SystemClock.uptimeMillis()
                                realHits++
                                lastRealOnset = t
                                if (rollStartReal == 0L) rollStartReal = t
                            }
                        }
                    }
                    avg = if (avg == 0.0) e else avg * 0.97 + e * 0.03
                    levelAcc = max(levelAcc, rms)
                    chunks++
                    if (chunks >= 5) {
                        val level = (levelAcc / 6000.0).coerceIn(0.0, 1.0)
                        chunks = 0
                        levelAcc = 0.0
                        runOnUiThread {
                            web.evaluateJavascript(String.format(Locale.US, "window.diceSound&&diceSound(%.3f)", level), null)
                        }
                    }
                }
            } catch (e: Exception) {
                // ไมค์ใช้ไม่ได้: ข้ามไป
            } finally {
                try { rec.stop() } catch (e: Exception) { }
                rec.release()
            }
        }
        micThread?.start()
    }

    private fun stopMic() {
        micRunning = false
        micThread = null
    }

    inner class Bridge {
        @JavascriptInterface
        fun vibrate(ms: Int) {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            val d = ms.coerceIn(5, 40).toLong()
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(d, 120))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(d)
            }
        }

        @JavascriptInterface
        fun toggleResearch() {
            runOnUiThread { setResearch(!research) }
        }

        @JavascriptInterface
        fun onCount(n: Int) {
            runOnUiThread {
                diceCount = n
                if (research) refreshPanel()
            }
        }

        @JavascriptInterface
        fun toggleMic() {
            runOnUiThread {
                micEnabled = !micEnabled
                prefs.edit().putBoolean("mic", micEnabled).apply()
                if (micEnabled) {
                    if (ContextCompat.checkSelfPermission(this@DiceCupActivity, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    ) startMic() else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    stopMic()
                }
                web.evaluateJavascript("window.diceMicState&&diceMicState($micEnabled)", null)
            }
        }

        @JavascriptInterface
        fun onStart(json: String) {
            runOnUiThread {
                startFaces = try {
                    val a = JSONArray(json)
                    List(a.length()) { a.getInt(it) }
                } catch (e: Exception) {
                    null
                }
                if (research) refreshPanel()
            }
        }

        @JavascriptInterface
        fun onEnsemble(json: String) {
            runOnUiThread {
                try {
                    val o = JSONObject(json)
                    val probs = o.getJSONArray("probs")
                    val start = o.getJSONArray("start")
                    val sb = StringBuilder()
                    val snd = o.optDouble("sound", -1.0)
                    sb.append("จำลอง ${o.getInt("total")} รอบ · ใช้ ${o.getInt("kept")} รอบ")
                    if (snd >= 0) sb.append(String.format(Locale.US, " ที่เสียงตรงสุด (ตรงเฉลี่ย %.0f%%)", snd * 100))
                    sb.append("\n        หน้า  1    2    3    4    5    6")
                    var confSum = 0.0
                    for (k in 0 until probs.length()) {
                        val pr = probs.getJSONArray(k)
                        var best = 0
                        for (v in 1 until 6) if (pr.getDouble(v) > pr.getDouble(best)) best = v
                        confSum += pr.getDouble(best)
                        sb.append(String.format(Locale.US, "\nลูก%d(เริ่ม%d)", k + 1, start.getInt(k)))
                        for (v in 0 until 6) {
                            val pc = Math.round(pr.getDouble(v) * 100).toInt()
                            sb.append(if (v == best) String.format(Locale.US, " [%2d]", pc) else String.format(Locale.US, "  %2d ", pc))
                        }
                    }
                    lastConf = if (probs.length() > 0) confSum / probs.length() else null
                    sb.append("\n[ ] = หน้าที่โอกาสสูงสุด · สุ่มเดา = 17% ต่อหน้า")
                    ensView.text = sb.toString()
                    ensView.visibility = View.VISIBLE
                } catch (e: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun onRollStats(json: String) {
            runOnUiThread {
                simStats = try { JSONObject(json) } catch (e: Exception) { null }
                if (research && frameView.visibility != View.VISIBLE && realHits > 0) {
                    showPhysics(realHits, max(0L, lastRealOnset - rollStartReal) / 1000f)
                }
            }
        }

        @JavascriptInterface
        fun onPrediction(json: String) {
            runOnUiThread {
                if (!research) return@runOnUiThread
                val real = if (frameView.visibility == View.VISIBLE) videoReal else doubleArrayOf(
                    realHits.toDouble(),
                    max(0L, lastRealOnset - lastRealMotion) / 1000.0
                )
                val sim = simStats
                trialFeatures = if (real != null && sim != null) JSONObject().apply {
                    put("realHits", real[0])
                    put("realSettle", real[1])
                    put("simHits", sim.optDouble("hits", 0.0))
                    put("simSettle", sim.optDouble("settle", 0.0))
                } else null
                if (frameView.visibility != View.VISIBLE) resetRealRoll()
                try {
                    val a = JSONArray(json)
                    lastPred = List(a.length()) { a.getInt(it) }
                    actual = videoTruth
                    refreshPanel()
                } catch (e: Exception) {
                }
            }
        }
    }
}
