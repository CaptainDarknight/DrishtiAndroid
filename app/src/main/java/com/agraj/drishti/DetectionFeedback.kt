package com.agraj.drishti

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import java.util.Locale

data class DetectionBox(
    val label: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val confidence: Float
) {
    val centerX: Float get() = (left + right) / 2f
    val area: Float get() = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
}

class DetectionFeedback(context: Context) : TextToSpeech.OnInitListener {
    private val appContext = context.applicationContext
    private val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        appContext.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        appContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private var textToSpeech: TextToSpeech? = TextToSpeech(appContext, this)
    private var speechReady = false
    private var lastAlertAt = 0L
    private var lastSpeechAt = 0L
    private var lastWatchAlertAt = 0L

    init {
        val channel = NotificationChannel(
            ALERT_CHANNEL,
            "Obstacle alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Obstacle alerts that may be mirrored to a paired watch."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 100, 350)
        }
        notificationManager.createNotificationChannel(channel)
    }

    override fun onInit(status: Int) {
        speechReady = status == TextToSpeech.SUCCESS
        if (speechReady) textToSpeech?.language = Locale.getDefault()
    }

    fun onFrame(detections: List<DetectionBox>) {
        val closestVisualCandidate = detections.maxByOrNull { it.area } ?: return
        val now = System.currentTimeMillis()
        val urgent = closestVisualCandidate.area >= 0.12f
        if (now - lastAlertAt < (if (urgent) 1_300 else 2_500)) return
        lastAlertAt = now

        val direction = when {
            closestVisualCandidate.centerX < 0.38f -> "left"
            closestVisualCandidate.centerX > 0.62f -> "right"
            else -> "ahead"
        }
        val category = closestVisualCandidate.label.takeIf { it.isNotBlank() } ?: "possible obstacle"
        if (urgent) WalkData.recordObstacle(category, direction)
        vibrate(direction, urgent)
        if (speechReady && now - lastSpeechAt >= 2_500L) {
            textToSpeech?.speak("$category, $direction", TextToSpeech.QUEUE_FLUSH, null, "drishti-obstacle")
            lastSpeechAt = now
        }
        if (urgent && now - lastWatchAlertAt >= 8_000L) {
            postWatchMirrorAlert(category, direction)
            lastWatchAlertAt = now
        }
    }

    fun testPulse() = vibrate("ahead", true)

    fun close() {
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
    }

    private fun vibrate(direction: String, urgent: Boolean) {
        if (!vibrator.hasVibrator()) return
        val repeatCount = when (direction) {
            "left" -> 1
            "right" -> 3
            else -> 2
        }
        val pulse = if (urgent) 240L else 140L
        val timings = LongArray(repeatCount * 2 + 1)
        val amplitudes = IntArray(timings.size)
        for (index in 0 until repeatCount) {
            timings[index * 2 + 1] = pulse
            if (index * 2 + 2 < timings.lastIndex) timings[index * 2 + 2] = 100L
            amplitudes[index * 2 + 1] = if (urgent) 255 else 180
        }
        vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
    }

    private fun postWatchMirrorAlert(label: String, direction: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            3,
            Intent(appContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(appContext, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Possible obstacle nearby")
            .setContentText("$label, $direction. Check your surroundings.")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(ALERT_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val ALERT_CHANNEL = "drishti_obstacle_alerts"
        private const val ALERT_NOTIFICATION_ID = 201
    }
}
