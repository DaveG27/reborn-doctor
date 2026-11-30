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
    const val STATUS_URL = ""

    /** Package name of the Reborn TV app, so "Clear Reborn's cache" opens the right settings page. */
    const val REBORN_APP_PACKAGE = "app.reborn.iptv"

    /** User-Agent sent to the Reborn server. If the server only allows certain apps, allow this one. */
    const val USER_AGENT = "RebornDoctor/1.0 (Android)"

    /** GitHub repo whose releases the app checks for updates. */
    const val UPDATE_REPO = "DaveG27/reborn-doctor"

    /** Shown in the app and on reports. */
    const val BRAND = "Reborn"
}
