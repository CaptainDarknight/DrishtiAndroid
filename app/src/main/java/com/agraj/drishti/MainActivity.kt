package com.agraj.drishti

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    private lateinit var audioController: GuidanceAudioController
    private lateinit var watchBridge: WatchHapticBridge
    private lateinit var feedback: DetectionFeedback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WalkData.initialize(applicationContext)
        audioController = GuidanceAudioController(this).apply {
            setSpeechRate(WalkData.settings.speechRate)
        }
        watchBridge = WatchHapticBridge(this)
        feedback = DetectionFeedback(this, audioController, watchBridge)
        enableEdgeToEdge()
        setContent {
            DrishtiTheme {
                DrishtiApp(feedback = feedback)
            }
        }
    }

    override fun onDestroy() {
        if (::watchBridge.isInitialized) watchBridge.close()
        if (::audioController.isInitialized) audioController.close()
        super.onDestroy()
    }
}
