# Drishti for Android

Standalone Android project for Drishti. It targets Android 16 (API 36), uses Kotlin and Jetpack Compose, and is separate from the existing `SafePath` iOS project.

## Open and run it

1. Install Android Studio and Android SDK Platform 36 / Build Tools 36 from **Tools → SDK Manager**.
2. In Android Studio, choose **Open** and select the `drishti android` folder itself (the one containing `settings.gradle.kts`).
3. Let Gradle sync; the included wrapper selects Gradle 8.13. Android Studio should use JDK 17. Internet is needed the first time to download the build plugins and libraries.
4. Connect the Android 16 phone with USB debugging enabled, accept the phone's debugging prompt, and press **Run** in Android Studio.
5. Allow Camera, location, microphone, activity recognition, and notifications only when you use the related feature.

To make a debug APK in Android Studio, choose **Build → Build App Bundle(s) / APK(s) → Build APK(s)**. Or run `gradlew.bat assembleDebug` in PowerShell from this folder. The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

## Features in this Android version

- **Forward-path obstacle awareness & "Did you get it?" confirmation**: CameraX + ML Kit object tracking filters out background/side noise to focus on a ground-weighted forward walking corridor (`PathObstacleAnalyzer`), tracks approaching objects, speaks directional avoidance cues (e.g., *"Near chair directly in your way. Step slightly right. Did you get it?"*), and opens a brief hands-free voice confirmation window (`"Yes"` / `"Got it"`) plus a large on-screen Confirm button.
- **Scaled phone & smartwatch vibration**: Phone haptics and watch alerts scale across four tiers (`LOW`, `MEDIUM`, `HIGH`, `CRITICAL`) based on apparent closeness and approach growth. `WatchHapticBridge` supports both direct BLE Immediate Alert Service (`0x1802` / `0x2A06`, sending `0x01` mild when far and `0x02` high when near) for compatible BLE wearables, and tiered Low/Medium/High Android notification channels for companion mirroring (Huawei Watch Fit 2 via Huawei Health, Wear OS, Garmin, Zepp).
- **Earbud-first walking guidance & live Obstacle Guard**: Destination entry or voice search, recent destination chips, Android `Geocoder` + OpenStreetMap Nominatim fallback, embedded OpenStreetMap route view, and Valhalla pedestrian `blind` turn-by-turn cues routed via `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` with audio-focus ducking, stereo left/right earbud panning, and an optional live Obstacle Guard camera strip inside navigation.
- **Home, walk history & configurable settings**: Save home from current GPS fix, route home with phrases such as *"take me back to home"*, record GPS breadcrumbs + steps (`TYPE_STEP_DETECTOR` with `TYPE_STEP_COUNTER` fallback), view walk history, and tune detection sensitivity, speech speed, spatial panning, and voice confirmation in Settings.
- **Triple-tap shortcut**: Triple-tap the `DRISHTI` title inside the open app to launch obstacle awareness.
- White, charcoal, and mint high-contrast UI with large accessible controls and “Developed by Agraj.”

## In-app routing and map data

Map tiles are loaded inside a WebView from OpenStreetMap's standard tile service, with the FOSSGIS OpenStreetMap Germany server as a fallback if the primary tiles fail. Both need internet access and are best-effort public services. The standard OSM tiles follow the [tile usage policy](https://operations.osmfoundation.org/policies/tiles/); attribution is shown in the map. The route is calculated by the public Valhalla demo server with its pedestrian `blind` costing profile. This asks for accessibility-oriented pedestrian instructions where available, but map coverage and individual instructions may be incomplete. Route requests send the current and destination coordinates to that public service. The project should move to managed routing and tile services before public-scale use.

## Limits to keep in mind

Google ML Kit's built-in detector is on-device AI. Multiple-object mode can report up to five objects per frame, with only broad labels such as food, plants, places, and home/fashion goods. Drishti then filters boxes to a perspective-shaped central forward corridor. This corridor is a camera-view approximation; aiming the phone differently changes what counts as in-path. The model cannot detect every object or guarantee hazard detection. Google Play services may need internet access to download the unbundled detector the first time; subsequent analysis runs on-device. Keep using your usual cane, guide dog, or other mobility aid.

Obstacle vibration has four levels based on the detected object's bounding-box area in the camera view. A bigger box often means an object appears closer, but this is not a distance measurement: perspective, object size, camera field of view, and missed detections can make the estimate wrong. Hardware controls the actual vibration strength. Drishti vibrates the phone; it cannot directly drive the Huawei Watch Fit 2 motor. Android notifications may be mirrored by Huawei Health depending on phone/watch settings. Android may limit GPS or notifications based on permissions, battery settings, and device firmware.

## Build configuration

- `compileSdk`: 36
- `targetSdk`: 36
- `minSdk`: 26
- Android Gradle Plugin 8.13.2 / Gradle 8.13 / JDK 17
- Compose BOM 2026.06.00, Lifecycle 2.10.0, CameraX 1.6.2, and ML Kit Object Detection 17.0.2

The optional GitHub Actions workflow builds a debug APK when this folder is pushed as the root of its own GitHub repository. The artifact is named `drishti-android-debug-apk`.
