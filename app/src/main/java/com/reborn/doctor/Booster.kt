package com.reborn.doctor

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Frees memory by closing apps sitting in the background, and clears this app's own cache.
 * Android only lets us stop BACKGROUND processes: anything on screen or playing is never touched.
 */
object Booster {

    data class Result(val beforeMb: Long, val afterMb: Long, val appsClosed: Int) {
        val freedMb: Long get() = maxOf(0L, afterMb - beforeMb)
    }

    fun availableMb(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.availMem / (1024 * 1024)
    }

    fun boost(ctx: Context): Result {
        val before = availableMb(ctx)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val pm = ctx.packageManager
        val me = ctx.packageName

        // Every app that shows on the home screen (phone launcher or TV launcher)
        val packages = mutableSetOf<String>()
        for (category in listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            try {
                pm.queryIntentActivities(intent, 0).forEach { packages += it.activityInfo.packageName }
            } catch (ignored: Exception) { }
        }
        packages -= me

        var closed = 0
        for (p in packages) {
            try {
                am.killBackgroundProcesses(p)
                closed++
            } catch (ignored: Exception) { }
        }

        // Our own cache (old update downloads etc.)
        try { ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() } } catch (ignored: Exception) { }

        Thread.sleep(1500)   // give the system a moment to reclaim the memory
        return Result(before, availableMb(ctx), closed)
    }
}
