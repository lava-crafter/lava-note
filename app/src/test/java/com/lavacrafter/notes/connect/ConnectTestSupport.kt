// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.util.PriorityQueue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBinder

/** The control thread as a queue the test runs itself, on a clock the test moves. */
internal class ManualControlThread : ControlThread {
    private class Timer(val at: Long, val order: Long, val task: () -> Unit)

    private val tasks = ArrayDeque<() -> Unit>()
    private val timers = PriorityQueue<Timer>(compareBy({ it.at }, { it.order }))
    private var order = 0L
    private var time = 1_000L

    @Synchronized override fun execute(task: () -> Unit) { tasks.addLast(task) }

    @Synchronized override fun schedule(delayMillis: Long, task: () -> Unit): ControlThread.Cancellation {
        val timer = Timer(time + delayMillis, order++, task)
        timers += timer
        return ControlThread.Cancellation { synchronized(this) { timers.remove(timer) } }
    }

    @Synchronized override fun now(): Long = time

    @Synchronized private fun nextTask(): (() -> Unit)? = tasks.removeFirstOrNull()

    @Synchronized private fun nextTimer(until: Long): Timer? =
        timers.peek()?.takeIf { it.at <= until }?.also { timers.remove(it); time = maxOf(time, it.at) }

    /** Runs what is submitted and what it submits. */
    fun runAll() {
        while (true) (nextTask() ?: return)()
    }

    /** Moves the clock, running every timer that comes due on the way. */
    fun advance(millis: Long) {
        runAll()
        val end = now() + millis
        while (true) {
            (nextTimer(end) ?: break).task()
            runAll()
        }
        synchronized(this) { time = end }
    }
}

internal fun device(id: String, allowed: Boolean = true, ready: Boolean = allowed) =
    SyncDevice(id, "Device $id", online = true, allowed = allowed, ready = ready)

/** A Lava Connect that is only a package and a signature, for the checks that ask Android about it. */
internal object FakeConnectPackage {
    const val UID = 23_456

    fun install(context: Context, signedLikeUs: Boolean = true) {
        val packages = shadowOf(context.packageManager)
        packages.getInternalMutablePackageInfo(context.packageName).sign("01")
        packages.installPackage(
            PackageInfo().apply {
                packageName = CONNECT_PACKAGE
                applicationInfo = ApplicationInfo().apply {
                    packageName = CONNECT_PACKAGE
                    uid = UID
                }
                sign(if (signedLikeUs) "01" else "02")
            },
        )
        ShadowBinder.setCallingUid(UID)
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.sign(key: String) {
        signatures = arrayOf(Signature(key))
    }
}

/** [local] behind a Binder of its own, so that calls go through a Parcel as between processes. */
internal fun remote(local: IBinder): IBinder = object : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = local.transact(code, data, reply, flags)
}
