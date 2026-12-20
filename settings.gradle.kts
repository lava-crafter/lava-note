// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "lava_note"
include(":app")
// Platform-neutral sync protocol and engine (Kotlin/JVM, no Android dependency).
include(":sync")
// The math plugin contract (com.lavacrafter.plugins:api/math) is built from source in a checkout of
// lava_plugin_api next to this one. Without it (e.g. GitHub's dependency submission, which checks out
// only this repository) the build still configures and resolves everything else; only compiling
// :app needs the contract.
val pluginApi = file("../lava_plugin_api")
if (pluginApi.isDirectory) {
    includeBuild(pluginApi)
} else {
    logger.warn("lava_plugin_api not found at ${pluginApi.path}: the math plugin contract will not resolve, so :app cannot compile")
}
