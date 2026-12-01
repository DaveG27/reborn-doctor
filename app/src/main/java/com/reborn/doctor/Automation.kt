package com.reborn.doctor

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

/**
 * Everything that happens without the customer pressing anything:
 *  - subscription expiry reminders
 *  - an overnight check-up + memory boost
 *  - reminders before big live matches
 *  - sending anonymous results to the patterns dashboard
 */
object Automation {

    const val OPT_EXPIRY = "opt_expiry"
    const val OPT_OVERNIGHT = "opt_overnight"
    const val OPT_MATCHES = "opt_matches"
    const val OPT_SHARE = "opt_share"
    const val EXTRA_AUTO_CHECK = "auto_check"

    private const val JOB_ID = 4201
    private const val CHANNEL = "doctor"

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("doctor", Context.MODE_PRIVATE)
    fun enabled(ctx: Context, key: String) = prefs(ctx).getBoolean(key, true)

    fun installId(ctx: Context): String {
        val p = prefs(ctx)
        return p.getString("install_id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("install_id", it).apply() }
    }

    // ------------------------------------------------------------ scheduling

    /** Runs the background work roughly every 6 hours, even after a restart. */
    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (js.allPendingJobs.any { it.id == JOB_ID }) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, DailyJobService::class.java))
            .setPeriodic(6 * 60 * 60 * 1000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        try { js.schedule(info) } catch (ignored: Exception) { }
    }

    /** Called by the job. Safe to run any time; each part decides if it's due. */
    fun runAll(ctx: Context) {
        val p = prefs(ctx)
        val user = p.getString("user", "") ?: ""
        val pass = p.getString("pass", "") ?: ""
        if (user.isBlank() || Config.REBORN_SERVER.isBlank()) return
        val account = try { fetchAccount(ctx, user, pass) } catch (e: Exception) { null }
        try { if (enabled(ctx, OPT_EXPIRY)) checkExpiry(ctx) } catch (ignored: Exception) { }
        try { if (enabled(ctx, OPT_OVERNIGHT)) overnight(ctx, account) } catch (ignored: Exception) { }
        try { if (enabled(ctx, OPT_MATCHES)) scanMatches(ctx, user, pass) } catch (ignored: Exception) { }
    }

    // --------------------------------------------------------------- account

    data class Account(val reachable: Boolean, val authOk: Boolean, val active: Int, val max: Int)

    /** Reads the account and remembers the expiry date for the reminders and the home screen. */
    fun fetchAccount(ctx: Context, user: String, pass: String): Account {
        val (code, body) = Net.get(Net.api(user, pass))
        if (code == -1) return Account(false, false, 0, 0)
        val ui = try { JSONObject(body).optJSONObject("user_info") } catch (e: Exception) { null }
        if (ui == null || ui.optInt("auth", 0) != 1) return Account(true, false, 0, 0)
        val exp = ui.optString("exp_date", "").toLongOrNull() ?: 0L
        prefs(ctx).edit().putLong("exp_date", exp).apply()
        return Account(true, true,
            ui.optString("active_cons", "0").toIntOrNull() ?: 0,
            ui.optString("max_connections", "1").toIntOrNull() ?: 1)
    }

    /** Whole days left on the subscription, or null if unknown / no expiry. */
    fun daysLeft(ctx: Context): Int? {
        val exp = prefs(ctx).getLong("exp_date", 0L)
        if (exp <= 0) return null
        return ceil((exp - System.currentTimeMillis() / 1000.0) / 86400.0).toInt()
    }

    // ---------------------------------------------------------------- expiry

    private fun checkExpiry(ctx: Context) {
        val left = daysLeft(ctx) ?: return
        val exp = prefs(ctx).getLong("exp_date", 0L)
        // Remind at 5, 3, 1 and 0 days left, and once after it has expired
        val step = when {
            left < 0 -> -1
            left == 0 -> 0
            left <= 1 -> 1
            left <= 3 -> 3
            left <= 5 -> 5
            else -> return
        }
        val key = "exp_notified_${exp}_$step"
        if (prefs(ctx).getBoolean(key, false)) return
        val title: String
        val text: String
        when {
            left < 0 -> { title = "Your ${Config.BRAND} subscription has ended"; text = "Renew now to get your channels back." }
            left == 0 -> { title = "Your ${Config.BRAND} subscription ends today"; text = "Renew now so your TV doesn't stop working tonight." }
            left == 1 -> { title = "Your ${Config.BRAND} subscription ends tomorrow"; text = "Renew today to avoid any break in service." }
            else -> { title = "Your ${Config.BRAND} subscription ends in $left days"; text = "Renew before ${fmtDate(exp)} to keep watching without a break." }
        }
        notify(ctx, 10, title, text, autoCheck = false)
        prefs(ctx).edit().putBoolean(key, true).apply()
    }

    fun fmtDate(sec: Long): String = SimpleDateFormat("EEEE d MMMM", Locale.UK).format(Date(sec * 1000))

    // ------------------------------------------------------------- overnight

    /**
     * Once a day, ideally between midnight and 6am: quick health check, free memory if it's low,
     * and keep the results for the home screen. Lines are "LEVEL|message|FIX" (FIX optional).
     */
    private fun overnight(ctx: Context, account: Account?) {
        val p = prefs(ctx)
        val last = p.getLong("maint_time", 0L)
        val now = System.currentTimeMillis()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val due = (now - last > 20 * 3600_000L && hour in 0..6) || now - last > 40 * 3600_000L
        if (!due) return

        val found = mutableListOf<String>()
        when {
            account == null || !account.reachable -> found += "WARN|Couldn't reach the ${Config.BRAND} server during the night check.|"
            !account.authOk -> found += "BAD|Your ${Config.BRAND} login wasn't accepted. Check your username and password.|RELOGIN"
            account.active >= account.max -> found += "WARN|All ${account.max} of your connections were in use by other devices. That can make streams cut out.|"
        }

        val st = StatFs(Environment.getDataDirectory().path)
        val freeMb = st.availableBlocksLong * st.blockSizeLong / (1024 * 1024)
        if (freeMb < 500) found += "BAD|Storage is almost full ($freeMb MB left), which causes freezing and buffering.|APP_LIST"
        else if (freeMb < 1500) found += "WARN|Storage is getting low ($freeMb MB left).|APP_LIST"

        if (Booster.availableMb(ctx) < 400) {
            val b = Booster.boost(ctx)
            found += if (b.afterMb >= 300) "GOOD|Memory was nearly full, so we freed ${b.freedMb} MB.|"
                     else "WARN|Memory is still low after clearing background apps. A restart will help.|"
        }

        val days = SystemClock.elapsedRealtime() / 86_400_000L
        if (days >= 7) found += "WARN|Your device hasn't been restarted for $days days. Unplug it for 30 seconds to refresh it.|"

        p.edit().putLong("maint_time", now).putString("maint_findings", found.joinToString("\n")).apply()

        found.firstOrNull { it.startsWith("BAD|") }?.let {
            notify(ctx, 11, "${Config.BRAND} Doctor found a problem", it.split("|")[1], autoCheck = false)
        }
    }

    // --------------------------------------------------------------- matches

    data class Match(val title: String, val channel: String, val start: Long)

    /** Looks through Reborn's own TV guide for big live games in the next day and sets reminders. */
    private fun scanMatches(ctx: Context, user: String, pass: String) {
        val p = prefs(ctx)
        val now = System.currentTimeMillis() / 1000
        if (now - p.getLong("match_scan", 0L) < 5 * 3600) return
        p.edit().putLong("match_scan", now).apply()

        val (c1, catsBody) = Net.get(Net.api(user, pass, "&action=get_live_categories"))
        if (c1 != 200) return
        val catRx = Regex(Config.SPORT_CATEGORY_REGEX, RegexOption.IGNORE_CASE)
        val cats = JSONArray(catsBody)
        val sportCats = (0 until cats.length()).map { cats.getJSONObject(it) }
            .filter { catRx.containsMatchIn(it.optString("category_name")) }
            .take(4)

        val chanRx = Regex(Config.BIG_CHANNEL_REGEX, RegexOption.IGNORE_CASE)
        val channels = linkedMapOf<String, Int>()   // cleaned name -> stream id (one per channel, skip HD/FHD copies)
        for (cat in sportCats) {
            val (c2, body) = Net.get(Net.api(user, pass, "&action=get_live_streams&category_id=${Net.enc(cat.optString("category_id"))}"), 15000)
            if (c2 != 200) continue
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                val name = s.optString("name")
                if (!chanRx.containsMatchIn(name)) continue
                val clean = name.lowercase(Locale.UK).replace(Regex("\\b(uhd|fhd|hd|sd|4k|uk|gb)\\b|[^a-z0-9 ]"), "").replace(Regex("\\s+"), " ").trim()
                if (clean !in channels) channels[clean] = s.optInt("stream_id")
                if (channels.size >= 12) break
            }
            if (channels.size >= 12) break
        }

        val liveRx = Regex(Config.LIVE_REGEX, RegexOption.IGNORE_CASE)
        val matchRx = Regex(Config.MATCH_REGEX, RegexOption.IGNORE_CASE)
        val found = mutableListOf<Match>()
        for ((name, id) in channels) {
            val (c3, body) = Net.get(Net.api(user, pass, "&action=get_short_epg&stream_id=$id&limit=12"))
            if (c3 != 200) continue
            val list = try { JSONObject(body).optJSONArray("epg_listings") } catch (e: Exception) { null } ?: continue
            for (i in 0 until list.length()) {
                val e = list.getJSONObject(i)
                val start = e.optString("start_timestamp").toLongOrNull() ?: continue
                if (start < now + 40 * 60 || start > now + 26 * 3600) continue
                val title = b64(e.optString("title"))
                val desc = b64(e.optString("description"))
                if (!liveRx.containsMatchIn("$title $desc")) continue
                if (!matchRx.containsMatchIn(" $title ")) continue
                found += Match(title.trim(), name, start)
            }
        }

        // Pick a few distinct games, at least 3 hours apart, that we haven't already set a reminder for
        val scheduled = p.getStringSet("match_sched", emptySet())!!.toMutableSet()
        scheduled.removeAll { (it.substringAfterLast('@').toLongOrNull() ?: 0L) < now - 86400 }
        val chosen = mutableListOf<Match>()
        for (m in found.sortedBy { it.start }.distinctBy { normalise(it.title) }) {
            val key = "${normalise(m.title)}@${m.start}"
            if (key in scheduled) continue
            if (chosen.any { kotlin.math.abs(it.start - m.start) < 3 * 3600 }) continue
            if (scheduled.any { kotlin.math.abs((it.substringAfterLast('@').toLongOrNull() ?: 0L) - m.start) < 3 * 3600 }) continue
            chosen += m
            if (chosen.size >= Config.MAX_MATCH_REMINDERS_PER_DAY) break
        }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (m in chosen) {
            val i = Intent(ctx, MatchReceiver::class.java)
                .putExtra("title", m.title)
                .putExtra("start", m.start)
            val pi = PendingIntent.getBroadcast(ctx, (m.start / 60).toInt(), i, piFlags())
            am.set(AlarmManager.RTC_WAKEUP, (m.start - 30 * 60) * 1000, pi)
            scheduled += "${normalise(m.title)}@${m.start}"
        }
        p.edit().putStringSet("match_sched", scheduled).apply()
    }

    private fun normalise(t: String) = t.lowercase(Locale.UK).replace(Regex("\\blive\\b|[^a-z0-9]"), "")

    private fun b64(s: String): String = try {
        String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
    } catch (e: Exception) { s }

    // ------------------------------------------------------------- reporting

    /** Sends the anonymous summary of a check-up to the patterns dashboard. */
    fun sendReport(ctx: Context, upload: String) {
        if (!enabled(ctx, OPT_SHARE) || Config.REPORT_URL.isBlank() || upload.isBlank()) return
        Thread {
            try {
                val json = JSONObject(upload).put("installId", installId(ctx)).toString()
                Net.postJson(Config.REPORT_URL, json)
            } catch (ignored: Exception) { }
        }.start()
    }

    // --------------------------------------------------------- notifications

    fun piFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)

    fun notify(ctx: Context, id: Int, title: String, text: String, autoCheck: Boolean) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "${Config.BRAND} Doctor", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_AUTO_CHECK, autoCheck)
        val pi = PendingIntent.getActivity(ctx, id, open, piFlags())
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL) else Notification.Builder(ctx)
        b.setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
        try { nm.notify(id, b.build()) } catch (ignored: Exception) { }
    }
}

/** Runs the background work. */
class DailyJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            Automation.runAll(applicationContext)
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}

/** Fires 30 minutes before a big game. */
class MatchReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!Automation.enabled(ctx, Automation.OPT_MATCHES)) return
        // Skip if they've run a check in the last 3 hours anyway
        if (System.currentTimeMillis() - Automation.prefs(ctx).getLong("last_check_time", 0L) < 3 * 3600_000L) return
        val title = intent.getStringExtra("title") ?: return
        val start = intent.getLongExtra("start", 0L)
        val time = SimpleDateFormat("HH:mm", Locale.UK).format(Date(start * 1000))
        Automation.notify(ctx, 12, "Big game at $time: $title",
            "Run a 40-second check now so everything's smooth for kick-off.", autoCheck = true)
    }
}
