package com.top3450.penreader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** เช็ก build ล่าสุดจาก GitHub Releases ดาวน์โหลด APK แล้วติดตั้งทับตัวเดิม */
class Updater(private val ctx: Context, private val ui: Handler) {

    data class Release(val build: Int, val apkUrl: String, val size: Long)

    companion object {
        const val API = "https://api.github.com/repos/Top3450/pen-reader/releases/latest"
    }

    val currentBuild: Int = try {
        PackageInfoCompat.getLongVersionCode(
            ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        ).toInt()
    } catch (e: Exception) {
        0
    }

    @Volatile var busy = false
        private set

    fun check(cb: (Release?, String?) -> Unit) {
        Thread {
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "PenReader")
                val code = c.responseCode
                if (code != 200) {
                    c.disconnect()
                    ui.post { cb(null, "เช็กอัปเดตไม่ได้ (HTTP $code)") }
                    return@Thread
                }
                val body = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                val json = JSONObject(body)
                val build = json.optString("tag_name").removePrefix("build-").toIntOrNull() ?: 0
                val assets = json.optJSONArray("assets")
                var url = ""
                var size = 0L
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) {
                            url = a.optString("browser_download_url")
                            size = a.optLong("size")
                            break
                        }
                    }
                }
                val rel = if (url.isNotEmpty()) Release(build, url, size) else null
                ui.post { cb(rel, null) }
            } catch (e: Exception) {
                ui.post { cb(null, "เช็กอัปเดตไม่ได้: ${e.message}") }
            }
        }.start()
    }

    fun download(rel: Release, progress: (Int) -> Unit, done: (File?, String?) -> Unit) {
        if (busy) return
        busy = true
        Thread {
            try {
                val dir = File(ctx.cacheDir, "updates")
                dir.mkdirs()
                val out = File(dir, "PenReader.apk")
                val c = URL(rel.apkUrl).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "PenReader")
                val code = c.responseCode
                if (code != 200) throw Exception("HTTP $code")
                val total = if (c.contentLengthLong > 0) c.contentLengthLong else rel.size
                c.inputStream.use { input ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        var lastPct = -1
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            o.write(buf, 0, r)
                            read += r
                            if (total > 0) {
                                val pct = (read * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    ui.post { progress(pct) }
                                }
                            }
                        }
                    }
                }
                c.disconnect()
                busy = false
                ui.post { done(out, null) }
            } catch (e: Exception) {
                busy = false
                ui.post { done(null, "ดาวน์โหลดไม่สำเร็จ: ${e.message}") }
            }
        }.start()
    }

    /** คืน false ถ้าต้องไปเปิดสิทธิ์ "ติดตั้งแอพที่ไม่รู้จัก" ให้ Pen Reader ก่อน */
    fun install(file: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val i = Intent(Intent.ACTION_VIEW)
        i.setDataAndType(uri, "application/vnd.android.package-archive")
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return true
    }
}
