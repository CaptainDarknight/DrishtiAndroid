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
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.text.DateFormat
import java.util.Date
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
    val audio = feedback.audio
    val watch = feedback.watch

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

    fun bluetoothPermissions(): List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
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
            feedback.announce(screenMessage)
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
            feedback.announce(screenMessage)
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
        listOf(
            "please take me to ", "can you take me to ", "i want to go to ",
            "take me back to ", "take back to ", "take me to ",
            "navigate to ", "go to ", "directions to "
        ).firstOrNull { normalized.startsWith(it) }?.let { prefix ->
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
                    feedback.announce(screenMessage)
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
        val perms = buildList {
            add(Manifest.permission.CAMERA)
            if (WalkData.settings.handsFreeVoiceConfirm) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        withPermissions(perms, {
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        }) {
            permissionMessage = ""
            screenMessage = ""
            cameraOpen = true
        }
    }

    // Keep screen awake during camera obstacle scanning or active walking navigation.
    val keepScreenOn = cameraOpen || navigationDestination != null
    SideEffect {
        activity?.window?.let { window ->
            if (keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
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
            feedback = feedback,
            onClose = {
                feedback.resetSession()
                cameraOpen = false
            },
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
            feedback = feedback,
            onRequestCameraPermission = { onGranted ->
                withPermissions(listOf(Manifest.permission.CAMERA), {
                    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                }, onGranted)
            },
            onEnd = {
                context.stopService(Intent(context, WalkTrackingService::class.java))
                navigationDestination = null
                screenMessage = "Navigation ended. Your GPS path and steps remain saved on this phone."
                feedback.announce("Navigation ended.")
            },
            onRecalculate = { navigationSession++ }
        )
        return
    }

    Scaffold(
        containerColor = Background,
        bottomBar = {
            NavigationBar(containerColor = White, tonalElevation = 2.dp) {
                val labels = listOf("Home", "My Walk", "Devices", "Settings")
                val marks = listOf("⌂", "◉", "⌁", "⚙")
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
                earbudsConnected = audio.earbudsConnected,
                audioRouteLabel = audio.audioRouteLabel,
                watchConnected = watch.directBleConnected,
                watchName = watch.connectedWatchName,
                onRoute = { routeToDestination(destination) },
                onSelectRecent = { saved ->
                    destination = saved.label
                    routeToDestination(saved.query)
                },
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
                },
                onClearLog = {
                    WalkData.clearWalkLog()
                    screenMessage = WalkData.message
                }
            )
            2 -> DevicesScreen(
                modifier = Modifier.padding(padding),
                audio = audio,
                watch = watch,
                feedback = feedback,
                message = screenMessage.ifBlank { permissionMessage },
                onBluetoothSettings = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                        .onFailure { screenMessage = "Could not open Bluetooth settings." }
                },
                onNotifications = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        withPermissions(listOf(Manifest.permission.POST_NOTIFICATIONS), {
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                        }) {
                            screenMessage = "Notifications allowed. Enable Drishti mirroring in Huawei Health or your watch app."
                        }
                    } else {
                        screenMessage = "Drishti alerts are enabled. Enable mirroring in your watch companion app."
                    }
                },
                onScanWatches = {
                    withPermissions(bluetoothPermissions(), { watch.hasConnectPermission() }) {
                        watch.startBleScan()
                    }
                },
                onRefreshBonded = {
                    withPermissions(bluetoothPermissions(), { watch.hasConnectPermission() }) {
                        watch.refreshBondedWatches()
                    }
                }
            )
            else -> SettingsAndHelpScreen(
                modifier = Modifier.padding(padding),
                audio = audio,
                onRequestMic = { onGranted ->
                    withPermissions(listOf(Manifest.permission.RECORD_AUDIO), {
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    }, onGranted)
                }
            )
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
    earbudsConnected: Boolean,
    audioRouteLabel: String,
    watchConnected: Boolean,
    watchName: String,
    onRoute: () -> Unit,
    onSelectRecent: (SavedDestination) -> Unit,
    onVoice: () -> Unit,
    onSaveHome: () -> Unit,
    onGoHome: () -> Unit,
    onCamera: () -> Unit,
    onTripleTapTitle: () -> Unit
) {
    var tapCount by remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableLongStateOf(0L) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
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
                        if (tapCount >= 3) {
                            tapCount = 0
                            onTripleTapTitle()
                        }
                    }
                )
                Text(greeting(), color = Muted, fontSize = 13.sp)
            }
            Text("Developed by Agraj", color = Muted, fontSize = 11.sp, maxLines = 2)
        }

        // Audio + Watch readiness pills
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Surface(
                color = if (earbudsConnected) Color(0xFFDDF5F0) else White,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (earbudsConnected) "🎧 $audioRouteLabel" else "🔊 $audioRouteLabel",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
            Surface(
                color = if (watchConnected) Color(0xFFDDF5F0) else White,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (watchConnected) "⌚ BLE: $watchName" else "⌚ Watch: Mirror alerts",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Ready to go?", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp)
            Text("Hear spoken directions in your earbuds and path obstacle alerts.", color = Muted, fontSize = 15.sp)
        }

        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = White)) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = destination,
                    onValueChange = onDestinationChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("Destination") },
                    placeholder = { Text("Library, station, or an address") },
                    trailingIcon = {
                        TextButton(
                            onClick = onVoice,
                            modifier = Modifier.semantics { contentDescription = "Speak destination" }
                        ) { Text("🎙", fontSize = 20.sp) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onRoute() }),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Mint, cursorColor = Mint)
                )
                if (WalkData.recentDestinations.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WalkData.recentDestinations.forEach { saved ->
                            FilterChip(
                                selected = false,
                                onClick = { onSelectRecent(saved) },
                                label = { Text(saved.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                }
                PrimaryButton("Start in-app walking navigation", "↗", onRoute)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Save home", "⌂", onSaveHome, Modifier.weight(1f))
                    SecondaryButton("Go home", "↶", onGoHome, Modifier.weight(1f), enabled = home != null)
                }
                Text(
                    home?.let { "Home saved · ${"%.4f".format(it.latitude)}, ${"%.4f".format(it.longitude)}" }
                        ?: "Save your current location so Drishti can route you home later.",
                    color = Muted,
                    fontSize = 12.sp
                )
            }
        }

        Card(shape = RoundedCornerShape(25.dp), colors = CardDefaults.cardColors(containerColor = Ink)) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("◉  OBSTACLE AWARENESS", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text("Look ahead. Hear & feel your path.", color = White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Detects objects in your forward walking corridor, adjusts phone & watch vibration by closeness, and asks \"Did you get it?\"",
                    color = Color(0xFFD5D9DC),
                    fontSize = 14.sp
                )
                Button(
                    onClick = onCamera,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)
                ) { Text("Start obstacle awareness", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }

        Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = White)) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
private fun WalkScreen(
    modifier: Modifier,
    status: String,
    onStartRoute: () -> Unit,
    onCamera: () -> Unit,
    onStopWalk: () -> Unit,
    onClearLog: () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        ScreenHeader("My Walk", "◉", "Your recorded steps, GPS path, and obstacles")
        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = Ink)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (WalkData.isTracking) "WALK RECORDING" else "WALK SUMMARY",
                    color = Mint,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Text(
                    String.format(Locale.getDefault(), "%.2f km", WalkData.routeKilometers()),
                    color = White,
                    fontSize = 38.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    "GPS path saved locally · ${WalkData.route.count { it.event == null }} location points",
                    color = Color.LightGray,
                    fontSize = 14.sp
                )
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
                    notes.forEach { note ->
                        Text(
                            "${note.event} · ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(note.time))}",
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
        if (WalkData.walkHistory.isNotEmpty()) {
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = White)) {
                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("PREVIOUS WALKS", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    WalkData.walkHistory.take(5).forEach { trip ->
                        val dateText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(trip.endedAt))
                        Text(
                            String.format(
                                Locale.getDefault(),
                                "%s · %.2f km · %d steps · %d alerts",
                                dateText,
                                trip.distanceKm,
                                trip.steps,
                                trip.obstacleCount
                            ),
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
        Text(status, color = Muted, fontSize = 14.sp)
        PrimaryButton("Start obstacle awareness", "◉", onCamera)
        if (WalkData.isTracking) SecondaryButton("Stop path recording", "■", onStopWalk, Modifier.fillMaxWidth())
        else PrimaryButton("Continue walking route", "↗", onStartRoute)
        if (WalkData.route.isNotEmpty() || WalkData.walkHistory.isNotEmpty() || WalkData.steps > 0) {
            OutlinedButton(
                onClick = onClearLog,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(16.dp)
            ) { Text("Clear saved walk log") }
        }
        SafetyNote()
    }
}

@Composable
private fun DevicesScreen(
    modifier: Modifier,
    audio: GuidanceAudioController,
    watch: WatchHapticBridge,
    feedback: DetectionFeedback,
    message: String,
    onBluetoothSettings: () -> Unit,
    onNotifications: () -> Unit,
    onScanWatches: () -> Unit,
    onRefreshBonded: () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        ScreenHeader("Devices & audio", "⌁", "Earbuds and smartwatch vibration")

        InfoCard(
            "Earbuds & stereo cues",
            "Active output: ${audio.audioRouteLabel}. Directions and obstacle alerts route via Android Navigation audio so connected earbuds play clearly and duck background media."
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                PrimaryButton("Bluetooth settings", "⌁", onBluetoothSettings)
            }
            SecondaryButton(
                "Refresh earbud route",
                "🎧",
                {
                    audio.refreshAudioRoute()
                    audio.speak(
                        "Audio route is ${audio.audioRouteLabel}.",
                        priority = GuidanceAudioController.SpeechPriority.STATUS
                    )
                },
                Modifier.fillMaxWidth()
            )
        }

        InfoCard(
            "Smartwatch vibration intensity",
            watch.statusMessage
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                SecondaryButton(
                    "Test Low (Far)",
                    "∿",
                    {
                        feedback.testPhoneIntensity(high = false)
                        watch.testWatchIntensity(highIntensity = false)
                    },
                    Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        feedback.testPhoneIntensity(high = true)
                        watch.testWatchIntensity(highIntensity = true)
                    },
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = White)
                ) { Text("∿  Test High (Near)", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                SecondaryButton(
                    if (watch.isScanning) "Scanning…" else "Scan BLE watches",
                    "⌚",
                    onScanWatches,
                    Modifier.weight(1f),
                    enabled = !watch.isScanning
                )
                SecondaryButton("Paired list", "↻", onRefreshBonded, Modifier.weight(1f))
            }

            if (watch.discoveredDevices.isNotEmpty()) {
                Text("AVAILABLE DEVICES (TAP TO CONNECT BLE 0x1802)", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                watch.discoveredDevices.forEach { dev ->
                    OutlinedButton(
                        onClick = { watch.connectToWatch(dev.address, dev.name) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        val suffix = if (dev.isBonded) "Paired" else "BLE"
                        Text("${dev.name} · $suffix", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            PrimaryButton("Allow notification mirroring", "♢", onNotifications)
            Text(
                "For Huawei Watch Fit 2: pair in Huawei Health and enable Drishti under Notification Settings. Drishti uses separate Low, Medium, and High vibration channels so near objects trigger stronger alerts than far objects.",
                color = Muted,
                fontSize = 12.sp
            )
        }

        if (message.isNotBlank()) Text(message, color = Muted, fontSize = 13.sp)
        SafetyNote()
    }
}

@Composable
private fun SettingsAndHelpScreen(
    modifier: Modifier,
    audio: GuidanceAudioController,
    onRequestMic: (onGranted: () -> Unit) -> Unit
) {
    val settings = WalkData.settings
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        ScreenHeader("Settings & help", "⚙", "Tune obstacle alerts, voice & safety")

        InfoCard("Path detection sensitivity", settings.sensitivity.description) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SensitivityPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = settings.sensitivity == preset,
                        onClick = { WalkData.updateSettings { it.copy(sensitivity = preset) } },
                        label = { Text(preset.title) }
                    )
                }
            }
        }

        InfoCard("Voice & confirmation", "Configure \"Did you get it?\" prompts and earbud playback.") {
            SettingToggleRow(
                title = "Ask \"Did you get it?\"",
                subtitle = "Prompts you to confirm when a path obstacle is detected",
                checked = settings.askConfirmationPrompt,
                onCheckedChange = { enabled ->
                    WalkData.updateSettings { it.copy(askConfirmationPrompt = enabled) }
                }
            )
            SettingToggleRow(
                title = "Hands-free voice reply",
                subtitle = "Listen briefly for \"Yes\" or \"Got it\" after the alert",
                checked = settings.handsFreeVoiceConfirm,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        onRequestMic {
                            WalkData.updateSettings { it.copy(handsFreeVoiceConfirm = true) }
                        }
                    } else {
                        WalkData.updateSettings { it.copy(handsFreeVoiceConfirm = false) }
                    }
                }
            )
            SettingToggleRow(
                title = "Spatial stereo earbuds",
                subtitle = "Pans left/right alerts toward the matching earbud",
                checked = settings.spatialEarbudsPanning,
                onCheckedChange = { enabled ->
                    WalkData.updateSettings { it.copy(spatialEarbudsPanning = enabled) }
                }
            )
            SettingToggleRow(
                title = "Watch notification mirroring",
                subtitle = "Send Low/Medium/High obstacle alerts to companion watch apps",
                checked = settings.watchMirrorNotificationsEnabled,
                onCheckedChange = { enabled ->
                    WalkData.updateSettings { it.copy(watchMirrorNotificationsEnabled = enabled) }
                }
            )
            Text(
                "Speech speed: ${String.format(Locale.getDefault(), "%.2fx", settings.speechRate)}",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Slider(
                value = settings.speechRate,
                onValueChange = { rate ->
                    WalkData.updateSettings { it.copy(speechRate = rate) }
                    audio.setSpeechRate(rate)
                },
                valueRange = 0.75f..1.5f
            )
        }

        InfoCard("How Drishti works", "The on-device detector filters objects to your forward walking corridor, scales phone and watch vibration intensity by apparent closeness, speaks directional avoidance cues into your earbuds, and asks \"Did you get it?\" so you can confirm by voice or tap.") { }
        InfoCard("Routes and home", "Save home from your current GPS location; say or type \"take me back home\" to start an in-app pedestrian route with spoken turn cues and live Obstacle Guard.") { }
        InfoCard("Triple tap shortcut", "Triple-tap the DRISHTI title on the Home tab to jump straight into Obstacle Awareness.") { }

        SafetyNote()
        Text("Developed by Agraj", color = Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, fontSize = 12.sp, color = Muted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CameraScreen(
    feedback: DetectionFeedback,
    onClose: () -> Unit,
    message: String
) {
    var detections by remember { mutableStateOf(emptyList<DetectionBox>()) }
    var cameraMessage by remember { mutableStateOf("Starting camera and loading on-device object detection…") }
    val assessment = feedback.currentAssessment
    val audio = feedback.audio

    LaunchedEffect(Unit) {
        feedback.announce(
            "Obstacle awareness is on. Point the camera straight ahead. Say got it or tap confirm when an object is announced."
        )
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        ForwardPathCameraView(
            modifier = Modifier.fillMaxSize(),
            onResults = { results ->
                val forwardPathObjects = results.filter { it.overlapsForwardPath(WalkData.settings.sensitivity) }
                detections = forwardPathObjects
                feedback.onFrame(results)
            },
            onError = { cameraMessage = it },
            onReady = { cameraMessage = "Scanning your forward walking path" }
        )

        ForwardCorridorOverlay(
            modifier = Modifier.fillMaxSize(),
            detections = detections,
            activeAssessment = assessment
        )

        Column(
            Modifier
                .fillMaxSize()
                .padding(WindowInsets.systemBars.asPaddingValues())
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onClose,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = .75f))
                ) {
                    Text("×  Close", color = White, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.weight(1f))
                Surface(color = Color.Black.copy(alpha = 0.68f), shape = CircleShape) {
                    Text(
                        if (audio.earbudsConnected) "🎧 EARBUDS · LIVE" else "DRISHTI · LIVE",
                        color = Mint,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = .86f))
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val headline = assessment?.let {
                        "${it.proximity.label.uppercase(Locale.getDefault())} · ${it.box.label}"
                    } ?: "Path looks clear"
                    val detail = assessment?.shortStatus ?: cameraMessage

                    Text(
                        headline,
                        color = White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    Text(detail, color = Color(0xFFE4E8E9), fontSize = 15.sp)

                    if (audio.isListeningForConfirmation) {
                        Text(
                            "🎙 Listening… say \"Got it\" or \"Yes\" (or tap Confirm below)",
                            color = Mint,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else if (feedback.confirmationFeedback.isNotBlank()) {
                        Text(feedback.confirmationFeedback, color = Color(0xFFBDEEE5), fontSize = 12.sp)
                    }

                    if (feedback.awaitingConfirmation || assessment != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { feedback.confirmCurrentObstacle(viaVoice = false) },
                                modifier = Modifier.weight(1f).height(58.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)
                            ) {
                                Text("✓  Yes, got it", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                            }
                            OutlinedButton(
                                onClick = { feedback.repeatLastAlert() },
                                modifier = Modifier.height(58.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Text("↻ Repeat", color = White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    if (message.isNotBlank()) Text(message, color = Color(0xFFFFD08A), fontSize = 12.sp)
                    Text(
                        "Vibration & watch alerts scale by apparent size. Keep using your cane, guide dog, or mobility aid.",
                        color = Color(0xFFFFD08A),
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
fun ForwardPathCameraView(
    modifier: Modifier,
    onResults: (List<DetectionBox>) -> Unit,
    onError: (String) -> Unit,
    onReady: () -> Unit
) {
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

    LaunchedEffect(controller, lifecycleOwner, objectDetector) {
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
                        confidence = confidence,
                        trackingId = obj.trackingId
                    )
                }
                Handler(Looper.getMainLooper()).post { onResults(found) }
                val failure = result?.getThrowable(objectDetector)
                if (failure != null) {
                    Handler(Looper.getMainLooper()).post {
                        onError("The on-device detector could not analyze this frame. Close other camera apps and retry.")
                    }
                }
            }
            controller.setImageAnalysisAnalyzer(worker, analyzer)
            controller.bindToLifecycle(lifecycleOwner)
            onReady()
        } catch (_: Exception) {
            onError("Camera could not start. Allow Camera access and close other camera apps.")
        }
    }

    DisposableEffect(controller, objectDetector, worker) {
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
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFE9EDEF),
            contentColor = Ink,
            disabledContainerColor = Color(0xFFE9EDEF),
            disabledContentColor = Muted
        )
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
        "Drishti is an assistive tool, not a certified medical or navigation device. Detection can miss hazards; keep using your cane, guide dog, or usual mobility aid.",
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

private fun findCurrentLocation(context: Context, completion: (Location?) -> Unit) {
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!hasFine && !hasCoarse) {
        completion(null)
        return
    }
    val candidates = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        if (hasFine) {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        } else {
            add(LocationManager.NETWORK_PROVIDER)
        }
    }.distinct()

    val providers = candidates
        .filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
    val cached = providers.mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
        .filter { System.currentTimeMillis() - it.time < 30_000L && it.hasAccuracy() && it.accuracy <= 100f }
        .minByOrNull { it.accuracy }
    if (cached != null) {
        completion(Location(cached))
        return
    }
    if (providers.isEmpty()) {
        completion(null)
        return
    }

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
            .filter { it.hasAccuracy() && it.accuracy <= 120f }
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
                    @Suppress("OVERRIDE_DEPRECATION")
                    @Deprecated("Deprecated by Android")
                    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                }
                listeners.add(listener)
                @Suppress("DEPRECATION")
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
            receive(null)
        } catch (_: IllegalArgumentException) {
            receive(null)
        }
    }
}
