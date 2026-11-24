/*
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
*/

import org.gradle.api.tasks.Delete

// Dependabot alerts: the build tooling (AGP, lint, Kotlin plugin) resolves versions of these
// libraries that have published advisories. Pin them to patched releases. They only run on
// the build machine; keep this list in sync with the subprojects block below.
buildscript {
    dependencies {
        constraints {
            listOf(
                "org.bouncycastle:bcprov-jdk18on:1.87",
                "org.bouncycastle:bcpkix-jdk18on:1.87",
                "org.bouncycastle:bcutil-jdk18on:1.87",
                "com.google.guava:guava:33.8.0-jre",
                "org.bitbucket.b_c:jose4j:0.9.7",
                "org.jdom:jdom2:2.0.6.1",
                "org.apache.commons:commons-lang3:3.22.0",
                "org.apache.httpcomponents:httpclient:4.5.14",
            ).forEach { add("classpath", it) }
        }
    }
}

plugins {
    id("com.android.application") version "9.5.1" apply false
    kotlin("android") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.14" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

// Same pins for the app's own configurations (lint tool, unit-test/UTP tooling, runtime).
val patchedVersions = mapOf(
    "org.bouncycastle:bcprov-jdk18on" to "1.87",
    "org.bouncycastle:bcpkix-jdk18on" to "1.87",
    "org.bouncycastle:bcutil-jdk18on" to "1.87",
    "org.bitbucket.b_c:jose4j" to "0.9.7",
    "org.jdom:jdom2" to "2.0.6.1",
    "org.apache.commons:commons-lang3" to "3.22.0",
    "org.apache.httpcomponents:httpclient" to "4.5.14",
)
subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            val key = "${requested.group}:${requested.name}"
            if (key == "com.google.guava:guava") {
                val flavor = if (requested.version.orEmpty().endsWith("-android")) "android" else "jre"
                useVersion("33.8.0-$flavor")
                because("Dependabot: guava <= 33.7.1 advisory")
            } else {
                patchedVersions[key]?.let {
                    useVersion(it)
                    because("Dependabot: patched release of $key")
                }
            }
        }
    }
}

tasks.register<Delete>("clean") {
    delete(rootProject.buildDir)
}
