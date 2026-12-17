package com.agraj.drishti

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.util.UUID

data class DiscoveredWatchDevice(
    val name: String,
    val address: String,
    val isBonded: Boolean
)

/**
 * Bridges obstacle intensity levels to smartwatches via two mechanisms:
 * 1. Direct BLE Immediate Alert Service (0x1802 / 0x2A06) for compatible BLE wearables
 *    (0x01 = Mild Alert when object is far, 0x02 = High Alert when object is near).
 * 2. Tiered Android Notification Channels (Low / Medium / High vibration patterns) so
 *    companion apps like Huawei Health (Watch Fit 2), Wear OS, Garmin, and Zepp mirror
 *    distinct alert urgencies when proprietary BLE control isn't exposed.
 */
class WatchHapticBridge(context: Context) {
    private val appContext = context.applicationContext
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
    private val bluetoothAdapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeGatt: BluetoothGatt? = null
    private var alertLevelCharacteristic: BluetoothGattCharacteristic? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var scanStopRunnable: Runnable? = null

    private var lastBleAlertAt = 0L
    private var lastBleLevel = ProximityLevel.NONE
    private var lastNotifyAlertAt = 0L
    private var lastNotifyLevel = ProximityLevel.NONE

    val discoveredDevices = mutableStateListOf<DiscoveredWatchDevice>()

    var isScanning by mutableStateOf(false)
        private set
    var directBleConnected by mutableStateOf(false)
        private set
    var connectedWatchName by mutableStateOf("")
        private set
    var statusMessage by mutableStateOf("Using tiered notification mirroring for watches (Huawei Health / Wear OS / companion apps).")
        private set

    init {
        createTieredChannels()
    }

    fun hasScanPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
    }

    fun hasConnectPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun refreshBondedWatches() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            statusMessage = "Turn on Bluetooth to inspect paired watches."
            return
        }
        if (!hasConnectPermission()) {
            statusMessage = "Allow Nearby devices / Bluetooth permission to view paired watches."
            return
        }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        bonded.forEach { device ->
            val label = device.name?.takeIf { it.isNotBlank() } ?: "Bluetooth device"
            upsertDevice(DiscoveredWatchDevice(name = label, address = device.address, isBonded = true))
        }
        if (discoveredDevices.isEmpty()) {
            statusMessage = "No paired Bluetooth watches found yet. Tap Scan BLE watches or pair via companion app."
        } else {
            statusMessage = "Found ${discoveredDevices.size} paired Bluetooth device(s). Tap one to test direct BLE Immediate Alert (0x1802)."
        }
    }

    @SuppressLint("MissingPermission")
    fun startBleScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            statusMessage = "Turn on Bluetooth before scanning for a smartwatch."
            return
        }
        if (!hasScanPermission() || !hasConnectPermission()) {
            statusMessage = "Bluetooth permissions are needed to scan for smartwatches."
            return
        }
        refreshBondedWatches()
        stopBleScan()

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            statusMessage = "BLE scanner is unavailable on this device. Companion notification mirroring remains active."
            return
        }
        activeScanner = scanner
        isScanning = true
        statusMessage = "Scanning for nearby BLE watches (10 seconds)…"
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching {
            scanner.startScan(null, settings, scanCallback)
        }.onFailure {
            isScanning = false
            statusMessage = "Could not start BLE scan. Companion notification mirroring remains active."
            return
        }

        val stopTask = Runnable {
            stopBleScan()
            if (!directBleConnected) {
                statusMessage = if (discoveredDevices.isEmpty()) {
                    "No BLE Immediate Alert watches found. Notification mirroring remains active for Huawei Watch Fit 2 and companion apps."
                } else {
                    "Scan finished. Select your watch below or keep using tiered notification mirroring."
                }
            }
        }
        scanStopRunnable = stopTask
        mainHandler.postDelayed(stopTask, 10_000L)
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan() {
        scanStopRunnable?.let { mainHandler.removeCallbacks(it) }
        scanStopRunnable = null
        if (isScanning) {
            runCatching { activeScanner?.stopScan(scanCallback) }
        }
        isScanning = false
    }

    @SuppressLint("MissingPermission")
    fun connectToWatch(address: String, displayName: String) {
        if (!hasConnectPermission()) {
            statusMessage = "Bluetooth connect permission is required."
            return
        }
        val adapter = bluetoothAdapter ?: return
        stopBleScan()
        disconnectBle()

        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: run {
            statusMessage = "Could not find watch at $address."
            return
        }
        connectedWatchName = displayName
        statusMessage = "Connecting to $displayName and checking BLE Immediate Alert service…"
        activeGatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnectBle() {
        alertLevelCharacteristic = null
        directBleConnected = false
        runCatching {
            activeGatt?.disconnect()
            activeGatt?.close()
        }
        activeGatt = null
    }

    fun sendWatchAlert(proximity: ProximityLevel, label: String, direction: String) {
        if (proximity == ProximityLevel.NONE) return
        val now = System.currentTimeMillis()

        // 1. Direct BLE Immediate Alert Service (0x1802 / 0x2A06) if available
        if (directBleConnected && alertLevelCharacteristic != null) {
            val bleCooldown = when (proximity) {
                ProximityLevel.CRITICAL -> 750L
                ProximityLevel.HIGH -> 1_100L
                ProximityLevel.MEDIUM -> 1_800L
                ProximityLevel.LOW -> 2_800L
                ProximityLevel.NONE -> 3_000L
            }
            if (proximity.rank > lastBleLevel.rank || now - lastBleAlertAt >= bleCooldown) {
                val alertValue: Byte = when (proximity) {
                    ProximityLevel.CRITICAL, ProximityLevel.HIGH -> ALERT_HIGH
                    ProximityLevel.MEDIUM, ProximityLevel.LOW -> ALERT_MILD
                    ProximityLevel.NONE -> ALERT_NONE
                }
                if (writeBleAlert(alertValue)) {
                    lastBleAlertAt = now
                    lastBleLevel = proximity
                }
            }
        }

        // 2. Tiered Notification Mirroring (Huawei Watch Fit 2 via Huawei Health, Wear OS, etc.)
        if (WalkData.settings.watchMirrorNotificationsEnabled) {
            val notifyCooldown = when (proximity) {
                ProximityLevel.CRITICAL -> 1_600L
                ProximityLevel.HIGH -> 2_200L
                ProximityLevel.MEDIUM -> 3_400L
                ProximityLevel.LOW -> 5_000L
                ProximityLevel.NONE -> 5_000L
            }
            val escalatedToNear = proximity.rank >= ProximityLevel.HIGH.rank && lastNotifyLevel.rank < ProximityLevel.HIGH.rank
            if (escalatedToNear || now - lastNotifyAlertAt >= notifyCooldown) {
                if (postTieredNotification(proximity, label, direction, now)) {
                    lastNotifyAlertAt = now
                    lastNotifyLevel = proximity
                }
            }
        }
    }

    fun testWatchIntensity(highIntensity: Boolean) {
        val level = if (highIntensity) ProximityLevel.HIGH else ProximityLevel.LOW
        val now = System.currentTimeMillis()
        if (directBleConnected && alertLevelCharacteristic != null) {
            writeBleAlert(if (highIntensity) ALERT_HIGH else ALERT_MILD)
        }
        val posted = postTieredNotification(
            proximity = level,
            label = if (highIntensity) "Test near obstacle" else "Test far obstacle",
            direction = "ahead",
            nowMs = now
        )
        statusMessage = when {
            directBleConnected -> if (highIntensity) {
                "Sent HIGH BLE alert (0x02) + strong notification to $connectedWatchName."
            } else {
                "Sent LOW BLE alert (0x01) + gentle notification to $connectedWatchName."
            }
            posted -> if (highIntensity) {
                "Sent HIGH-intensity watch alert notification. Check your paired watch vibration."
            } else {
                "Sent LOW-intensity watch alert notification. Check your paired watch vibration."
            }
            else -> "Allow Drishti notifications in Android Settings so your watch companion app can mirror alerts."
        }
    }

    fun close() {
        stopBleScan()
        disconnectBle()
    }

    private fun createTieredChannels() {
        val low = NotificationChannel(
            CHANNEL_LOW,
            "Far obstacle alerts (Low intensity)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Gentle single-pulse alert for distant objects in your forward path."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 120)
        }
        val medium = NotificationChannel(
            CHANNEL_MEDIUM,
            "Moderate obstacle alerts (Medium intensity)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Double-pulse alert for mid-range objects in your forward path."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 200, 100, 200)
        }
        val high = NotificationChannel(
            CHANNEL_HIGH,
            "Near obstacle alerts (High intensity)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Strong triple-burst alert for close objects blocking your path."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 380, 90, 380, 90, 480)
        }
        notificationManager.createNotificationChannels(listOf(low, medium, high))
    }

    private fun postTieredNotification(
        proximity: ProximityLevel,
        label: String,
        direction: String,
        nowMs: Long
    ): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false

        val (channelId, notifId, title) = when (proximity) {
            ProximityLevel.CRITICAL -> Triple(CHANNEL_HIGH, NOTIF_ID_HIGH, "STOP · Very close obstacle")
            ProximityLevel.HIGH -> Triple(CHANNEL_HIGH, NOTIF_ID_HIGH, "NEAR OBSTACLE · High alert")
            ProximityLevel.MEDIUM -> Triple(CHANNEL_MEDIUM, NOTIF_ID_MEDIUM, "Obstacle ahead · Medium alert")
            ProximityLevel.LOW -> Triple(CHANNEL_LOW, NOTIF_ID_LOW, "Far obstacle · Low alert")
            ProximityLevel.NONE -> return false
        }

        val pendingIntent = PendingIntent.getActivity(
            appContext,
            3,
            Intent(appContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(appContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText("$label $direction. Did you get it?")
            .setWhen(nowMs)
            .setShowWhen(true)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        // Cancel lower/other tier notification so companion watch apps treat escalation as fresh.
        listOf(NOTIF_ID_LOW, NOTIF_ID_MEDIUM, NOTIF_ID_HIGH)
            .filter { it != notifId }
            .forEach { notificationManager.cancel(it) }
        notificationManager.notify(notifId, notification)
        return true
    }

    @SuppressLint("MissingPermission")
    private fun writeBleAlert(alertByte: Byte): Boolean {
        val gatt = activeGatt ?: return false
        val characteristic = alertLevelCharacteristic ?: return false
        if (!hasConnectPermission()) return false
        val payload = byteArrayOf(alertByte)
        val writeType = if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(characteristic, payload, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = payload
                @Suppress("DEPRECATION")
                characteristic.writeType = writeType
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(characteristic)
            }
        }.getOrDefault(false)
    }

    private fun upsertDevice(device: DiscoveredWatchDevice) {
        val existingIndex = discoveredDevices.indexOfFirst { it.address == device.address }
        if (existingIndex >= 0) {
            val prev = discoveredDevices[existingIndex]
            discoveredDevices[existingIndex] = prev.copy(
                name = if (device.name.isNotBlank()) device.name else prev.name,
                isBonded = prev.isBonded || device.isBonded
            )
        } else {
            discoveredDevices.add(device)
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!hasConnectPermission()) return
            val device = result.device ?: return
            val name = device.name?.takeIf { it.isNotBlank() }
                ?: result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                ?: return
            mainHandler.post {
                upsertDevice(DiscoveredWatchDevice(name = name, address = device.address, isBonded = false))
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (hasConnectPermission()) {
                    gatt.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                mainHandler.post {
                    directBleConnected = false
                    alertLevelCharacteristic = null
                    statusMessage = "Watch disconnected from BLE GATT. Tiered notification mirroring remains active."
                }
                runCatching { gatt.close() }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val service = gatt.getService(UUID_IMMEDIATE_ALERT_SERVICE)
            val char = service?.getCharacteristic(UUID_ALERT_LEVEL_CHAR)
            mainHandler.post {
                if (status == BluetoothGatt.GATT_SUCCESS && char != null) {
                    alertLevelCharacteristic = char
                    directBleConnected = true
                    statusMessage = "Direct BLE Immediate Alert connected on $connectedWatchName (Low=0x01, High=0x02)."
                } else {
                    alertLevelCharacteristic = null
                    directBleConnected = false
                    statusMessage = "$connectedWatchName does not expose public BLE Immediate Alert (0x1802) — typical for Huawei Watch Fit 2. Using tiered notification mirroring via Huawei Health."
                    if (hasConnectPermission()) {
                        runCatching { gatt.disconnect(); gatt.close() }
                    }
                }
            }
        }
    }

    companion object {
        private val UUID_IMMEDIATE_ALERT_SERVICE = UUID.fromString("00001802-0000-1000-8000-00805f9b34fb")
        private val UUID_ALERT_LEVEL_CHAR = UUID.fromString("00002a06-0000-1000-8000-00805f9b34fb")

        private const val ALERT_NONE: Byte = 0x00
        private const val ALERT_MILD: Byte = 0x01
        private const val ALERT_HIGH: Byte = 0x02

        private const val CHANNEL_LOW = "drishti_watch_low_v2"
        private const val CHANNEL_MEDIUM = "drishti_watch_medium_v2"
        private const val CHANNEL_HIGH = "drishti_watch_high_v2"

        private const val NOTIF_ID_LOW = 210
        private const val NOTIF_ID_MEDIUM = 211
        private const val NOTIF_ID_HIGH = 212
    }
}
