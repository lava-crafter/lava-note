package com.lavacrafter.notes.pluginpoc

import android.os.IBinder
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.math.IMathPlugin
import com.lavacrafter.plugin.math.MathProtocol

internal object MathPluginConfig {
    const val HOST_PACKAGE = BuildConfig.APPLICATION_ID
    const val PLUGIN_PACKAGE = "com.lavacrafter.math.plugin.debug"
    const val SERVICE = "com.lavacrafter.math.plugin.MathPluginService"
    fun connect(binder: IBinder, major: Int = MathProtocol.MAJOR): IMathPlugin {
        val plugin = ILavaPlugin.Stub.asInterface(binder)
        require(plugin.negotiate(PluginProtocol.MAJOR, PluginProtocol.MINOR) >= 0) { "PROTOCOL_UNSUPPORTED" }
        val capability = plugin.getCapability(MathProtocol.CAPABILITY, major, MathProtocol.MINOR)
        requireNotNull(capability) { "PROTOCOL_UNSUPPORTED" }
        return IMathPlugin.Stub.asInterface(capability)
    }
}
