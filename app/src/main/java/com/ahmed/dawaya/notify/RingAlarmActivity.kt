package com.ahmed.dawaya.notify

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationAttributes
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class RingAlarmState(
    val active: Boolean = false,
    val byName: String = "",
    val label: String = "",
    val secondsLeft: Int = RING_AUTO_STOP_SECONDS
)

/**
 * Independent alarm audio + vibration + auto-stop controller for Ring-now.
 *
 * Plays directly on STREAM_ALARM (with USAGE_ALARM vibration, AudioFocus, and ToneGenerator
 * fallback) BEFORE launching RingAlarmActivity, so the alarm ALWAYS sounds loudly even if:
 * - The phone is unlocked and another app is open (Android shows heads-up instead of full-screen)
 * - Xiaomi MIUI/HyperOS or OPPO ColorOS blocks lock-screen pop-ups
 * - The user's system alarm ringtone is set to "Silent/None"
 * - The phone is on Silent, Vibrate, or Do-Not-Disturb
 */
object RingAlarmPlayer {
    private const val TAG = "RingAlarmPlayer"
    private val lock = Any()
    private val scope = CoroutineScope(Dispatchers.Default)

    private var player: MediaPlayer? = null
    private var toneJob: Job? = null
    private var autoStopJob: Job? = null
    private var vibrator: Vibrator? = null
    private var prevAlarmVol: Int? = null
    private var focusReq: AudioFocusRequest? = null

    private val _state = MutableStateFlow(RingAlarmState())
    val state: StateFlow<RingAlarmState> = _state.asStateFlow()

    fun start(ctx: Context, byName: String, label: String) {
        val appCtx = ctx.applicationContext
        synchronized(lock) {
            stopMediaOnly(appCtx)
            _state.value = RingAlarmState(
                active = true,
                byName = byName,
                label = label,
                secondsLeft = RING_AUTO_STOP_SECONDS
            )
            requestAudioFocus(appCtx)
            boostAlarmVolume(appCtx)
            val startedMedia = startMediaPlayer(appCtx)
            if (!startedMedia) startToneFallback()
            startAlarmVibration(appCtx)
            autoStopJob?.cancel()
            autoStopJob = scope.launch {
                var left = RING_AUTO_STOP_SECONDS
                while (isActive && left > 0) {
                    delay(1000L)
                    left--
                    if (_state.value.active) {
                        _state.value = _state.value.copy(secondsLeft = left)
                    }
                }
                if (isActive) stop(appCtx)
            }
        }
    }

    fun stop(ctx: Context) {
        val appCtx = ctx.applicationContext
        synchronized(lock) {
            autoStopJob?.cancel()
            autoStopJob = null
            stopMediaOnly(appCtx)
            restoreAlarmVolume(appCtx)
            abandonAudioFocus(appCtx)
            _state.value = _state.value.copy(active = false, secondsLeft = 0)
            runCatching { NotificationManagerCompat.from(appCtx).cancel(RingAlarmActivity.RING_NOTIF_ID) }
        }
    }

    private fun stopMediaOnly(ctx: Context) {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        toneJob?.cancel()
        toneJob = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun alarmAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    private fun requestAudioFocus(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(AudioManager::class.java) ?: return
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(alarmAudioAttributes())
                .setWillPauseWhenDucked(false)
                .build()
            am.requestAudioFocus(req)
            focusReq = req
        }
    }

    private fun abandonAudioFocus(ctx: Context) {
        focusReq?.let { req ->
            runCatching { ctx.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(req) }
            focusReq = null
        }
    }

    private fun boostAlarmVolume(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(AudioManager::class.java) ?: return
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val target = (max * 0.8f).toInt().coerceAtLeast(1)
            if (cur < target) {
                if (prevAlarmVol == null) prevAlarmVol = cur
                am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
            }
        }
    }

    private fun restoreAlarmVolume(ctx: Context) {
        prevAlarmVol?.let { prev ->
            runCatching {
                ctx.getSystemService(AudioManager::class.java)
                    ?.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0)
            }
            prevAlarmVol = null
        }
    }

    private fun startMediaPlayer(ctx: Context): Boolean {
        val candidates = listOfNotNull(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        )
        for (uri in candidates) {
            try {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(alarmAudioAttributes())
                    setDataSource(ctx, uri)
                    isLooping = true
                    prepare()
                    start()
                }
                player = mp
                return true
            } catch (e: Throwable) {
                Log.w(TAG, "MediaPlayer candidate failed ($uri): ${e.message}")
            }
        }
        return false
    }

    private fun startToneFallback() {
        toneJob = scope.launch {
            var tg: ToneGenerator? = null
            try {
                tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
                while (isActive) {
                    tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600)
                    delay(1000L)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "ToneGenerator fallback failed", e)
            } finally {
                runCatching { tg?.release() }
            }
        }
    }

    private fun startAlarmVibration(ctx: Context) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Vibrator::class.java)
            } ?: return
            vibrator = vib
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0)
            if (Build.VERSION.SDK_INT >= 33) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                vib.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(effect, alarmAudioAttributes())
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to vibrate", e)
        }
    }
}

/** Stops RingAlarmPlayer when the user taps "Stop ringing" or swipes away the ring notification. */
class RingStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        RingAlarmPlayer.stop(context)
    }
}

/**
 * Full-screen loud dose alert UI launched alongside RingAlarmPlayer.
 * Observes RingAlarmPlayer.state so stopping from either the notification or this screen stays in sync.
 */
class RingAlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching {
            val km = getSystemService(KeyguardManager::class.java)
            km?.requestDismissKeyguard(this, null)
        }

        val ar = Prefs(this).lang == "ar"
        val theme = DawayaThemes.firstOrNull { it.id == Prefs(this).theme } ?: DawayaThemes[0]
        val extraByName = intent.getStringExtra(EXTRA_BY_NAME) ?: ""
        val extraLabel = intent.getStringExtra(EXTRA_LABEL) ?: ""
        if (!RingAlarmPlayer.state.value.active && (extraByName.isNotBlank() || extraLabel.isNotBlank())) {
            RingAlarmPlayer.start(this, extraByName, extraLabel)
        }

        setContent {
            val ringState by RingAlarmPlayer.state.collectAsState()
            LaunchedEffect(ringState.active) {
                if (!ringState.active) finish()
            }
            val byName = ringState.byName.ifBlank { extraByName }
            val label = ringState.label.ifBlank { extraLabel }
            val secondsLeft = ringState.secondsLeft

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
                            onClick = {
                                RingAlarmPlayer.stop(this@RingAlarmActivity)
                                finish()
                            },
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
    }

    companion object {
        private const val TAG = "RingAlarmActivity"
        const val CHANNEL_RING = "dawaya_ring_now"
        const val RING_NOTIF_ID = 799_001
        const val STOP_REQ_CODE = 799_003
        const val ACTION_STOP_RING = "com.ahmed.dawaya.STOP_RING"
        const val EXTRA_BY_NAME = "by_name"
        const val EXTRA_LABEL = "dose_label"

        fun ensureRingChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_RING) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_RING, "دوايا — رنين العائلة", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Loud missed-dose ring from a linked family member"
                        setBypassDnd(true)
                        setSound(null, null) // RingAlarmPlayer plays STREAM_ALARM directly
                    }
                )
            }
        }

        fun launchFullScreenRing(ctx: Context, byName: String, label: String) {
            val appCtx = ctx.applicationContext
            ensureRingChannel(appCtx)
            // Start loud STREAM_ALARM + USAGE_ALARM vibration + 30s auto-stop immediately,
            // regardless of screen lock state or OEM pop-up restrictions.
            RingAlarmPlayer.start(appCtx, byName, label)

            val ar = Prefs(appCtx).lang == "ar"
            val intent = Intent(appCtx, RingAlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_BY_NAME, byName)
                .putExtra(EXTRA_LABEL, label)
            val fullScreenPi = PendingIntent.getActivity(
                appCtx,
                RING_NOTIF_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopPi = PendingIntent.getBroadcast(
                appCtx,
                STOP_REQ_CODE,
                Intent(appCtx, RingStopReceiver::class.java).setAction(ACTION_STOP_RING),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = if (ar) "🔔 تذكير جرعة فائتة" else "🔔 Missed dose alert"
            val body = if (ar) "تنبيه من $byName: $label" else "From $byName: $label"
            val notif = NotificationCompat.Builder(appCtx, CHANNEL_RING)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setOngoing(false)
                .setFullScreenIntent(fullScreenPi, true)
                .setContentIntent(fullScreenPi)
                .setDeleteIntent(stopPi)
                .addAction(0, if (ar) "إيقاف الرنين" else "Stop ringing", stopPi)
                .build()
            try {
                NotificationManagerCompat.from(appCtx).notify(RING_NOTIF_ID, notif)
            } catch (e: SecurityException) {
                Log.w(TAG, "Missing POST_NOTIFICATIONS for ring notification")
            }
            // Also launch directly when app is in foreground / permitted.
            runCatching { appCtx.startActivity(intent) }
        }
    }
}
