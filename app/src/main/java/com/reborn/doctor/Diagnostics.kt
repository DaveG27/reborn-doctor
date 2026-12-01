package com.reborn.doctor

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Runs every check, in order, on a background thread.
 * [progress] gets (step description, percent 0-100).
 */
class Diagnostics(
    private val ctx: Context,
    private val username: String,
    private val password: String,
    private val progress: (String, Int) -> Unit
) {
    private val results = mutableListOf<CheckResult>()
    private val facts = linkedMapOf<String, String>()   // short lines for the support report

    private val server: URL = URL(Config.REBORN_SERVER.trimEnd('/'))
    private val host: String = server.host
    private val port: Int = if (server.port != -1) server.port else server.defaultPort

    // Values that later checks use to reach a combined conclusion
    private var online = false
    private var onVpn = false
    private var onWifi = false
    private var weakWifi = false
    private var dnsBlocked = false
    private var internetMbps = -1.0
    private var serverPingMs = -1
    private var streamStalled = false
    private var streamOk = false
    private var serverUnreachable = false
    private var serverTimeSec = 0L
    private var ourEnd = false
    private var statusMessage: String? = null
    private var wifiBand = ""
    private var isp = ""

    fun run(): Report {
        step("Checking for known problems", 3) { checkStatus() }
        step("Checking your connection", 10) { checkConnection() }
        if (online) step("Checking your connection", 14) { lookUpProvider() }
        if (online) {
            step("Looking up the ${Config.BRAND} server", 20) { checkDns() }
            step("Checking your account", 30) { checkAccount() }
            step("Measuring server response", 42) { checkLatency() }
            step("Testing a live channel (about 10 seconds)", 55) { checkStream() }
            step("Measuring your internet speed", 75) { checkInternetSpeed() }
            step("Checking the clock", 88) { checkClock() }
        }
        step("Checking your device", 93) { checkDevice() }
        progress("Putting your results together", 100)
        return buildReport()
    }

    private fun step(label: String, pct: Int, block: () -> Unit) {
        progress(label, pct)
        try {
            block()
        } catch (e: Exception) {
            results += CheckResult(label, Level.INFO, "Couldn't complete this check (${e.javaClass.simpleName}).")
        }
    }

    // ---------------------------------------------------------------- status

    private fun checkStatus() {
        if (Config.STATUS_URL.isBlank()) return
        val (code, body) = httpGet(Config.STATUS_URL, 6000)
        if (code != 200) return
        val json = JSONObject(body)
        val level = json.optString("level", "ok").lowercase(Locale.UK)
        val msg = json.optString("message", "")
        if (level == "ok") {
            results += CheckResult("${Config.BRAND} service", Level.GOOD, "No known problems right now.")
            facts["Status"] = "OK"
        } else {
            ourEnd = level == "outage"
            statusMessage = msg.ifBlank { "We know about a problem and we're working on it." }
            results += CheckResult(
                "${Config.BRAND} service",
                if (ourEnd) Level.BAD else Level.WARN,
                statusMessage!!,
                "This one is at our end, not yours. No need to change anything — it'll come back on its own."
            )
            facts["Status"] = "$level: $msg"
        }
    }

    // ------------------------------------------------------------ connection

    @Suppress("DEPRECATION")
    private fun checkConnection() {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val info = cm.activeNetworkInfo
        online = info != null && info.isConnected
        if (!online) {
            results += CheckResult(
                "Connection", Level.BAD, "This device isn't connected to the internet.",
                "Check your router is on, then reconnect this device to Wi-Fi or plug in a network cable.",
                listOf(Fix.WIFI_SETTINGS, Fix.NETWORK_SETTINGS)
            )
            facts["Net"] = "OFFLINE"
            return
        }

        var type = info!!.typeName ?: "Unknown"
        if (Build.VERSION.SDK_INT >= 23) {
            cm.activeNetwork?.let { n ->
                cm.getNetworkCapabilities(n)?.let { caps ->
                    onVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    onWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) type = "Ethernet"
                    if (onWifi) type = "Wi-Fi"
                }
            }
        } else {
            onWifi = info.type == ConnectivityManager.TYPE_WIFI
            onVpn = info.type == ConnectivityManager.TYPE_VPN
            if (info.type == ConnectivityManager.TYPE_ETHERNET) type = "Ethernet"
        }
        if (onVpn) {
            // With a VPN up, the underlying transport may still be Wi-Fi — check the Wi-Fi radio directly.
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null && wm.isWifiEnabled && (wm.connectionInfo?.networkId ?: -1) != -1) onWifi = true
        }

        if (type == "Ethernet" && !onWifi) {
            results += CheckResult("Connection", Level.GOOD, "Wired (Ethernet) — the most reliable way to stream.")
            facts["Net"] = "Ethernet"
        } else if (onWifi) {
            checkWifi()
        } else {
            results += CheckResult("Connection", Level.INFO, "Connected via $type.")
            facts["Net"] = type
        }

        results += if (onVpn) {
            CheckResult("VPN", Level.INFO, "A VPN is switched on.",
                "VPNs can help if your broadband provider slows down streaming, but a busy VPN server can cause buffering too. We'll compare speeds below.")
        } else {
            CheckResult("VPN", Level.INFO, "No VPN in use.")
        }
        facts["VPN"] = if (onVpn) "yes" else "no"
    }

    @Suppress("DEPRECATION")
    private fun checkWifi() {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val wi = wm.connectionInfo
        val rssi = wi?.rssi ?: -127
        val freq = if (wi != null) wi.frequency else 0
        val link = wi?.linkSpeed ?: -1
        val band = when {
            freq >= 5900 -> "6 GHz"
            freq >= 4900 -> "5 GHz"
            freq in 2400..2500 -> "2.4 GHz"
            else -> "unknown band"
        }
        val bars = when {
            rssi >= -55 -> "excellent"
            rssi >= -65 -> "good"
            rssi >= -72 -> "weak"
            else -> "very weak"
        }
        wifiBand = band
        facts["Net"] = "Wi-Fi $band ${rssi}dBm ${if (link > 0) "${link}Mbps link" else ""}".trim()

        val level: Level
        val advice: String?
        when {
            rssi < -72 -> {
                weakWifi = true
                level = Level.BAD
                advice = "Your Wi-Fi signal is very weak here — the most common cause of buffering. Move the router closer, " +
                    "remove anything blocking it, or use a network cable (an Ethernet adapter for Fire TV costs about £15)."
            }
            rssi < -65 -> {
                weakWifi = true
                level = Level.WARN
                advice = "Signal is on the weak side. If you get buffering, try moving the router or device, or use a network cable."
            }
            band == "2.4 GHz" -> {
                level = Level.WARN
                advice = "You're on the slower 2.4 GHz Wi-Fi band. If your router has a 5 GHz network (often ending in \"5G\"), connect to that instead."
            }
            else -> {
                level = Level.GOOD
                advice = null
            }
        }
        val summary = "Wi-Fi signal is $bars ($rssi dBm) on $band" + if (link > 0) ", link speed $link Mbps." else "."
        val fixes = if (level == Level.GOOD) emptyList() else listOf(Fix.WIFI_SETTINGS)
        results += CheckResult("Wi-Fi", level, summary, advice, fixes)
    }

    /** Broadband provider name, e.g. "Virgin Media Limited" — used for spotting provider-wide problems. */
    private fun lookUpProvider() {
        val (code, body) = httpGet("https://ipinfo.io/json", 5000, mapOf("Accept" to "application/json"))
        if (code != 200) return
        val org = JSONObject(body).optString("org", "")
        isp = org.replace(Regex("^AS\\d+\\s+"), "").trim()
        if (isp.isNotBlank()) facts["Provider"] = isp
    }

    // ------------------------------------------------------------------- DNS

    private fun checkDns() {
        if (isIpLiteral(host)) {
            facts["DNS"] = "n/a (IP)"
            return
        }
        val t0 = SystemClock.elapsedRealtime()
        val ok = try {
            InetAddress.getAllByName(host).isNotEmpty()
        } catch (e: Exception) {
            false
        }
        val ms = SystemClock.elapsedRealtime() - t0

        if (ok) {
            val level = if (ms > 1500) Level.WARN else Level.GOOD
            results += CheckResult(
                "Server lookup (DNS)", level,
                "Found the ${Config.BRAND} server in $ms ms.",
                if (level == Level.WARN) "Lookups are slow. Changing your DNS to 1.1.1.1 or 8.8.8.8 in network settings can make channels start faster." else null,
                if (level == Level.WARN) listOf(Fix.NETWORK_SETTINGS) else emptyList()
            )
            facts["DNS"] = "OK ${ms}ms"
            return
        }

        // Your ISP couldn't find it — can a public DNS? If yes, the ISP is blocking it.
        val publicOk = try {
            val (code, body) = httpGet(
                "https://cloudflare-dns.com/dns-query?name=${URLEncoder.encode(host, "UTF-8")}&type=A", 6000,
                mapOf("Accept" to "application/dns-json")
            )
            code == 200 && (JSONObject(body).optJSONArray("Answer")?.length() ?: 0) > 0
        } catch (e: Exception) {
            false
        }
        if (publicOk) {
            dnsBlocked = true
            results += CheckResult(
                "Server lookup (DNS)", Level.BAD,
                "Your broadband provider is blocking the ${Config.BRAND} server address.",
                "Change this device's DNS to 1.1.1.1 and 1.0.0.1 (or use a VPN). That gets round the block.",
                listOf(Fix.NETWORK_SETTINGS)
            )
            facts["DNS"] = "BLOCKED by ISP"
        } else {
            serverUnreachable = true
            results += CheckResult(
                "Server lookup (DNS)", Level.BAD,
                "Couldn't find the ${Config.BRAND} server at all.",
                "Restart your router and this device. If it still fails, send this report to support."
            )
            facts["DNS"] = "FAILED"
        }
    }

    // --------------------------------------------------------------- account

    private fun checkAccount() {
        val url = "${base()}/player_api.php?username=${enc(username)}&password=${enc(password)}"
        val (code, body, dateHeader) = httpGetWithDate(url, 10000)
        if (dateHeader > 0) serverTimeSec = dateHeader / 1000

        if (code == -1) {
            serverUnreachable = true
            results += CheckResult(
                "Account", Level.BAD, "Couldn't reach the ${Config.BRAND} server.",
                if (dnsBlocked) "Fix the DNS block above first." else "Restart your router and device, then run the check again. If it still fails, send this report to support."
            )
            facts["Account"] = "server unreachable"
            return
        }
        if (code == 403 || code == 401) {
            results += CheckResult(
                "Account", Level.BAD, "The server refused the connection (error $code).",
                "Send this report to support so we can look at your line.", listOf(Fix.RELOGIN)
            )
            facts["Account"] = "HTTP $code"
            return
        }

        val json = try { JSONObject(body) } catch (e: Exception) { null }
        val ui = json?.optJSONObject("user_info")
        json?.optJSONObject("server_info")?.let { si ->
            val ts = si.optLong("timestamp_now", 0L)
            if (ts > 0) serverTimeSec = ts
        }
        if (ui == null || ui.optInt("auth", 0) != 1) {
            results += CheckResult(
                "Account", Level.BAD, "Your username or password wasn't accepted.",
                "Check them carefully (they're case-sensitive) and enter them again.", listOf(Fix.RELOGIN)
            )
            facts["Account"] = "LOGIN FAILED"
            return
        }

        val status = ui.optString("status", "Unknown")
        val exp = ui.optString("exp_date", "").toLongOrNull() ?: 0L
        val active = ui.optString("active_cons", "0").toIntOrNull() ?: 0
        val maxCons = ui.optString("max_connections", "1").toIntOrNull() ?: 1
        val now = System.currentTimeMillis() / 1000
        val daysLeft = if (exp > 0) ((exp - now) / 86400.0).roundToInt() else -1
        val expText = if (exp > 0) SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date(exp * 1000)) else "no expiry"
        facts["Account"] = "$status, exp $expText, conns $active/$maxCons"

        if (!status.equals("Active", true)) {
            results += CheckResult("Account", Level.BAD, "Your subscription is $status.",
                "Contact ${Config.BRAND} to renew or reactivate your line.")
            return
        }
        results += when {
            exp > 0 && daysLeft < 0 -> CheckResult("Account", Level.BAD, "Your subscription expired on $expText.",
                "Contact ${Config.BRAND} to renew.")
            exp > 0 && daysLeft <= 5 -> CheckResult("Account", Level.WARN,
                "Active, but expires in $daysLeft day${if (daysLeft == 1) "" else "s"} ($expText).",
                "Renew soon so your service doesn't stop.")
            else -> CheckResult("Account", Level.GOOD, "Active until $expText.")
        }

        // Connections: we're not streaming right now, so anything in use is ANOTHER device.
        results += if (active >= maxCons) {
            CheckResult(
                "Connections", Level.BAD,
                "All $maxCons of your connection${if (maxCons == 1) " is" else "s are"} in use by other devices right now.",
                "When too many devices use the same login, streams cut out or kick each other off. " +
                    "Close ${Config.BRAND} on your other TVs, or ask about adding a connection."
            )
        } else if (active > 0) {
            CheckResult("Connections", Level.INFO, "$active of $maxCons connection${if (maxCons == 1) "" else "s"} in use by your other devices.")
        } else {
            CheckResult("Connections", Level.GOOD, "No other devices are using your login ($maxCons allowed).")
        }
    }

    // --------------------------------------------------------------- latency

    private fun checkLatency() {
        if (serverUnreachable) return
        val times = mutableListOf<Long>()
        repeat(6) {
            try {
                val t0 = SystemClock.elapsedRealtime()
                Socket().use { s -> s.connect(InetSocketAddress(host, port), 4000) }
                times += SystemClock.elapsedRealtime() - t0
            } catch (ignored: Exception) { }
            Thread.sleep(150)
        }
        if (times.isEmpty()) {
            results += CheckResult("Server response", Level.BAD, "The ${Config.BRAND} server didn't answer.",
                "Send this report to support.")
            facts["Ping"] = "no reply"
            serverUnreachable = true
            return
        }
        val sorted = times.sorted()
        val median = sorted[sorted.size / 2]
        val jitter = sorted.last() - sorted.first()
        val lost = 6 - times.size
        serverPingMs = median.toInt()
        facts["Ping"] = "${median}ms (spread ${jitter}ms, lost $lost/6)"

        val level = when {
            lost >= 2 || median > 300 -> Level.BAD
            lost == 1 || median > 120 || jitter > 250 -> Level.WARN
            else -> Level.GOOD
        }
        val summary = "Server replies in $median ms" + (if (lost > 0) ", $lost of 6 attempts lost" else "") + "."
        val advice = when (level) {
            Level.BAD -> "The route between you and the server is struggling. Restart your router; if you use a VPN, try a UK server."
            Level.WARN -> if (jitter > 250) "Response times jump about a lot, which usually means something else on your network is busy (downloads, game updates, other streams)." else null
            else -> null
        }
        results += CheckResult("Server response", level, summary, advice)
    }

    // ---------------------------------------------------------------- stream

    /**
     * A live stream arrives at roughly its own bitrate, so raw speed isn't the point.
     * What matters is whether data keeps flowing without pauses — a pause = buffering.
     */
    private fun checkStream() {
        if (serverUnreachable) return
        val streamId = if (Config.TEST_STREAM_ID > 0) Config.TEST_STREAM_ID else findTestStream()
        if (streamId <= 0) {
            results += CheckResult("Live channel test", Level.INFO, "Couldn't pick a channel to test.")
            return
        }
        val url = "${base()}/live/${enc(username)}/${enc(password)}/$streamId.ts"
        var conn: HttpURLConnection? = null
        try {
            val t0 = SystemClock.elapsedRealtime()
            conn = open(url, 8000, 8000)
            val code = conn.responseCode
            if (code != 200) {
                results += CheckResult("Live channel test", Level.BAD, "The test channel wouldn't start (error $code).",
                    if (code == 403 || code == 509 || code == 429) "This often means all your connections are in use. Close ${Config.BRAND} on other devices and try again." else "Send this report to support.")
                facts["Stream"] = "HTTP $code"
                return
            }
            val input: InputStream = conn.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            var firstByteMs = -1L
            var last = SystemClock.elapsedRealtime()
            var maxGap = 0L
            var stallsOver1s = 0
            val end = t0 + 12_000
            while (SystemClock.elapsedRealtime() < end) {
                val n = input.read(buf)
                if (n < 0) break
                val now = SystemClock.elapsedRealtime()
                if (firstByteMs < 0) {
                    firstByteMs = now - t0
                } else {
                    val gap = now - last
                    if (gap > maxGap) maxGap = gap
                    if (gap > 1000) stallsOver1s++
                }
                last = now
                total += n
            }
            val secs = max(1L, SystemClock.elapsedRealtime() - t0 - max(0L, firstByteMs)) / 1000.0
            val mbps = total * 8 / 1_000_000.0 / secs
            facts["Stream"] = "start ${firstByteMs}ms, ${fmt(mbps)}Mbps avg, max pause ${maxGap}ms, stalls $stallsOver1s"

            when {
                total == 0L -> {
                    streamStalled = true
                    results += CheckResult("Live channel test", Level.BAD, "The channel connected but sent no picture data.",
                        "Send this report to support.")
                }
                stallsOver1s >= 2 || maxGap > 2500 || mbps < 1.5 -> {
                    streamStalled = true
                    results += CheckResult("Live channel test", Level.BAD,
                        "The channel kept pausing (longest pause ${fmt(maxGap / 1000.0)} s). That's what buffering looks like.",
                        null)
                }
                stallsOver1s == 1 || firstByteMs > 4000 -> {
                    results += CheckResult("Live channel test", Level.WARN,
                        "Mostly smooth, with one pause. Channel took ${fmt(firstByteMs / 1000.0)} s to start.", null)
                    streamOk = true
                }
                else -> {
                    streamOk = true
                    results += CheckResult("Live channel test", Level.GOOD,
                        "Smooth — started in ${fmt(firstByteMs / 1000.0)} s and played with no pauses (${fmt(mbps)} Mbps).")
                }
            }
        } catch (e: Exception) {
            streamStalled = true
            results += CheckResult("Live channel test", Level.BAD, "The test channel dropped out (${e.javaClass.simpleName}).", null)
            facts["Stream"] = "error ${e.javaClass.simpleName}"
        } finally {
            try { conn?.disconnect() } catch (ignored: Exception) { }   // frees the connection straight away
        }
    }

    private fun findTestStream(): Int {
        val (c1, cats) = httpGet("${base()}/player_api.php?username=${enc(username)}&password=${enc(password)}&action=get_live_categories", 10000)
        if (c1 != 200) return 0
        val arr = org.json.JSONArray(cats)
        // Prefer a news or entertainment category: these are usually 24/7 and reliable.
        var catId: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.optString("category_name").lowercase(Locale.UK)
            if (catId == null && ("news" in name || "entertain" in name)) catId = o.optString("category_id")
        }
        if (catId == null && arr.length() > 0) catId = arr.getJSONObject(0).optString("category_id")
        if (catId == null) return 0
        val (c2, streams) = httpGet("${base()}/player_api.php?username=${enc(username)}&password=${enc(password)}&action=get_live_streams&category_id=${enc(catId)}", 10000)
        if (c2 != 200) return 0
        val sa = org.json.JSONArray(streams)
        return if (sa.length() > 0) sa.getJSONObject(0).optInt("stream_id", 0) else 0
    }

    // -------------------------------------------------------- internet speed

    private fun checkInternetSpeed() {
        var conn: HttpURLConnection? = null
        try {
            conn = open("https://speed.cloudflare.com/__down?bytes=40000000", 8000, 8000)
            val input = conn.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - t0 < 8000) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
            }
            val secs = max(1L, SystemClock.elapsedRealtime() - t0) / 1000.0
            internetMbps = total * 8 / 1_000_000.0 / secs
        } catch (ignored: Exception) {
            results += CheckResult("Internet speed", Level.INFO, "Couldn't run the speed test.")
            return
        } finally {
            try { conn?.disconnect() } catch (ignored: Exception) { }
        }
        facts["Internet"] = "${fmt(internetMbps)}Mbps"

        val m = internetMbps
        val (level, summary) = when {
            m >= 25 -> Level.GOOD to "${fmt(m)} Mbps — plenty, even for 4K."
            m >= 12 -> Level.GOOD to "${fmt(m)} Mbps — fine for HD. 4K may buffer at busy times."
            m >= 6 -> Level.WARN to "${fmt(m)} Mbps — OK for SD/HD on one TV, but tight."
            else -> Level.BAD to "${fmt(m)} Mbps — too slow for smooth streaming."
        }
        val advice = when (level) {
            Level.BAD, Level.WARN -> if (weakWifi) "Your weak Wi-Fi is probably the reason — fix that first."
                else "Pause other downloads and streams in the house, or ask your broadband provider about the speed you're paying for."
            else -> null
        }
        results += CheckResult("Internet speed", level, summary, advice,
            if (weakWifi && level != Level.GOOD) listOf(Fix.WIFI_SETTINGS) else emptyList())
    }

    // ----------------------------------------------------------------- clock

    private fun checkClock() {
        if (serverTimeSec <= 0) return
        val diff = abs(System.currentTimeMillis() / 1000 - serverTimeSec)
        if (diff > 300) {
            results += CheckResult(
                "Date & time", Level.WARN,
                "This device's clock is ${diff / 60} minutes out.",
                "A wrong clock breaks the TV guide and catch-up. Turn on automatic date & time.",
                listOf(Fix.DATE_SETTINGS)
            )
            facts["Clock"] = "off by ${diff}s"
        } else {
            facts["Clock"] = "OK"
        }
    }

    // ---------------------------------------------------------------- device

    private fun checkDevice() {
        facts["Device"] = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"

        // Storage
        val st = StatFs(Environment.getDataDirectory().path)
        val freeMb = st.availableBlocksLong * st.blockSizeLong / (1024 * 1024)
        val freeText = if (freeMb >= 1024) "${fmt(freeMb / 1024.0)} GB" else "$freeMb MB"
        facts["Storage"] = "$freeText free"
        results += when {
            freeMb < 500 -> CheckResult("Storage", Level.BAD, "Only $freeText of storage left.",
                "A nearly-full device buffers and freezes. Uninstall apps you don't use and clear app caches.",
                listOf(Fix.STORAGE_SETTINGS, Fix.APP_LIST, Fix.REBORN_APP))
            freeMb < 1500 -> CheckResult("Storage", Level.WARN, "$freeText of storage left — getting low.",
                "Clearing out unused apps will help keep things smooth.", listOf(Fix.APP_LIST, Fix.REBORN_APP))
            else -> CheckResult("Storage", Level.GOOD, "$freeText free.")
        }

        // Memory
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val availMb = mi.availMem / (1024 * 1024)
        val totalMb = mi.totalMem / (1024 * 1024)
        facts["RAM"] = "${availMb}MB free of ${totalMb}MB"
        if (mi.lowMemory || availMb < 300) {
            // Memory is tight: free some up straight away, then report what changed
            progress("Freeing up memory", 96)
            val b = Booster.boost(ctx)
            facts["RAM"] = "${b.beforeMb}MB -> ${b.afterMb}MB free of ${totalMb}MB (boosted, ${b.appsClosed} apps)"
            val did = "Memory was nearly full (${b.beforeMb} MB free), so we closed background apps" +
                (if (b.freedMb > 0) " and freed ${b.freedMb} MB. Now ${b.afterMb} MB free." else ".")
            results += if (b.afterMb >= 300) {
                CheckResult("Memory", Level.GOOD, did,
                    "Fixed for now. If it keeps filling up, uninstall apps you don't use.")
            } else {
                CheckResult("Memory", Level.WARN, did,
                    "It's still low. Restart the device (unplug it for 30 seconds) and uninstall apps you don't use.",
                    listOf(Fix.BOOST, Fix.APP_LIST))
            }
        } else {
            results += CheckResult("Memory", Level.GOOD, "$availMb MB of memory free.")
        }

        // Uptime
        val days = SystemClock.elapsedRealtime() / 86_400_000L
        facts["Uptime"] = "${days}d"
        if (days >= 7) {
            results += CheckResult("Last restart", Level.WARN, "This device hasn't been restarted for $days days.",
                "Fire TV and Android boxes slow down over time. Unplug it from the power for 30 seconds, then plug it back in.")
        }
    }

    // ---------------------------------------------------------------- report

    private fun buildReport(): Report {
        val bad = results.count { it.level == Level.BAD }
        val warn = results.count { it.level == Level.WARN }

        // The combined conclusion — this is what makes it a "doctor" rather than a list of numbers.
        val diagnosis: CheckResult? = when {
            ourEnd -> null
            streamStalled && internetMbps >= 15 && !weakWifi && !onVpn -> CheckResult(
                "Diagnosis", Level.BAD,
                "Your internet is fast, but ${Config.BRAND} channels still pause.",
                "That points to your broadband provider slowing down streaming traffic, or a problem on the route to our server. " +
                    "Try a VPN with a UK server and run the check again — if it's smooth then, it's your provider. Otherwise, send this report to support."
            )
            streamStalled && onVpn && internetMbps in 0.0..15.0 -> CheckResult(
                "Diagnosis", Level.BAD, "Your VPN looks like the bottleneck.",
                "Switch to a different (UK) VPN server, or turn the VPN off, and run the check again."
            )
            streamStalled && weakWifi -> CheckResult(
                "Diagnosis", Level.BAD, "Weak Wi-Fi is the most likely cause of your buffering.",
                "Move the router closer, switch to 5 GHz, or use a network cable.", listOf(Fix.WIFI_SETTINGS)
            )
            else -> null
        }
        val all = buildList {
            if (diagnosis != null) add(diagnosis)
            // Problems first, then warnings, then the good stuff
            addAll(results.sortedBy { when (it.level) { Level.BAD -> 0; Level.WARN -> 1; Level.GOOD -> 2; Level.INFO -> 3 } })
        }

        val verdict: Level
        val headline: String
        val sub: String
        when {
            ourEnd -> { verdict = Level.BAD; headline = "It's not you — it's us"; sub = statusMessage ?: "" }
            !online -> { verdict = Level.BAD; headline = "You're offline"; sub = "This device isn't connected to the internet." }
            bad > 0 -> { verdict = Level.BAD; headline = "Found ${if (bad == 1) "a problem" else "$bad problems"}"; sub = "The fixes are listed below, most important first." }
            warn > 0 -> { verdict = Level.WARN; headline = "Mostly good"; sub = "A few things could make it even smoother." }
            else -> { verdict = Level.GOOD; headline = "Everything looks great"; sub = "Your setup is in great shape for streaming." }
        }

        val code = randomCode()
        val now = System.currentTimeMillis()
        val time = SimpleDateFormat("d MMM yyyy HH:mm", Locale.UK).format(Date(now))
        val text = buildString {
            appendLine("${Config.BRAND.uppercase(Locale.UK)} DOCTOR REPORT #$code")
            appendLine("$time | user: $username")
            for ((k, v) in facts) appendLine("$k: $v")
            val problems = all.filter { it.level == Level.BAD || it.level == Level.WARN }
            if (problems.isNotEmpty()) {
                appendLine("Issues:")
                problems.forEach { appendLine("- ${it.title}: ${it.summary}") }
            } else appendLine("Issues: none")
        }.trim()

        val dateShort = SimpleDateFormat("d MMM HH:mm", Locale.UK).format(Date(now))
        val history = "$dateShort|${verdict.name}|$headline|" +
            (if (internetMbps >= 0) "${fmt(internetMbps)} Mbps" else "–") + "|" +
            (if (serverPingMs >= 0) "$serverPingMs ms" else "–")

        // Anonymous summary for the patterns dashboard: no login details, no IP address
        val net = facts["Net"] ?: ""
        val upload = JSONObject().apply {
            put("verdict", verdict.name)
            put("ourEnd", ourEnd)
            put("issues", org.json.JSONArray(all.filter { it.level == Level.BAD || it.level == Level.WARN }.map { it.title }.distinct()))
            put("isp", isp)
            put("net", when { net == "OFFLINE" -> "Offline"; net.startsWith("Wi-Fi") -> "Wi-Fi"; net.startsWith("Ethernet") -> "Ethernet"; else -> net.take(20) })
            put("band", wifiBand)
            put("vpn", onVpn)
            if (internetMbps >= 0) put("mbps", internetMbps)
            if (serverPingMs >= 0) put("ping", serverPingMs)
            put("stream", when { streamStalled -> "stall"; streamOk -> "ok"; else -> "" })
            val dns = facts["DNS"] ?: ""
            put("dns", when { dns.startsWith("BLOCKED") -> "blocked"; dns.startsWith("FAILED") -> "failed"; dns.startsWith("OK") -> "ok"; else -> "" })
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("appVersion", BuildConfig.VERSION_NAME)
        }.toString()

        return Report(code, now, verdict, headline, sub, ourEnd, all, text, history, upload)
    }

    // ---------------------------------------------------------------- helpers

    private fun base() = Config.REBORN_SERVER.trimEnd('/')
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun fmt(d: Double) = if (d >= 10) d.roundToInt().toString() else String.format(Locale.UK, "%.1f", d)
    private fun isIpLiteral(h: String) = h.matches(Regex("^[0-9.]+$")) || h.contains(':')

    private fun randomCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..6).map { chars.random() }.joinToString("")
    }

    /**
     * Opens a connection and follows redirects ourselves. Android's built-in redirect handling
     * won't hop between http and https (or some load-balancer setups), which IPTV servers do all the time.
     * Returns a connection that has already received its response.
     */
    private fun open(url: String, connectTimeout: Int, readTimeout: Int, headers: Map<String, String> = emptyMap()): HttpURLConnection {
        var current = URL(url)
        var hops = 0
        while (true) {
            val c = current.openConnection() as HttpURLConnection
            c.connectTimeout = connectTimeout
            c.readTimeout = readTimeout
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", Config.USER_AGENT)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            val location = c.getHeaderField("Location")
            if (code in listOf(301, 302, 303, 307, 308) && !location.isNullOrBlank() && hops < 8) {
                try { c.disconnect() } catch (ignored: Exception) { }
                current = URL(current, location)   // handles relative and absolute addresses
                hops++
                continue
            }
            return c
        }
    }

    /** Returns (http code, body). Code -1 = couldn't connect. */
    private fun httpGet(url: String, timeout: Int, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val (c, b, _) = httpGetWithDate(url, timeout, headers)
        return c to b
    }

    private fun httpGetWithDate(url: String, timeout: Int, headers: Map<String, String> = emptyMap()): Triple<Int, String, Long> {
        var c: HttpURLConnection? = null
        return try {
            c = open(url, timeout, timeout, headers)
            val code = c.responseCode
            val date = c.getHeaderFieldDate("Date", 0L)
            val stream = if (code in 200..399) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            Triple(code, body, date)
        } catch (e: Exception) {
            Triple(-1, "", 0L)
        } finally {
            try { c?.disconnect() } catch (ignored: Exception) { }
        }
    }
}
