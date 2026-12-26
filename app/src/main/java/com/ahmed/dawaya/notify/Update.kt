package com.ahmed.dawaya.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.os.SystemClock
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
import java.io.File
import androidx.core.content.FileProvider

/** Auto-update: checks GitHub releases only. No personal or medical data is sent. */
object Update {
    const val CURRENT_VERSION = "1.6.0"
    private const val API = "https://api.github.com/repos/Ghidan1/dawaya/releases/latest"
    const val DOWNLOAD_URL = "https://github.com/Ghidan1/dawaya/releases/latest/download/Dawaya.apk"
    private const val CHANNEL = "dawaya_updates"

    data class Release(val version: String, val notes: String, val downloadUrl: String = DOWNLOAD_URL)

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
                // Use the real asset URL from GitHub so renames never break updates.
                var apkUrl = DOWNLOAD_URL
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        if (a.optString("name").endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", apkUrl); break
                        }
                    }
                }
                Release(json.optString("tag_name").removePrefix("v"),
                        json.optString("body"), apkUrl)
            }.getOrNull()
        }
        prefs.lastUpdateCheck = now
        if (release == null || compareVersions(release.version, CURRENT_VERSION) <= 0) return null
        if (prefs.notifiedUpdate != release.version) {
            notify(ctx, release); prefs.notifiedUpdate = release.version
        }
        return release
    }

    /** Download the APK inside the app (with progress), then open the installer. */
    suspend fun downloadAndInstall(ctx: Context, release: Release,
                                   onProgress: (Int) -> Unit): Boolean {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, "Dawaya.apk")
                val conn = URL(release.downloadUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 30000
                conn.instanceFollowRedirects = true
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            output.write(buf, 0, n); done += n
                            if (total > 0) onProgress((done * 100 / total).toInt())
                        }
                    }
                }
                out
            }.getOrNull()
        } ?: return false
        val uri = FileProvider.getUriForFile(ctx, "com.ahmed.dawaya.files", file)
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { ctx.startActivity(install); true }.getOrDefault(false)
    }

    private fun notify(ctx: Context, release: Release) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL, "دوايا — التحديثات", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val ar = Prefs(ctx).lang == "ar"
        val open = PendingIntent.getActivity(ctx, 4242,
            Intent(ctx, com.ahmed.dawaya.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (ar) "في تحديث جديد لدوايا 🎉" else "Dawaya update available 🎉")
            .setContentText(if (ar) "النسخة ${release.version} جاهزة، افتح دوايا وحمّلها من الإعدادات"
                            else "Version ${release.version} is ready — open Dawaya to download")
            .setAutoCancel(true).setContentIntent(open).build()
        try { NotificationManagerCompat.from(ctx).notify(4242, notif) }
        catch (e: SecurityException) { }
    }
}

/** Background daily update check (inexact alarm, no extra libraries). */
class UpdateCheckReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val pending = goAsync()
        Thread {
            try {
                kotlinx.coroutines.runBlocking {
                    if (Prefs(ctx).autoUpdate) Update.check(ctx, force = true)
                }
            } catch (e: Throwable) {
                android.util.Log.e("UpdateCheckReceiver", "Update check failed", e)
            } finally { pending.finish() }
        }.start()
    }
}

fun scheduleDailyUpdateCheck(ctx: Context) {
    val am = ctx.getSystemService(AlarmManager::class.java) ?: return
    val pi = PendingIntent.getBroadcast(ctx, 4243,
        Intent(ctx, UpdateCheckReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    am.setInexactRepeating(
        AlarmManager.ELAPSED_REALTIME_WAKEUP,
        SystemClock.elapsedRealtime() + 6 * 3600_000L,   // first background check in ~6h
        AlarmManager.INTERVAL_DAY, pi)
}
