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

// The format documents carry .proto schemas; tests check them against the message classes.
val schemas = mapOf(
    "wireSchema" to "docs/sync-protocol.proto",
    "objectSchema" to "docs/sync-objects.proto",
    "taskSchema" to "docs/sync-tasks.proto",
)
tasks.withType<Test>().configureEach {
    for ((name, path) in schemas) {
        val schema = rootProject.layout.projectDirectory.file(path)
        inputs.file(schema).withPropertyName(name).withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty("lava.sync.$name", schema.asFile.absolutePath)
    }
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
