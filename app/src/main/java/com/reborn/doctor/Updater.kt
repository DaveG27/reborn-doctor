package com.reborn.doctor

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks the GitHub releases page for a newer APK and downloads it. */
object Updater {

    data class Update(val versionCode: Int, val versionName: String, val notes: String, val apkUrl: String)

    /** Returns the newer release, or null if this copy is up to date (or the check failed). */
    fun check(): Update? {
        val c = URL("https://api.github.com/repos/${Config.UPDATE_REPO}/releases/latest").openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", Config.USER_AGENT)
            if (c.responseCode != 200) return null
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")                       // e.g. "v1.0.5"
            val code = tag.substringAfterLast('.').toIntOrNull() ?: return null
            if (code <= BuildConfig.VERSION_CODE) return null
            val assets = json.optJSONArray("assets") ?: return null
            var url: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
            }
            if (url.isNullOrBlank()) return null
            // First line of the release notes after "What's new:" (if present)
            val body = json.optString("body", "")
            val notes = body.lines().map { it.trim() }
                .firstOrNull { it.startsWith("What's new:", true) }
                ?.substringAfter(':')?.trim().orEmpty()
            Update(code, tag.removePrefix("v"), notes, url)
        } catch (e: Exception) {
            null
        } finally {
            try { c.disconnect() } catch (ignored: Exception) { }
        }
    }

    /** Downloads the APK into the app's cache. [progress] gets 0-100 (or -1 if size unknown). */
    fun download(ctx: Context, update: Update, progress: (Int) -> Unit): File {
        // Android 7+ installs through a FileProvider; older versions need a file the installer can read directly
        val base = if (android.os.Build.VERSION.SDK_INT >= 24) ctx.cacheDir else (ctx.externalCacheDir ?: ctx.cacheDir)
        val dir = File(base, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }   // clear old downloads
        val out = File(dir, "RebornDoctor-${update.versionName}.apk")

        var url = URL(update.apkUrl)
        var conn: HttpURLConnection? = null
        var hops = 0
        while (true) {   // GitHub redirects the download to its file storage
            val c = url.openConnection() as HttpURLConnection
            conn = c
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", Config.USER_AGENT)
            val code = c.responseCode
            val loc = c.getHeaderField("Location")
            if (code in 300..399 && loc != null && hops < 8) {
                c.disconnect(); url = URL(url, loc); hops++; continue
            }
            if (code != 200) { c.disconnect(); throw IllegalStateException("HTTP $code") }
            break
        }
        val c = conn!!
        try {
            val total = c.contentLength.toLong()
            var done = 0L
            var lastPct = -2
            c.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) { lastPct = pct; progress(pct) }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return out
    }
}
