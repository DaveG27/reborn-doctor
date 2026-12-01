package com.reborn.doctor

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URLEncoder

class MainActivity : Activity() {

    private enum class Screen { LOGIN, HOME, RUNNING, RESULTS, HISTORY, UPDATING, SETTINGS }

    private val prefs by lazy { getSharedPreferences("doctor", Context.MODE_PRIVATE) }
    private var screen = Screen.HOME
    private var running = false
    private var lastReport: Report? = null
    private var availableUpdate: Updater.Update? = null
    private var updateChecked = false
    private var pendingApk: java.io.File? = null

    // Colours
    private val cBg = Color.parseColor("#0B0F1A")
    private val cCard = Color.parseColor("#151B2B")
    private val cCardFocus = Color.parseColor("#1F2940")
    private val cText = Color.parseColor("#F3F4F6")
    private val cMuted = Color.parseColor("#9CA3AF")
    private val cGood = Color.parseColor("#22C55E")
    private val cWarn = Color.parseColor("#F59E0B")
    private val cBad = Color.parseColor("#EF4444")
    private val cInfo = Color.parseColor("#60A5FA")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Automation.schedule(this)
        askForNotifications()
        if (user().isBlank()) showLogin() else showHome()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** A match-day notification opens the app straight into a check-up. */
    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(Automation.EXTRA_AUTO_CHECK, false) == true && user().isNotBlank() && !running) {
            i.removeExtra(Automation.EXTRA_AUTO_CHECK)
            startCheck()
        }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notif", false) &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("asked_notif", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            Screen.RESULTS, Screen.HISTORY, Screen.SETTINGS -> showHome()
            Screen.RUNNING, Screen.UPDATING -> Unit // let it finish
            Screen.LOGIN -> if (user().isNotBlank()) showHome() else super.onBackPressed()
            Screen.HOME -> super.onBackPressed()
        }
    }

    private fun user() = prefs.getString("user", "") ?: ""
    private fun pass() = prefs.getString("pass", "") ?: ""

    // =============================================================== screens

    private fun showLogin() {
        screen = Screen.LOGIN
        val col = page()
        col.addView(brandHeader())
        col.addView(text("Sign in with your ${Config.BRAND} username and password — the same ones you use in the ${Config.BRAND} app.", 18f, cMuted).apply {
            setPadding(0, dp(8), 0, dp(24))
        })
        val u = input("Username", false).apply { setText(user()) }
        val p = input("Password", true).apply { setText(pass()) }
        col.addView(u)
        col.addView(p)
        val go = button("Save and continue", primary = true) {
            val un = u.text.toString().trim()
            val pw = p.text.toString().trim()
            if (un.isEmpty() || pw.isEmpty()) {
                toast("Please enter both your username and password")
            } else {
                prefs.edit().putString("user", un).putString("pass", pw).apply()
                Thread { try { Automation.fetchAccount(applicationContext, un, pw) } catch (ignored: Exception) { } }.start()
                showHome()
            }
        }
        p.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { go.performClick(); true } else false
        }
        col.addView(go)
        u.requestFocus()
    }

    private fun showHome() {
        screen = Screen.HOME
        val col = page()
        col.addView(brandHeader())
        availableUpdate?.let { col.addView(updateBanner(it), lp(top = 16)) }
        serviceStatus?.let { col.addView(statusBanner(it.first, it.second), lp(top = 16)) }
        expiryBanner()?.let { col.addView(it, lp(top = 16)) }
        overnightCard()?.let { col.addView(it, lp(top = 16)) }
        col.addView(text("Buffering? Channels not loading? Run a check-up and we'll find out why — and tell you how to fix it.", 20f, cMuted).apply {
            setPadding(0, dp(8), 0, dp(28))
        })
        val run = button("▶  Run check-up", primary = true, big = true) { startCheck() }
        col.addView(run)
        col.addView(text("Takes about 40 seconds. Close the ${Config.BRAND} app on this device first for the most accurate result.", 15f, cMuted).apply {
            setPadding(0, dp(10), 0, dp(24))
        })

        val hist = history()
        if (hist.isNotEmpty()) {
            val p = hist.first().split("|")
            if (p.size >= 3) {
                col.addView(text("Last check: ${p[0]} — ${p[2]}", 16f, levelColour(p[1])).apply { setPadding(0, 0, 0, dp(12)) })
            }
        }

        col.addView(button("⚡  Boost: free up memory") { runBoost() }, lp(bottom = 12))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Past results") { showHistory() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        row.addView(button("Change login") { showLogin() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        row.addView(button("Settings") { showSettings() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        col.addView(row)
        col.addView(text("Signed in as ${user()}  ·  version ${BuildConfig.VERSION_NAME}", 14f, cMuted).apply { setPadding(0, dp(20), 0, dp(10)) })
        col.addView(button("Check for updates", small = true) { checkForUpdate(manual = true) }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        run.requestFocus()
        if (!updateChecked) checkForUpdate(manual = false)
        if (!statusChecked) checkServiceStatus()
    }

    // ======================================================== home banners

    private var serviceStatus: Pair<String, String>? = null
    private var statusChecked = false

    /** Shows the live "known problem" notice on the home screen as soon as the app opens. */
    private fun checkServiceStatus() {
        statusChecked = true
        if (Config.STATUS_URL.isBlank()) return
        Thread {
            val (code, body) = Net.get(Config.STATUS_URL + "?t=" + System.currentTimeMillis() / 60000, 6000)
            val st = try {
                val j = org.json.JSONObject(body)
                val level = j.optString("level", "ok")
                if (code == 200 && level != "ok") level to j.optString("message", "") else null
            } catch (e: Exception) { null }
            runOnUiThread {
                if (isFinishing || st == null) return@runOnUiThread
                serviceStatus = st
                if (screen == Screen.HOME) showHome()
            }
        }.start()
    }

    private fun statusBanner(level: String, msg: String): View {
        val c = if (level == "outage") cBad else cWarn
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = rounded(blend(c, cBg, 0.18f), dp(14)).apply { setStroke(dp(2), c) }
        }
        box.addView(text(if (level == "outage") "It's not you — we're fixing a problem" else "Heads up", 19f, c, bold = true))
        box.addView(text(msg, 16f, cText).apply { setPadding(0, dp(4), 0, 0) })
        return box
    }

    private fun expiryBanner(): View? {
        val left = Automation.daysLeft(this) ?: return null
        if (left > 5) return null
        val exp = prefs.getLong("exp_date", 0L)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = rounded(blend(cWarn, cBg, 0.18f), dp(14)).apply { setStroke(dp(2), cWarn) }
        }
        box.addView(text(when {
            left < 0 -> "Your subscription has ended"
            left == 0 -> "Your subscription ends today"
            left == 1 -> "Your subscription ends tomorrow"
            else -> "Your subscription ends in $left days"
        }, 19f, cWarn, bold = true))
        box.addView(text(if (left < 0) "Renew to get your channels back." else "Renew before ${Automation.fmtDate(exp)} to keep watching without a break.",
            16f, cText).apply { setPadding(0, dp(4), 0, 0) })
        if (Config.RENEW_URL.isNotBlank()) {
            box.addView(button("Renew now", primary = true) {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Config.RENEW_URL))) }
                catch (e: Exception) { toast("Visit ${Config.RENEW_URL} on your phone to renew") }
            }, lp(top = 12))
        }
        return box
    }

    /** Results of the overnight check, shown for a day and a half afterwards. */
    private fun overnightCard(): View? {
        val time = prefs.getLong("maint_time", 0L)
        if (System.currentTimeMillis() - time > 36 * 3600_000L) return null
        val lines = (prefs.getString("maint_findings", "") ?: "").split("\n").filter { it.count { ch -> ch == '|' } >= 2 }
        if (lines.isEmpty()) return null
        val card = card().apply { isFocusable = false }
        val at = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.UK).format(java.util.Date(time))
        card.addView(text("Overnight check ($at)", 19f, cText, bold = true))
        for (l in lines) {
            val (lvl, msg, fix) = l.split("|", limit = 3)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
            row.addView(dot(levelColour(lvl)))
            row.addView(text(msg, 16f, cText).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(row)
            val f = try { Fix.valueOf(fix) } catch (e: Exception) { null }
            if (f != null) card.addView(button(f.label, small = true) { doFix(f) }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(26); topMargin = dp(6) })
        }
        return card
    }

    // ============================================================= settings

    private fun showSettings() {
        screen = Screen.SETTINGS
        val col = page()
        col.addView(text("Settings", 28f, cText, bold = true).apply { setPadding(0, 0, 0, dp(16)) })
        val items = listOf(
            Triple(Automation.OPT_EXPIRY, "Renewal reminders", "A reminder 5, 3 and 1 days before your subscription ends."),
            Triple(Automation.OPT_OVERNIGHT, "Overnight check-up", "A quick check and memory boost while you're asleep. Anything that needs fixing shows here in the morning."),
            Triple(Automation.OPT_MATCHES, "Match-day reminders", "Before big live games, a reminder to run a quick check so it's smooth at kick-off."),
            Triple(Automation.OPT_SHARE, "Help improve ${Config.BRAND}", "Share check-up results anonymously (no login details), so we can spot problems with broadband providers or areas.")
        )
        var first: View? = null
        for ((key, title, desc) in items) {
            val card = card().apply { isFocusable = false }
            card.addView(text(title, 19f, cText, bold = true))
            card.addView(text(desc, 15f, cMuted).apply { setPadding(0, dp(4), 0, dp(10)) })
            val on = Automation.enabled(this, key)
            val b = button(if (on) "On" else "Off", primary = on, small = true) {
                prefs.edit().putBoolean(key, !Automation.enabled(this, key)).apply()
                showSettings()
            }
            card.addView(b, LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(card, lp(bottom = 12))
            if (first == null) first = b
        }
        val back = button("Back") { showHome() }
        col.addView(back, lp(top = 8))
        first?.requestFocus()
    }

    // ================================================================= boost

    private fun runBoost() {
        if (running) return
        running = true
        val back = screen
        screen = Screen.RUNNING
        val col = page()
        col.addView(brandHeader())
        col.addView(text("Freeing up memory…", 26f, cText, bold = true).apply { setPadding(0, dp(24), 0, dp(16)) })
        col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(cGood)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)))
        col.addView(text("Closing apps left running in the background.", 17f, cMuted).apply { setPadding(0, dp(14), 0, 0) })
        Thread {
            val r = try { Booster.boost(applicationContext) } catch (e: Exception) { null }
            runOnUiThread {
                running = false
                if (isFinishing) return@runOnUiThread
                if (r == null) { toast("Couldn't free up memory this time."); showHome(); return@runOnUiThread }
                showBoostResult(r, back)
            }
        }.start()
    }

    private fun showBoostResult(r: Booster.Result, back: Screen) {
        screen = Screen.HISTORY   // Back returns home
        val col = page()
        col.addView(brandHeader())
        val good = r.afterMb >= 300
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            val c = if (good) cGood else cWarn
            background = rounded(blend(c, cBg, 0.18f), dp(16)).apply { setStroke(dp(2), c) }
        }
        banner.addView(text(if (r.freedMb > 0) "Freed ${r.freedMb} MB" else "Background apps closed", 30f, if (good) cGood else cWarn, bold = true))
        banner.addView(text("Memory free: ${r.beforeMb} MB → ${r.afterMb} MB", 19f, cText).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(banner, lp(top = 16, bottom = 16))
        col.addView(text(
            if (good) "Your device has room to breathe again. Open ${Config.BRAND} and enjoy."
            else "Memory is still low. Restart the device (unplug it for 30 seconds), and uninstall apps you don't use.",
            18f, cText).apply { setPadding(0, 0, 0, dp(16)) })
        val done = button("Done", primary = true) { if (back == Screen.RESULTS && lastReport != null) showResults(lastReport!!) else showHome() }
        col.addView(done)
        col.addView(button("Clear ${Config.BRAND}'s cache") { doFix(Fix.REBORN_APP) }, lp(top = 12))
        col.addView(button("Manage apps") { doFix(Fix.APP_LIST) }, lp(top = 12))
        done.requestFocus()
    }

    // =============================================================== updates

    private fun checkForUpdate(manual: Boolean) {
        updateChecked = true
        if (manual) toast("Checking for updates…")
        Thread {
            val u = Updater.check()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (u != null) {
                    availableUpdate = u
                    if (screen == Screen.HOME) showHome()
                } else if (manual) {
                    toast("You've got the latest version (${BuildConfig.VERSION_NAME})")
                }
            }
        }.start()
    }

    private fun updateBanner(u: Updater.Update): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = rounded(blend(cInfo, cBg, 0.18f), dp(14)).apply { setStroke(dp(2), cInfo) }
        }
        box.addView(text("Update available — version ${u.versionName}", 19f, cText, bold = true))
        if (u.notes.isNotBlank()) box.addView(text(u.notes, 16f, cMuted).apply { setPadding(0, dp(4), 0, 0) })
        box.addView(button("Update now", primary = true) { startUpdate(u) }, lp(top = 12))
        return box
    }

    private fun startUpdate(u: Updater.Update) {
        screen = Screen.UPDATING
        val col = page()
        col.addView(brandHeader())
        col.addView(text("Downloading version ${u.versionName}…", 24f, cText, bold = true).apply { setPadding(0, dp(24), 0, dp(16)) })
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(cInfo)
        }
        col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)))
        val pctText = text("", 16f, cMuted).apply { setPadding(0, dp(10), 0, 0) }
        col.addView(pctText)
        Thread {
            val file = try {
                Updater.download(applicationContext, u) { pct ->
                    runOnUiThread {
                        if (pct >= 0) { bar.isIndeterminate = false; bar.progress = pct; pctText.text = "$pct%" }
                        else bar.isIndeterminate = true
                    }
                }
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (file == null) {
                    toast("The download didn't finish. Check your connection and try again.")
                    showHome()
                } else {
                    pendingApk = file
                    installApk(file)
                }
            }
        }.start()
    }

    private fun installApk(file: java.io.File) {
        // Android 8+ asks the user to allow this app to install updates, once
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            showAllowInstalls()
            return
        }
        try {
            val uri = if (Build.VERSION.SDK_INT >= 24)
                androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
            else Uri.fromFile(file)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
            pendingApk = null
            showHome()
        } catch (e: Exception) {
            toast("Couldn't open the installer. Download the update with Downloader instead.")
            showHome()
        }
    }

    private fun showAllowInstalls() {
        screen = Screen.UPDATING
        val col = page()
        col.addView(brandHeader())
        col.addView(text("One-time permission needed", 24f, cText, bold = true).apply { setPadding(0, dp(24), 0, dp(12)) })
        col.addView(text("To install updates, allow ${Config.BRAND} Doctor to install apps. Turn it on, then press Back to come here and the update will install.", 18f, cText).apply { setPadding(0, 0, 0, dp(10)) })
        col.addView(text("On Fire TV: Settings → My Fire TV → Developer options → Install unknown apps → ${Config.BRAND} Doctor → On.", 16f, cMuted).apply { setPadding(0, 0, 0, dp(20)) })
        val allow = button("Open the setting", primary = true) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (ignored: Exception) { toast("Open Settings on your device") }
            }
        }
        col.addView(allow)
        col.addView(button("Cancel") { pendingApk = null; showHome() }, lp(top = 12))
        allow.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        // Back from the "install unknown apps" setting: carry on with the update
        val apk = pendingApk
        if (apk != null && screen == Screen.UPDATING && apk.exists()) {
            if (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()) installApk(apk)
        }
    }

    private fun startCheck() {
        if (running) return
        if (Config.REBORN_SERVER.isBlank()) {
            toast("This copy of ${Config.BRAND} Doctor was built without a server address. Please contact support.")
            return
        }
        running = true
        screen = Screen.RUNNING
        val col = page()
        col.addView(brandHeader())
        col.addView(text("Running your check-up…", 26f, cText, bold = true).apply { setPadding(0, dp(24), 0, dp(16)) })
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(cGood)
        }
        col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)))
        val step = text("Starting", 18f, cMuted).apply { setPadding(0, dp(14), 0, 0) }
        col.addView(step)
        col.addView(text("Please don't press anything — this can take up to a minute.", 15f, cMuted).apply { setPadding(0, dp(30), 0, 0) })

        val u = user()
        val p = pass()
        Thread {
            val report = try {
                Diagnostics(applicationContext, u, p) { label, pct ->
                    runOnUiThread { step.text = label; bar.progress = pct }
                }.run()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                running = false
                if (isFinishing) return@runOnUiThread
                if (report == null) {
                    toast("Something went wrong running the check. Please try again.")
                    showHome()
                } else {
                    saveHistory(report.historyLine)
                    prefs.edit().putLong("last_check_time", System.currentTimeMillis()).apply()
                    Automation.sendReport(applicationContext, report.upload)
                    lastReport = report
                    showResults(report)
                }
            }
        }.start()
    }

    private fun showResults(r: Report) {
        screen = Screen.RESULTS
        val col = page()

        // Verdict banner
        val vc = colourOf(r.verdict)
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            background = rounded(blend(vc, cBg, 0.18f), dp(16)).apply { setStroke(dp(2), vc) }
        }
        banner.addView(text(r.headline, 30f, vc, bold = true))
        if (r.subline.isNotBlank()) banner.addView(text(r.subline, 18f, cText).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(banner, lp(bottom = 16))

        // Action buttons
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val again = button("Run again", primary = true) { startCheck() }
        actions.addView(again, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        actions.addView(button("Share report") { shareReport(r) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        actions.addView(button("Home") { showHome() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        col.addView(actions, lp(bottom = 20))

        // Results
        for (res in r.results) col.addView(resultCard(res), lp(bottom = 12))

        // Support panel
        col.addView(supportPanel(r), lp(top = 12, bottom = 24))
        again.requestFocus()
    }

    private fun showHistory() {
        screen = Screen.HISTORY
        val col = page()
        col.addView(text("Past results", 28f, cText, bold = true).apply { setPadding(0, 0, 0, dp(16)) })
        val hist = history()
        if (hist.isEmpty()) col.addView(text("No check-ups yet.", 18f, cMuted))
        var first: View? = null
        for (line in hist) {
            val p = line.split("|")
            if (p.size < 5) continue
            val card = card()
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(dot(levelColour(p[1])))
            val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
            t.addView(text(p[2], 19f, cText, bold = true))
            t.addView(text("${p[0]}  ·  internet ${p[3]}  ·  server ${p[4]}", 15f, cMuted))
            row.addView(t)
            card.addView(row)
            col.addView(card, lp(bottom = 10))
            if (first == null) first = card
        }
        val back = button("Back") { showHome() }
        col.addView(back, lp(top = 12))
        (first ?: back).requestFocus()
    }

    // ============================================================ components

    private fun resultCard(res: CheckResult): View {
        val card = card()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(dot(colourOf(res.level)))
        head.addView(text(res.title, 19f, cText, bold = true).apply { setPadding(dp(12), 0, 0, 0) })
        card.addView(head)
        card.addView(text(res.summary, 17f, cText).apply { setPadding(dp(26), dp(6), 0, 0) })
        res.advice?.let { card.addView(text(it, 16f, cMuted).apply { setPadding(dp(26), dp(6), 0, 0) }) }
        if (res.fixes.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(26), dp(10), 0, 0) }
            for (f in res.fixes) {
                row.addView(button(f.label, small = true) { doFix(f) }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
            }
            card.addView(row)
            // The card itself doesn't need focus when it has buttons
            card.isFocusable = false
        }
        return card
    }

    private fun supportPanel(r: Report): View {
        val panel = card()
        panel.addView(text("Still having problems?", 21f, cText, bold = true))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        val qrText = if (Config.SUPPORT_WHATSAPP.isNotBlank())
            "https://wa.me/${Config.SUPPORT_WHATSAPP}?text=${URLEncoder.encode(r.supportText, "UTF-8")}"
        else r.supportText
        val qr = makeQr(qrText, dp(190))
        if (qr != null) {
            row.addView(ImageView(this).apply {
                setImageBitmap(qr)
                setBackgroundColor(Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }, LinearLayout.LayoutParams(dp(206), dp(206)))
        }
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, 0, 0) }
        t.addView(text(
            if (Config.SUPPORT_WHATSAPP.isNotBlank()) "Scan this with your phone camera — it opens WhatsApp with your full report ready to send to ${Config.BRAND} support."
            else "Scan this with your phone camera to copy your full report, then send it to ${Config.BRAND} support.",
            17f, cText))
        t.addView(text("Or just quote this code:", 16f, cMuted).apply { setPadding(0, dp(12), 0, 0) })
        t.addView(text(r.code, 34f, cGood, bold = true).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); letterSpacing = 0.15f })
        row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(row)
        panel.addView(text("Report details", 16f, cMuted, bold = true).apply { setPadding(0, dp(16), 0, dp(4)) })
        panel.addView(text(r.supportText, 13f, cMuted).apply { typeface = Typeface.MONOSPACE })
        return panel
    }

    private fun brandHeader(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_launcher_fg) }, LinearLayout.LayoutParams(dp(64), dp(64)))
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        t.addView(text("${Config.BRAND} Doctor", 32f, cText, bold = true))
        t.addView(text("Your free streaming check-up", 15f, cGood))
        row.addView(t)
        return row
    }

    // =============================================================== actions

    private fun doFix(f: Fix) {
        val intent = when (f) {
            Fix.WIFI_SETTINGS -> Intent(Settings.ACTION_WIFI_SETTINGS)
            Fix.NETWORK_SETTINGS -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
            Fix.STORAGE_SETTINGS -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            Fix.APP_LIST -> Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
            Fix.REBORN_APP -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${Config.REBORN_APP_PACKAGE}"))
            Fix.DATE_SETTINGS -> Intent(Settings.ACTION_DATE_SETTINGS)
            Fix.RELOGIN -> { showLogin(); return }
            Fix.BOOST -> { runBoost(); return }
        }
        if (f == Fix.REBORN_APP) toast("Choose \"Clear cache\" (not \"Clear data\" — that would log you out)")
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // Fire TV hides some settings pages — fall back to the main settings screen
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (ignored: Exception) { toast("Open Settings on your device") }
        } catch (e: SecurityException) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (ignored: Exception) { toast("Open Settings on your device") }
        }
    }

    private fun shareReport(r: Report) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "${Config.BRAND} Doctor report #${r.code}")
            putExtra(Intent.EXTRA_TEXT, r.supportText)
        }
        try {
            startActivity(Intent.createChooser(i, "Send report"))
        } catch (e: Exception) {
            toast("Sharing isn't available on this device — scan the QR code with your phone instead")
        }
    }

    // ================================================================ history

    private fun history(): List<String> =
        (prefs.getString("history", "") ?: "").split("\n").filter { it.isNotBlank() }

    private fun saveHistory(line: String) {
        val list = (listOf(line) + history()).take(15)
        prefs.edit().putString("history", list.joinToString("\n")).apply()
    }

    // ================================================================ helpers

    private fun page(): LinearLayout {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
            isSmoothScrollingEnabled = true
        }
        val frame = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        // Keep things readable on big TVs: limit the column width and centre it
        val maxW = dp(900)
        val screenW = resources.displayMetrics.widthPixels
        frame.addView(col, FrameLayout.LayoutParams(
            if (screenW > maxW) maxW else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(frame)
        setContentView(scroll)
        return col
    }

    private fun text(s: String, size: Float, colour: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(colour)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

    private fun button(label: String, primary: Boolean = false, big: Boolean = false, small: Boolean = false, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = when { big -> 24f; small -> 15f; else -> 18f }
        b.setTypeface(b.typeface, Typeface.BOLD)
        val base = if (primary) cGood else cCard
        val focus = if (primary) Color.parseColor("#4ADE80") else Color.parseColor("#334155")
        b.setTextColor(if (primary) Color.parseColor("#04140A") else cText)
        b.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(focus, dp(12)).apply { setStroke(dp(3), Color.WHITE) })
            addState(intArrayOf(android.R.attr.state_pressed), rounded(focus, dp(12)))
            addState(intArrayOf(), rounded(base, dp(12)))
        }
        val v = if (big) 22 else if (small) 8 else 14
        b.setPadding(dp(20), dp(v), dp(20), dp(v))
        b.isFocusable = true
        b.stateListAnimator = null
        b.setOnFocusChangeListener { view, has -> view.animate().scaleX(if (has) 1.03f else 1f).scaleY(if (has) 1.03f else 1f).setDuration(120).start() }
        b.setOnClickListener { onClick() }
        b.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return b
    }

    private fun input(hint: String, password: Boolean) = EditText(this).apply {
        this.hint = hint
        textSize = 20f
        setTextColor(cText)
        setHintTextColor(cMuted)
        isSingleLine = true
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = if (password) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(cCardFocus, dp(12)).apply { setStroke(dp(3), cGood) })
            addState(intArrayOf(), rounded(cCard, dp(12)))
        }
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14) }
    }

    /** A focusable card so the remote's D-pad can scroll through results. */
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        isFocusable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(cCardFocus, dp(14)).apply { setStroke(dp(2), cMuted) })
            addState(intArrayOf(), rounded(cCard, dp(14)))
        }
    }

    private fun dot(colour: Int) = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour) }
        layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
    }

    private fun rounded(colour: Int, radius: Int) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = radius.toFloat()
    }

    private fun lp(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    private fun colourOf(l: Level) = when (l) {
        Level.GOOD -> cGood
        Level.WARN -> cWarn
        Level.BAD -> cBad
        Level.INFO -> cInfo
    }

    private fun levelColour(name: String) = try { colourOf(Level.valueOf(name)) } catch (e: Exception) { cMuted }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x * t + y * (1 - t)).toInt()
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    private fun makeQr(content: String, size: Int): Bitmap? = try {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val px = IntArray(m.width * m.height)
        for (y in 0 until m.height) for (x in 0 until m.width) px[y * m.width + x] = if (m.get(x, y)) Color.BLACK else Color.WHITE
        Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.RGB_565)
    } catch (e: Exception) {
        null
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
