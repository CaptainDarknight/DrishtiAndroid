package com.agraj.drishti

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    private lateinit var feedback: DetectionFeedback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WalkData.initialize(applicationContext)
        feedback = DetectionFeedback(this)
        enableEdgeToEdge()
        setContent {
            DrishtiTheme {
                DrishtiApp(feedback = feedback)
            }
        }
    }

    override fun onDestroy() {
        if (::feedback.isInitialized) feedback.close()
        super.onDestroy()
    }
}
