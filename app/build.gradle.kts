// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import groovy.json.JsonSlurper
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.tasks.Exec
import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseSigningPropertiesFile = File(System.getProperty("user.home"), ".android/release-signing.properties")
val releaseKeystoreFile = File(System.getProperty("user.home"), ".android/my-release-key.jks")

val releaseSigningProperties = Properties()
val enableShapeDebugRecording = providers.gradleProperty("enableShapeDebugRecording")
    .orNull?.toBooleanStrictOrNull() ?: false
val enablePdfDebugDiagnostics = providers.gradleProperty("enablePdfDebugDiagnostics")
    .orNull?.toBooleanStrictOrNull() ?: true

val hasReleaseSigning =
    releaseSigningPropertiesFile.exists() && releaseKeystoreFile.exists()

if (hasReleaseSigning) {
    releaseSigningPropertiesFile.inputStream().use {
        releaseSigningProperties.load(it)
    }
} else {
    println("Release signing files not found. Release builds will be unsigned.")
}

extensions.configure<ApplicationExtension> {
    namespace = "com.lavacrafter.notes"
    // Compose 1.13 requires compiling against API 37.1 or later; targetSdk stays 37.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.lavacrafter.notes"
        minSdk = 24
        targetSdk = 37
        versionCode = 2
        versionName = "1.0.0-alpha.1"
        manifestPlaceholders["mathPluginPackage"] = "com.lavacrafter.math.plugin"
        buildConfigField("String", "MATH_PLUGIN_PACKAGE", "\"com.lavacrafter.math.plugin\"")
        manifestPlaceholders["connectPackage"] = "com.lavacrafter.connect"
        buildConfigField("String", "CONNECT_PACKAGE", "\"com.lavacrafter.connect\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["clearPackageData"] = "true"

        ndk {
            abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        animationsDisabled = true
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseSigningProperties.getProperty("storePassword")
                keyAlias = releaseSigningProperties.getProperty("keyAlias")
                keyPassword = releaseSigningProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["mathPluginPackage"] = "com.lavacrafter.math.plugin.debug"
            buildConfigField("String", "MATH_PLUGIN_PACKAGE", "\"com.lavacrafter.math.plugin.debug\"")
            manifestPlaceholders["connectPackage"] = "com.lavacrafter.connect.debug"
            buildConfigField("String", "CONNECT_PACKAGE", "\"com.lavacrafter.connect.debug\"")
            buildConfigField("boolean", "ENABLE_PDF_BACKEND", "true")
            buildConfigField("boolean", "ENABLE_HISTORY_TILE_APPEND_CACHE", "true")
            buildConfigField("boolean", "ENABLE_SHAPE_DEBUG_RECORDING", enableShapeDebugRecording.toString())
            buildConfigField("boolean", "ENABLE_PDF_DEBUG_DIAGNOSTICS", enablePdfDebugDiagnostics.toString())
            buildConfigField("boolean", "ENABLE_CANVAS_PERFORMANCE_METRICS", "false")
            buildConfigField("boolean", "ENABLE_CANVAS_MEASUREMENT_DETAILS", "false")
        }

        release {
            isMinifyEnabled = false

            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }

            buildConfigField("boolean", "ENABLE_PDF_BACKEND", "true")
            buildConfigField("boolean", "ENABLE_HISTORY_TILE_APPEND_CACHE", "true")
            buildConfigField("boolean", "ENABLE_SHAPE_DEBUG_RECORDING", "false")
            buildConfigField("boolean", "ENABLE_PDF_DEBUG_DIAGNOSTICS", "false")
            // Small numeric counters only: no debug snapshots, strings, or test automation.
            buildConfigField("boolean", "ENABLE_CANVAS_PERFORMANCE_METRICS", "true")
            buildConfigField("boolean", "ENABLE_CANVAS_MEASUREMENT_DETAILS", "false")
        }

        create("profile") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".profile"
            manifestPlaceholders["mathPluginPackage"] = "com.lavacrafter.math.plugin.profile"
            buildConfigField("String", "MATH_PLUGIN_PACKAGE", "\"com.lavacrafter.math.plugin.profile\"")
            manifestPlaceholders["connectPackage"] = "com.lavacrafter.connect.profile"
            buildConfigField("String", "CONNECT_PACKAGE", "\"com.lavacrafter.connect.profile\"")
            isDebuggable = false
            buildConfigField("boolean", "ENABLE_CANVAS_MEASUREMENT_DETAILS", "true")
            // Profileable builds must be locally installable even when release signing is absent.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    sourceSets {
        // Test the exact input-source helper with the existing unit-test variant. Automation
        // remains exclusive to the Profile app; neither Debug nor Release app includes it.
        getByName("profile").kotlin.srcDir("src/profileShared/java")
        getByName("test").kotlin.srcDir("src/profileShared/java")
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // The sync engine; the app supplies its state store (data/sync) and its byte streams (connect).
    implementation(project(":sync"))
    implementation("com.lavacrafter.plugins:sync:1.0.0-alpha.1")
    implementation("com.lavacrafter.plugins:math:1.0.0-alpha.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")

    implementation(composeBom)
    testImplementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Versions come from the BOM.
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.input:input-motionprediction:1.0.0")

    val inkVersion = "1.1.0-alpha10"
    implementation("androidx.ink:ink-brush:$inkVersion")
    implementation("androidx.ink:ink-geometry:$inkVersion")
    implementation("androidx.ink:ink-authoring:$inkVersion")
    implementation("androidx.ink:ink-strokes:$inkVersion")
    implementation("androidx.ink:ink-rendering:$inkVersion")
    implementation("androidx.ink:ink-nativeloader:$inkVersion")

    val roomVersion = "2.8.4"

    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    implementation("androidx.navigation3:navigation3-runtime:1.2.2")
    implementation("androidx.navigation3:navigation3-ui:1.2.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-navigation3:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.datastore:datastore-preferences:1.2.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.commonmark:commonmark:0.24.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.24.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.24.0")
    implementation("org.commonmark:commonmark-ext-task-list-items:0.24.0")
    implementation("io.legere:pdfiumandroid:2.0.3")

    testImplementation("junit:junit:4.13.2")
    // The state store contract and the two-replica harness of :sync.
    testImplementation(testFixtures(project(":sync")))
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.7.0")
    androidTestImplementation("androidx.room:room-testing:$roomVersion")
    androidTestImplementation(testFixtures(project(":sync")))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestUtil("androidx.test:orchestrator:1.6.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// RealBackupRehearsalTest restores a real backup and runs only when given one:
// -PrehearsalZip=<archive> [-PrehearsalReport=<file>]. It reads every note of the archive.
val rehearsalZip = providers.gradleProperty("rehearsalZip").orNull
val rehearsalReport = providers.gradleProperty("rehearsalReport").orNull
tasks.withType<Test>().configureEach {
    if (rehearsalZip != null) {
        systemProperty("lava.rehearsalZip", file(rehearsalZip).absolutePath)
        rehearsalReport?.let { systemProperty("lava.rehearsalReport", file(it).absolutePath) }
        maxHeapSize = "6g"
    }
}

/** Fails when a module shipped in the release has no entry in assets/licenses/components.json. */
abstract class VerifyLicensesTask : DefaultTask() {
    @get:Input abstract val modules: SetProperty<String>
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val licenses: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val appLicense: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val appNotice: RegularFileProperty

    @TaskAction
    fun verify() {
        val directory = licenses.get().asFile
        @Suppress("UNCHECKED_CAST")
        val components = JsonSlurper().parse(directory.resolve("components.json")) as List<Map<String, Any>>
        // "group:name" covers every version; an entry with a version covers that one only.
        val patterns = components.flatMap { it["modules"] as List<*> }.map { pattern ->
            Regex(pattern.toString().split("*").joinToString(".*") { Regex.escape(it) } + "(:.*)?")
        }
        val problems = modules.get().sorted().filter { module -> patterns.none { it.matches(module) } }
            .map { "no license entry for $it" } +
            components.flatMap { it["files"] as List<*> }.distinct().filterNot { directory.resolve(it.toString()).isFile }
                .map { "missing text $it" } +
            listOf("Apache-2.0.txt" to appLicense, "NOTICE.txt" to appNotice)
                .filter { (name, original) -> directory.resolve(name).readText() != original.get().asFile.readText() }
                .map { (name, original) -> "$name differs from ${original.get().asFile.name}" }
        if (problems.isNotEmpty()) {
            throw GradleException("Update app/src/main/assets/licenses:\n" + problems.joinToString("\n"))
        }
    }
}

fun shippedModules(root: ResolvedComponentResult): Set<String> {
    val seen = mutableSetOf(root)
    val queue = ArrayDeque(listOf(root))
    while (queue.isNotEmpty()) {
        queue.removeFirst().dependencies.filterIsInstance<ResolvedDependencyResult>()
            .forEach { if (seen.add(it.selected)) queue += it.selected }
    }
    return seen.mapNotNull { (it.id as? ModuleComponentIdentifier)?.displayName }.toSet()
}

val verifyLicenses = tasks.register<VerifyLicensesTask>("verifyLicenses") {
    group = "verification"
    description = "Checks that the app shows a license for every module in the release."
    licenses.set(layout.projectDirectory.dir("src/main/assets/licenses"))
    appLicense.set(rootProject.layout.projectDirectory.file("LICENSE"))
    appNotice.set(rootProject.layout.projectDirectory.file("NOTICE"))
    modules.addAll(configurations.named("coreLibraryDesugaring")
        .flatMap { it.incoming.resolutionResult.rootComponent }.map(::shippedModules))
}
extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants(selector().withBuildType("release")) { variant ->
        verifyLicenses.configure {
            modules.addAll(variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map(::shippedModules))
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyLicenses) }

tasks.register("verifyFast") {
    group = "verification"
    description = "Runs deterministic tests, Android-test compilation, and debug dex packaging."
    dependsOn("testDebugUnitTest", "compileDebugAndroidTestKotlin", "assembleDebug", "verifyLicenses")
}

tasks.register("verifyStatic") {
    group = "verification"
    description = "Runs Android lint separately from the green fast verification gate."
    dependsOn("lintDebug")
}

tasks.register("verifyDevice") {
    group = "verification"
    description = "Runs instrumented tests on all connected Android devices."
    dependsOn("connectedDebugAndroidTest")
}

/**
 * Options every tools/device-test/run.py task takes besides -Pserial and -Porientation:
 * -PnoDeviceSettings=true changes no device setting (remote device labs can drop the device on
 * `svc power stayon`), -PtimeoutMinutes=<n> stops an instrumentation run that takes longer,
 * -PupgradeFromAppApk / -PupgradeFromTestApk name the older build for -Psuite=storage-upgrade.
 */
fun deviceRunnerOptions(): List<String> = buildList {
    if (providers.gradleProperty("noDeviceSettings").map(String::toBoolean).getOrElse(false)) add("--no-device-settings")
    providers.gradleProperty("timeoutMinutes").orNull?.takeIf(String::isNotBlank)?.let { addAll(listOf("--timeout-minutes", it)) }
    providers.gradleProperty("measurementRetrievalSeconds").orNull?.takeIf(String::isNotBlank)?.let {
        addAll(listOf("--measurement-retrieval-seconds", it))
    }
    // -Psuite=storage-upgrade: the older debug build whose notes this build must read.
    addAll(apkOption("upgradeFromAppApk", "--upgrade-from-app-apk"))
    addAll(apkOption("upgradeFromTestApk", "--upgrade-from-test-apk"))
}

/** A relative path is taken from where Gradle was started; run.py itself runs in app/. */
fun apkOption(property: String, option: String): List<String> =
    providers.gradleProperty(property).orNull?.takeIf(String::isNotBlank)
        ?.let { listOf(option, gradle.startParameter.currentDir.resolve(it).absolutePath) }.orEmpty()

tasks.register<Exec>("deviceAcceptance") {
    group = "verification"
    description = "Builds and runs debug-only real-device acceptance tests with automatic artifacts."
    dependsOn("assembleDebug", "assembleDebugAndroidTest")
    val serial = providers.gradleProperty("serial")
    val suite = providers.gradleProperty("suite").orElse("smoke")
    val orientation = providers.gradleProperty("orientation")
    val guidedStylus = providers.gradleProperty("guidedStylus").map(String::toBoolean).orElse(false)
    val arguments = mutableListOf(
        "python3",
        rootProject.file("tools/device-test/run.py").absolutePath,
        "--suite",
        suite.get(),
    )
    serial.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--serial", it) }
    orientation.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--orientation", it) }
    arguments += deviceRunnerOptions()
    // A second device: the suite then runs on both at once.
    providers.gradleProperty("peerSerial").orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--peer-serial", it) }
    // A debug build of Lava Connect to install next to the app.
    arguments += apkOption("connectApk", "--connect-apk")
    if (guidedStylus.get()) arguments += "--guided-stylus"
    commandLine(arguments)
}

tasks.register<Exec>("profileBaseline") {
    group = "verification"
    description = "Runs the profileable release-like PDF raster baseline with device artifacts."
    dependsOn("assembleProfile")
    val serial = providers.gradleProperty("serial")
    val orientation = providers.gradleProperty("orientation")
    val arguments = mutableListOf(
        "python3",
        rootProject.file("tools/device-test/run.py").absolutePath,
        "--suite",
        "profile-baseline",
    )
    serial.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--serial", it) }
    orientation.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--orientation", it) }
    arguments += deviceRunnerOptions()
    commandLine(arguments)
}

tasks.register<Exec>("profilePerformance") {
    group = "verification"
    description = "Runs the Phase 4 profileable performance workload with device artifacts."
    dependsOn("assembleProfile")
    val serial = providers.gradleProperty("serial")
    val orientation = providers.gradleProperty("orientation")
    val refreshRate = providers.gradleProperty("refreshRate")
    val arguments = mutableListOf(
        "python3",
        rootProject.file("tools/device-test/run.py").absolutePath,
        "--suite",
        "profile-performance",
    )
    serial.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--serial", it) }
    orientation.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--orientation", it) }
    arguments += deviceRunnerOptions()
    refreshRate.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--refresh-rate", it) }
    commandLine(arguments)
}

tasks.register<Exec>("profileCanvasPerformance") {
    group = "verification"
    description = "Runs five repeated real-Canvas profileable workloads and summarizes their distributions."
    dependsOn("assembleProfile")
    val serial = providers.gradleProperty("serial")
    val orientation = providers.gradleProperty("orientation")
    val refreshRate = providers.gradleProperty("refreshRate")
    val iterations = providers.gradleProperty("iterations").orElse("5")
    val arguments = mutableListOf(
        "python3",
        rootProject.file("tools/device-test/run.py").absolutePath,
        "--suite",
        "profile-canvas-performance",
        "--iterations",
        iterations.get(),
    )
    serial.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--serial", it) }
    orientation.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--orientation", it) }
    arguments += deviceRunnerOptions()
    refreshRate.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--refresh-rate", it) }
    // -Pscenarios=canvas-strokes,canvas-mixed runs only those scenarios; the report is then marked partial.
    providers.gradleProperty("scenarios").orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--scenarios", it) }
    commandLine(arguments)
}

val verificationPython = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"

tasks.register<Exec>("verifyReleaseIsolation") {
    group = "verification"
    description = "Verifies that debug automation code and semantic markers are absent from release."
    dependsOn("assembleRelease", "verifyProfileIsolation")
    val python = verificationPython
    val script = rootProject.file("tools/device-test/verify_release_isolation.py").absolutePath
    // Without release signing files AGP writes app-release-unsigned.apk instead. Pick the name from
    // the same condition that decides signing, so a leftover APK of the other kind is never checked.
    val releaseApkName = if (hasReleaseSigning) "app-release.apk" else "app-release-unsigned.apk"
    val releaseApk = layout.buildDirectory.file("outputs/apk/release/$releaseApkName")
    doFirst {
        val apk = releaseApk.get().asFile
        if (!apk.isFile) throw GradleException("Release APK not found: $apk")
        commandLine(python, script, apk.absolutePath, "--release")
    }
}

tasks.register<Exec>("verifyProfileIsolation") {
    group = "verification"
    description = "Verifies that the profileable release-like APK excludes debug automation code."
    dependsOn("assembleProfile")
    commandLine(
        verificationPython,
        rootProject.file("tools/device-test/verify_release_isolation.py").absolutePath,
        layout.buildDirectory.file("outputs/apk/profile/app-profile.apk").get().asFile.absolutePath,
    )
}

tasks.register<Exec>("deviceGuidedStylus") {
    group = "verification"
    description = "Prepares a debug-only note, then guides a physical S Pen session while collecting artifacts."
    dependsOn("assembleDebug", "assembleDebugAndroidTest")
    notCompatibleWithConfigurationCache("Interactive S Pen confirmation requires the caller's standard input.")
    val serial = providers.gradleProperty("serial")
    val orientation = providers.gradleProperty("orientation")
    val arguments = mutableListOf(
        "python3",
        rootProject.file("tools/device-test/run.py").absolutePath,
        "--suite",
        "smoke",
        "--guided-stylus",
    )
    serial.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--serial", it) }
    orientation.orNull?.takeIf(String::isNotBlank)?.let { arguments += listOf("--orientation", it) }
    arguments += deviceRunnerOptions()
    standardInput = System.`in`
    commandLine(arguments)
}
