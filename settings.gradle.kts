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
