// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.system

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.WeakHashMap

class WindowExperienceSession(
    private val restoreAction: () -> Unit,
) {
    fun restore() {
        restoreAction()
    }
}

object WindowExperienceController {
    // Navigation transitions can briefly compose two immersive routes in the same window.
    // Releasing the outgoing route must not show bars over the incoming route.
    private val immersiveOwners = WeakHashMap<ComponentActivity, Int>()

    fun enterImmersive(activity: ComponentActivity): WindowExperienceSession {
        immersiveOwners[activity] = (immersiveOwners[activity] ?: 0) + 1
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        var restored = false
        return WindowExperienceSession {
            if (!restored) {
                restored = true
                val remaining = (immersiveOwners[activity] ?: 1) - 1
                if (remaining > 0) {
                    immersiveOwners[activity] = remaining
                } else {
                    immersiveOwners.remove(activity)
                    WindowCompat.setDecorFitsSystemWindows(window, true)
                    WindowInsetsControllerCompat(window, window.decorView)
                        .show(WindowInsetsCompat.Type.systemBars())
                }
            }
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
