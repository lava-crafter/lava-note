import org.gradle.api.tasks.Delete

plugins {
    id("com.android.application") version "8.5.1" apply false
    kotlin("android") version "1.9.24" apply false
    kotlin("kapt") version "1.9.24" apply false
}

tasks.register<Delete>("clean") {
    delete(rootProject.buildDir)
}