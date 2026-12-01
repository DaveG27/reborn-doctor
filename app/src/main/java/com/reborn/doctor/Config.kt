package com.reborn.doctor

/**
 * EVERYTHING YOU NEED TO EDIT LIVES IN THIS FILE.
 * Change the values, commit, and GitHub Actions builds a new APK.
 */
object Config {

    /**
     * Reborn's Xtream server. Set it as the GitHub secret PROVIDER_SERVER
     * (repo Settings > Secrets and variables > Actions), not here, so it stays hidden.
     */
    val REBORN_SERVER: String = BuildConfig.PROVIDER_SERVER.trimEnd('/')

    /**
     * Optional: the stream ID of a channel that's always on and reliable (a 24/7 news channel is ideal)
     * to use for the stream speed test. Leave at 0 and the app picks the first live channel itself.
     */
    const val TEST_STREAM_ID = 0

    /**
     * Optional: Reborn support WhatsApp number in international format, no + or spaces
     * (e.g. "447700900123"). When set, the support QR code opens WhatsApp with the report
     * already typed out. Leave blank and the QR just holds the report text.
     */
    const val SUPPORT_WHATSAPP = ""

    /**
     * Optional: a status file you can edit from your phone to tell customers about known problems.
     * Easiest: keep status.json in a PUBLIC GitHub repo and paste its "raw" link here.
     * Leave blank to switch the feature off.
     */
    const val STATUS_URL = "https://raw.githubusercontent.com/DaveG27/reborn-doctor/main/status.json"

    /** Package name of the Reborn TV app, so "Clear Reborn's cache" opens the right settings page. */
    const val REBORN_APP_PACKAGE = "app.reborn.iptv"

    /** User-Agent sent to the Reborn server. If the server only allows certain apps, allow this one. */
    const val USER_AGENT = "RebornDoctor/1.0 (Android)"

    /** Where anonymous check-up results are sent for the patterns dashboard. Blank = off. */
    const val REPORT_URL = "https://reborn-doctor-reports.vercel.app/api/report"

    /** Optional: a link shown on the "subscription ending" banner. Leave blank to hide the button. */
    const val RENEW_URL = ""

    // ---- Match-day reminders (all read from Reborn's own TV guide) ----
    /** Categories to look in. */
    const val SPORT_CATEGORY_REGEX = "sport"
    /** The big sports channels whose guide we read. */
    const val BIG_CHANNEL_REGEX = "sky ?sports? ?(main ?event|premier ?league|football|f1|action|arena|mix)|tnt ?sports? ?[1-4]|premier ?sports? ?[12]|box ?office|dazn ?1"
    /** A programme must be live... */
    const val LIVE_REGEX = "\\blive\\b"
    /** ...and look like a match or big event. */
    const val MATCH_REGEX = " v | vs\\.? |grand prix|boxing|fight night|\\bufc\\b|final\\b|derby"
    const val MAX_MATCH_REMINDERS_PER_DAY = 2

    /** GitHub repo whose releases the app checks for updates. */
    const val UPDATE_REPO = "DaveG27/reborn-doctor"

    /** Shown in the app and on reports. */
    const val BRAND = "Reborn"
}
