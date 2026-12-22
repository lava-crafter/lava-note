// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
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
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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
 *
 * Calls to Lava Connect run on a thread of their binding ([BindingCalls]) while the control thread waits,
 * so that one that never returns costs a timeout and not the control thread.
 */
internal class ConnectTransport(
    context: Context,
    private val control: ControlThread,
    private val callTimeoutMillis: Long = ANSWER_TIMEOUT_MILLIS,
) : SyncTransport {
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

    /**
     * One for all bindings: Lava Connect keeps the listener set last, and a call of an earlier binding
     * that was given up can still arrive after the one of its successor.
     */
    private val events = object : ISyncEvents.Stub() {
        override fun onPeerChanged(peer: SyncPeer?) {
            PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
            whileConnected { binding -> peer.toDevice(binding.localDeviceId)?.let { device -> tell { it.onDeviceChanged(device) } } }
        }

        override fun onPeerRemoved(deviceId: String?) {
            PeerIdentity.requireCaller(context, CONNECT_PACKAGE)
            if (deviceId == null || !SyncProtocol.isValidDeviceId(deviceId)) return
            whileConnected { tell { it.onDeviceRemoved(deviceId) } }
        }

        /** Without a connection there is no news to take: the next one begins with the complete list. */
        private fun whileConnected(task: (Binding) -> Unit) = control.execute { binding?.takeIf { it.transport != null }?.let(task) }
    }

    private inner class Binding : ServiceConnection {
        var ended = false
        val calls = BindingCalls(callTimeoutMillis)
        var answerTimeout: ControlThread.Cancellation? = null
        var transport: ISyncTransport? = null
        var localDeviceId = ""
        var connectedAt = 0L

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
        call(discard = { it?.close() }) { transport, _ -> transport.openChannel(deviceId)?.let(::SyncChannel) }

    private fun <T> call(discard: (T?) -> Unit = {}, block: (ISyncTransport, Binding) -> T?): T? {
        val current = binding ?: return null
        val transport = current.transport ?: return null
        return try {
            current.calls.run(discard) { block(transport, current) }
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
            // By default binding would start a stopped app: a user who force-stopped Lava Connect does not want it back.
            val intent = Intent(SyncProtocol.ACTION_TRANSPORT).setPackage(CONNECT_PACKAGE).addFlags(Intent.FLAG_EXCLUDE_STOPPED_PACKAGES)
            if (!context.bindService(intent, next, Context.BIND_AUTO_CREATE)) {
                unusable(next, if (isStopped()) TransportState.STOPPED else TransportState.INCOMPATIBLE)
            }
        } catch (e: SecurityException) {
            unusable(next, TransportState.UNTRUSTED)
        }
    }

    private fun isStopped(): Boolean = try {
        context.packageManager.getApplicationInfo(CONNECT_PACKAGE, 0).flags and ApplicationInfo.FLAG_STOPPED != 0
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private class Answer(val transport: ISyncTransport, val localDeviceId: String, val devices: List<SyncDevice>)

    /** Null when Lava Connect offers no sync this app can use. */
    private fun ask(binder: IBinder): Answer? {
        val plugin = ILavaPlugin.Stub.asInterface(binder)
        if (plugin.negotiate(PluginProtocol.MAJOR, PluginProtocol.MINOR) < 0) return null
        val capability = plugin.getCapability(SyncProtocol.CAPABILITY, SyncProtocol.MAJOR, SyncProtocol.MINOR)
        val transport = capability?.let(ISyncTransport.Stub::asInterface) ?: return null
        val localDeviceId = transport.localDeviceId()
        if (localDeviceId == null || !SyncProtocol.isValidDeviceId(localDeviceId)) return null
        // First the listener, then the list: no change falls between them.
        transport.setListener(events)
        return Answer(transport, localDeviceId, transport.peers().toDevices(localDeviceId))
    }

    private fun connected(current: Binding, binder: IBinder) {
        try {
            val answer = current.calls.run { ask(binder) }
            if (answer == null) {
                unusable(current, TransportState.INCOMPATIBLE)
                return
            }
            current.localDeviceId = answer.localDeviceId
            current.answerTimeout?.cancel()
            current.transport = answer.transport
            current.connectedAt = control.now()
            setState(TransportState.CONNECTED)
            tell { it.onConnected(answer.localDeviceId, answer.devices) }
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
        current.transport?.let { transport -> runCatching { current.calls.run({ listenerTakenBackLate() }) { transport.setListener(null) } } }
        current.calls.end()
        runCatching { context.unbindService(current) }
    }

    /** From another thread: the listener of a binding made meanwhile may be gone too. Connecting again sets it. */
    private fun listenerTakenBackLate() = control.execute { binding?.takeIf { it.transport != null }?.let { lost(it, "its listener was taken back") } }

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

/**
 * The calls into one binding, made one after the other on a thread of its own. [run] and [end] are for the
 * control thread. After a call that did not return in time no other is made: its thread is given up.
 */
internal class BindingCalls(private val timeoutMillis: Long) {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "sync-connect").apply { isDaemon = true } }
    private var hangs = false

    /** The result of [block], or what it threw. What comes after the timeout goes to [discard]. */
    fun <T> run(discard: (T) -> Unit = {}, block: () -> T): T {
        if (hangs) throw RemoteException("an earlier call has not returned")
        val lock = Any()
        var returned = false
        var abandoned = false
        val result = thread.submit(Callable {
            val value = block()
            val late = synchronized(lock) {
                returned = true
                abandoned
            }
            if (late) discard(value)
            value
        })
        return try {
            try {
                result.get(timeoutMillis, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                val justInTime = synchronized(lock) {
                    abandoned = !returned
                    returned
                }
                if (!justInTime) {
                    hangs = true
                    throw RemoteException("no answer to a call within $timeoutMillis ms")
                }
                result.get()
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    fun end() = thread.shutdown()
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
