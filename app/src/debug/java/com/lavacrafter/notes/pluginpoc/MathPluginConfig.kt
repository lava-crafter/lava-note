// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.os.IBinder
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.plugin.math.IMathPlugin
import com.lavacrafter.plugin.math.MathProtocol
import com.lavacrafter.notes.math.compute.MathComputeConfig

internal object MathPluginConfig {
    const val HOST_PACKAGE = BuildConfig.APPLICATION_ID
    const val PLUGIN_PACKAGE = MathComputeConfig.PLUGIN_PACKAGE
    const val SERVICE = MathComputeConfig.SERVICE
    fun connect(binder: IBinder, major: Int = MathProtocol.MAJOR): IMathPlugin {
        return MathComputeConfig.connect(binder, requiredMinor = 1, major = major)
    }
}
