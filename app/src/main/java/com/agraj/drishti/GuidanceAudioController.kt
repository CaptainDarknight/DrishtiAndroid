package com.agraj.drishti

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/**
 * Unified assistive audio engine:
 * - Routes TTS & spatial earcon chimes using USAGE_ASSISTANCE_NAVIGATION_GUIDANCE (earbud-first)
 * - Detects Bluetooth/wired earbuds via AudioDeviceCallback
 * - Ducks background media cleanly with AudioFocusRequest
 * - Supports stereo panning (-1 left .. +1 right) for directional obstacle/turn cues
 * - Runs a brief hands-free SpeechRecognizer window after "Did you get it?" prompts
 */
class GuidanceAudioController(context: Context) : TextToSpeech.OnInitListener {
    enum class SpeechPriority {
        STATUS,
        NAVIGATION,
        OBSTACLE,
        CRITICAL
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val chimeExecutor = Executors.newSingleThreadExecutor()

    private val guidanceAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(guidanceAudioAttributes)
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener { }
        .build()

    private var textToSpeech: TextToSpeech? = TextToSpeech(appContext, this)
    private var speechReady = false
    private var pendingUtterance: PendingSpeech? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var activeConfirmCallback: ((Boolean) -> Unit)? = null
    private var activeRepeatCallback: (() -> Unit)? = null
    private var listenTimeoutRunnable: Runnable? = null
    private var speechRate = 1.0f

    var earbudsConnected by mutableStateOf(false)
        private set
    var audioRouteLabel by mutableStateOf("Phone speaker")
        private set
    var isListeningForConfirmation by mutableStateOf(false)
        private set
    var lastHeardReply by mutableStateOf("")
        private set

    private data class PendingSpeech(
        val text: String,
        val priority: SpeechPriority,
        val pan: Float,
        val utteranceId: String,
        val listenAfter: Boolean,
        val onConfirmed: ((Boolean) -> Unit)?,
        val onRepeat: (() -> Unit)?
    )

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val wasConnected = earbudsConnected
            refreshAudioRoute()
            if (!wasConnected && earbudsConnected) {
                speak(
                    text = "Earbuds connected. Spoken directions and obstacle alerts will play in your earbuds.",
                    priority = SpeechPriority.STATUS
                )
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val wasConnected = earbudsConnected
            refreshAudioRoute()
            if (wasConnected && !earbudsConnected) {
                speak(
                    text = "Earbuds disconnected. Using phone speaker.",
                    priority = SpeechPriority.STATUS
                )
            }
        }
    }

    init {
        refreshAudioRoute()
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
    }

    override fun onInit(status: Int) {
        speechReady = status == TextToSpeech.SUCCESS
        if (!speechReady) return

        val engine = textToSpeech ?: return
        engine.language = Locale.getDefault()
        engine.setAudioAttributes(guidanceAudioAttributes)
        engine.setSpeechRate(speechRate)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                mainHandler.post {
                    abandonFocus()
                    if (utteranceId != null && utteranceId.startsWith(CONFIRM_UTTERANCE_PREFIX)) {
                        beginVoiceConfirmationWindow()
                    }
                }
            }

            @Suppress("OVERRIDE_DEPRECATION")
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post { abandonFocus() }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post { abandonFocus() }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                mainHandler.post { abandonFocus() }
            }
        })

        pendingUtterance?.let { queued ->
            pendingUtterance = null
            speak(
                text = queued.text,
                priority = queued.priority,
                pan = queued.pan,
                listenForConfirmation = queued.listenAfter,
                onConfirmed = queued.onConfirmed,
                onRepeat = queued.onRepeat
            )
        }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.75f, 1.6f)
        if (speechReady) {
            textToSpeech?.setSpeechRate(speechRate)
        }
    }

    fun refreshAudioRoute() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val headset = outputs.firstOrNull { isPersonalAudioDevice(it) }
        earbudsConnected = headset != null
        audioRouteLabel = when {
            headset == null -> "Phone speaker"
            else -> {
                val product = headset.productName?.toString()?.trim().orEmpty()
                val kind = when (headset.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth earbuds"
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> "Wired earbuds"
                    else -> "Earbuds / headset"
                }
                if (product.isNotBlank() && !product.equals(Build.MODEL, ignoreCase = true)) {
                    "$kind ($product)"
                } else {
                    kind
                }
            }
        }
    }

    fun speak(
        text: String,
        priority: SpeechPriority = SpeechPriority.NAVIGATION,
        pan: Float = 0f,
        playChime: Boolean = false,
        highUrgencyChime: Boolean = false,
        listenForConfirmation: Boolean = false,
        onConfirmed: ((Boolean) -> Unit)? = null,
        onRepeat: (() -> Unit)? = null
    ) {
        if (text.isBlank()) return
        val effectivePan = if (WalkData.settings.spatialEarbudsPanning) pan.coerceIn(-1f, 1f) else 0f
        val utteranceId = if (listenForConfirmation) {
            "$CONFIRM_UTTERANCE_PREFIX${System.currentTimeMillis()}"
        } else {
            "drishti-say-${System.currentTimeMillis()}"
        }

        if (listenForConfirmation) {
            activeConfirmCallback = onConfirmed
            activeRepeatCallback = onRepeat
        }

        if (!speechReady) {
            pendingUtterance = PendingSpeech(
                text = text,
                priority = priority,
                pan = effectivePan,
                utteranceId = utteranceId,
                listenAfter = listenForConfirmation,
                onConfirmed = onConfirmed,
                onRepeat = onRepeat
            )
            return
        }

        if (playChime) {
            playEarconChime(highUrgency = highUrgencyChime, pan = effectivePan)
        }

        mainHandler.post {
            stopVoiceListeningOnly()
            requestFocus()
            val queueMode = when (priority) {
                SpeechPriority.CRITICAL, SpeechPriority.OBSTACLE, SpeechPriority.STATUS -> TextToSpeech.QUEUE_FLUSH
                SpeechPriority.NAVIGATION -> TextToSpeech.QUEUE_ADD
            }
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_PAN, effectivePan)
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            textToSpeech?.speak(text, queueMode, params, utteranceId)
        }
    }

    fun playConfirmationBeep(pan: Float = 0f) {
        playEarconChime(highUrgency = false, pan = pan, freqHz = 880.0, durationMs = 70)
    }

    fun stopSpeaking() {
        mainHandler.post {
            stopVoiceListeningOnly()
            textToSpeech?.stop()
            abandonFocus()
        }
    }

    fun cancelConfirmationWindow() {
        mainHandler.post {
            stopVoiceListeningOnly()
            activeConfirmCallback = null
            activeRepeatCallback = null
        }
    }

    fun close() {
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        mainHandler.post {
            stopVoiceListeningOnly()
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
            abandonFocus()
        }
        chimeExecutor.shutdownNow()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
    }

    private fun isPersonalAudioDevice(info: AudioDeviceInfo): Boolean {
        val type = info.type
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET
        ) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) return true
        return false
    }

    private fun beginVoiceConfirmationWindow() {
        if (!WalkData.settings.handsFreeVoiceConfirm) return
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) return

        stopVoiceListeningOnly()
        try {
            val recognizer = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(appContext).also {
                speechRecognizer = it
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningForConfirmation = true
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    isListeningForConfirmation = false
                }

                override fun onError(error: Int) {
                    isListeningForConfirmation = false
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    handleRecognitionBundle(partialResults, isFinal = false)
                }

                override fun onResults(results: Bundle?) {
                    isListeningForConfirmation = false
                    handleRecognitionBundle(results, isFinal = true)
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            recognizer.startListening(intent)
            isListeningForConfirmation = true

            val timeout = Runnable { stopVoiceListeningOnly() }
            listenTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, 4_200L)
        } catch (_: Exception) {
            isListeningForConfirmation = false
        }
    }

    private fun handleRecognitionBundle(bundle: Bundle?, isFinal: Boolean) {
        val matches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (matches.isEmpty()) return
        val normalized = matches.joinToString(" ") { it.lowercase(Locale.getDefault()) }
        lastHeardReply = matches.firstOrNull().orEmpty()

        val positive = listOf("yes", "got it", "i got it", "okay", "ok", "yeah", "yep", "clear", "understood", "copy", "sure")
        val repeatWords = listOf("repeat", "again", "what", "no", "pardon", "say again")

        when {
            positive.any { normalized.contains(it) } -> {
                val cb = activeConfirmCallback
                stopVoiceListeningOnly()
                activeConfirmCallback = null
                activeRepeatCallback = null
                cb?.invoke(true)
            }
            isFinal && repeatWords.any { normalized.contains(it) } -> {
                val cb = activeRepeatCallback
                stopVoiceListeningOnly()
                activeRepeatCallback = null
                cb?.invoke()
            }
        }
    }

    private fun stopVoiceListeningOnly() {
        listenTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        listenTimeoutRunnable = null
        if (isListeningForConfirmation) {
            runCatching { speechRecognizer?.cancel() }
        }
        isListeningForConfirmation = false
    }

    private fun requestFocus() {
        runCatching { audioManager.requestAudioFocus(focusRequest) }
    }

    private fun abandonFocus() {
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
    }

    private fun playEarconChime(
        highUrgency: Boolean,
        pan: Float,
        freqHz: Double = if (highUrgency) 980.0 else 620.0,
        durationMs: Int = if (highUrgency) 95 else 75
    ) {
        chimeExecutor.execute {
            runCatching {
                val sampleRate = 22_050
                val frames = (sampleRate * durationMs) / 1_000
                val pcm = ShortArray(frames * 2)
                val leftGain = ((1f - pan) * 0.55f).coerceIn(0.15f, 1f)
                val rightGain = ((1f + pan) * 0.55f).coerceIn(0.15f, 1f)
                val fadeSamples = (frames / 5).coerceAtLeast(1)

                for (i in 0 until frames) {
                    val env = when {
                        i < fadeSamples -> i.toFloat() / fadeSamples
                        i > frames - fadeSamples -> (frames - i).toFloat() / fadeSamples
                        else -> 1f
                    }
                    val sample = sin(2.0 * PI * freqHz * i / sampleRate) * 0.35 * env
                    pcm[i * 2] = (sample * leftGain * Short.MAX_VALUE).toInt().toShort()
                    pcm[i * 2 + 1] = (sample * rightGain * Short.MAX_VALUE).toInt().toShort()
                }

                val bufferBytes = pcm.size * 2
                val track = AudioTrack.Builder()
                    .setAudioAttributes(guidanceAudioAttributes)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
                try {
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    Thread.sleep(durationMs.toLong() + 25L)
                } finally {
                    runCatching { track.stop() }
                    track.release()
                }
            }
        }
    }

    companion object {
        private const val CONFIRM_UTTERANCE_PREFIX = "drishti-confirm-"
    }
}
