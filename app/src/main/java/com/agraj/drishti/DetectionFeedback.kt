package com.agraj.drishti

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Coordinates forward-path obstacle analysis, scaled phone vibration,
 * smartwatch vibration (BLE Immediate Alert + tiered notification mirroring),
 * stereo earbud speech cues, and "Did you get it?" user confirmation.
 */
class DetectionFeedback(
    context: Context,
    val audio: GuidanceAudioController,
    val watch: WatchHapticBridge
) {
    private val appContext = context.applicationContext
    private val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        appContext.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        appContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
    private val analyzer = PathObstacleAnalyzer()

    var currentAssessment by mutableStateOf<PathObstacleAssessment?>(null)
        private set
    var awaitingConfirmation by mutableStateOf(false)
        private set
    var confirmationFeedback by mutableStateOf("")
        private set

    private var pendingConfirmKey: String? = null
    private var lastSpokenCueAt = 0L
    private var lastSpokenProximity = ProximityLevel.NONE

    fun announce(message: String) {
        audio.speak(
            text = message,
            priority = GuidanceAudioController.SpeechPriority.STATUS
        )
    }

    fun onFrame(detections: List<DetectionBox>): PathObstacleAssessment? {
        val settings = WalkData.settings
        val assessment = analyzer.evaluate(
            detections = detections,
            sensitivity = settings.sensitivity,
            askConfirmation = settings.askConfirmationPrompt
        )
        currentAssessment = assessment

        if (assessment == null) {
            lastSpokenProximity = ProximityLevel.NONE
            return null
        }

        if (!assessment.shouldAlert) {
            return assessment
        }

        if (assessment.proximity.rank >= ProximityLevel.HIGH.rank) {
            WalkData.recordObstacle(assessment.box.label, assessment.directionLabel)
        }

        vibratePhone(assessment.position, assessment.proximity)
        watch.sendWatchAlert(assessment.proximity, assessment.box.label, assessment.directionLabel)

        val now = System.currentTimeMillis()
        val speechCooldown = when (assessment.proximity) {
            ProximityLevel.CRITICAL -> 1_300L
            ProximityLevel.HIGH -> 1_900L
            ProximityLevel.MEDIUM -> 2_600L
            ProximityLevel.LOW -> 3_400L
            ProximityLevel.NONE -> 3_500L
        }
        val escalated = assessment.proximity.rank > lastSpokenProximity.rank
        if (escalated || now - lastSpokenCueAt >= speechCooldown) {
            lastSpokenCueAt = now
            lastSpokenProximity = assessment.proximity
            val pan = when (assessment.position) {
                PathPosition.LEFT_CORRIDOR -> -0.75f
                PathPosition.RIGHT_CORRIDOR -> 0.75f
                PathPosition.CENTER_BLOCKING -> 0.0f
            }
            if (assessment.shouldPromptConfirmation) {
                pendingConfirmKey = assessment.obstacleKey
                awaitingConfirmation = true
                confirmationFeedback = "Asked: Did you get it? Say \"Got it\" or tap Confirm."
            }
            audio.speak(
                text = assessment.spokenCue,
                priority = if (assessment.proximity == ProximityLevel.CRITICAL) {
                    GuidanceAudioController.SpeechPriority.CRITICAL
                } else {
                    GuidanceAudioController.SpeechPriority.OBSTACLE
                },
                pan = pan,
                playChime = true,
                highUrgencyChime = assessment.proximity.rank >= ProximityLevel.HIGH.rank,
                listenForConfirmation = assessment.shouldPromptConfirmation,
                onConfirmed = { viaVoice -> confirmCurrentObstacle(viaVoice = viaVoice) },
                onRepeat = { repeatLastAlert() }
            )
        }

        return assessment
    }

    fun confirmCurrentObstacle(viaVoice: Boolean = false) {
        val key = pendingConfirmKey ?: currentAssessment?.obstacleKey
        if (key != null) {
            analyzer.confirmObstacle(key)
        }
        awaitingConfirmation = false
        pendingConfirmKey = null
        audio.cancelConfirmationWindow()
        audio.playConfirmationBeep()
        vibrateConfirmAck()
        confirmationFeedback = if (viaVoice) {
            "Confirmed by voice. Continuing path scan."
        } else {
            "Confirmed. Continuing path scan."
        }
        audio.speak(
            text = "Got it. Continuing to scan your path.",
            priority = GuidanceAudioController.SpeechPriority.STATUS
        )
    }

    fun repeatLastAlert() {
        val active = currentAssessment
        if (active == null) {
            audio.speak(
                text = "Your forward path looks clear right now.",
                priority = GuidanceAudioController.SpeechPriority.STATUS
            )
            return
        }
        val pan = when (active.position) {
            PathPosition.LEFT_CORRIDOR -> -0.75f
            PathPosition.RIGHT_CORRIDOR -> 0.75f
            PathPosition.CENTER_BLOCKING -> 0.0f
        }
        audio.speak(
            text = active.spokenCue,
            priority = GuidanceAudioController.SpeechPriority.OBSTACLE,
            pan = pan,
            playChime = true,
            highUrgencyChime = active.proximity.rank >= ProximityLevel.HIGH.rank,
            listenForConfirmation = WalkData.settings.askConfirmationPrompt,
            onConfirmed = { viaVoice -> confirmCurrentObstacle(viaVoice = viaVoice) },
            onRepeat = { repeatLastAlert() }
        )
    }

    fun resetSession() {
        analyzer.reset()
        currentAssessment = null
        awaitingConfirmation = false
        pendingConfirmKey = null
        confirmationFeedback = ""
        lastSpokenProximity = ProximityLevel.NONE
        audio.cancelConfirmationWindow()
    }

    fun testPhoneIntensity(high: Boolean) {
        val level = if (high) ProximityLevel.CRITICAL else ProximityLevel.LOW
        vibratePhone(PathPosition.CENTER_BLOCKING, level)
    }

    private fun vibratePhone(position: PathPosition, proximity: ProximityLevel) {
        if (!vibrator.hasVibrator() || proximity == ProximityLevel.NONE) return
        val repeatCount = when {
            proximity == ProximityLevel.CRITICAL -> 3
            position == PathPosition.LEFT_CORRIDOR -> 1
            position == PathPosition.RIGHT_CORRIDOR -> 3
            else -> 2
        }
        val pulseMs = when (proximity) {
            ProximityLevel.CRITICAL -> 280L
            ProximityLevel.HIGH -> 215L
            ProximityLevel.MEDIUM -> 145L
            ProximityLevel.LOW -> 85L
            ProximityLevel.NONE -> 0L
        }
        val gapMs = when (proximity) {
            ProximityLevel.CRITICAL -> 70L
            ProximityLevel.HIGH -> 90L
            else -> 110L
        }
        val amplitude = when (proximity) {
            ProximityLevel.CRITICAL -> 255
            ProximityLevel.HIGH -> 215
            ProximityLevel.MEDIUM -> 145
            ProximityLevel.LOW -> 75
            ProximityLevel.NONE -> 0
        }
        val timings = LongArray(repeatCount * 2 + 1)
        val amplitudes = IntArray(timings.size)
        for (i in 0 until repeatCount) {
            timings[i * 2 + 1] = pulseMs
            if (i * 2 + 2 < timings.lastIndex) timings[i * 2 + 2] = gapMs
            amplitudes[i * 2 + 1] = amplitude
        }
        val effect = if (vibrator.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(timings, amplitudes, -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
        vibrator.vibrate(effect)
    }

    private fun vibrateConfirmAck() {
        if (!vibrator.hasVibrator()) return
        val timings = longArrayOf(0, 50, 55, 65)
        val effect = if (vibrator.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(timings, intArrayOf(0, 120, 0, 150), -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
        vibrator.vibrate(effect)
    }
}
