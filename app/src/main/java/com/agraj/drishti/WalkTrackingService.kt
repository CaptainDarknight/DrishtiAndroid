package com.agraj.drishti

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat

class WalkTrackingService : Service(), LocationListener, SensorEventListener {
    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private val activeProviders = mutableSetOf<String>()
    private var detectorRegistered = false
    private var trackingStarted = false

    override fun onCreate() {
        super.onCreate()
        WalkData.initialize(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startRecording()
        }
        return START_STICKY
    }

    private fun startRecording() {
        if (trackingStarted) return
        trackingStarted = true
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        WalkData.markTracking()

        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val candidates = when {
            fine -> listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            coarse -> listOf(LocationManager.NETWORK_PROVIDER)
            else -> emptyList()
        }
        val providers = candidates.filter { provider ->
            runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
        }
        if (providers.isEmpty()) {
            WalkData.message = "Allow location and turn on Location Services to record this walk."
        } else {
            try {
                providers.forEach { provider ->
                    locationManager.requestLocationUpdates(provider, 5_000L, 4f, this, Looper.getMainLooper())
                    activeProviders.add(provider)
                }
                val lastKnown = providers.mapNotNull { provider ->
                    runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
                }.filter { it.hasAccuracy() && it.accuracy <= 100f }
                    .minByOrNull { it.accuracy }
                lastKnown?.let(WalkData::addLocation)
            } catch (_: SecurityException) {
                WalkData.message = "Location permission is needed to record your path."
            }
        }

        val activityAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        val stepSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        if (activityAllowed && stepSensor != null) {
            detectorRegistered = sensorManager.registerListener(this, stepSensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    override fun onLocationChanged(location: Location) {
        if (location.accuracy <= 0f || location.accuracy > 100f) return
        WalkData.addLocation(location)
        WalkData.message = "Recording your walking path"
    }

    @Deprecated("Deprecated by Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
    override fun onProviderEnabled(provider: String) { WalkData.message = "Location recording is active" }
    override fun onProviderDisabled(provider: String) { WalkData.message = "Turn on Location Services to keep recording your path" }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_STEP_DETECTOR) {
            WalkData.addSteps(event.values.firstOrNull()?.toInt()?.coerceAtLeast(1) ?: 1)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDestroy() {
        if (activeProviders.isNotEmpty()) runCatching { locationManager.removeUpdates(this) }
        activeProviders.clear()
        if (detectorRegistered) sensorManager.unregisterListener(this)
        WalkData.endTrip()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Walk recording", NotificationManager.IMPORTANCE_LOW)
            .apply { description = "Shows while Drishti records steps and GPS breadcrumbs." }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Drishti is recording your walk")
            .setContentText("GPS path and available step data stay on this phone")
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.agraj.drishti.action.START_WALK"
        const val ACTION_STOP = "com.agraj.drishti.action.STOP_WALK"
        private const val CHANNEL_ID = "drishti_walk_recording"
        private const val NOTIFICATION_ID = 101
    }
}
