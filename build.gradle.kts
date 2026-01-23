import org.gradle.api.tasks.Delete

plugins {
    id("com.android.application") version "8.4.2" apply false
    kotlin("android") version "1.9.22" apply false
}

tasks.register<Delete>("clean") {
    delete(rootProject.buildDir)
}