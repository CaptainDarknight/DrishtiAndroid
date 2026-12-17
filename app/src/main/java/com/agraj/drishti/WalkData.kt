package com.agraj.drishti

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

data class RoutePoint(
    val latitude: Double,
    val longitude: Double,
    val time: Long,
    val event: String? = null
)

data class WalkHistoryEntry(
    val endedAt: Long,
    val distanceKm: Double,
    val steps: Int,
    val obstacleCount: Int
)

data class SavedDestination(
    val label: String,
    val query: String,
    val lastUsedAt: Long
)

data class DrishtiSettings(
    val sensitivity: SensitivityPreset = SensitivityPreset.BALANCED,
    val askConfirmationPrompt: Boolean = true,
    val handsFreeVoiceConfirm: Boolean = true,
    val spatialEarbudsPanning: Boolean = true,
    val watchMirrorNotificationsEnabled: Boolean = true,
    val obstacleGuardDuringNav: Boolean = true,
    val speechRate: Float = 1.0f
)

/** Shared in-process walk state & settings. Persists locally on the phone. */
object WalkData {
    private var preferences: SharedPreferences? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()

    val route = mutableStateListOf<RoutePoint>()
    val recentDestinations = mutableStateListOf<SavedDestination>()
    val walkHistory = mutableStateListOf<WalkHistoryEntry>()

    var steps by mutableIntStateOf(0)
        private set
    var isTracking by mutableStateOf(false)
        private set
    var message by mutableStateOf("Ready when you are")
    var home by mutableStateOf<RoutePoint?>(null)
        private set
    var lastLocation by mutableStateOf<Location?>(null)
        private set
    var settings by mutableStateOf(DrishtiSettings())
        private set

    fun initialize(context: Context) {
        if (preferences != null) return
        val prefs = context.applicationContext.getSharedPreferences("drishti_local", Context.MODE_PRIVATE)
        preferences = prefs

        home = if (prefs.contains("home_lat_bits") && prefs.contains("home_lon_bits")) {
            RoutePoint(
                java.lang.Double.longBitsToDouble(prefs.getLong("home_lat_bits", 0L)),
                java.lang.Double.longBitsToDouble(prefs.getLong("home_lon_bits", 0L)),
                0L
            )
        } else null

        steps = prefs.getInt("steps", 0)

        val sensitivityName = prefs.getString("pref_sensitivity", SensitivityPreset.BALANCED.name)
        val sensitivity = SensitivityPreset.entries.firstOrNull { it.name == sensitivityName } ?: SensitivityPreset.BALANCED
        settings = DrishtiSettings(
            sensitivity = sensitivity,
            askConfirmationPrompt = prefs.getBoolean("pref_ask_confirm", true),
            handsFreeVoiceConfirm = prefs.getBoolean("pref_voice_confirm", true),
            spatialEarbudsPanning = prefs.getBoolean("pref_spatial_pan", true),
            watchMirrorNotificationsEnabled = prefs.getBoolean("pref_watch_mirror", true),
            obstacleGuardDuringNav = prefs.getBoolean("pref_nav_obstacle_guard", true),
            speechRate = prefs.getFloat("pref_speech_rate", 1.0f).coerceIn(0.75f, 1.6f)
        )

        runCatching {
            val saved = JSONArray(prefs.getString("route", "[]") ?: "[]")
            route.clear()
            for (i in 0 until saved.length()) {
                val point = saved.getJSONObject(i)
                route.add(
                    RoutePoint(
                        point.getDouble("lat"),
                        point.getDouble("lon"),
                        point.getLong("time"),
                        point.optString("event").takeIf(String::isNotBlank)
                    )
                )
            }
        }

        runCatching {
            val savedRecent = JSONArray(prefs.getString("recent_destinations", "[]") ?: "[]")
            recentDestinations.clear()
            for (i in 0 until savedRecent.length()) {
                val item = savedRecent.getJSONObject(i)
                recentDestinations.add(
                    SavedDestination(
                        label = item.getString("label"),
                        query = item.getString("query"),
                        lastUsedAt = item.optLong("time", 0L)
                    )
                )
            }
        }

        runCatching {
            val savedHistory = JSONArray(prefs.getString("walk_history", "[]") ?: "[]")
            walkHistory.clear()
            for (i in 0 until savedHistory.length()) {
                val item = savedHistory.getJSONObject(i)
                walkHistory.add(
                    WalkHistoryEntry(
                        endedAt = item.getLong("endedAt"),
                        distanceKm = item.getDouble("distanceKm"),
                        steps = item.getInt("steps"),
                        obstacleCount = item.optInt("obstacles", 0)
                    )
                )
            }
        }
    }

    fun updateSettings(transform: (DrishtiSettings) -> DrishtiSettings) {
        val updated = transform(settings)
        settings = updated
        preferences?.edit()
            ?.putString("pref_sensitivity", updated.sensitivity.name)
            ?.putBoolean("pref_ask_confirm", updated.askConfirmationPrompt)
            ?.putBoolean("pref_voice_confirm", updated.handsFreeVoiceConfirm)
            ?.putBoolean("pref_spatial_pan", updated.spatialEarbudsPanning)
            ?.putBoolean("pref_watch_mirror", updated.watchMirrorNotificationsEnabled)
            ?.putBoolean("pref_nav_obstacle_guard", updated.obstacleGuardDuringNav)
            ?.putFloat("pref_speech_rate", updated.speechRate)
            ?.apply()
    }

    fun beginTrip() {
        if (route.isNotEmpty() || steps > 0) {
            archiveCurrentWalkIfMeaningful()
        }
        route.clear()
        steps = 0
        isTracking = true
        message = "Recording your walking path"
        preferences?.edit()?.putInt("steps", 0)?.putString("route", "[]")?.apply()
    }

    fun endTrip() {
        if (isTracking) {
            archiveCurrentWalkIfMeaningful()
        }
        isTracking = false
        message = "Walk paused. Your route is saved on this phone."
    }

    fun markTracking() {
        isTracking = true
        message = "Recording your walking path"
    }

    fun addLocation(location: Location) {
        lastLocation = Location(location)
        val previous = route.lastOrNull()
        if (previous != null) {
            val last = Location("drishti").apply {
                latitude = previous.latitude
                longitude = previous.longitude
            }
            if (last.distanceTo(location) < 3f) return
        }
        route.add(RoutePoint(location.latitude, location.longitude, location.time))
        while (route.size > 5_000) route.removeAt(0)
        saveRouteAsync()
    }

    fun recordObstacle(label: String, direction: String) {
        if (!isTracking) return
        val location = lastLocation ?: return
        val event = "$label · $direction"
        val lastNote = route.lastOrNull { it.event != null }
        val now = System.currentTimeMillis()
        if (lastNote != null && now - lastNote.time < 8_000L) return
        route.add(RoutePoint(location.latitude, location.longitude, now, event))
        saveRouteAsync()
    }

    fun addSteps(increment: Int) {
        if (increment <= 0) return
        steps += increment
        preferences?.edit()?.putInt("steps", steps)?.apply()
    }

    fun saveHome(location: Location) {
        home = RoutePoint(location.latitude, location.longitude, location.time)
        preferences?.edit()
            ?.putLong("home_lat_bits", java.lang.Double.doubleToRawLongBits(location.latitude))
            ?.putLong("home_lon_bits", java.lang.Double.doubleToRawLongBits(location.longitude))
            ?.apply()
        message = "Home saved on this phone"
    }

    fun recordRecentDestination(label: String, query: String) {
        if (label.isBlank() || label.equals("Home", ignoreCase = true)) return
        val now = System.currentTimeMillis()
        recentDestinations.removeAll { it.label.equals(label, ignoreCase = true) }
        recentDestinations.add(0, SavedDestination(label = label, query = query, lastUsedAt = now))
        while (recentDestinations.size > 5) recentDestinations.removeAt(recentDestinations.lastIndex)
        val snapshot = recentDestinations.toList()
        ioExecutor.execute {
            val array = JSONArray()
            snapshot.forEach { item ->
                array.put(
                    JSONObject()
                        .put("label", item.label)
                        .put("query", item.query)
                        .put("time", item.lastUsedAt)
                )
            }
            preferences?.edit()?.putString("recent_destinations", array.toString())?.apply()
        }
    }

    fun clearWalkLog() {
        route.clear()
        steps = 0
        walkHistory.clear()
        preferences?.edit()
            ?.putInt("steps", 0)
            ?.putString("route", "[]")
            ?.putString("walk_history", "[]")
            ?.apply()
        message = "Walk log cleared from this phone."
    }

    fun routeKilometers(): Double {
        if (route.size < 2) return 0.0
        val distance = FloatArray(1)
        var total = 0.0
        for (i in 1 until route.size) {
            val a = route[i - 1]
            val b = route[i]
            Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, distance)
            total += distance[0]
        }
        return total / 1_000.0
    }

    private fun archiveCurrentWalkIfMeaningful() {
        val km = routeKilometers()
        val obstacleCount = route.count { it.event != null }
        if (km < 0.02 && steps < 15) return
        val entry = WalkHistoryEntry(
            endedAt = System.currentTimeMillis(),
            distanceKm = km,
            steps = steps,
            obstacleCount = obstacleCount
        )
        walkHistory.add(0, entry)
        while (walkHistory.size > 10) walkHistory.removeAt(walkHistory.lastIndex)
        val snapshot = walkHistory.toList()
        ioExecutor.execute {
            val array = JSONArray()
            snapshot.forEach { h ->
                array.put(
                    JSONObject()
                        .put("endedAt", h.endedAt)
                        .put("distanceKm", h.distanceKm)
                        .put("steps", h.steps)
                        .put("obstacles", h.obstacleCount)
                )
            }
            preferences?.edit()?.putString("walk_history", array.toString())?.apply()
        }
    }

    private fun saveRouteAsync() {
        val snapshot = route.toList()
        ioExecutor.execute {
            val array = JSONArray()
            snapshot.forEach { point ->
                val jsonPoint = JSONObject()
                    .put("lat", point.latitude)
                    .put("lon", point.longitude)
                    .put("time", point.time)
                point.event?.let { jsonPoint.put("event", it) }
                array.put(jsonPoint)
            }
            preferences?.edit()?.putString("route", array.toString())?.apply()
        }
    }
}
