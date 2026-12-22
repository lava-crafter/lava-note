// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.sync.ISyncEvents
import com.lavacrafter.plugin.sync.ISyncTransport
import com.lavacrafter.plugin.sync.SyncPeer
import com.lavacrafter.plugin.sync.SyncProtocol
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

/** Binding Lava Connect, against a fake one whose calls go through a Parcel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectTransportTest {
    private val context = RuntimeEnvironment.getApplication()
    private val application = shadowOf(context)
    private val control = ManualControlThread()
    private val news = ArrayList<String>()
    private val connect = FakeConnect()
    private val component = ComponentName(CONNECT_PACKAGE, "$CONNECT_PACKAGE.SyncService")

    private val transport = ConnectTransport(context, control, callTimeoutMillis = 2_000).apply {
        listener = object : SyncTransport.Listener {
            override fun onConnected(localDeviceId: String, devices: List<SyncDevice>) {
                news += "connected $localDeviceId ${devices.map { it.deviceId }}"
            }
            override fun onDeviceChanged(device: SyncDevice) { news += "changed ${device.deviceId} ${device.ready}" }
            override fun onDeviceRemoved(deviceId: String) { news += "removed $deviceId" }
            override fun onUnavailable(state: TransportState) { news += "unavailable $state" }
        }
    }

    private class FakeConnect : ISyncTransport.Stub() {
        var minor = PluginProtocol.MINOR
        var offersSync = true
        var id = "self"
        var list: Array<SyncPeer?> = arrayOf(peer("b", ready = true), peer("c"))
        var events: ISyncEvents? = null
        var failure: RuntimeException? = null

        /** Runs inside `peers()`, before it answers. */
        var duringPeers: () -> Unit = {}
        val handed = ArrayList<ParcelFileDescriptor>()

        /** `openChannel` waits for this before it answers. */
        var beforeChannel: CountDownLatch? = null

        /** `localDeviceId` waits for this. */
        var beforeId: CountDownLatch? = null
        val listenersSet = LinkedBlockingQueue<Boolean>()

        override fun localDeviceId() = id.also { beforeId?.await() }
        override fun peers(): Array<SyncPeer?> = list.also { failure?.let { throw it }; duringPeers() }
        override fun setListener(listener: ISyncEvents?) { events = listener; listenersSet.add(listener != null) }
        override fun openChannel(peerId: String?): ParcelFileDescriptor? {
            failure?.let { throw it }
            beforeChannel?.await()
            if (peerId != "b") return null
            val (read, write) = ParcelFileDescriptor.createPipe()
            handed += write
            return read
        }

        val plugin = object : ILavaPlugin.Stub() {
            override fun negotiate(major: Int, minor: Int) = this@FakeConnect.minor
            override fun getCapability(id: String?, major: Int, minor: Int): IBinder? =
                if (offersSync && id == SyncProtocol.CAPABILITY && major == 1 && minor == 0) remote(this@FakeConnect) else null
        }
    }

    @After fun tearDown() {
        connect.handed.forEach { it.close() }
        ShadowBinder.reset()
    }

    private fun settle() = repeat(3) {
        control.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        control.runAll()
    }

    private fun install(binder: IBinder? = remote(connect.plugin)) {
        FakeConnectPackage.install(context)
        application.setComponentNameAndServiceForBindServiceForIntent(
            Intent(SyncProtocol.ACTION_TRANSPORT).setPackage(CONNECT_PACKAGE), component, binder,
        )
    }

    private fun connected() {
        install()
        transport.setWanted(true)
        settle()
        assertEquals(TransportState.CONNECTED, transport.state.value)
    }

    private val bound get() = application.boundServiceConnections
    private val unbound get() = application.unboundServiceConnections

    private fun assertUnusable(state: TransportState) {
        transport.setWanted(true)
        settle()
        assertEquals(state, transport.state.value)
        assertEquals(listOf("unavailable $state"), news)
        assertTrue("nothing stays bound", bound.isEmpty())
        assertNull(transport.openStream("b"))
        assertNull(transport.devices())
        control.advance(3_600_000)
        settle()
        assertEquals("not tried again by itself", 1, news.size)
    }

    @Test fun listsDevicesAndOpensStreams() {
        connected()
        assertEquals(listOf("connected self [b, c]"), news)
        assertEquals(listOf(true, false), transport.devices()!!.map { it.ready })
        assertNull(transport.openStream("c"))
        val stream = transport.openStream("b")
        assertNotNull(stream)
        stream!!.close()
    }

    @Test fun eventsThatOvertakeTheListAreAppliedAfterIt() {
        connect.duringPeers = {
            connect.events!!.onPeerChanged(peer("c", ready = true))
            connect.events!!.onPeerRemoved("b")
        }
        connected()
        assertEquals(listOf("connected self [b, c]", "changed c true", "removed b"), news)
    }

    @Test fun unusableDeviceIdsAreIgnored() {
        connect.list = arrayOf(peer("../x"), peer("Upper"), peer("self"), null, peer("b").apply { name = null })
        connected()
        assertEquals(listOf("connected self [b]"), news)
        assertEquals("", transport.devices()!!.single().name)
        connect.events!!.onPeerChanged(peer(""))
        connect.events!!.onPeerChanged(null)
        connect.events!!.onPeerRemoved("a/b")
        connect.events!!.onPeerRemoved(null)
        settle()
        assertEquals(1, news.size)
    }

    @Test fun onlyLavaConnectMaySendEvents() {
        connected()
        ShadowBinder.setCallingUid(FakeConnectPackage.UID + 1)
        assertThrows(SecurityException::class.java) { connect.events!!.onPeerRemoved("b") }
        assertThrows(SecurityException::class.java) { connect.events!!.onPeerChanged(peer("b")) }
        settle()
        assertEquals(1, news.size)
    }

    @Test fun notInstalled() = assertUnusable(TransportState.NOT_INSTALLED)

    @Test fun signedWithAnotherKey() {
        FakeConnectPackage.install(context, signedLikeUs = false)
        assertUnusable(TransportState.UNTRUSTED)
    }

    @Test fun bindingNotAllowed() {
        install()
        application.setThrowInBindService(SecurityException("no permission"))
        assertUnusable(TransportState.UNTRUSTED)
    }

    @Test fun noSyncService() {
        install()
        application.declareActionUnbindable(SyncProtocol.ACTION_TRANSPORT)
        assertUnusable(TransportState.INCOMPATIBLE)
    }

    @Test fun aStoppedAppIsLeftAlone() {
        install()
        val info = shadowOf(context.packageManager).getInternalMutablePackageInfo(CONNECT_PACKAGE).applicationInfo!!
        info.flags = info.flags or ApplicationInfo.FLAG_STOPPED
        application.declareActionUnbindable(SyncProtocol.ACTION_TRANSPORT)
        assertUnusable(TransportState.STOPPED)
    }

    @Test fun bindingLeavesOutStoppedApps() {
        var asked: Intent? = null
        FakeConnectPackage.install(context)
        val recording = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun bindService(service: Intent, connection: ServiceConnection, flags: Int): Boolean {
                asked = service
                return false
            }
        }
        ConnectTransport(recording, control).setWanted(true)
        assertTrue(asked!!.flags and Intent.FLAG_EXCLUDE_STOPPED_PACKAGES != 0)
    }

    @Test fun aCallThatHangsLosesTheBindingAndNothingElse() {
        connected()
        val release = CountDownLatch(1)
        connect.beforeChannel = release
        assertNull(transport.openStream("b"))
        settle()
        assertEquals(TransportState.UNREACHABLE, transport.state.value)
        connect.beforeChannel = null
        control.advance(5_000)
        settle()
        assertEquals("a new binding does not wait for the old call", TransportState.CONNECTED, transport.state.value)
        release.countDown()
    }

    @Test fun aListenerSetByAnEarlierBindingStillReportsToThisOne() {
        install()
        val release = CountDownLatch(1)
        connect.beforeId = release
        transport.setWanted(true)
        settle()
        assertEquals(TransportState.UNREACHABLE, transport.state.value)
        connect.beforeId = null
        control.advance(5_000)
        settle()
        assertEquals(TransportState.CONNECTED, transport.state.value)
        assertEquals(true, connect.listenersSet.poll(10, TimeUnit.SECONDS))
        // Now the call that was given up goes on, and sets its listener last.
        release.countDown()
        assertEquals(true, connect.listenersSet.poll(10, TimeUnit.SECONDS))
        news.clear()
        connect.events!!.onPeerChanged(peer("c", ready = true))
        settle()
        assertEquals(listOf("changed c true"), news)
    }

    @Test fun whatACallReturnsTooLateIsDiscarded() {
        val calls = BindingCalls(timeoutMillis = 200)
        val release = CountDownLatch(1)
        val discarded = LinkedBlockingQueue<String>()
        assertEquals("in time", calls.run<String>({ discarded.add(it) }) { "in time" })
        assertThrows(IllegalStateException::class.java) { calls.run { error("thrown there") } }
        assertThrows(RemoteException::class.java) { calls.run<String>({ discarded.add(it) }) { release.await(); "late" } }
        assertThrows("no second wait", RemoteException::class.java) { calls.run { "next" } }
        release.countDown()
        assertEquals("late", discarded.poll(10, TimeUnit.SECONDS))
        assertTrue(discarded.isEmpty())
        calls.end()
    }

    @Test fun anotherBaseProtocol() {
        connect.minor = -1
        install()
        assertUnusable(TransportState.INCOMPATIBLE)
    }

    @Test fun noSyncCapability() {
        connect.offersSync = false
        install()
        assertUnusable(TransportState.INCOMPATIBLE)
    }

    @Test fun anUnusableIdOfThisDevice() {
        connect.id = "Not Valid"
        install()
        assertUnusable(TransportState.INCOMPATIBLE)
    }

    @Test fun nullBinding() {
        connected()
        news.clear()
        bound.single().onNullBinding(component)
        settle()
        assertEquals(TransportState.INCOMPATIBLE, transport.state.value)
        assertEquals(1, unbound.size)
    }

    @Test fun installingItLaterIsNoticed() {
        transport.setWanted(true)
        settle()
        assertEquals(TransportState.NOT_INSTALLED, transport.state.value)
        install()
        transport.retryNow()
        settle()
        assertEquals(TransportState.CONNECTED, transport.state.value)
    }

    @Test fun aDeadServiceIsBoundAgainAfterGrowingDelays() {
        connected()
        val delays = List(3) {
            val events = connect.events!!
            news.clear()
            bound.single().onServiceDisconnected(component)
            settle()
            assertEquals(listOf("unavailable UNREACHABLE"), news)
            assertTrue(bound.isEmpty())
            events.onPeerRemoved("b")
            settle()
            assertEquals("a dead binding has no news", 1, news.size)
            var waited = 0
            while (transport.state.value != TransportState.CONNECTED) {
                control.advance(1_000)
                settle()
                waited++
            }
            waited
        }
        assertEquals(listOf(5, 30, 120), delays)
        control.advance(ConnectTransport.STABLE_MILLIS)
        bound.single().onBindingDied(component)
        settle()
        control.advance(5_000)
        settle()
        assertEquals("it had worked for a while", TransportState.CONNECTED, transport.state.value)
    }

    @Test fun aServiceThatThrowsIsLost() {
        connected()
        connect.failure = IllegalStateException("broken")
        assertNull(transport.openStream("b"))
        settle()
        assertEquals(TransportState.UNREACHABLE, transport.state.value)
        control.advance(5_000)
        settle()
        assertEquals("also while connecting", TransportState.UNREACHABLE, transport.state.value)
        connect.failure = null
        control.advance(30_000)
        settle()
        assertEquals(TransportState.CONNECTED, transport.state.value)
    }

    @Test fun aServiceThatNeverAnswersIsGivenUp() {
        install()
        transport.setWanted(true)
        // The main thread never gets to the callback.
        control.advance(ConnectTransport.ANSWER_TIMEOUT_MILLIS)
        assertEquals(TransportState.UNREACHABLE, transport.state.value)
        assertTrue(bound.isEmpty())
        settle()
        assertEquals("too late", TransportState.UNREACHABLE, transport.state.value)
    }

    @Test fun theBindingLingersAndThenEnds() {
        connected()
        transport.setWanted(false)
        control.advance(10_000)
        transport.setWanted(true)
        control.advance(60_000)
        assertEquals(1, bound.size)
        transport.setWanted(false)
        control.advance(ConnectTransport.LINGER_MILLIS)
        settle()
        assertTrue(bound.isEmpty())
        assertNull("the listener is taken back", connect.events)
        assertEquals(TransportState.IDLE, transport.state.value)
        assertEquals("unavailable IDLE", news.last())
    }

    private companion object {
        fun peer(id: String, ready: Boolean = false) = SyncPeer().apply {
            deviceId = id
            name = "Device $id"
            online = ready
            allowed = true
            this.ready = ready
        }
    }
}
