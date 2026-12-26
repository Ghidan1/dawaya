package com.ahmed.dawaya.notify

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ahmed.dawaya.R
import com.ahmed.dawaya.core.RING_AUTO_STOP_SECONDS
import com.ahmed.dawaya.data.Prefs
import com.ahmed.dawaya.ui.DawayaThemes
import kotlinx.coroutines.delay

/**
 * Full-screen loud dose alert launched when a linked family watcher triggers Ring-now
 * (only after explicit member consent). Plays on STREAM_ALARM so it rings loudly even
 * in silent or vibrate mode, and auto-stops after RING_AUTO_STOP_SECONDS.
 */
class RingAlarmActivity : ComponentActivity() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var prevAlarmVol: Int? = null
    private var byNameState by mutableStateOf("")
    private var labelState by mutableStateOf("")
    private var ringTriggerKey by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching {
            val km = getSystemService(KeyguardManager::class.java)
            km?.requestDismissKeyguard(this, null)
        }

        byNameState = intent.getStringExtra(EXTRA_BY_NAME) ?: ""
        labelState = intent.getStringExtra(EXTRA_LABEL) ?: ""
        val ar = Prefs(this).lang == "ar"
        val theme = DawayaThemes.firstOrNull { it.id == Prefs(this).theme } ?: DawayaThemes[0]

        startAlarmSoundAndVibration()

        setContent {
            val triggerKey = ringTriggerKey
            val byName = byNameState
            val label = labelState
            var secondsLeft by remember(triggerKey) { mutableIntStateOf(RING_AUTO_STOP_SECONDS) }
            LaunchedEffect(triggerKey) {
                while (secondsLeft > 0) {
                    delay(1000L)
                    secondsLeft--
                }
                stopAndFinish()
            }
            CompositionLocalProvider(
                LocalLayoutDirection provides if (ar) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(theme.primary)
                        .padding(28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("🔔", fontSize = 64.sp)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            if (ar) "تذكير جرعة فائتة" else "Missed dose alert",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 18.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            label.ifBlank { if (ar) "ميعاد دواك" else "Time for your dose" },
                            color = Color.White,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        if (byName.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (ar) "تنبيه من $byName" else "Rung by $byName",
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 17.sp
                            )
                        }
                        Spacer(Modifier.height(36.dp))
                        Button(
                            onClick = { stopAndFinish() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = theme.primary
                            )
                        ) {
                            Text(
                                if (ar) "إيقاف الرنين" else "Stop ringing",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            if (ar) "يتوقف تلقائيًا خلال $secondsLeft ثانية"
                            else "Stops automatically in ${secondsLeft}s",
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        byNameState = intent.getStringExtra(EXTRA_BY_NAME) ?: ""
        labelState = intent.getStringExtra(EXTRA_LABEL) ?: ""
        ringTriggerKey++
        if (player == null) startAlarmSoundAndVibration()
    }

    private fun startAlarmSoundAndVibration() {
        try {
            val am = getSystemService(AudioManager::class.java)
            if (am != null) {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
                val target = (max * 0.8f).toInt().coerceAtLeast(1)
                if (cur < target) {
                    if (prevAlarmVol == null) prevAlarmVol = cur
                    runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0) }
                }
            }
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@RingAlarmActivity, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to start alarm audio", e)
        }
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            vibrator = vib
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to vibrate", e)
        }
    }

    private fun stopAlarm() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        prevAlarmVol?.let { prev ->
            runCatching {
                getSystemService(AudioManager::class.java)
                    ?.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0)
            }
            prevAlarmVol = null
        }
        runCatching { NotificationManagerCompat.from(this).cancel(RING_NOTIF_ID) }
    }

    private fun stopAndFinish() {
        stopAlarm()
        finish()
    }

    override fun onDestroy() {
        stopAlarm()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RingAlarmActivity"
        const val CHANNEL_RING = "dawaya_ring_now"
        const val CHANNEL_RING_FALLBACK = "dawaya_ring_now_sound"
        const val RING_NOTIF_ID = 799_001
        const val EXTRA_BY_NAME = "by_name"
        const val EXTRA_LABEL = "dose_label"

        fun ensureRingChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_RING) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_RING, "دوايا — رنين العائلة", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Loud missed-dose ring from a linked family member"
                        setBypassDnd(true)
                        setSound(null, null) // RingAlarmActivity plays STREAM_ALARM directly
                    }
                )
            }
            if (nm.getNotificationChannel(CHANNEL_RING_FALLBACK) == null) {
                val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_RING_FALLBACK, "دوايا — تنبيه رنين العائلة", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Alarm sound fallback when full-screen intent is not granted"
                        setBypassDnd(true)
                        setSound(alarmUri, attrs)
                        enableVibration(true)
                    }
                )
            }
        }

        fun launchFullScreenRing(ctx: Context, byName: String, label: String) {
            ensureRingChannel(ctx)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val canFullScreen = Build.VERSION.SDK_INT < 34 || nm?.canUseFullScreenIntent() == true
            val channelId = if (canFullScreen) CHANNEL_RING else CHANNEL_RING_FALLBACK
            val ar = Prefs(ctx).lang == "ar"
            val intent = Intent(ctx, RingAlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_BY_NAME, byName)
                .putExtra(EXTRA_LABEL, label)
            val fullScreenPi = PendingIntent.getActivity(
                ctx,
                RING_NOTIF_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = if (ar) "🔔 تذكير جرعة فائتة" else "🔔 Missed dose alert"
            val body = if (ar) "تنبيه من $byName: $label" else "From $byName: $label"
            val notif = NotificationCompat.Builder(ctx, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setFullScreenIntent(fullScreenPi, true)
                .setContentIntent(fullScreenPi)
                .build()
            try {
                NotificationManagerCompat.from(ctx).notify(RING_NOTIF_ID, notif)
            } catch (e: SecurityException) {
                Log.w(TAG, "Missing POST_NOTIFICATIONS for ring notification")
            }
            // Also launch directly when app is in foreground / permitted.
            runCatching { ctx.startActivity(intent) }
        }
    }
}
