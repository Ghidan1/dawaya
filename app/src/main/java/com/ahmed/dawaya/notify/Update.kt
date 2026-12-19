package com.ahmed.dawaya.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ahmed.dawaya.R
import com.ahmed.dawaya.core.compareVersions
import com.ahmed.dawaya.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Auto-update: checks GitHub releases only. No personal or medical data is sent. */
object Update {
    const val CURRENT_VERSION = "1.1.0"
    private const val API = "https://api.github.com/repos/Ghidan1/dawaya/releases/latest"
    const val DOWNLOAD_URL = "https://github.com/Ghidan1/dawaya/releases/latest/download/app-debug.apk"
    private const val CHANNEL = "dawaya_updates"

    data class Release(val version: String, val notes: String)

    suspend fun check(ctx: Context, force: Boolean = false): Release? {
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.lastUpdateCheck < 24 * 3600_000L) return null
        val release = withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(API).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000; conn.readTimeout = 8000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val text = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(text)
                Release(json.optString("tag_name").removePrefix("v"),
                        json.optString("body"))
            }.getOrNull()
        }
        prefs.lastUpdateCheck = now
        if (release == null || compareVersions(release.version, CURRENT_VERSION) <= 0) return null
        notify(ctx, release)
        return release
    }

    private fun notify(ctx: Context, release: Release) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL, "دوايا — التحديثات", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val ar = Prefs(ctx).lang == "ar"
        val open = PendingIntent.getActivity(ctx, 4242,
            Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (ar) "في تحديث جديد لدوايا 🎉" else "Dawaya update available 🎉")
            .setContentText(if (ar) "النسخة ${release.version} جاهزة، دوس للتحميل والتثبيت"
                            else "Version ${release.version} is ready — tap to download")
            .setAutoCancel(true).setContentIntent(open).build()
        try { NotificationManagerCompat.from(ctx).notify(4242, notif) }
        catch (e: SecurityException) { }
    }
}
