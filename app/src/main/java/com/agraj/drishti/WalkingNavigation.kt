package com.agraj.drishti

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Build
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private const val ROUTING_URL = "https://valhalla1.openstreetmap.de/route"
private const val NOMINATIM_URL = "https://nominatim.openstreetmap.org/search"
private val NavigationInk = Color(0xFF15171A)
private val NavigationMuted = Color(0xFF687078)
private val NavigationMint = Color(0xFF35B6A1)
private val NavigationWhite = Color.White

data class MapCoordinate(val latitude: Double, val longitude: Double)

data class WalkingManeuver(
    val instruction: String,
    val verbalAlert: String,
    val verbalInstruction: String,
    val shapeIndex: Int
)

data class WalkingRoutePlan(
    val destinationLabel: String,
    val points: List<MapCoordinate>,
    val maneuvers: List<WalkingManeuver>,
    val cumulativeMeters: List<Double>,
    val totalMeters: Double
)

object WalkingRouteService {
    suspend fun plan(context: Context, origin: Location, destination: String): WalkingRoutePlan =
        withContext(Dispatchers.IO) {
            val target = resolveDestination(context, origin, destination)
            val directDistance = FloatArray(1)
            Location.distanceBetween(origin.latitude, origin.longitude, target.latitude, target.longitude, directDistance)
            if (directDistance[0] <= 25f) {
                val points = listOf(
                    MapCoordinate(origin.latitude, origin.longitude),
                    MapCoordinate(target.latitude, target.longitude)
                )
                return@withContext WalkingRoutePlan(
                    destination,
                    points,
                    emptyList(),
                    listOf(0.0, directDistance[0].toDouble()),
                    directDistance[0].toDouble()
                )
            }
            val request = JSONObject()
                .put(
                    "locations",
                    JSONArray()
                        .put(JSONObject().put("lat", origin.latitude).put("lon", origin.longitude))
                        .put(JSONObject().put("lat", target.latitude).put("lon", target.longitude))
                )
                .put("costing", "pedestrian")
                .put("costing_options", JSONObject().put("pedestrian", JSONObject().put("type", "blind")))
                .put("directions_type", "instructions")
                .put("units", "kilometers")
                .put("language", Locale.getDefault().toLanguageTag())

            val connection = (URL(ROUTING_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 25_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "DrishtiAndroid/1.0 (walking accessibility app)")
                setRequestProperty("X-Client-Id", "drishti-android-agraj")
            }
            try {
                connection.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
                val responseCode = connection.responseCode
                val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (responseCode !in 200..299) {
                    val reason = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                    throw IOException(reason.ifBlank { "Walking route service returned HTTP $responseCode." })
                }
                parseRoute(JSONObject(body), destination)
            } finally {
                connection.disconnect()
            }
        }

    private suspend fun resolveDestination(
        context: Context,
        origin: Location,
        query: String
    ): MapCoordinate {
        val pieces = query.split(',', limit = 2)
        if (pieces.size == 2) {
            val latitude = pieces[0].trim().toDoubleOrNull()
            val longitude = pieces[1].trim().toDoubleOrNull()
            if (latitude != null && longitude != null && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                return MapCoordinate(latitude, longitude)
            }
        }

        val androidMatch = geocodeWithAndroid(context, query)
        if (androidMatch != null) return androidMatch

        val nominatimMatch = geocodeWithNominatim(origin, query)
        if (nominatimMatch != null) return nominatimMatch

        throw IOException("I couldn’t find \"$query\". Try a nearby street, landmark, or full address.")
    }

    private suspend fun geocodeWithAndroid(context: Context, query: String): MapCoordinate? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        return runCatching {
            val addresses: List<Address> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                withTimeoutOrNull(6_000L) {
                    suspendCancellableCoroutine { cont ->
                        geocoder.getFromLocationName(query, 1) { list ->
                            if (cont.isActive) cont.resume(list)
                        }
                    }
                }.orEmpty()
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocationName(query, 1).orEmpty()
            }
            addresses.firstOrNull()?.let { MapCoordinate(it.latitude, it.longitude) }
        }.getOrNull()
    }

    private fun geocodeWithNominatim(origin: Location, query: String): MapCoordinate? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val left = origin.longitude - 0.35
        val right = origin.longitude + 0.35
        val top = origin.latitude + 0.35
        val bottom = origin.latitude - 0.35
        val url = "$NOMINATIM_URL?format=jsonv2&limit=1&q=$encoded&viewbox=$left,$top,$right,$bottom"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", "DrishtiAndroid/1.0 (walking accessibility app)")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val results = JSONArray(body)
            if (results.length() == 0) return null
            val first = results.getJSONObject(0)
            val lat = first.optString("lat").toDoubleOrNull() ?: return null
            val lon = first.optString("lon").toDoubleOrNull() ?: return null
            MapCoordinate(lat, lon)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun parseRoute(response: JSONObject, destination: String): WalkingRoutePlan {
        val trip = response.optJSONObject("trip") ?: throw IOException("The walking route service returned no route.")
        val legs = trip.optJSONArray("legs") ?: throw IOException("The walking route has no directions.")
        if (legs.length() == 0) throw IOException("The walking route has no directions.")
        val firstLeg = legs.getJSONObject(0)
        val shape = firstLeg.optString("shape")
        val points = decodePolyline6(shape)
        if (points.size < 2) throw IOException("The route shape was empty. Try a closer destination.")

        val maneuversJson = firstLeg.optJSONArray("maneuvers") ?: JSONArray()
        val maneuvers = buildList {
            for (index in 0 until maneuversJson.length()) {
                val item = maneuversJson.optJSONObject(index) ?: continue
                val instruction = item.optString("instruction").trim()
                if (instruction.isBlank()) continue
                add(
                    WalkingManeuver(
                        instruction = instruction,
                        verbalAlert = item.optString("verbal_transition_alert_instruction").trim(),
                        verbalInstruction = item.optString("verbal_pre_transition_instruction").trim(),
                        shapeIndex = item.optInt("begin_shape_index", 0).coerceIn(0, points.lastIndex)
                    )
                )
            }
        }
        val cumulative = cumulativeDistances(points)
        val summary = trip.optJSONObject("summary")
        val totalMeters = summary?.optDouble("length", 0.0)?.times(1000.0)
            ?.takeIf { it > 0.0 } ?: cumulative.last()
        return WalkingRoutePlan(destination, points, maneuvers, cumulative, totalMeters)
    }

    private fun decodePolyline6(encoded: String): List<MapCoordinate> {
        val points = ArrayList<MapCoordinate>()
        var cursor = 0
        var latitude = 0
        var longitude = 0
        while (cursor < encoded.length) {
            var result = 0
            var shift = 0
            var byte: Int
            do {
                if (cursor >= encoded.length) throw IOException("The route geometry was incomplete.")
                byte = encoded[cursor++].code - 63
                result = result or ((byte and 0x1f) shl shift)
                shift += 5
            } while (byte >= 0x20)
            latitude += if ((result and 1) != 0) (result shr 1).inv() else result shr 1

            result = 0
            shift = 0
            do {
                if (cursor >= encoded.length) throw IOException("The route geometry was incomplete.")
                byte = encoded[cursor++].code - 63
                result = result or ((byte and 0x1f) shl shift)
                shift += 5
            } while (byte >= 0x20)
            longitude += if ((result and 1) != 0) (result shr 1).inv() else result shr 1
            points.add(MapCoordinate(latitude / 1_000_000.0, longitude / 1_000_000.0))
        }
        return points
    }

    private fun cumulativeDistances(points: List<MapCoordinate>): List<Double> {
        val result = ArrayList<Double>(points.size)
        result.add(0.0)
        val distance = FloatArray(1)
        for (index in 1 until points.size) {
            val previous = points[index - 1]
            val current = points[index]
            Location.distanceBetween(previous.latitude, previous.longitude, current.latitude, current.longitude, distance)
            result.add(result.last() + distance[0])
        }
        return result
    }
}

@Composable
fun WalkingNavigationScreen(
    destination: String,
    destinationLabel: String,
    session: Int,
    currentLocation: Location?,
    feedback: DetectionFeedback,
    onRequestCameraPermission: (onGranted: () -> Unit) -> Unit,
    onEnd: () -> Unit,
    onRecalculate: () -> Unit
) {
    val context = LocalContext.current
    val audio = feedback.audio
    var route by remember(session) { mutableStateOf<WalkingRoutePlan?>(null) }
    var status by remember(session) { mutableStateOf("Getting your location for an accessible walking route…") }
    var guidanceText by remember(session) { mutableStateOf("Route guidance will be spoken in your earbuds when ready.") }
    var voiceEnabled by remember(session) { mutableStateOf(true) }
    var obstacleGuardEnabled by remember {
        mutableStateOf(
            WalkData.settings.obstacleGuardDuringNav &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraMessage by remember { mutableStateOf("Obstacle Guard ready") }
    var navDetections by remember { mutableStateOf(emptyList<DetectionBox>()) }

    var progressIndex by remember(session) { mutableIntStateOf(0) }
    var nextManeuverIndex by remember(session) { mutableIntStateOf(0) }
    var lastPreAlert by remember(session) { mutableIntStateOf(-1) }
    var lastTurnAlert by remember(session) { mutableIntStateOf(-1) }
    var arrivalAnnounced by remember(session) { mutableStateOf(false) }
    var offRouteSinceMs by remember(session) { mutableStateOf<Long?>(null) }
    var offRouteAnnounced by remember(session) { mutableStateOf(false) }
    var remainingMeters by remember(session) { mutableStateOf<Double?>(null) }
    var mapView by remember { mutableStateOf<WebView?>(null) }
    var mapReady by remember { mutableStateOf(false) }

    val currentLocationState by rememberUpdatedState(currentLocation)

    DisposableEffect(Unit) {
        onDispose {
            feedback.resetSession()
        }
    }

    fun speakTurn(message: String, pan: Float = 0f, forceFlush: Boolean = false) {
        if (!voiceEnabled || message.isBlank()) return
        audio.speak(
            text = message,
            priority = if (forceFlush) {
                GuidanceAudioController.SpeechPriority.STATUS
            } else {
                GuidanceAudioController.SpeechPriority.NAVIGATION
            },
            pan = pan
        )
    }

    LaunchedEffect(destination, session) {
        route = null
        remainingMeters = null
        arrivalAnnounced = false
        status = "Getting your location for an accessible walking route…"
        val origin = withTimeoutOrNull<Location?>(22_000L) {
            repeat(30) { attempt ->
                val latest = WalkData.lastLocation
                val maxAge = if (attempt < 14) 30_000L else 120_000L
                val maxAccuracy = if (attempt < 14) 100f else 180f
                if (latest != null && System.currentTimeMillis() - latest.time < maxAge && latest.accuracy <= maxAccuracy) {
                    return@withTimeoutOrNull Location(latest)
                }
                delay(700L)
            }
            null
        }
        if (origin == null) {
            status = "Couldn’t get a fresh location. Move near a window or outdoors, then tap Recalculate."
            guidanceText = status
            speakTurn(status, forceFlush = true)
            return@LaunchedEffect
        }
        status = "Calculating accessible pedestrian route…"
        val routeTargetSpeech = if (audio.earbudsConnected) {
            "Finding your walking route to $destinationLabel through your earbuds."
        } else {
            "Finding your walking route to $destinationLabel."
        }
        guidanceText = routeTargetSpeech
        speakTurn(routeTargetSpeech, forceFlush = true)
        try {
            val result = WalkingRouteService.plan(context.applicationContext, origin, destination)
            route = result
            remainingMeters = result.totalMeters
            WalkData.recordRecentDestination(destinationLabel, destination)
            status = "Walking route ready · GPS & step recording active"
            val first = result.maneuvers.firstOrNull()?.instruction ?: "Continue along the route."
            guidanceText = "Walking route to $destinationLabel. ${formatDistance(result.totalMeters)}. First: $first"
            speakTurn(guidanceText, pan = turnPanFor(first))
        } catch (error: Exception) {
            status = error.message?.takeIf { it.isNotBlank() } ?: "Couldn’t calculate this route. Check your connection and try again."
            guidanceText = status
            speakTurn(status, forceFlush = true)
        }
    }

    LaunchedEffect(route, currentLocationState?.time, voiceEnabled) {
        val plan = route ?: return@LaunchedEffect
        val location = currentLocationState ?: return@LaunchedEffect
        if (plan.points.isEmpty()) return@LaunchedEffect

        val closestIndex = plan.points.indices.minByOrNull { index ->
            val point = plan.points[index]
            val distance = FloatArray(1)
            Location.distanceBetween(location.latitude, location.longitude, point.latitude, point.longitude, distance)
            distance[0]
        } ?: 0
        progressIndex = maxOf(progressIndex, closestIndex)
        val progressMeters = plan.cumulativeMeters[progressIndex.coerceIn(0, plan.cumulativeMeters.lastIndex)]
        val closestPoint = plan.points[progressIndex.coerceIn(0, plan.points.lastIndex)]
        val lateralDistance = FloatArray(1)
        Location.distanceBetween(location.latitude, location.longitude, closestPoint.latitude, closestPoint.longitude, lateralDistance)

        val now = System.currentTimeMillis()
        if (lateralDistance[0] > 42f) {
            if (offRouteSinceMs == null) offRouteSinceMs = now
            if (!offRouteAnnounced) {
                offRouteAnnounced = true
                guidanceText = "You may be off the planned path. Stop somewhere safe."
                speakTurn("You seem off route. Stop somewhere safe. Recalculating in a moment.", forceFlush = true)
            } else if (now - (offRouteSinceMs ?: now) > 10_000L) {
                offRouteSinceMs = null
                onRecalculate()
                return@LaunchedEffect
            }
        } else if (lateralDistance[0] <= 28f) {
            offRouteSinceMs = null
            offRouteAnnounced = false
        }

        val totalRemaining = (plan.totalMeters - progressMeters).coerceAtLeast(0.0)
        remainingMeters = totalRemaining
        if (totalRemaining <= 18.0) {
            guidanceText = "You are near $destinationLabel. Stop somewhere safe and check your surroundings."
            if (!arrivalAnnounced) {
                arrivalAnnounced = true
                speakTurn(guidanceText, forceFlush = true)
            }
            return@LaunchedEffect
        }

        while (nextManeuverIndex < plan.maneuvers.size &&
            plan.maneuvers[nextManeuverIndex].shapeIndex < progressIndex - 2
        ) {
            nextManeuverIndex++
        }
        val maneuver = plan.maneuvers.getOrNull(nextManeuverIndex)
        if (maneuver == null) {
            guidanceText = "Continue along the route for ${formatDistance(totalRemaining)}."
            return@LaunchedEffect
        }
        val maneuverMeters = plan.cumulativeMeters[maneuver.shapeIndex.coerceIn(0, plan.cumulativeMeters.lastIndex)]
        val untilManeuver = (maneuverMeters - progressMeters).coerceAtLeast(0.0)
        guidanceText = if (untilManeuver <= 18.0) {
            "Next: ${maneuver.instruction}"
        } else {
            "In ${formatDistance(untilManeuver)}, ${maneuver.instruction}"
        }

        val pan = turnPanFor(maneuver.instruction)
        if (untilManeuver <= 18.0 && lastTurnAlert != nextManeuverIndex) {
            lastTurnAlert = nextManeuverIndex
            speakTurn(maneuver.verbalInstruction.ifBlank { maneuver.instruction }, pan = pan)
        } else if (untilManeuver <= 65.0 && lastPreAlert != nextManeuverIndex) {
            lastPreAlert = nextManeuverIndex
            speakTurn(
                maneuver.verbalAlert.ifBlank { "In ${formatDistance(untilManeuver)}, ${maneuver.instruction}" },
                pan = pan
            )
        }
    }

    val mapDescription = route?.let {
        "Visual map with a walking route to $destinationLabel and your current position. Turn-by-turn instructions are listed below."
    } ?: "Map will show here when the walking route is ready."
    val pointsJson = remember(route, currentLocation) {
        val payload = JSONObject()
        payload.put("route", JSONArray().apply {
            route?.points?.forEach { point ->
                put(JSONArray().put(point.latitude).put(point.longitude))
            }
        })
        currentLocation?.let { payload.put("current", JSONArray().put(it.latitude).put(it.longitude)) }
        payload.toString()
    }

    LaunchedEffect(mapReady, pointsJson) {
        if (mapReady) mapView?.evaluateJavascript("window.setDrishtiRoute($pointsJson)", null)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("DRISHTI · WALKING GUIDANCE", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = NavigationMuted)
        Text("Route to $destinationLabel", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)

        // Earbuds + Obstacle Guard status bar
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NavigationInk)
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (audio.earbudsConnected) "🎧 Audio route: ${audio.audioRouteLabel}" else "🔊 Audio route: ${audio.audioRouteLabel}",
                    color = NavigationMint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Live Obstacle Guard", color = NavigationWhite, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            if (obstacleGuardEnabled) {
                                feedback.currentAssessment?.shortStatus ?: cameraMessage
                            } else {
                                "Turn on to detect objects in your path while navigating"
                            },
                            color = Color(0xFFD0D5DA),
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = obstacleGuardEnabled,
                        onCheckedChange = { wantOn ->
                            if (wantOn) {
                                val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                if (hasCam) {
                                    obstacleGuardEnabled = true
                                    WalkData.updateSettings { it.copy(obstacleGuardDuringNav = true) }
                                } else {
                                    onRequestCameraPermission {
                                        obstacleGuardEnabled = true
                                        WalkData.updateSettings { it.copy(obstacleGuardDuringNav = true) }
                                    }
                                }
                            } else {
                                obstacleGuardEnabled = false
                                navDetections = emptyList()
                                feedback.resetSession()
                                WalkData.updateSettings { it.copy(obstacleGuardDuringNav = false) }
                            }
                        }
                    )
                }

                if (obstacleGuardEnabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(155.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black)
                    ) {
                        ForwardPathCameraView(
                            modifier = Modifier.fillMaxSize(),
                            onResults = { results ->
                                val inPath = results.filter { it.overlapsForwardPath(WalkData.settings.sensitivity) }
                                navDetections = inPath
                                feedback.onFrame(results)
                            },
                            onError = { cameraMessage = it },
                            onReady = { cameraMessage = "Scanning your forward path" }
                        )
                        ForwardCorridorOverlay(
                            modifier = Modifier.fillMaxSize(),
                            detections = navDetections,
                            activeAssessment = feedback.currentAssessment
                        )
                    }
                }

                if (feedback.awaitingConfirmation) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { feedback.confirmCurrentObstacle(viaVoice = false) },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NavigationMint, contentColor = NavigationInk)
                        ) { Text("✓ Yes, got it", fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = { feedback.repeatLastAlert() },
                            modifier = Modifier.height(48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text("Repeat", color = NavigationWhite) }
                    }
                }
            }
        }

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(18.dp))
                .semantics { contentDescription = mapDescription },
            factory = { viewContext ->
                WebView(viewContext).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.userAgentString = "DrishtiAndroid/1.0 (OpenStreetMap navigation)"
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String?) {
                            mapReady = true
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                    }
                    mapView = this
                    val mapHtml = viewContext.assets.open("drishti_map.html").bufferedReader().use { it.readText() }
                    loadDataWithBaseURL(
                        "https://appassets.androidplatform.net/assets/",
                        mapHtml,
                        "text/html",
                        "UTF-8",
                        null
                    )
                }
            },
            update = { mapView = it }
        )
        Text("© OpenStreetMap contributors", fontSize = 11.sp, color = NavigationMuted)

        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = NavigationWhite)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("NEXT INSTRUCTION", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = NavigationMuted)
                    remainingMeters?.let { meters ->
                        val etaMin = ((meters / 1.2) / 60.0).roundToInt().coerceAtLeast(1)
                        Text("${formatDistance(meters)} · ~$etaMin min walk", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = NavigationMint)
                    }
                }
                Text(
                    guidanceText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                Text(status, fontSize = 13.sp, color = NavigationMuted)

                val upcoming = route?.maneuvers?.drop(nextManeuverIndex + 1)?.take(3).orEmpty()
                if (upcoming.isNotEmpty()) {
                    Text("UPCOMING TURNS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = NavigationMuted, modifier = Modifier.padding(top = 4.dp))
                    upcoming.forEach { step ->
                        Text("• ${step.instruction}", fontSize = 13.sp, color = NavigationInk)
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { speakTurn(guidanceText, forceFlush = true) },
                modifier = Modifier.weight(1f).height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NavigationInk)
            ) { Text("Repeat turn", fontWeight = FontWeight.Bold) }
            OutlinedButton(
                onClick = {
                    voiceEnabled = !voiceEnabled
                    if (voiceEnabled) speakTurn(guidanceText, forceFlush = true)
                    else audio.stopSpeaking()
                },
                modifier = Modifier.weight(1f).height(56.dp),
                shape = RoundedCornerShape(16.dp)
            ) { Text(if (voiceEnabled) "Mute turns" else "Resume turns") }
        }

        Button(
            onClick = onRecalculate,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = NavigationMint, contentColor = NavigationInk)
        ) { Text("Recalculate route from here", fontWeight = FontWeight.Bold) }

        OutlinedButton(
            onClick = {
                feedback.resetSession()
                onEnd()
            },
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(16.dp)
        ) { Text("End navigation") }

        Text(
            "GPS, map coverage, and route data can be wrong. Obstacle Guard and walking directions do not replace a cane, guide dog, or orientation training.",
            fontSize = 12.sp,
            color = NavigationMuted
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
fun ForwardCorridorOverlay(
    modifier: Modifier,
    detections: List<DetectionBox>,
    activeAssessment: PathObstacleAssessment?
) {
    Canvas(modifier) {
        val corridorColor = when (activeAssessment?.proximity) {
            ProximityLevel.CRITICAL -> Color(0xFFFF4D4F)
            ProximityLevel.HIGH -> Color(0xFFFF9F43)
            ProximityLevel.MEDIUM -> Color(0xFFFFD166)
            else -> NavigationMint
        }
        val forwardPathGuide = Path().apply {
            moveTo(size.width * 0.34f, size.height * 0.22f)
            lineTo(size.width * 0.66f, size.height * 0.22f)
            lineTo(size.width * 0.84f, size.height)
            lineTo(size.width * 0.16f, size.height)
            close()
        }
        drawPath(
            path = forwardPathGuide,
            color = corridorColor.copy(alpha = 0.42f),
            style = Stroke(width = 3.dp.toPx())
        )
        detections.forEach { result ->
            val rectLeft = result.left * size.width
            val rectTop = result.top * size.height
            val rectWidth = result.width * size.width
            val rectHeight = result.height * size.height
            val boxColor = if (result == activeAssessment?.box) corridorColor else NavigationMint
            drawRoundRect(
                color = boxColor,
                topLeft = Offset(rectLeft, rectTop),
                size = Size(rectWidth, rectHeight),
                cornerRadius = CornerRadius(18f, 18f),
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

private fun turnPanFor(instruction: String): Float {
    val lower = instruction.lowercase(Locale.getDefault())
    return when {
        lower.contains("left") -> -0.5f
        lower.contains("right") -> 0.5f
        else -> 0f
    }
}

private fun formatDistance(meters: Double): String = when {
    meters >= 1_000.0 -> String.format(Locale.getDefault(), "%.1f kilometers", meters / 1_000.0)
    else -> "${meters.toInt().coerceAtLeast(0)} meters"
}
