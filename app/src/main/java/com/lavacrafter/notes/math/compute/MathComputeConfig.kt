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
        return IMathPlugin.Stub.asInterface(requireNotNull(plugin.getCapability(MathProtocol.CAPABILITY, major, requiredMinor)) {
            "PROTOCOL_UNSUPPORTED"
        })
    }
}
