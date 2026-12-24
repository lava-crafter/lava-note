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
import com.lavacrafter.notes.sync.engine.SyncConfig
import com.lavacrafter.notes.sync.engine.SyncIndex
import com.lavacrafter.notes.sync.engine.SyncSession
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.SyncStateStore
import java.io.Closeable
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.StateFlow

/**
 * Runs the sync sessions of the app, one at a time.
 *
 * The app opens sessions only while it is on screen and for a minute after, to send the last changes;
 * a session another device opens is served at any time. So two devices sync whenever the app is open on either of them.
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
    private val maxObjectBytes: Long = SyncConfig().maxObjectBytes,
    /** Wall-clock time, by which the newer of two devices' changes wins. */
    private val clock: () -> Long = System::currentTimeMillis,
) : SyncTransport.Listener {
    val isEnabled: Boolean = !types.isEmpty

    val transportState: StateFlow<TransportState> get() = transport.state

    private val slot = SyncSlot()
    private val scheduler = SyncScheduler()
    private var visible = false

    /**
     * After leaving the screen, sessions due before this time are still opened. Set only when the app is
     * left and never extended, whatever happens until then, so that nothing keeps the app syncing by itself.
     */
    private var openUntil = Long.MIN_VALUE

    /** Null while the transport is not connected. */
    private var localDeviceId: String? = null
    private val devices = HashMap<String, SyncDevice>()
    private var timer: ControlThread.Cancellation? = null

    /** A stream another device opened before the transport was connected. */
    private var waiting: SyncSlot.Claim? = null
    private var waitingTimeout: ControlThread.Cancellation? = null

    /** Session thread only. */
    private var state: SyncStateStore? = null

    /** The index may differ from the repositories: compare them before the next session. Set on the session thread only. */
    @Volatile private var indexOutdated = true

    private class Running(val deviceId: String, val runner: StreamSyncRunner)

    /**
     * Session thread only. Smaller for a while after a session ran out of memory, so that one object
     * cannot stop them all. The memory may have been needed elsewhere, so the full limit is tried again
     * later; if that fails, the next session goes straight to [fallbackLimit] and not down by halves.
     */
    private var objectLimit = maxObjectBytes

    /** Twice the limit that worked before the full one was tried again, until that has proved itself; otherwise [objectLimit]. */
    private var fallbackLimit = maxObjectBytes
    private var objectLimitUntil = 0L

    private class Change(val hash: ContentHash?, val size: Long, val atMillis: Long)

    /** Guards the two below, so that the changes of one object are recorded in the order they were made. */
    private val changeLock = Any()
    private var running: Running? = null

    /** The latest change of each object that no session has taken over; recorded before the next one. */
    private val pendingChanges = LinkedHashMap<ObjectKey, Change>()

    /** The changes [running] has taken over: pending again if it throws, which could be before it recorded them. */
    private val takenChanges = LinkedHashMap<ObjectKey, Change>()

    private sealed interface Outcome {
        class Finished(val hasUnsentChanges: Boolean) : Outcome
        data object Failed : Outcome
    }

    init {
        transport.listener = this
    }

    /** Whether the app is on screen. From any thread. */
    fun setVisible(visible: Boolean) = onControl {
        if (this.visible && !visible) {
            // Screens save when they are left, so more changes may come just after this.
            openUntil = control.now() + LEAVING_MILLIS
            scheduler.hurry(control.now())
        }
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
        val change = Change(hash, size, clock())
        // The device whose session has taken the change over.
        val informed = synchronized(changeLock) {
            val taken = running?.takeIf { it.runner.notifyLocalChange(key, hash, size, change.atMillis) }
            (if (taken == null) pendingChanges else takenChanges)[key] = change
            taken?.deviceId
        }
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
        sessionThread.execute { forget(deviceId) }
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
        // A device missing here is not forgotten: a Lava Connect that was installed again also lacks
        // it. Forgetting a device for nothing makes the next merge with it worse; remembering one
        // only takes space.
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

    /**
     * Opens the next session if one is due, or sets the timer for it. While sessions may be opened the
     * transport stays wanted, also with nothing to send: without it no device is ready when that changes.
     */
    private fun update() {
        timer?.cancel()
        timer = null
        val now = control.now()
        val isLeaving = !visible && now < openUntil
        transport.setWanted(visible || isLeaving || slot.isBusy)
        if (slot.isBusy) return
        val local = localDeviceId
        val due = if (local != null && (visible || isLeaving)) scheduler.next() else null
        when {
            local != null && due != null && due.at <= now -> open(due.deviceId, local)
            due != null && (visible || due.at < openUntil) -> timer = control.schedule(due.at - now) { update() }
            isLeaving -> timer = control.schedule(openUntil - now) { update() }
        }
    }

    private fun open(deviceId: String, localDeviceId: String) {
        // Null when a stream came in just now; its session brings everything up to date.
        val claim = slot.claim(deviceId, localDeviceId) ?: return
        holding(claim) { open(claim, localDeviceId) }
    }

    private fun open(claim: SyncSlot.Claim, localDeviceId: String) {
        scheduler.started(claim.deviceId)
        when {
            !keepAlive.start() -> end(claim, Outcome.Failed)
            // Before the stream is opened: the other device does not wait long for a first frame.
            indexOutdated -> onSessionThread(claim) {
                if (!claim.isCancelled) passOnNews(claim) { updateIndex(SyncIndex(state(), localDeviceId, clock), null) }
                control.execute { connect(claim, localDeviceId) }
            }
            else -> connect(claim, localDeviceId)
        }
    }

    /** On the control thread: whatever [task] throws, the claim ends. One left behind would block the slot for good. */
    private fun holding(claim: SyncSlot.Claim, task: () -> Unit) {
        try {
            task()
        } catch (e: Throwable) {
            Log.e(TAG, "session with ${shortId(claim.deviceId)} not started", e)
            end(claim, Outcome.Failed)
        }
    }

    private fun connect(claim: SyncSlot.Claim, localDeviceId: String) = holding(claim) {
        val stream = if (claim.isCancelled) null else transport.openStream(claim.deviceId)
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
    private fun admit(claim: SyncSlot.Claim) = holding(claim) {
        // It has replaced the one before.
        takeWaiting()?.let { end(it, Outcome.Failed) }
        if (localDeviceId != null) {
            serve(claim)
            return@holding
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

    private fun serve(claim: SyncSlot.Claim) = holding(claim) {
        val local = localDeviceId
        // The stream may be faster than the news that the user has allowed the device.
        if (devices[claim.deviceId]?.allowed != true) transport.devices()?.let(::apply)
        if (local == null || claim.deviceId == local || devices[claim.deviceId]?.allowed != true) {
            Log.w(TAG, "refused a stream from ${shortId(claim.deviceId)}: sync with it is not allowed")
            end(claim, Outcome.Failed)
            return@holding
        }
        scheduler.started(claim.deviceId)
        run(claim, local)
        update()
    }

    private fun run(claim: SyncSlot.Claim, localDeviceId: String) = onSessionThread(claim) {
        val outcome = if (claim.isCancelled) Outcome.Failed else passOnNews(claim) { runSession(claim, localDeviceId) }
        claim.close()
        control.execute { end(claim, outcome) }
    }

    /** Runs [task], which sees to it that the claim ends, or ends it as failed when [task] throws. */
    private fun onSessionThread(claim: SyncSlot.Claim, task: () -> Unit) = sessionThread.execute {
        try {
            task()
        } catch (e: Exception) {
            failed(claim, e)
        } catch (e: OutOfMemoryError) {
            // It ends the session, not the app.
            failed(claim, e)
        }
    }

    private fun failed(claim: SyncSlot.Claim, e: Throwable) {
        Log.w(TAG, "session with ${shortId(claim.deviceId)} failed", e)
        closeState()
        control.execute { end(claim, Outcome.Failed) }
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

    /**
     * After an error. Only opening the store finds a damaged database, and then starts over with an empty
     * index; and the index may no longer describe an object that was being written.
     */
    private fun closeState() {
        indexOutdated = true
        val old = state ?: return
        state = null
        try {
            (old as? Closeable)?.close()
        } catch (e: Exception) {
            Log.w(TAG, "cannot close the sync state", e)
        }
    }

    /** Whatever [block] adds to the index is new to the devices other than that of [claim], also when it throws. */
    private fun <T> passOnNews(claim: SyncSlot.Claim, block: () -> T): T {
        val state = state()
        val known = state.localSequence
        try {
            return block()
        } finally {
            if (state.localSequence > known) control.execute {
                scheduler.changed(control.now(), except = claim.deviceId)
                update()
            }
        }
    }

    /** Brings the index in line with the repositories. From then on changes go to [next], if given. */
    private fun updateIndex(index: SyncIndex, next: Running?) {
        if (indexOutdated) {
            recordPending { known ->
                val inventory = types.inventory()
                // It may have found newer content than what was reported, or what was reported meanwhile.
                val reported = known + synchronized(changeLock) { pendingChanges.toMap() }
                val changedAt = reported.filter { (key, change) -> change.hash == inventory[key]?.first }.mapValues { it.value.atMillis }
                index.scan(inventory, changedAt, types::covers)
            }
            indexOutdated = false
        }
        while (true) {
            synchronized(changeLock) {
                if (pendingChanges.isEmpty()) {
                    running = next
                    return
                }
            }
            recordPending { for ((key, change) in it) index.recordLocalHash(key, change.hash, change.size, change.atMillis) }
        }
    }

    /** Hands the pending changes to [record]; they stay pending when it throws, for the time they were made. */
    private fun recordPending(record: (Map<ObjectKey, Change>) -> Unit) {
        val changes = synchronized(changeLock) { pendingChanges.toMap().also { pendingChanges.clear() } }
        try {
            record(changes)
        } catch (e: Throwable) {
            synchronized(changeLock) { keepPending(changes) }
            throw e
        }
    }

    /** Under [changeLock]. A later change of the same object replaces an earlier one. */
    private fun keepPending(changes: Map<ObjectKey, Change>) {
        for ((key, change) in changes) pendingChanges.putIfAbsent(key, change)
    }

    private fun runSession(claim: SyncSlot.Claim, localDeviceId: String): Outcome {
        val startedAt = control.now()
        val state = state()
        val index = SyncIndex(state, localDeviceId, clock)
        if (fallbackLimit < maxObjectBytes && startedAt >= objectLimitUntil) {
            // Once the full limit has held for as long, the shortage is history.
            fallbackLimit = if (objectLimit == maxObjectBytes) maxObjectBytes else minOf(fallbackLimit * 2, maxObjectBytes)
            objectLimit = maxObjectBytes
            objectLimitUntil = startedAt + OBJECT_LIMIT_MILLIS
        }
        val config = SyncConfig().let { it.copy(maxObjectBytes = objectLimit, maxBytesInFlight = minOf(it.maxBytesInFlight, objectLimit)) }
        val session = SyncSession(localDeviceId, state, index, types, config, claim.deviceId)
        val runner = StreamSyncRunner(session, checkNotNull(claim.stream()))
        updateIndex(index, Running(claim.deviceId, runner))
        val result = try {
            runner.run().also { stopRunning(keep = false) }
        } catch (e: Throwable) {
            stopRunning(keep = true)
            if (e is OutOfMemoryError) {
                objectLimit = if (objectLimit > fallbackLimit) fallbackLimit else maxOf(objectLimit / 2, MIN_OBJECT_LIMIT_BYTES)
                fallbackLimit = objectLimit
                objectLimitUntil = control.now() + OBJECT_LIMIT_MILLIS
            }
            throw e
        }
        val stats = result.stats
        Log.i(
            TAG,
            "session with ${shortId(claim.deviceId)} ${if (claim.isOutgoing) "opened here" else "opened there"}: " +
                "${if (result.finished) "finished" else "failed (${result.failure})"} in ${control.now() - startedAt} ms, " +
                "fetched ${stats.objectsFetched}, served ${stats.objectsServed}, merged ${stats.merges}, " +
                "deferred ${result.deferredKeys.size}",
        )
        return if (result.finished) Outcome.Finished(result.hasUnsentChanges) else Outcome.Failed
    }

    private fun stopRunning(keep: Boolean) = synchronized(changeLock) {
        running = null
        if (keep) keepPending(takenChanges)
        takenChanges.clear()
    }

    /** Drops what the state store knows about a device the user removed. */
    private fun forget(deviceId: String) {
        try {
            val state = state()
            if (deviceId in state.peerIds()) {
                state.forgetPeer(deviceId)
                Log.i(TAG, "forgot ${shortId(deviceId)}")
            }
        } catch (e: Exception) {
            // What stays behind only takes space.
            Log.w(TAG, "cannot forget ${shortId(deviceId)}", e)
            closeState()
        }
    }

    companion object {
        const val WAIT_FOR_TRANSPORT_MILLIS = 10_000L

        /** About as long as Android lets an app that was left start a service. */
        const val LEAVING_MILLIS = 60_000L
        const val MIN_OBJECT_LIMIT_BYTES = 1L shl 20
        const val OBJECT_LIMIT_MILLIS = 30 * 60_000L

        fun create(context: Context, types: List<SyncObjectType>): SyncCoordinator {
            val control = ExecutorControlThread()
            return SyncCoordinator(
                types = SyncObjectTypes(types),
                transport = ConnectTransport(context, control),
                control = control,
                sessionThread = Executors.newSingleThreadExecutor { Thread(it, "sync-session").apply { isDaemon = true } },
                keepAlive = ServiceSyncKeepAlive(context),
                openState = { PersistentSyncStateStore.open(context) },
                // Moving an object takes about three times its size, and the app needs most of the rest.
                maxObjectBytes = minOf(SyncConfig().maxObjectBytes, Runtime.getRuntime().maxMemory() / 8),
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
