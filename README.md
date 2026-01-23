# lava_note

Lava Note is a minimal Jetpack Compose whiteboard that records smooth pen strokes on a full-screen canvas.

## Requirements

1. **Java Development Kit:** On Linux you can `sudo apt install openjdk-17-jdk-headless` and then `export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64` (add the export to your shell profile so Gradle always picks it up).
2. **Android SDK:** After `sudo apt install android-sdk`, export `ANDROID_SDK_ROOT=/usr/lib/android-sdk` (or `ANDROID_HOME=/usr/lib/android-sdk`) and add it to your shell profile. Use `sdkmanager --install "platform-tools" "platforms;android-34"` to pull in SDK 34 and `yes | sdkmanager --licenses` to accept licenses. Create `local.properties` beside `build.gradle.kts` with `sdk.dir=/usr/lib/android-sdk` so Gradle can find the SDK.
3. **Gradle:** Either install Gradle locally or generate the Gradle wrapper once via `gradle wrapper`. After that you can run `./gradlew assembleDebug`.

## Building the Debug APK

1. Confirm `local.properties` exists with `sdk.dir` and that your `JAVA_HOME` references JDK 17.
2. From the project root, run `./gradlew assembleDebug`. The APK will appear under `app/build/outputs/apk/debug/app-debug.apk`.
3. This build uses `com.lavacrafter.lavanote` as the `applicationId` and targets SDK 34 with a `minSdkVersion` of 24.

## Development notes

- The entry point is `MainActivity` which simply renders `CanvasScreen` (see `app/src/main/java/com/lavanote/CanvasScreen.kt`).
- `CanvasScreen` smooths raw drag input with quadratic Bézier segments, forcing redraws via an `updateTrigger` state so the drawn path stays fluid.
- UI colors and theme styles live in `app/src/main/res/values`, and the manifest declares `Theme.LavaNote` as the launcher theme.