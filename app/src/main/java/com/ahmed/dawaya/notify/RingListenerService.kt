package com.ahmed.dawaya.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ahmed.dawaya.MainActivity
import com.ahmed.dawaya.R
import com.ahmed.dawaya.data.FirebaseFamilySync
import com.ahmed.dawaya.data.Prefs

/**
 * Lightweight, strictly opt-in Foreground Service that keeps the Firestore Ring-now
 * listener alive on Xiaomi/OPPO/Realme/Samsung/Pixel when the user has explicitly
 * consented to Ring-now and is sharing status with linked family.
 *
 * Non-Family users and users with Ring-now consent OFF never start this service.
 */
class RingListenerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = Prefs(this)
        if (!prefs.familyEnabled || !prefs.familyRingConsent || prefs.familySharedPairIds.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel(this)
        val ar = prefs.lang == "ar"
        val open = PendingIntent.getActivity(
            this,
            SERVICE_NOTIF_ID,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (ar) "دوايا — رنين العائلة مفعّل" else "Dawaya — Family Ring-now ready")
            .setContentText(
                if (ar) "مستعد لاستقبال تنبيه الجرعة الفائتة من عائلتك"
                else "Ready to receive missed-dose rings from family"
            )
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    SERVICE_NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
                )
            } else {
                startForeground(SERVICE_NOTIF_ID, notif)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Could not promote RingListenerService to foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        FirebaseFamilySync.startListeningForRings(applicationContext)
        return START_STICKY
    }

    override fun onDestroy() {
        val prefs = Prefs(this)
        if (!prefs.familyEnabled || !prefs.familyRingConsent) {
            FirebaseFamilySync.stopListeningForRings()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RingListenerService"
        const val CHANNEL_SERVICE = "dawaya_ring_service"
        const val SERVICE_NOTIF_ID = 799_002

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_SERVICE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_SERVICE,
                        "دوايا — خدمة رنين العائلة",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Keeps Family Ring-now listening reliably in the background"
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    }
                )
            }
        }

        /** Start the service if opted-in and sharing, otherwise stop it immediately. */
        fun syncState(ctx: Context) {
            val appCtx = ctx.applicationContext
            val prefs = Prefs(appCtx)
            val shouldRun = prefs.familyEnabled &&
                prefs.familyRingConsent &&
                prefs.familySharedPairIds.isNotEmpty()
            val intent = Intent(appCtx, RingListenerService::class.java)
            if (shouldRun) {
                try {
                    ContextCompat.startForegroundService(appCtx, intent)
                } catch (e: Throwable) {
                    // Android 12+ may defer foreground service start from background;
                    // fall back to in-process listener so rings still work while alive.
                    Log.w(TAG, "Foreground service start deferred: ${e.message}")
                    FirebaseFamilySync.startListeningForRings(appCtx)
                }
            } else {
                runCatching { appCtx.stopService(intent) }
            }
        }
    }
}
