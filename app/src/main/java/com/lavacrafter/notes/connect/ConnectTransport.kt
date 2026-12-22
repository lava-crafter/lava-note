// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PeerIdentity
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.sync.ISyncEvents
import com.lavacrafter.plugin.sync.ISyncTransport
import com.lavacrafter.plugin.sync.SyncPeer
import com.lavacrafter.plugin.sync.SyncProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Lava Connect of this build type. A profile build has none, so it finds nothing installed. */
internal const val CONNECT_PACKAGE = BuildConfig.CONNECT_PACKAGE

/**
 * Lava Connect as a [SyncTransport]: binds its service while wanted, checks its signature and
 * version, and follows its devices. A transport that is missing, incompatible or dead only shows in
 * [state] and the log; nothing is thrown to the caller.
 *
 * Android calls back on the main thread and Lava Connect on Binder threads; both only pass the news
 * on to the control thread, in order. An event that overtakes the reply to `peers()` therefore waits
 * behind the task that asked for the list, and is applied after it, as the contract requires.
 */
internal class ConnectTransport(context: Context, private val control: ControlThread) : SyncTransport {
    private val context = context.applicationContext
    private val mutableState = MutableStateFlow(TransportState.IDLE)
    override val state: StateFlow<TransportState> get() = mutableState
    override var listener: SyncTransport.Listener? = null

    private var wanted = false
    private var binding: Binding? = null
    private var unbindLater: ControlThread.Cancellation? = null
    private var retry: ControlThread.Cancellation? = null

    /** Failures in a row, for the delay before the next try. */
    private var failures = 0

    private inner class Binding : ServiceConnection {
        var ended = false
        var answerTimeout: ControlThread.Cancellation? = null
        var transport: ISyncTransport? = null
        var localDeviceId = ""
        var connectedAt = 0L

        val events = object : ISyncEvents.Stub() {
            override fun onPeerChanged(peer: SyncPeer?) {
                PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
                onControl { peer.toDevice(localDeviceId)?.let { device -> tell { it.onDeviceChanged(device) } } }
            }

            override fun onPeerRemoved(deviceId: String?) {
                PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
                if (deviceId == null || !SyncProtocol.isValidDeviceId(deviceId)) return
                onControl { tell { it.onDeviceRemoved(deviceId) } }
            }
        }

        override fun onServiceConnected(name: ComponentName?, binder: IBinder) = onControl { connected(this, binder) }
        override fun onServiceDisconnected(name: ComponentName?) = onControl { lost(this, "its process ended") }
        override fun onBindingDied(name: ComponentName?) = onControl { lost(this, "the binding died") }
        override fun onNullBinding(name: ComponentName?) = onControl { unusable(this, TransportState.INCOMPATIBLE) }

        /** What comes from a binding that ended meanwhile is out of date. */
        private fun onControl(task: () -> Unit) = control.execute { if (!ended) task() }
    }

    override fun setWanted(wanted: Boolean) {
        if (wanted == this.wanted) return
        this.wanted = wanted
        if (wanted) {
            unbindLater?.cancel()
            unbindLater = null
            if (binding == null) bind()
        } else {
            retry?.cancel()
            retry = null
            val current = binding
            if (current == null) {
                setState(TransportState.IDLE)
            } else {
                unbindLater = control.schedule(LINGER_MILLIS) {
                    end(current)
                    setState(TransportState.IDLE)
                    tell { it.onUnavailable(TransportState.IDLE) }
                }
            }
        }
    }

    override fun retryNow() {
        if (wanted && binding == null) bind()
    }

    override fun devices(): List<SyncDevice>? = call { transport, binding -> transport.peers().toDevices(binding.localDeviceId) }

    override fun openStream(deviceId: String): SyncStream? =
        call { transport, _ -> transport.openChannel(deviceId)?.let(::SyncChannel) }

    private fun <T> call(block: (ISyncTransport, Binding) -> T?): T? {
        val current = binding ?: return null
        val transport = current.transport ?: return null
        return try {
            block(transport, current)
        } catch (e: RemoteException) {
            lost(current, e.toString())
            null
        } catch (e: RuntimeException) {
            // What the other side threw, or a reply that cannot be read.
            lost(current, e.toString())
            null
        }
    }

    private fun bind() {
        retry?.cancel()
        retry = null
        try {
            PeerIdentity.requireTrustedPackage(context, CONNECT_PACKAGE)
        } catch (e: SecurityException) {
            val missing = e.cause is PackageManager.NameNotFoundException
            unusable(null, if (missing) TransportState.NOT_INSTALLED else TransportState.UNTRUSTED)
            return
        }
        val next = Binding()
        binding = next
        setState(TransportState.CONNECTING)
        next.answerTimeout = control.schedule(ANSWER_TIMEOUT_MILLIS) { lost(next, "no answer") }
        try {
            // Without FLAG_INCLUDE_STOPPED_PACKAGES: a user who force-stopped Lava Connect does not want it back.
            val intent = Intent(SyncProtocol.ACTION_TRANSPORT).setPackage(CONNECT_PACKAGE)
            if (!context.bindService(intent, next, Context.BIND_AUTO_CREATE)) unusable(next, TransportState.INCOMPATIBLE)
        } catch (e: SecurityException) {
            unusable(next, TransportState.UNTRUSTED)
        }
    }

    private fun connected(current: Binding, binder: IBinder) {
        try {
            val plugin = ILavaPlugin.Stub.asInterface(binder)
            val capability = if (plugin.negotiate(PluginProtocol.MAJOR, PluginProtocol.MINOR) < 0) null
                else plugin.getCapability(SyncProtocol.CAPABILITY, SyncProtocol.MAJOR, SyncProtocol.MINOR)
            val transport = capability?.let(ISyncTransport.Stub::asInterface)
            val localDeviceId = transport?.localDeviceId()
            if (transport == null || localDeviceId == null || !SyncProtocol.isValidDeviceId(localDeviceId)) {
                unusable(current, TransportState.INCOMPATIBLE)
                return
            }
            current.localDeviceId = localDeviceId
            // First the listener, then the list: no change falls between them.
            transport.setListener(current.events)
            val devices = transport.peers().toDevices(localDeviceId)
            current.answerTimeout?.cancel()
            current.transport = transport
            current.connectedAt = control.now()
            setState(TransportState.CONNECTED)
            tell { it.onConnected(localDeviceId, devices) }
        } catch (e: RemoteException) {
            lost(current, e.toString())
        } catch (e: RuntimeException) {
            lost(current, e.toString())
        }
    }

    /** The binding broke; tries again after a while. */
    private fun lost(current: Binding, why: String) {
        if (current.ended) return
        Log.w(TAG, "lost Lava Connect: $why")
        // A service that dies soon after each start must not be started again at once every time.
        if (current.transport != null && control.now() - current.connectedAt >= STABLE_MILLIS) failures = 0
        end(current)
        setState(TransportState.UNREACHABLE)
        tell { it.onUnavailable(TransportState.UNREACHABLE) }
        if (wanted) retry = control.schedule(retryDelayMillis(failures++)) { bind() }
    }

    /** Lava Connect cannot be used as it is; looks again when next wanted or on [retryNow]. */
    private fun unusable(current: Binding?, state: TransportState) {
        current?.let(::end)
        setState(state)
        tell { it.onUnavailable(state) }
    }

    private fun end(current: Binding) {
        if (current.ended) return
        current.ended = true
        current.answerTimeout?.cancel()
        unbindLater?.cancel()
        unbindLater = null
        if (binding === current) binding = null
        // Also after bindService returned false or threw: the system may still hold the connection.
        runCatching { current.transport?.setListener(null) }
        runCatching { context.unbindService(current) }
    }

    private fun setState(state: TransportState) {
        if (mutableState.value == state) return
        mutableState.value = state
        Log.i(TAG, "Lava Connect: $state")
    }

    /** Behind whatever runs now, so that the listener can call the transport again. */
    private fun tell(block: (SyncTransport.Listener) -> Unit) = control.execute { listener?.let(block) }

    companion object {
        const val LINGER_MILLIS = 15_000L
        const val ANSWER_TIMEOUT_MILLIS = 10_000L
        const val STABLE_MILLIS = 60_000L
    }
}

private fun Array<SyncPeer?>?.toDevices(localDeviceId: String): List<SyncDevice> =
    this?.mapNotNull { it.toDevice(localDeviceId) }.orEmpty()

/** Null for a device ID this app cannot use, which the contract says to ignore. */
private fun SyncPeer?.toDevice(localDeviceId: String): SyncDevice? {
    val id = this?.deviceId
    if (id == null || !SyncProtocol.isValidDeviceId(id) || id == localDeviceId) {
        Log.w(TAG, "ignored a device with an unusable ID")
        return null
    }
    return SyncDevice(id, name.orEmpty(), online, allowed, ready)
}
