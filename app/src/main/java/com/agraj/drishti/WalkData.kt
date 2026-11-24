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

data class RoutePoint(val latitude: Double, val longitude: Double, val time: Long, val event: String? = null)

/** Shared in-process walk state. The service writes route data locally after every GPS fix. */
object WalkData {
    private var preferences: SharedPreferences? = null
    val route = mutableStateListOf<RoutePoint>()
    var steps by mutableIntStateOf(0)
        private set
    var isTracking by mutableStateOf(false)
        private set
    var message by mutableStateOf("Ready when you are")
    var home by mutableStateOf<RoutePoint?>(null)
        private set
    var lastLocation by mutableStateOf<Location?>(null)
        private set

    fun initialize(context: Context) {
        if (preferences != null) return
        preferences = context.applicationContext.getSharedPreferences("drishti_local", Context.MODE_PRIVATE)
        val prefs = preferences ?: return
        home = if (prefs.contains("home_lat_bits") && prefs.contains("home_lon_bits")) {
            RoutePoint(
                java.lang.Double.longBitsToDouble(prefs.getLong("home_lat_bits", 0L)),
                java.lang.Double.longBitsToDouble(prefs.getLong("home_lon_bits", 0L)),
                0L
            )
        } else null
        steps = prefs.getInt("steps", 0)
        runCatching {
            val saved = JSONArray(prefs.getString("route", "[]") ?: "[]")
            route.clear()
            for (i in 0 until saved.length()) {
                val point = saved.getJSONObject(i)
                route.add(RoutePoint(point.getDouble("lat"), point.getDouble("lon"), point.getLong("time"), point.optString("event").takeIf(String::isNotBlank)))
            }
        }
    }

    fun beginTrip() {
        route.clear()
        steps = 0
        lastLocation = null
        isTracking = true
        message = "Recording your walking path"
        preferences?.edit()?.putInt("steps", 0)?.putString("route", "[]")?.apply()
    }

    fun endTrip() {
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
            if (last.distanceTo(location) < 4f) return
        }
        route.add(RoutePoint(location.latitude, location.longitude, location.time))
        while (route.size > 5_000) route.removeAt(0)
        saveRoute()
    }

    fun recordObstacle(label: String, direction: String) {
        if (!isTracking) return
        val location = lastLocation ?: return
        val event = "$label · $direction"
        val lastNote = route.lastOrNull { it.event != null }
        val now = System.currentTimeMillis()
        if (lastNote != null && now - lastNote.time < 8_000L) return
        route.add(RoutePoint(location.latitude, location.longitude, now, event))
        saveRoute()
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

    private fun saveRoute() {
        val array = JSONArray()
        route.forEach { point ->
            val jsonPoint = JSONObject().put("lat", point.latitude).put("lon", point.longitude).put("time", point.time)
            point.event?.let { jsonPoint.put("event", it) }
            array.put(jsonPoint)
        }
        preferences?.edit()?.putString("route", array.toString())?.apply()
    }
}
