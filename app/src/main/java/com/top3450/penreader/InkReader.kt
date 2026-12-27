package com.top3450.penreader

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import com.google.mlkit.vision.digitalink.RecognitionContext

/** แปลงเส้นที่จับได้เป็นข้อความภาษาอังกฤษด้วย ML Kit Digital Ink (ทำงานในเครื่อง) */
class InkReader(private val onStatus: (String) -> Unit) {

    private var model: DigitalInkRecognitionModel? = null
    private var recognizer: DigitalInkRecognizer? = null
    private var downloading = false

    @Volatile var ready = false
        private set

    fun init() {
        val id = try {
            DigitalInkRecognitionModelIdentifier.fromLanguageTag("en-US")
        } catch (e: Exception) {
            null
        }
        if (id == null) {
            onStatus("หาโมเดลภาษาอังกฤษไม่เจอ")
            return
        }
        val m = DigitalInkRecognitionModel.builder(id).build()
        model = m
        recognizer = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(m).build())
        download()
    }

    fun download() {
        val m = model ?: return
        if (ready || downloading) return
        downloading = true
        val manager = RemoteModelManager.getInstance()
        manager.isModelDownloaded(m)
            .addOnSuccessListener { has ->
                if (has) {
                    downloading = false
                    ready = true
                    onStatus("พร้อมอ่านภาษาอังกฤษ")
                } else {
                    onStatus("กำลังโหลดโมเดลภาษาอังกฤษ… (ใช้เน็ตแค่ครั้งแรก)")
                    manager.download(m, DownloadConditions.Builder().build())
                        .addOnSuccessListener {
                            downloading = false
                            ready = true
                            onStatus("พร้อมอ่านภาษาอังกฤษ")
                        }
                        .addOnFailureListener { e ->
                            downloading = false
                            onStatus("โหลดโมเดลไม่สำเร็จ แตะตรงนี้เพื่อลองใหม่ (${e.message})")
                        }
                }
            }
            .addOnFailureListener { e ->
                downloading = false
                onStatus("เช็กโมเดลไม่ได้ แตะตรงนี้เพื่อลองใหม่ (${e.message})")
            }
    }

    /** strokes = เส้นของคำปัจจุบัน, pre = ข้อความก่อนหน้า (ช่วยเดาคำ) */
    fun recognize(strokes: List<List<P>>, pre: String, cb: (List<String>) -> Unit) {
        val r = recognizer
        if (r == null || !ready || strokes.isEmpty()) {
            cb(emptyList())
            return
        }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (s in strokes) {
            for (p in s) {
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
        }
        val span = maxOf(maxX - minX, maxY - minY, 1e-4f)
        val scale = 600f / span
        val step = span / 110f   // ระยะกระจายจุดให้สม่ำเสมอ

        val inkBuilder = Ink.builder()
        var t = 0L
        for (s in strokes) {
            val clean = resample(smooth(s), step)
            if (clean.size < 2) continue
            val sb = Ink.Stroke.builder()
            for (p in clean) {
                sb.addPoint(Ink.Point.create((p.first - minX) * scale, (p.second - minY) * scale, t))
                t += 10
            }
            inkBuilder.addStroke(sb.build())
            t += 120   // ช่องว่างเวลาเล็กน้อยระหว่างเส้น
        }

        val ctx = RecognitionContext.builder()
            .setPreContext(pre.takeLast(20))
            .build()

        r.recognize(inkBuilder.build(), ctx)
            .addOnSuccessListener { res -> cb(res.candidates.map { it.text }) }
            .addOnFailureListener { cb(emptyList()) }
    }

    fun close() {
        recognizer?.close()
    }
}
