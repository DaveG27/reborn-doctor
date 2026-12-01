package com.reborn.doctor

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Small HTTP helper for the background jobs. Follows redirects across http/https. */
object Net {

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun api(user: String, pass: String, extra: String = ""): String =
        "${Config.REBORN_SERVER}/player_api.php?username=${enc(user)}&password=${enc(pass)}$extra"

    /** Returns (http code, body). Code -1 = couldn't connect. */
    fun get(url: String, timeout: Int = 10000): Pair<Int, String> {
        var current = URL(url)
        var hops = 0
        while (true) {
            var c: HttpURLConnection? = null
            try {
                c = current.openConnection() as HttpURLConnection
                c.connectTimeout = timeout
                c.readTimeout = timeout
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", Config.USER_AGENT)
                val code = c.responseCode
                val loc = c.getHeaderField("Location")
                if (code in 300..399 && !loc.isNullOrBlank() && hops < 8) {
                    current = URL(current, loc); hops++; continue
                }
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
            } catch (e: Exception) {
                return -1 to ""
            } finally {
                try { c?.disconnect() } catch (ignored: Exception) { }
            }
        }
    }

    /** POSTs JSON; returns the http code (-1 = failed). */
    fun postJson(url: String, json: String, timeout: Int = 8000): Int {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = timeout
            c.readTimeout = timeout
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", Config.USER_AGENT)
            c.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            c.responseCode
        } catch (e: Exception) {
            -1
        } finally {
            try { c?.disconnect() } catch (ignored: Exception) { }
        }
    }
}
