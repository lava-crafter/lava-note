// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import com.lavacrafter.notes.sync.engine.SyncStream
import kotlinx.coroutines.flow.StateFlow

/** One device Lava Connect trusts. */
internal data class SyncDevice(
    val deviceId: String,
    val name: String,
    val online: Boolean,
    /** The user allows sync with it on this device. */
    val allowed: Boolean,
    /** A channel can be opened now. */
    val ready: Boolean,
)

/** Whether Lava Connect can be used. */
internal enum class TransportState(
    /** Asking again soon would give the same answer: it takes the user to install or update something. */
    val needsUser: Boolean = false,
) {
    /** Not bound, because nothing needs it. */
    IDLE,
    CONNECTING,
    CONNECTED,
    NOT_INSTALLED(needsUser = true),

    /** Signed with another key, or it does not let this app bind it. */
    UNTRUSTED(needsUser = true),

    /** The user force-stopped it, or has never opened it; it is not started against their will. */
    STOPPED(needsUser = true),

    /** It has no sync service, or none in a version this app knows. */
    INCOMPATIBLE(needsUser = true),

    /** It died or did not answer; tried again after a while. */
    UNREACHABLE,
}

/** The way to other devices. Everything here is called, and calls back, on the control thread. */
internal interface SyncTransport {
    interface Listener {
        /** The transport works; [devices] is the complete list. */
        fun onConnected(localDeviceId: String, devices: List<SyncDevice>)

        fun onDeviceChanged(device: SyncDevice)

        /** The device is no longer trusted. */
        fun onDeviceRemoved(deviceId: String)

        /** Nothing is known about any device until the next [onConnected]. */
        fun onUnavailable(state: TransportState)
    }

    val state: StateFlow<TransportState>

    /** Set once, before the first [setWanted]. Calls to it never happen inside a call to the transport. */
    var listener: Listener?

    /** Whether to stay connected. Turning it off keeps the connection for a short time. */
    fun setWanted(wanted: Boolean)

    /** If wanted and not connected, tries again at once: the user may have installed or updated something. */
    fun retryNow()

    /** The complete list, asked for again; null when that is not possible. */
    fun devices(): List<SyncDevice>?

    /** Opens a stream to a ready device, or null. A stream can still end at once when the device refuses it. */
    fun openStream(deviceId: String): SyncStream?
}
