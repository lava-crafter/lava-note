import org.gradle.api.tasks.Delete

plugins {
    id("com.android.application") version "9.1.0" apply false
    kotlin("android") version "2.3.20" apply false
    id("com.google.devtools.ksp") version "2.3.6" apply false
    kotlin("plugin.serialization") version "2.3.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
}

tasks.register<Delete>("clean") {
    delete(rootProject.buildDir)
}