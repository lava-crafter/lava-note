package com.lavacrafter.notes.ui.system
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


import android.os.Build
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class WindowExperienceSession(
    private val restoreAction: () -> Unit,
) {
    fun restore() {
        restoreAction()
    }
}

object WindowExperienceController {

    fun enterImmersive(activity: ComponentActivity): WindowExperienceSession {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        return WindowExperienceSession {
            WindowCompat.setDecorFitsSystemWindows(window, true)
            WindowInsetsControllerCompat(window, window.decorView)
                .show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun enterHighestRefreshRate(activity: ComponentActivity): WindowExperienceSession {
        val window = activity.window
        val originalPreferredRefreshRate = window.attributes.preferredRefreshRate
        val originalPreferredDisplayModeId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                window.attributes.preferredDisplayModeId
            } else {
                0
            }

        val params = window.attributes
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            window.windowManager.defaultDisplay
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val bestMode = display?.supportedModes?.maxByOrNull { it.refreshRate }
            if (bestMode != null) {
                params.preferredDisplayModeId = bestMode.modeId
            }
        }

        val maxRefreshRate = display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: display?.refreshRate
        if (maxRefreshRate != null && maxRefreshRate > 0f) {
            params.preferredRefreshRate = maxRefreshRate
        }
        window.attributes = params

        return WindowExperienceSession {
            val restoreParams = window.attributes
            restoreParams.preferredRefreshRate = originalPreferredRefreshRate
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                restoreParams.preferredDisplayModeId = originalPreferredDisplayModeId
            }
            window.attributes = restoreParams
        }
    }
}
