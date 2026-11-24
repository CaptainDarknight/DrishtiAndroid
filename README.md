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

- Destination text entry and Android speech recognition, followed by Google Maps walking directions. The app opens Google Maps when installed and falls back to the browser Maps URL otherwise; this does not need a Maps API key.
- Save home from the phone's current GPS fix and route there with a home button or phrases such as “take me back to home.”
- A location foreground service records GPS breadcrumbs and available step-sensor events while Google Maps is in front. Large obstacle detections can add occasional notes beside the current GPS point. Data is saved in app-private storage on the phone.
- CameraX live camera with ML Kit object tracking and broad category labels, bounding boxes, spoken left/ahead/right cues, phone vibration, and alert notifications that a supported companion app may mirror to a watch.
- Earbuds use the phone's current Bluetooth audio route. The Devices screen opens Android Bluetooth settings and explains Huawei Health notification mirroring for the Watch Fit 2.
- Triple-tap the `DRISHTI` title inside the open app to start obstacle awareness. Android does not provide ordinary apps a reliable power-button triple-click event.
- White, charcoal, and mint UI with large controls and “Developed by Agraj.”

## Limits to keep in mind

Google ML Kit's built-in detector is on-device AI, but it returns a limited number of tracked objects and only broad labels such as food, plants, places, and home/fashion goods. It cannot detect every object or guarantee hazard detection. The object model is bundled with the app, so camera analysis can run offline after installation. Keep using your usual cane, guide dog, or other mobility aid. Drishti does not provide reliable distance measurement or turn-by-turn instructions inside the app.

Drishti vibrates the phone. It cannot directly drive the Huawei Watch Fit 2 motor; alerts may be mirrored by Huawei Health depending on phone/watch settings. Android may limit GPS or notifications based on permissions, battery settings, and device firmware.

## Build configuration

- `compileSdk`: 36
- `targetSdk`: 36
- `minSdk`: 26
- Android Gradle Plugin 8.13.2 / Gradle 8.13 / JDK 17
- Compose BOM 2026.07.00, Lifecycle 2.10.0, CameraX 1.6.2, and ML Kit Object Detection 17.0.2

The optional GitHub Actions workflow builds a debug APK when this folder is pushed as the root of its own GitHub repository. The artifact is named `drishti-android-debug-apk`.
