package com.top3450.penreader

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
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
        tracker = ColorTracker { r -> main.post { onTrack(r) } }

        web = WebView(this)
        web.setBackgroundColor(0xFF0B1224.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Bridge(), "Android")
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
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) startMic() else micPerm.launch(Manifest.permission.RECORD_AUDIO)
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
            tracker.requestPick(dx, dy)
            camOverlay.msg = ""
            camOverlay.invalidate()
        }
        camFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            addView(previewView, FrameLayout.LayoutParams(match, match))
            addView(camOverlay, FrameLayout.LayoutParams(match, match))
        }
        root.addView(camFrame, LinearLayout.LayoutParams(match, 0, 0.85f))
        root.addView(web, LinearLayout.LayoutParams(match, 0, 1.6f))

        predView = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        actualView = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        statsView = TextView(this).apply {
            textSize = 12f
            setTextColor(MainActivity.C_MUTED)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn("อ่านผลจริงจากกล้อง") { startTruthRead() })
            addView(btn("ใส่ผลจริงเอง") { toggleEntry() })
            addView(btn("บันทึกผล") { saveTrial() })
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
            addView(predView)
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
        predView.text = "คาดการณ์ (ภาพ + เสียง): " + fmt(lastPred)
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
            web.evaluateJavascript(String.format(Locale.US, "window.diceMotion&&diceMotion(%.3f,%.3f,0)", sx, sy), null)
        } else {
            vX = 0f
            vY = 0f
        }
        pX = x
        pY = y
        tPrev = r.t
    }

    // ---------------- ผลจริง ----------------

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

    private fun startTruthRead() {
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
        return String.format(Locale.US,
            "ทดลอง %d ครั้ง · ตรงต่อลูก %.0f%% (สุ่มเดา %.0f%%) · ตรงทั้งชุด %.0f%% (สุ่ม %.0f%%) · ผลรวมคลาดเฉลี่ย %.1f (สุ่ม %.1f)",
            k, hit / k * 100, chHit / k * 100, exact * 100.0 / k, chExact / k * 100, sumErr / k, chSum / k)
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
        })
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
        val sb = StringBuilder("time,dice,predicted,actual,matched,sum_pred,sum_actual\n")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val p = o.getString("pred").split(" ").map { it.toInt() }
            val a = o.getString("actual").split(" ").map { it.toInt() }
            sb.append(df.format(Date(o.getLong("time")))).append(',')
                .append(p.size).append(',')
                .append(p.joinToString(" ")).append(',')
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
                            web.evaluateJavascript(String.format(Locale.US, "window.diceHit&&diceHit(%.3f)", s), null)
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
        fun onPrediction(json: String) {
            runOnUiThread {
                if (!research) return@runOnUiThread
                try {
                    val a = JSONArray(json)
                    lastPred = List(a.length()) { a.getInt(it) }
                    actual = null
                    refreshPanel()
                } catch (e: Exception) {
                }
            }
        }
    }
}
