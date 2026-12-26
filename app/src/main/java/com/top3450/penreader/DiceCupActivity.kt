package com.top3450.penreader

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.sqrt

/** ถ้วยเต๋าเสมือน: หน้า 3D ใน WebView + ส่งค่าการขยับ (เซนเซอร์) และความดังเสียง (ไมค์) ให้หน้าเว็บ */
class DiceCupActivity : ComponentActivity(), SensorEventListener {

    private lateinit var web: WebView
    private lateinit var sensors: SensorManager
    private var linear: Sensor? = null
    private var useGravityFilter = false
    private val gravity = FloatArray(3)
    private var lastSend = 0L

    @Volatile private var micRunning = false
    private var micThread: Thread? = null

    private val micPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startMic()
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = 0xFF0B1224.toInt()
        window.navigationBarColor = 0xFF0B1224.toInt()

        web = WebView(this)
        web.setBackgroundColor(0xFF0B1224.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("file:///android_asset/dice/index.html")
        setContentView(web)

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
        linear?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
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
        super.onDestroy()
    }

    // ---------------- เซนเซอร์การขยับ ----------------

    override fun onSensorChanged(e: SensorEvent) {
        var x = e.values[0]
        var y = e.values[1]
        var z = e.values[2]
        if (useGravityFilter) {
            // ตัดแรงโน้มถ่วงออก เหลือแต่การขยับ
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
        js(String.format(Locale.US, "window.diceMotion&&diceMotion(%.3f,%.3f,%.3f)", x, y, z))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------- ไมค์: ส่งความดังเสียง 0..1 ----------------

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
                AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        } catch (e: Exception) {
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }
        micRunning = true
        micThread = Thread {
            val buf = ShortArray(rate / 20)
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
                    val rms = sqrt(sum / n)
                    val level = (rms / 6000.0).coerceIn(0.0, 1.0)
                    runOnUiThread {
                        js(String.format(Locale.US, "window.diceSound&&diceSound(%.3f)", level))
                    }
                }
            } catch (e: Exception) {
                // ไมค์ใช้ไม่ได้: ข้ามไป ยังเขย่าด้วยการขยับได้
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

    private fun js(code: String) {
        web.evaluateJavascript(code, null)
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
    }
}
