package com.agraj.drishti

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private val Ink = Color(0xFF15171A)
private val Muted = Color(0xFF687078)
private val Background = Color(0xFFF4F6F7)
private val Mint = Color(0xFF35B6A1)
private val White = Color.White

@Composable
fun DrishtiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = androidx.compose.material3.lightColorScheme(
            primary = Ink,
            secondary = Mint,
            background = Background,
            surface = White,
            onPrimary = White,
            onBackground = Ink,
            onSurface = Ink
        ),
        content = content
    )
}

@Composable
fun DrishtiApp(feedback: DetectionFeedback) {
    val context = LocalContext.current
    val activity = context as? Activity
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    var destination by rememberSaveable { mutableStateOf("") }
    var screenMessage by rememberSaveable { mutableStateOf("") }
    var permissionMessage by rememberSaveable { mutableStateOf("") }
    var navigationDestination by rememberSaveable { mutableStateOf<String?>(null) }
    var navigationLabel by rememberSaveable { mutableStateOf("") }
    var navigationSession by rememberSaveable { mutableIntStateOf(0) }
    var pendingPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingPermissionGate by remember { mutableStateOf<((Map<String, Boolean>) -> Boolean)?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val action = pendingPermissionAction
        val gate = pendingPermissionGate
        pendingPermissionAction = null
        pendingPermissionGate = null
        if (gate?.invoke(results) == true) {
            permissionMessage = ""
            screenMessage = ""
            action?.invoke()
        } else {
            permissionMessage = "Permission is off. Enable it in Android Settings to use that feature."
            screenMessage = permissionMessage
        }
    }

    fun withPermissions(
        permissions: List<String>,
        canContinue: (Map<String, Boolean>) -> Boolean,
        action: () -> Unit
    ) {
        val missing = permissions.distinct().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            action()
        } else {
            pendingPermissionAction = action
            pendingPermissionGate = canContinue
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    fun locationPermissions(): List<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun startTrackingAndNavigate(query: String, label: String) {
        try {
            if (!WalkData.isTracking) WalkData.beginTrip()
            val serviceIntent = Intent(context, WalkTrackingService::class.java).setAction(WalkTrackingService.ACTION_START)
            ContextCompat.startForegroundService(context, serviceIntent)
            navigationDestination = query
            navigationLabel = label
            navigationSession++
            screenMessage = "In-app walking guidance started. Drishti is recording your GPS path."
        } catch (_: SecurityException) {
            screenMessage = "Allow location access before starting a recorded walking route."
        } catch (_: RuntimeException) {
            screenMessage = "Could not start walk recording. Check location permissions and try again."
        }
    }

    fun routeToHome() {
        val home = WalkData.home
        if (home == null) {
            screenMessage = "Save your home location first."
            return
        }
        withPermissions(locationPermissions(), { hasLocationPermission() }) {
            startTrackingAndNavigate("${home.latitude},${home.longitude}", "Home")
        }
    }

    fun routeToDestination(rawDestination: String) {
        val query = rawDestination.trim()
        if (query.isEmpty()) {
            screenMessage = "Enter or speak a destination first."
            return
        }
        val normalized = query.lowercase(Locale.getDefault()).trim().trimEnd('.', '!', '?')
        val homeCommands = setOf(
            "home", "go home", "back home", "take me home", "take me back home",
            "take me to home", "take me back to home", "take back home", "take back to home", "navigate home"
        )
        if (normalized in homeCommands) {
            routeToHome()
            return
        }
        var cleaned = query
        listOf("please take me to ", "can you take me to ", "i want to go to ", "take me back to ", "take back to ", "take me to ", "navigate to ", "go to ", "directions to ").firstOrNull { normalized.startsWith(it) }?.let { prefix ->
            cleaned = query.drop(prefix.length).trim()
        }
        if (cleaned.equals("home", ignoreCase = true)) {
            routeToHome()
            return
        }
        withPermissions(locationPermissions(), { hasLocationPermission() }) {
            startTrackingAndNavigate(cleaned, cleaned)
        }
    }

    fun saveHomeFromLocation() {
        withPermissions(locationPermissions(), { hasLocationPermission() }) {
            screenMessage = "Finding your current location…"
            findCurrentLocation(context) { location ->
                if (location == null) {
                    screenMessage = "Could not get a GPS fix. Move outdoors, check Location Services, and try again."
                } else {
                    WalkData.saveHome(location)
                    screenMessage = "Home saved on this phone."
                }
            }
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !spoken.isNullOrBlank()) {
            destination = spoken
            routeToDestination(spoken)
        } else if (result.resultCode == Activity.RESULT_OK) {
            screenMessage = "I didn’t catch a destination. Try again or type one."
        }
    }

    fun startVoiceSearch() {
        withPermissions(listOf(Manifest.permission.RECORD_AUDIO), {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Where would you like to walk?")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            runCatching { speechLauncher.launch(intent) }
                .onFailure { screenMessage = "Voice search is unavailable. Type your destination instead." }
        }
    }

    fun openCamera() {
        withPermissions(listOf(Manifest.permission.CAMERA), {
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        }) {
            permissionMessage = ""
            screenMessage = ""
            cameraOpen = true
        }
    }

    SideEffect {
        activity?.window?.let { window ->
            val bars = WindowInsetsCompat.Type.systemBars()
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            if (cameraOpen) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(bars)
            } else {
                controller.show(bars)
            }
        }
    }

    if (cameraOpen) {
        CameraScreen(
            onClose = { cameraOpen = false },
            onDetectionFrame = feedback::onFrame,
            onAnnounce = feedback::announce,
            message = permissionMessage
        )
        return
    }

    val routeDestination = navigationDestination
    if (routeDestination != null) {
        WalkingNavigationScreen(
            destination = routeDestination,
            destinationLabel = navigationLabel,
            session = navigationSession,
            currentLocation = WalkData.lastLocation,
            onEnd = {
                context.stopService(Intent(context, WalkTrackingService::class.java))
                navigationDestination = null
                screenMessage = "Navigation ended. Your GPS path and steps remain saved on this phone."
            },
            onRecalculate = { navigationSession++ }
        )
        return
    }

    Scaffold(
        containerColor = Background,
        bottomBar = {
            NavigationBar(containerColor = White, tonalElevation = 2.dp) {
                val labels = listOf("Home", "My Walk", "Devices", "Help")
                val marks = listOf("⌂", "◉", "⌁", "?")
                labels.forEachIndexed { index, label ->
                    NavigationBarItem(
                        selected = activeTab == index,
                        onClick = { activeTab = index },
                        icon = { Text(marks[index], fontSize = 20.sp, fontWeight = FontWeight.Bold) },
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
        }
    ) { padding ->
        when (activeTab) {
            0 -> HomeScreen(
                modifier = Modifier.padding(padding),
                destination = destination,
                onDestinationChange = { destination = it },
                status = screenMessage.ifBlank { permissionMessage.ifBlank { WalkData.message } },
                home = WalkData.home,
                onRoute = { routeToDestination(destination) },
                onVoice = ::startVoiceSearch,
                onSaveHome = ::saveHomeFromLocation,
                onGoHome = ::routeToHome,
                onCamera = ::openCamera,
                onTripleTapTitle = ::openCamera
            )
            1 -> WalkScreen(
                modifier = Modifier.padding(padding),
                status = screenMessage.ifBlank { permissionMessage.ifBlank { WalkData.message } },
                onStartRoute = { routeToDestination(destination) },
                onCamera = ::openCamera,
                onStopWalk = {
                    context.stopService(Intent(context, WalkTrackingService::class.java))
                    screenMessage = "Walk paused. Your GPS path and steps remain saved on this phone."
                }
            )
            2 -> DevicesScreen(
                modifier = Modifier.padding(padding),
                message = screenMessage.ifBlank { permissionMessage },
                onBluetooth = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                        .onFailure { screenMessage = "Could not open Bluetooth settings." }
                },
                onNotifications = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        withPermissions(listOf(Manifest.permission.POST_NOTIFICATIONS), {
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                        }) { screenMessage = "Allow Drishti alerts in Android notification settings so a paired watch can mirror them." }
                    } else screenMessage = "Drishti can send alerts. Watch mirroring depends on your watch companion app."
                },
                onTestPulse = feedback::testPulse
            )
            else -> HelpScreen(modifier = Modifier.padding(padding))
        }
    }
}

@Composable
private fun HomeScreen(
    modifier: Modifier,
    destination: String,
    onDestinationChange: (String) -> Unit,
    status: String,
    home: RoutePoint?,
    onRoute: () -> Unit,
    onVoice: () -> Unit,
    onSaveHome: () -> Unit,
    onGoHome: () -> Unit,
    onCamera: () -> Unit,
    onTripleTapTitle: () -> Unit
) {
    var tapCount by remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableStateOf(0L) }
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(color = Ink, shape = CircleShape, modifier = Modifier.size(48.dp)) {
                Box(contentAlignment = Alignment.Center) { Text("◉", color = Mint, fontSize = 25.sp, fontWeight = FontWeight.Black) }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "DRISHTI",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.1.sp,
                    modifier = Modifier.clickable {
                        val now = android.os.SystemClock.elapsedRealtime()
                        tapCount = if (now - lastTap < 650) tapCount + 1 else 1
                        lastTap = now
                        if (tapCount >= 3) { tapCount = 0; onTripleTapTitle() }
                    }
                )
                Text(greeting(), color = Muted, fontSize = 13.sp)
            }
            Text("Developed by Agraj", color = Muted, fontSize = 11.sp, maxLines = 2)
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Ready to go?", fontSize = 31.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp)
            Text("Choose a place or head back to your saved home.", color = Muted, fontSize = 15.sp)
        }

        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = White)) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                OutlinedTextField(
                    value = destination,
                    onValueChange = onDestinationChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("Destination") },
                    placeholder = { Text("Library, station, or an address") },
                    trailingIcon = {
                        TextButton(onClick = onVoice) { Text("🎙", fontSize = 20.sp) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onRoute() }),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Mint, cursorColor = Mint)
                )
                PrimaryButton("Start in-app walking navigation", "↗", onRoute)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Save home", "⌂", onSaveHome, Modifier.weight(1f))
                    SecondaryButton("Go home", "↶", onGoHome, Modifier.weight(1f), enabled = home != null)
                }
                Text(
                    home?.let { "Home is saved on this phone · ${"%.4f".format(it.latitude)}, ${"%.4f".format(it.longitude)}" }
                        ?: "Save your current location so Drishti can route you home later.",
                    color = Muted,
                    fontSize = 12.sp
                )
            }
        }

        Card(shape = RoundedCornerShape(25.dp), colors = CardDefaults.cardColors(containerColor = Ink)) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("◉  OBSTACLE AWARENESS", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text("Look ahead. Hear the cue.", color = White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Live camera detection, direction cues, and vibration alerts.", color = Color(0xFFD5D9DC), fontSize = 14.sp)
                Button(
                    onClick = onCamera,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)
                ) { Text("Start obstacle awareness", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }

        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = White)) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                Text("TODAY’S WALK", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricTile("${WalkData.steps}", "Steps", Modifier.weight(1f))
                    MetricTile(String.format(Locale.getDefault(), "%.2f km", WalkData.routeKilometers()), "Recorded path", Modifier.weight(1f))
                }
                Text(status, color = Muted, fontSize = 13.sp)
            }
        }
        SafetyNote()
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun WalkScreen(modifier: Modifier, status: String, onStartRoute: () -> Unit, onCamera: () -> Unit, onStopWalk: () -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ScreenHeader("My Walk", "◉", "Your recorded steps and GPS path")
        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = Ink)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (WalkData.isTracking) "WALK RECORDING" else "WALK SUMMARY", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(String.format(Locale.getDefault(), "%.2f km", WalkData.routeKilometers()), color = White, fontSize = 38.sp, fontWeight = FontWeight.ExtraBold)
        Text("GPS path saved locally · ${WalkData.route.count { it.event == null }} location points", color = Color.LightGray, fontSize = 14.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricTile("${WalkData.steps}", "Steps", Modifier.weight(1f))
            MetricTile("${WalkData.route.count { it.event == null }}", "GPS points", Modifier.weight(1f))
        }
        val notes = WalkData.route.filter { it.event != null }.takeLast(5).asReversed()
        if (notes.isNotEmpty()) {
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = White)) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("RECENT OBSTACLE NOTES", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    notes.forEach { note -> Text("${note.event} · ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(note.time))}", fontSize = 14.sp) }
                }
            }
        }
        Text(status, color = Muted, fontSize = 14.sp)
        PrimaryButton("Start obstacle awareness", "◉", onCamera)
        if (WalkData.isTracking) SecondaryButton("Stop path recording", "■", onStopWalk, Modifier.fillMaxWidth())
        else PrimaryButton("Continue walking route", "↗", onStartRoute)
        SafetyNote()
    }
}

@Composable
private fun DevicesScreen(modifier: Modifier, message: String, onBluetooth: () -> Unit, onNotifications: () -> Unit, onTestPulse: () -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        ScreenHeader("Devices & audio", "⌁", "Earbuds and wearable alerts")
        InfoCard("Bluetooth earbuds", "Pair earbuds in Android Bluetooth settings. Spoken cues use the phone’s active audio route, including connected earbuds.") {
            PrimaryButton("Open Bluetooth settings", "⌁", onBluetooth)
        }
        InfoCard("Huawei Watch Fit 2", "Pair the Fit 2 through Huawei Health, then allow Drishti notifications in Android and enable notification sync in Huawei Health. The watch may mirror obstacle alerts.") {
            PrimaryButton("Enable notification alerts", "♢", onNotifications)
            SecondaryButton("Test phone vibration", "∿", onTestPulse, Modifier.fillMaxWidth())
            Text("Drishti can vibrate the phone. It cannot directly control a Fit 2 vibration motor; mirroring and timing depend on Huawei Health and watch settings.", color = Muted, fontSize = 12.sp)
        }
        InfoCard("Other wearables", "Wear OS and other watches use their own pairing apps. Notification mirroring depends on the companion app. Drishti does not create a universal direct watch pairing.") { }
        if (message.isNotBlank()) Text(message, color = Muted, fontSize = 13.sp)
        SafetyNote()
    }
}

@Composable
private fun HelpScreen(modifier: Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        ScreenHeader("Help & safety", "?", "Use Drishti as an assistive tool")
        InfoCard("Routes and home", "Maps and walking guidance stay inside Drishti. Save home from your current GPS location; say or type “take me back home” to start an accessible pedestrian route with spoken turn cues.") { }
        InfoCard("AI object detection", "The on-device model can detect up to five visible objects per frame, then Drishti alerts only for boxes that overlap the central forward-path corridor. Its labels are broad and it can miss hazards or misjudge closeness. Keep using your cane, guide dog, or other usual mobility aid.") { }
        InfoCard("Path recording", "When a route starts, Android keeps a location foreground service running while Drishti is open or in the background. Steps use the phone’s step sensor when available and permitted. Recorded path points stay on this phone.") { }
        InfoCard("Map and guidance", "The in-app map uses OpenStreetMap tiles. Route calculation sends your start and destination coordinates to a public Valhalla demo service. GPS and route data can be wrong, and public routing may be unavailable.") { }
        InfoCard("Vibration range", "Haptic strength increases with the detected object's apparent camera-frame size. This is only a rough visual closeness cue: the camera does not measure distance, and objects can be missed or misjudged.") { }
        InfoCard("Triple tap", "Triple tap the DRISHTI title while this app is open to start obstacle awareness. Android apps cannot reliably monitor the phone’s power button.") { }
        SafetyNote()
        Text("Developed by Agraj", color = Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun CameraScreen(onClose: () -> Unit, onDetectionFrame: (List<DetectionBox>) -> Unit, onAnnounce: (String) -> Unit, message: String) {
    var detections by remember { mutableStateOf(emptyList<DetectionBox>()) }
    var cameraMessage by remember { mutableStateOf("Starting camera and loading on-device object detection…") }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        onAnnounce("Obstacle awareness is on. Point the camera straight ahead. Alerts focus on the central path; side objects are filtered out.")
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        CameraPreview(
            modifier = Modifier.fillMaxSize(),
            onResults = { results ->
                val forwardPathObjects = results.filter(DetectionBox::overlapsForwardPath)
                detections = forwardPathObjects
                onDetectionFrame(forwardPathObjects)
            },
            onError = { cameraMessage = it },
            onReady = { cameraMessage = "Scanning with the on-device model" }
        )
        Canvas(Modifier.fillMaxSize()) {
            val forwardPathGuide = Path().apply {
                moveTo(size.width * 0.32f, size.height * 0.20f)
                lineTo(size.width * 0.68f, size.height * 0.20f)
                lineTo(size.width * 0.84f, size.height)
                lineTo(size.width * 0.16f, size.height)
                close()
            }
            drawPath(
                path = forwardPathGuide,
                color = Mint.copy(alpha = 0.34f),
                style = Stroke(width = 3.dp.toPx())
            )
            detections.forEach { result ->
                val rectLeft = result.left * size.width
                val rectTop = result.top * size.height
                val rectWidth = (result.right - result.left).coerceAtLeast(0f) * size.width
                val rectHeight = (result.bottom - result.top).coerceAtLeast(0f) * size.height
                drawRoundRect(
                    color = Mint,
                    topLeft = Offset(rectLeft, rectTop),
                    size = Size(rectWidth, rectHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(18f, 18f),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        Column(Modifier.fillMaxSize().padding(WindowInsets.systemBars.asPaddingValues()).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onClose, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = .72f))) {
                    Text("×  Close", color = White, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.weight(1f))
                Text("DRISHTI · LIVE", color = White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = .82f))) {
                Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val main = detections.maxByOrNull { it.area }
                    Text(main?.let { "Possible ${it.label}" } ?: "Scanning the path", color = White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(main?.let { "${proximityDescription(it)} · ${directionFor(it)}" } ?: cameraMessage, color = Color(0xFFE4E8E9), fontSize = 14.sp)
                    if (message.isNotBlank()) Text(message, color = Color(0xFFFFD08A), fontSize = 12.sp)
                    Text("Haptic level follows apparent box size. It is not a measured distance.", color = Color(0xFFFFD08A), fontSize = 12.sp)
                    Text("It can miss hazards and doesn’t recognize every object. First use may need internet to load the detector. Keep using your usual mobility aid.", color = Color(0xFFFFD08A), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun CameraPreview(modifier: Modifier, onResults: (List<DetectionBox>) -> Unit, onError: (String) -> Unit, onReady: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewReference = remember { AtomicReference<PreviewView?>(null) }
    val worker = remember { Executors.newSingleThreadExecutor() }
    val controller = remember { LifecycleCameraController(context) }
    val options = remember {
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()
    }
    val objectDetector = remember { ObjectDetection.getClient(options) }
    val analysisExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                this.controller = controller
                previewReference.set(this)
            }
        },
        update = { view ->
            if (view.controller !== controller) view.controller = controller
            previewReference.set(view)
        }
    )

    androidx.compose.runtime.LaunchedEffect(controller, lifecycleOwner, objectDetector) {
        try {
            controller.cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            controller.imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            val analyzer = MlKitAnalyzer(
                listOf(objectDetector),
                ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
                analysisExecutor
            ) { result ->
                val view = previewReference.get()
                val width = (view?.width ?: 1).toFloat().coerceAtLeast(1f)
                val height = (view?.height ?: 1).toFloat().coerceAtLeast(1f)
                val found = result?.getValue(objectDetector).orEmpty().map { obj ->
                    val rect = obj.boundingBox
                    val label = obj.labels.firstOrNull()?.text ?: "possible obstacle"
                    val confidence = obj.labels.firstOrNull()?.confidence ?: 0f
                    DetectionBox(
                        label = label,
                        left = (rect.left / width).coerceIn(0f, 1f),
                        top = (rect.top / height).coerceIn(0f, 1f),
                        right = (rect.right / width).coerceIn(0f, 1f),
                        bottom = (rect.bottom / height).coerceIn(0f, 1f),
                        confidence = confidence
                    )
                }
                android.os.Handler(Looper.getMainLooper()).post { onResults(found) }
                val failure = result?.getThrowable(objectDetector)
                if (failure != null) android.os.Handler(Looper.getMainLooper()).post {
                    onError("The on-device detector could not analyze this frame. Close other camera apps and retry.")
                }
            }
            controller.setImageAnalysisAnalyzer(worker, analyzer)
            controller.bindToLifecycle(lifecycleOwner)
            onReady()
        } catch (_: Exception) {
            onError("Camera could not start. Allow Camera access and close other camera apps.")
        }
    }

    androidx.compose.runtime.DisposableEffect(controller, objectDetector, worker) {
        onDispose {
            runCatching { controller.clearImageAnalysisAnalyzer() }
            runCatching { controller.unbind() }
            worker.shutdown()
            objectDetector.close()
        }
    }
}

@Composable
private fun PrimaryButton(text: String, mark: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(17.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = White)
    ) {
        Text("$mark  $text", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

@Composable
private fun SecondaryButton(text: String, mark: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        modifier = modifier.height(52.dp),
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE9EDEF), contentColor = Ink, disabledContainerColor = Color(0xFFE9EDEF), disabledContentColor = Muted)
    ) {
        Text("$mark  $text", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
private fun MetricTile(value: String, title: String, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(19.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF4F6F7))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, fontSize = 12.sp, color = Muted)
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(23.dp), colors = CardDefaults.cardColors(containerColor = White)) {
        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(body, color = Muted, fontSize = 14.sp)
            content()
        }
    }
}

@Composable
private fun ScreenHeader(title: String, mark: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(mark, color = Mint, fontSize = 25.sp, fontWeight = FontWeight.Black)
            Text(title, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold)
        }
        Text(subtitle, color = Muted, fontSize = 14.sp)
    }
}

@Composable
private fun SafetyNote() {
    Text(
        "Drishti is an assistive prototype, not a certified navigation device. Detection can miss hazards; keep using your usual mobility aid.",
        color = Muted,
        fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp)
    )
}

private fun greeting(): String {
    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    return when {
        hour < 12 -> "Good morning"
        hour < 17 -> "Good afternoon"
        else -> "Good evening"
    }
}

private fun directionFor(box: DetectionBox): String = when {
    box.centerX < 0.38f -> "Possible object to your left · listen for the spoken cue"
    box.centerX > 0.62f -> "Possible object to your right · listen for the spoken cue"
    else -> "Possible object ahead · listen for the spoken cue"
}

private fun proximityDescription(box: DetectionBox): String = when {
    box.area >= 0.24f -> "Appears very close · strongest vibration"
    box.area >= 0.12f -> "Appears close · strong vibration"
    box.area >= 0.04f -> "Medium visual size · medium vibration"
    else -> "Small visual size · light vibration"
}

private fun findCurrentLocation(context: Context, completion: (Location?) -> Unit) {
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!hasFine && !hasCoarse) { completion(null); return }
    val candidates = if (hasFine) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        else listOf(LocationManager.NETWORK_PROVIDER)
    val providers = candidates
        .filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
    val cached = providers.mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
        .filter { System.currentTimeMillis() - it.time < 30_000L && it.hasAccuracy() && it.accuracy <= 100f }
        .minByOrNull { it.accuracy }
    if (cached != null) { completion(Location(cached)); return }
    if (providers.isEmpty()) { completion(null); return }

    val finished = AtomicBoolean(false)
    val remaining = java.util.concurrent.atomic.AtomicInteger(providers.size)
    val best = AtomicReference<Location?>(null)
    val handler = Handler(Looper.getMainLooper())
    val signals = mutableListOf<CancellationSignal>()
    val listeners = mutableListOf<LocationListener>()
    lateinit var timeout: Runnable

    fun finish(candidate: Location?) {
        if (!finished.compareAndSet(false, true)) return
        handler.removeCallbacks(timeout)
        signals.forEach { runCatching { it.cancel() } }
        listeners.forEach { listener -> runCatching { manager.removeUpdates(listener) } }
        val mostAccurate = listOfNotNull(best.get(), candidate)
            .filter { it.hasAccuracy() && it.accuracy <= 100f }
            .minByOrNull { it.accuracy }
        completion(mostAccurate?.let { Location(it) })
    }

    fun receive(location: Location?) {
        if (finished.get()) return
        if (location != null && location.hasAccuracy()) {
            val previous = best.get()
            if (previous == null || !previous.hasAccuracy() || location.accuracy < previous.accuracy) {
                best.set(Location(location))
            }
            if (location.accuracy <= 100f) {
                handler.postDelayed({ finish(best.get()) }, 1_200L)
            }
        }
        if (remaining.decrementAndGet() == 0) finish(best.get())
    }

    timeout = Runnable { finish(best.get()) }
    handler.postDelayed(timeout, 18_000L)
    providers.forEach { provider ->
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val signal = CancellationSignal()
                signals.add(signal)
                manager.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context), ::receive)
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) = receive(location)
                    override fun onProviderEnabled(provider: String) = Unit
                    override fun onProviderDisabled(provider: String) = Unit
                    @Deprecated("Deprecated by Android")
                    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                }
                listeners.add(listener)
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
            receive(null)
        } catch (_: IllegalArgumentException) {
            receive(null)
        }
    }
}
