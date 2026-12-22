// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import com.lavacrafter.notes.data.sync.PersistentSyncStateStore
import com.lavacrafter.notes.sync.engine.StreamSyncRunner
import com.lavacrafter.notes.sync.engine.SyncIndex
import com.lavacrafter.notes.sync.engine.SyncSession
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.SyncStateStore
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.StateFlow

/**
 * Runs the sync sessions of the app, one at a time.
 *
 * The app opens sessions only while it is on screen; a session another device opens is served at any
 * time. So two devices sync whenever the app is open on either of them.
 *
 * - The control thread owns everything here that is not marked otherwise, and all of [transport].
 * - The session thread owns the state store and the index: it opens the store, brings the index in
 *   line with the repositories, runs the sessions and forgets removed devices.
 * - Binder threads only call [offer], which asks [slot] and returns.
 *
 * With no object type registered nothing happens at all: no thread, no binding, no state on disk.
 */
internal class SyncCoordinator(
    private val types: SyncObjectTypes,
    private val transport: SyncTransport,
    private val control: ControlThread,
    private val sessionThread: Executor,
    private val keepAlive: SyncKeepAlive,
    private val openState: () -> SyncStateStore,
) : SyncTransport.Listener {
    val isEnabled: Boolean = !types.isEmpty

    val transportState: StateFlow<TransportState> get() = transport.state

    private val slot = SyncSlot()
    private val scheduler = SyncScheduler()
    private var visible = false

    /** Null while the transport is not connected. */
    private var localDeviceId: String? = null
    private val devices = HashMap<String, SyncDevice>()
    private var timer: ControlThread.Cancellation? = null

    /** A stream another device opened before the transport was connected. */
    private var waiting: SyncSlot.Claim? = null
    private var waitingTimeout: ControlThread.Cancellation? = null

    /** Session thread only. */
    private var state: SyncStateStore? = null

    /** The index may differ from the repositories: compare them before the next session. */
    @Volatile private var indexOutdated = true

    private class Running(val deviceId: String, val runner: StreamSyncRunner)

    @Volatile private var running: Running? = null

    private sealed interface Outcome {
        class Finished(val hasUnsentChanges: Boolean) : Outcome
        data object Failed : Outcome
    }

    init {
        transport.listener = this
    }

    /** Whether the app is on screen. From any thread. */
    fun setVisible(visible: Boolean) = onControl {
        this.visible = visible
        // The user may have installed or updated Lava Connect meanwhile.
        if (visible) transport.retryNow()
        update()
    }

    /**
     * Takes a [stream] that [deviceId] opened, or returns false and leaves it to the caller. Returns
     * at once. Whether the device may sync is checked afterwards; the stream just ends if not.
     */
    fun offer(deviceId: String, stream: SyncStream): Boolean {
        if (!isEnabled) return false
        val claim = slot.offer(deviceId, stream) ?: return false
        onControl { admit(claim) }
        return true
    }

    /** The app changed [key] to content with [hash] and [size] (null hash: deleted). Call after the change is stored; from any thread. */
    fun localChanged(key: ObjectKey, hash: ContentHash?, size: Long) {
        if (!isEnabled) return
        // The device whose session has taken the change over.
        val informed = running?.takeIf { it.runner.notifyLocalChange(key, hash, size) }?.deviceId
        if (informed == null) indexOutdated = true
        onControl {
            scheduler.changed(control.now(), except = informed)
            update()
        }
    }

    /** Objects whose writing was deferred can be written now. From any thread. */
    fun deferredObjectsReady() = onControl {
        scheduler.wantAll(control.now())
        update()
    }

    private fun onControl(task: () -> Unit) {
        if (isEnabled) control.execute(task)
    }

    override fun onConnected(localDeviceId: String, devices: List<SyncDevice>) {
        this.localDeviceId = localDeviceId
        apply(devices)
        val claim = takeWaiting()
        if (claim != null) serve(claim) else update()
    }

    override fun onDeviceChanged(device: SyncDevice) {
        apply(device)
        update()
    }

    override fun onDeviceRemoved(deviceId: String) {
        drop(deviceId)
        sessionThread.execute { forget { it == deviceId } }
        update()
    }

    override fun onUnavailable(state: TransportState) {
        localDeviceId = null
        // A session in progress ends by itself when its stream does.
        for (id in devices.keys) scheduler.setReady(id, false, control.now())
        devices.clear()
        if (state.needsUser) takeWaiting()?.let { end(it, Outcome.Failed) }
        update()
    }

    private fun apply(list: List<SyncDevice>) {
        val listed = list.mapTo(HashSet()) { it.deviceId }
        for (id in devices.keys - listed) drop(id)
        list.forEach(::apply)
        // An empty list also comes from a Lava Connect that was just installed again. Forgetting a
        // device for nothing makes the next merge with it worse; remembering one only takes space.
        if (listed.isNotEmpty()) sessionThread.execute { forget { it !in listed } }
    }

    private fun apply(device: SyncDevice) {
        devices[device.deviceId] = device
        scheduler.setReady(device.deviceId, device.ready, control.now())
        if (!device.allowed) slot.cancel(device.deviceId)
    }

    private fun drop(deviceId: String) {
        devices.remove(deviceId)
        scheduler.remove(deviceId)
        slot.cancel(deviceId)
    }

    /** Opens the next session if one is due, or sets the timer for it. */
    private fun update() {
        transport.setWanted(visible || slot.isBusy)
        timer?.cancel()
        timer = null
        val local = localDeviceId
        if (!visible || local == null || slot.isBusy) return
        val due = scheduler.next() ?: return
        val delay = due.at - control.now()
        if (delay > 0) timer = control.schedule(delay) { update() } else open(due.deviceId, local)
    }

    private fun open(deviceId: String, localDeviceId: String) {
        // Null when a stream came in just now; its session brings everything up to date.
        val claim = slot.claim(deviceId, localDeviceId) ?: return
        scheduler.started(deviceId)
        val stream = if (keepAlive.start()) transport.openStream(deviceId) else null
        when {
            stream == null -> end(claim, Outcome.Failed)
            claim.attach(stream) -> run(claim, localDeviceId)
            else -> {
                stream.close()
                end(claim, Outcome.Failed)
            }
        }
    }

    /** A stream another device opened now has the slot. */
    private fun admit(claim: SyncSlot.Claim) {
        // It has replaced the one before.
        takeWaiting()?.let { end(it, Outcome.Failed) }
        if (localDeviceId != null) {
            serve(claim)
            return
        }
        waiting = claim
        waitingTimeout = control.schedule(WAIT_FOR_TRANSPORT_MILLIS) {
            Log.w(TAG, "refused a stream from ${shortId(claim.deviceId)}: Lava Connect does not answer")
            takeWaiting()?.let { end(it, Outcome.Failed) }
        }
        update()
        transport.retryNow()
    }

    private fun takeWaiting(): SyncSlot.Claim? {
        waitingTimeout?.cancel()
        waitingTimeout = null
        return waiting.also { waiting = null }
    }

    private fun serve(claim: SyncSlot.Claim) {
        val local = localDeviceId
        // The stream may be faster than the news that the user has allowed the device.
        if (devices[claim.deviceId]?.allowed != true) transport.devices()?.let(::apply)
        if (local == null || claim.deviceId == local || devices[claim.deviceId]?.allowed != true) {
            Log.w(TAG, "refused a stream from ${shortId(claim.deviceId)}: sync with it is not allowed")
            end(claim, Outcome.Failed)
            return
        }
        scheduler.started(claim.deviceId)
        run(claim, local)
        update()
    }

    private fun run(claim: SyncSlot.Claim, localDeviceId: String) = sessionThread.execute {
        var outcome: Outcome = Outcome.Failed
        try {
            if (!claim.isCancelled) outcome = runSession(claim, localDeviceId)
        } catch (e: Exception) {
            // The index may no longer describe the object that was being written.
            indexOutdated = true
            Log.w(TAG, "session with ${shortId(claim.deviceId)} failed", e)
        } finally {
            running = null
            claim.close()
            control.execute { end(claim, outcome) }
        }
    }

    private fun end(claim: SyncSlot.Claim, outcome: Outcome) {
        claim.close()
        slot.release(claim)
        if (!slot.isBusy) keepAlive.stop()
        val now = control.now()
        when (outcome) {
            // A cancelled session was replaced, or its device may not sync any more.
            Outcome.Failed -> if (!claim.isCancelled) scheduler.failed(claim.deviceId, now)
            is Outcome.Finished -> scheduler.succeeded(claim.deviceId, outcome.hasUnsentChanges, now)
        }
        update()
    }

    // The rest runs on the session thread.

    private fun state(): SyncStateStore = state ?: openState().also { state = it }

    private fun runSession(claim: SyncSlot.Claim, localDeviceId: String): Outcome {
        val startedAt = control.now()
        val state = state()
        val index = SyncIndex(state, localDeviceId)
        val session = SyncSession(localDeviceId, state, index, types, expectedPeer = claim.deviceId)
        val runner = StreamSyncRunner(session, checkNotNull(claim.stream()))
        // Before the scan: a change made during it waits in the runner and is recorded after it.
        running = Running(claim.deviceId, runner)
        val known = state.localSequence
        if (indexOutdated) {
            // Reset first: a change that comes too late for this scan sets it again.
            indexOutdated = false
            index.scan(types.inventory(), types::covers)
        }
        val result = runner.run()
        val stats = result.stats
        Log.i(
            TAG,
            "session with ${shortId(claim.deviceId)} ${if (claim.isOutgoing) "opened here" else "opened there"}: " +
                "${if (result.finished) "finished" else "failed (${result.failure})"} in ${control.now() - startedAt} ms, " +
                "fetched ${stats.objectsFetched}, served ${stats.objectsServed}, merged ${stats.merges}, " +
                "deferred ${result.deferredKeys.size}",
        )
        // Also after a failed session: what this device received is new to the other devices.
        if (state.localSequence > known) control.execute {
            scheduler.changed(control.now(), except = claim.deviceId)
            update()
        }
        return if (result.finished) Outcome.Finished(result.hasUnsentChanges) else Outcome.Failed
    }

    /** Drops what the state store knows about the devices [gone] accepts. */
    private fun forget(gone: (String) -> Boolean) {
        try {
            val state = state()
            for (id in state.peerIds().filter(gone)) {
                state.forgetPeer(id)
                Log.i(TAG, "forgot ${shortId(id)}")
            }
        } catch (e: Exception) {
            // Tried again with the next complete list of devices.
            Log.w(TAG, "cannot forget removed devices", e)
        }
    }

    companion object {
        const val WAIT_FOR_TRANSPORT_MILLIS = 10_000L

        fun create(context: Context, types: List<SyncObjectType>): SyncCoordinator {
            val control = ExecutorControlThread()
            return SyncCoordinator(
                types = SyncObjectTypes(types),
                transport = ConnectTransport(context, control),
                control = control,
                sessionThread = Executors.newSingleThreadExecutor { Thread(it, "sync-session").apply { isDaemon = true } },
                keepAlive = ServiceSyncKeepAlive(context),
                openState = { PersistentSyncStateStore.open(context) },
            )
        }
    }
}

/** Reports when the first activity of the app shows and when the last one no longer does. */
internal class AppVisibility(private val onChange: (Boolean) -> Unit) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) onChange(true)
    }

    override fun onActivityStopped(activity: Activity) {
        // An activity that was already started when this was registered is not counted.
        if (started > 0 && --started == 0) onChange(false)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
