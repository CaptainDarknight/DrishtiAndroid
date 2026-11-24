package com.agraj.drishti

import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.speech.tts.TextToSpeech
import android.view.View
import android.webkit.WebView
import android.webkit.WebSettings
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private const val ROUTING_URL = "https://valhalla1.openstreetmap.de/route"
private val NavigationInk = androidx.compose.ui.graphics.Color(0xFF15171A)
private val NavigationMint = androidx.compose.ui.graphics.Color(0xFF35B6A1)
private val NavigationWhite = androidx.compose.ui.graphics.Color.White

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
            val target = resolveDestination(context, destination)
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
                .put("locations", JSONArray()
                    .put(JSONObject().put("lat", origin.latitude).put("lon", origin.longitude))
                    .put(JSONObject().put("lat", target.latitude).put("lon", target.longitude)))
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
                setRequestProperty("User-Agent", "DrishtiAndroid/1.0 (walking accessibility prototype)")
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

    private fun resolveDestination(context: Context, query: String): MapCoordinate {
        val pieces = query.split(',', limit = 2)
        if (pieces.size == 2) {
            val latitude = pieces[0].trim().toDoubleOrNull()
            val longitude = pieces[1].trim().toDoubleOrNull()
            if (latitude != null && longitude != null && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                return MapCoordinate(latitude, longitude)
            }
        }
        if (!Geocoder.isPresent()) throw IOException("Address lookup is unavailable on this phone.")
        @Suppress("DEPRECATION")
        val matches = Geocoder(context, Locale.getDefault()).getFromLocationName(query, 1).orEmpty()
        val match = matches.firstOrNull() ?: throw IOException("I couldn’t find that place. Try a nearby landmark or full address.")
        return MapCoordinate(match.latitude, match.longitude)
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
    onEnd: () -> Unit,
    onRecalculate: () -> Unit
) {
    val context = LocalContext.current
    var route by remember(session) { mutableStateOf<WalkingRoutePlan?>(null) }
    var status by remember(session) { mutableStateOf("Getting your location for an accessible walking route…") }
    var guidanceText by remember(session) { mutableStateOf("Route guidance will be spoken when the route is ready.") }
    var voiceEnabled by remember(session) { mutableStateOf(true) }
    var progressIndex by remember(session) { mutableStateOf(0) }
    var nextManeuverIndex by remember(session) { mutableStateOf(0) }
    var lastPreAlert by remember(session) { mutableStateOf(-1) }
    var lastTurnAlert by remember(session) { mutableStateOf(-1) }
    var offRouteAnnounced by remember(session) { mutableStateOf(false) }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var ttsReady by remember { mutableStateOf(false) }
    var mapView by remember { mutableStateOf<WebView?>(null) }
    var mapReady by remember { mutableStateOf(false) }

    val currentLocationState by rememberUpdatedState(currentLocation)

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { result ->
            ttsReady = result == TextToSpeech.SUCCESS
            if (result == TextToSpeech.SUCCESS) tts?.language = Locale.getDefault()
        }
        tts = engine
        onDispose {
            engine.stop()
            engine.shutdown()
            tts = null
        }
    }

    fun speak(message: String) {
        if (voiceEnabled && ttsReady && message.isNotBlank()) {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "drishti-route-guidance")
        }
    }

    LaunchedEffect(destination, session) {
        route = null
        status = "Getting your location for an accessible walking route…"
        val origin = withTimeoutOrNull<Location?>(30_000L) {
            repeat(40) {
                val latest = WalkData.lastLocation
                if (latest != null && System.currentTimeMillis() - latest.time < 30_000L && latest.accuracy <= 100f) {
                    return@withTimeoutOrNull Location(latest)
                }
                delay(750L)
            }
            null
        }
        if (origin == null) {
            status = "Couldn’t get a fresh location. Check Location Services, then recalculate."
            guidanceText = status
            return@LaunchedEffect
        }
        status = "Finding the destination and calculating pedestrian directions…"
        guidanceText = "Finding a route. Drishti sends your current and destination coordinates to a public routing service."
        speak(guidanceText)
        try {
            val result = WalkingRouteService.plan(context.applicationContext, origin, destination)
            route = result
            status = "Walking route ready. GPS updates and steps are being recorded on this phone."
            val first = result.maneuvers.firstOrNull()?.instruction ?: "Continue along the route."
            guidanceText = "Walking route to $destinationLabel. ${formatDistance(result.totalMeters)}. First instruction: $first"
        } catch (error: Exception) {
            status = error.message?.takeIf { it.isNotBlank() } ?: "Couldn’t calculate this route. Check your connection and try again."
            guidanceText = status
        }
    }

    LaunchedEffect(route, ttsReady) {
        val readyRoute = route ?: return@LaunchedEffect
        if (ttsReady && voiceEnabled) {
            val first = readyRoute.maneuvers.firstOrNull()?.instruction ?: "Continue along the route."
            speak("Walking route to $destinationLabel. ${formatDistance(readyRoute.totalMeters)}. $first")
        }
    }

    LaunchedEffect(route, currentLocationState?.time, voiceEnabled, ttsReady) {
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

        if (lateralDistance[0] > 45f && !offRouteAnnounced) {
            guidanceText = "You may be off the planned path. Stop somewhere safe and choose Recalculate route."
            if (voiceEnabled && ttsReady) {
                offRouteAnnounced = true
                speak(guidanceText)
            }
        } else if (lateralDistance[0] <= 30f) {
            offRouteAnnounced = false
        }

        val totalRemaining = (plan.totalMeters - progressMeters).coerceAtLeast(0.0)
        if (totalRemaining <= 18.0) {
            guidanceText = "You are near your destination. Stop somewhere safe and check your surroundings."
            speak(guidanceText)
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

        if (untilManeuver <= 18.0 && lastTurnAlert != nextManeuverIndex) {
            if (voiceEnabled && ttsReady) {
                lastTurnAlert = nextManeuverIndex
                speak(maneuver.verbalInstruction.ifBlank { maneuver.instruction })
            }
        } else if (untilManeuver <= 70.0 && lastPreAlert != nextManeuverIndex) {
            if (voiceEnabled && ttsReady) {
                lastPreAlert = nextManeuverIndex
                speak(maneuver.verbalAlert.ifBlank { "In ${formatDistance(untilManeuver)}, ${maneuver.instruction}" })
            }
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("DRISHTI · WALKING GUIDANCE", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text("Route to $destinationLabel", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(250.dp).semantics { contentDescription = mapDescription },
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

                        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = true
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
        Text("© OpenStreetMap contributors", fontSize = 11.sp)
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = NavigationWhite)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("NEXT INSTRUCTION", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(
                    guidanceText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                Text(status, fontSize = 13.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { speak(guidanceText) },
                modifier = Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NavigationInk)
            ) { Text("Repeat instruction", fontWeight = FontWeight.Bold) }
            OutlinedButton(
                onClick = { voiceEnabled = !voiceEnabled; if (voiceEnabled) speak(guidanceText) },
                modifier = Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(16.dp)
            ) { Text(if (voiceEnabled) "Pause voice" else "Resume voice") }
        }
        Button(
            onClick = onRecalculate,
            modifier = Modifier.fillMaxWidth().height(58.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = NavigationMint, contentColor = NavigationInk)
        ) { Text("Recalculate route from here", fontWeight = FontWeight.Bold) }
        OutlinedButton(
            onClick = onEnd,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(16.dp)
        ) { Text("End navigation") }
        Text(
            "This in-app route uses map data and pedestrian routing. GPS, map coverage, and route data can be wrong. It cannot detect hazards or replace a cane, guide dog, or orientation training.",
            fontSize = 12.sp
        )
        Text(
            "Map tiles are OpenStreetMap. Route calculations send your current and destination coordinates to the Valhalla public demo service; service availability and routes are best-effort.",
            fontSize = 11.sp
        )
        Spacer(Modifier.height(8.dp))
    }
}

private fun formatDistance(meters: Double): String = when {
    meters >= 1_000.0 -> String.format(Locale.getDefault(), "%.1f kilometers", meters / 1_000.0)
    else -> "${meters.toInt().coerceAtLeast(0)} meters"
}
