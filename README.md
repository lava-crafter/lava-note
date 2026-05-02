<!--
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->

# lava_note

Lava Note is a Jetpack Compose whiteboard focused on fast handwriting, per-brush presets, and low-latency stroke rendering.

## Requirements

1. **Java Development Kit:** On Linux you can `sudo apt install openjdk-17-jdk-headless` and then `export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64` (add the export to your shell profile so Gradle always picks it up).
2. **Android SDK:** After `sudo apt install android-sdk`, export `ANDROID_SDK_ROOT=/usr/lib/android-sdk` (or `ANDROID_HOME=/usr/lib/android-sdk`) and add it to your shell profile. Use `sdkmanager --install "platform-tools" "platforms;android-34"` to pull in SDK 34 and `yes | sdkmanager --licenses` to accept licenses. Create `local.properties` beside `build.gradle.kts` with `sdk.dir=/usr/lib/android-sdk` so Gradle can find the SDK.
3. **Gradle:** Either install Gradle locally or generate the Gradle wrapper once via `gradle wrapper`. After that you can run `./gradlew assembleDebug`.

## Building the Debug APK

1. Confirm `local.properties` exists with `sdk.dir` and that your `JAVA_HOME` references JDK 17.
2. From the project root, run `./gradlew assembleDebug`. The APK will appear under `app/build/outputs/apk/debug/app-debug.apk`.
3. This build uses `com.lavacrafter.notes` as the `applicationId` and targets SDK 34 with a `minSdkVersion` of 24.

## Development notes

- The entry point is `MainActivity` which simply renders `CanvasScreen` (see `app/src/main/java/com/lavacrafter/lavanote/CanvasScreen.kt`).
- Brush presets are slot-based: pen 1, pen 2, pencil, highlighter 1, and highlighter 2 each keep their own color, size, and opacity.
- Brush preset settings are stored locally via DataStore and restored when a note is reopened.
- `CanvasScreen` feeds `androidx.input.motionprediction` predicted events into the in-progress layer, while only the real stroke is committed to history and storage.
- The prediction profile is tuned from the current display refresh rate so 60 Hz, 90 Hz, 120 Hz, and 144 Hz devices can use different prediction windows.
- UI colors and theme styles live in `app/src/main/res/values`, and the manifest declares `Theme.LavaNote` as the launcher theme.