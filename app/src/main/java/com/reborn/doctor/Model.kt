package com.reborn.doctor

enum class Level { GOOD, WARN, BAD, INFO }

/** One-tap fixes the app can open for the customer. */
enum class Fix(val label: String) {
    BOOST("Free up memory again"),
    WIFI_SETTINGS("Open Wi-Fi settings"),
    NETWORK_SETTINGS("Open network settings"),
    STORAGE_SETTINGS("Open storage settings"),
    APP_LIST("Manage apps"),
    REBORN_APP("Clear Reborn's cache"),
    DATE_SETTINGS("Fix date & time"),
    RELOGIN("Re-enter my login")
}

data class CheckResult(
    val title: String,
    val level: Level,
    val summary: String,
    val advice: String? = null,
    val fixes: List<Fix> = emptyList()
)

data class Report(
    val code: String,
    val timestamp: Long,
    val verdict: Level,
    val headline: String,
    val subline: String,
    val ourEnd: Boolean,
    val results: List<CheckResult>,
    val supportText: String,
    val historyLine: String,
    val upload: String = ""
)
