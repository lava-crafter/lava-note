// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import android.os.IBinder
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.math.IMathPlugin
import com.lavacrafter.plugin.math.MathProtocol

internal object MathComputeConfig {
    const val PLUGIN_PACKAGE = BuildConfig.MATH_PLUGIN_PACKAGE
    const val SERVICE = "com.lavacrafter.math.plugin.MathPluginService"

    fun connect(binder: IBinder, requiredMinor: Int = 2, major: Int = MathProtocol.MAJOR): IMathPlugin {
        val plugin = ILavaPlugin.Stub.asInterface(binder)
        check(plugin.negotiate(PluginProtocol.MAJOR, PluginProtocol.MINOR) >= 0) { "PROTOCOL_UNSUPPORTED" }
        val capability = plugin.getCapability(MathProtocol.CAPABILITY, major, requiredMinor) ?: throw MathCapabilityUnsupportedException()
        return IMathPlugin.Stub.asInterface(capability)
    }
}

/** The installed math plugin does not offer the requested capability version (an older plugin). */
internal class MathCapabilityUnsupportedException : IllegalArgumentException(PROTOCOL_UNSUPPORTED) {
    companion object { const val PROTOCOL_UNSUPPORTED = "PROTOCOL_UNSUPPORTED" }
}

/** Also true for a copy made by coroutine stack-trace recovery, which keeps the message. */
internal fun Throwable.isCapabilityUnsupported(): Boolean = generateSequence(this) { it.cause }.any {
    it is MathCapabilityUnsupportedException || (it is IllegalArgumentException && it.message == MathCapabilityUnsupportedException.PROTOCOL_UNSUPPORTED)
}
