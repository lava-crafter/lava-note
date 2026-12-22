// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PeerIdentity
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.sync.ISyncReceiver
import com.lavacrafter.plugin.sync.SyncProtocol

/** Lava Connect binds this to hand over a channel another device opened; it wakes the app if needed. */
class SyncReceiverService : Service() {
    override fun onBind(intent: Intent?): IBinder {
        val coordinator = (application as LavaNoteApplication).appContainer.syncCoordinator
        return SyncReceiverPlugin(applicationContext, coordinator.isEnabled, coordinator::offer)
    }
}

/**
 * What [SyncReceiverService] serves. While nothing can sync ([enabled] false) it has no sync
 * capability, so Lava Connect does not offer the user a switch that would do nothing.
 */
internal class SyncReceiverPlugin(
    private val context: Context,
    private val enabled: Boolean,
    /** Takes a stream opened by a device, or returns false without touching it. Returns at once. */
    private val offer: (deviceId: String, stream: SyncStream) -> Boolean,
) : ILavaPlugin.Stub() {
    private val receiver = object : ISyncReceiver.Stub() {
        override fun onIncomingChannel(peerId: String?, channel: ParcelFileDescriptor?): Boolean {
            var kept = false
            try {
                PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
                if (peerId != null && channel != null && SyncProtocol.isValidDeviceId(peerId)) kept = offer(peerId, SyncChannel(channel))
                return kept
            } finally {
                // This copy is ours whatever happens, also when the caller is refused with an exception.
                if (!kept) channel?.close()
            }
        }
    }

    override fun negotiate(major: Int, minor: Int): Int {
        PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
        return if (major == PluginProtocol.MAJOR && minor >= 0) PluginProtocol.MINOR else -1
    }

    override fun getCapability(capabilityId: String?, major: Int, minor: Int): IBinder? {
        PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
        val known = capabilityId == SyncProtocol.CAPABILITY && major == SyncProtocol.MAJOR && minor in 0..SyncProtocol.MINOR
        return if (enabled && known) receiver.asBinder() else null
    }
}
