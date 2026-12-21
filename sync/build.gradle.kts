// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The sync protocol and engine: plain Kotlin/JVM so that it can run outside Android. It only knows
// a byte stream and an object repository; the app supplies both.
plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.android.lint")
    // The state store contract and the two-replica harness, shared with :app's store tests.
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testFixturesImplementation("junit:junit:4.13.2")
}

// The wire-format document carries the .proto schema; a test checks it against the message classes.
val wireSchema = rootProject.layout.projectDirectory.file("docs/sync-protocol.proto")
tasks.withType<Test>().configureEach {
    inputs.file(wireSchema).withPropertyName("wireSchema").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("lava.sync.wireSchema", wireSchema.asFile.absolutePath)
}

tasks.register("verifyFast") {
    group = "verification"
    description = "Runs the sync module's unit tests."
    dependsOn("test")
}

tasks.register("verifyStatic") {
    group = "verification"
    description = "Runs lint on the sync module."
    dependsOn("lint")
}
