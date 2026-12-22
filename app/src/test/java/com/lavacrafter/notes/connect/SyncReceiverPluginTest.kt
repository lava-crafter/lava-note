// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.ParcelFileDescriptor
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.sync.ISyncReceiver
import com.lavacrafter.plugin.sync.SyncProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

/** What Lava Connect sees of this app: the receiver service and its manifest entry. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncReceiverPluginTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val offers = ArrayList<Pair<String, SyncStream>>()
    private var answer: () -> Boolean = { true }
    private val pipes = ArrayList<ParcelFileDescriptor>()

    @Before fun setUp() = FakeConnectPackage.install(context)

    @After fun tearDown() {
        pipes.forEach { runCatching { it.close() } }
        ShadowBinder.reset()
    }

    private fun plugin(enabled: Boolean = true): ILavaPlugin =
        SyncReceiverPlugin(context, enabled) { id, stream -> offers += id to stream; answer() }

    private fun receiver(): ISyncReceiver =
        ISyncReceiver.Stub.asInterface(plugin().getCapability(SyncProtocol.CAPABILITY, SyncProtocol.MAJOR, SyncProtocol.MINOR))

    private fun channel(): ParcelFileDescriptor = ParcelFileDescriptor.createPipe().also { pipes += it }[0]

    private fun ParcelFileDescriptor.isOpen() = fileDescriptor.valid()

    @Test fun anAcceptedChannelStaysOpen() {
        val channel = channel()
        assertTrue(receiver().onIncomingChannel("b", channel))
        assertEquals("b", offers.single().first)
        assertTrue(channel.isOpen())
    }

    @Test fun everyRefusalClosesTheChannel() {
        val receiver = receiver()
        val invalid = channel()
        assertFalse(receiver.onIncomingChannel("../b", invalid))
        val unnamed = channel()
        assertFalse(receiver.onIncomingChannel(null, unnamed))
        assertFalse(receiver.onIncomingChannel("b", null))
        assertTrue(offers.isEmpty())

        val busy = channel()
        answer = { false }
        assertFalse(receiver.onIncomingChannel("b", busy))

        val broken = channel()
        answer = { throw IllegalStateException("broken") }
        assertThrows(IllegalStateException::class.java) { receiver.onIncomingChannel("b", broken) }

        val stranger = channel()
        ShadowBinder.setCallingUid(FakeConnectPackage.UID + 1)
        assertThrows(SecurityException::class.java) { receiver.onIncomingChannel("b", stranger) }

        for (channel in listOf(invalid, unnamed, busy, broken, stranger)) assertFalse(channel.isOpen())
        assertEquals(2, offers.size)
    }

    @Test fun offersTheCapabilityOnlyWhenSomethingCanSync() {
        assertNull(plugin(enabled = false).getCapability(SyncProtocol.CAPABILITY, 1, 0))
        val plugin = plugin()
        assertNull(plugin.getCapability("com.lavacrafter.math", 1, 0))
        assertNull(plugin.getCapability(SyncProtocol.CAPABILITY, 2, 0))
        assertNull(plugin.getCapability(SyncProtocol.CAPABILITY, 1, SyncProtocol.MINOR + 1))
        assertNull(plugin.getCapability(SyncProtocol.CAPABILITY, 1, -1))
        assertEquals(PluginProtocol.MINOR, plugin.negotiate(PluginProtocol.MAJOR, 0))
        assertEquals(-1, plugin.negotiate(PluginProtocol.MAJOR + 1, 0))
        ShadowBinder.setCallingUid(FakeConnectPackage.UID + 1)
        assertThrows(SecurityException::class.java) { plugin.negotiate(PluginProtocol.MAJOR, 0) }
        assertThrows(SecurityException::class.java) { plugin.getCapability(SyncProtocol.CAPABILITY, 1, 0) }
    }

    @Test fun theManifestGuardsTheServices() {
        val packages = context.packageManager
        val permission = SyncProtocol.permission(context.packageName)
        val receiver = packages.getServiceInfo(ComponentName(context, SyncReceiverService::class.java), 0)
        assertTrue(receiver.exported)
        assertEquals(permission, receiver.permission)
        // The sync state may be open in one process only.
        assertEquals(context.applicationInfo.processName, receiver.processName)
        val found = packages.queryIntentServices(Intent(SyncProtocol.ACTION_RECEIVER).setPackage(context.packageName), 0)
        assertEquals(listOf(SyncReceiverService::class.java.name), found.map { it.serviceInfo.name })

        val keepAlive = packages.getServiceInfo(ComponentName(context, SyncKeepAliveService::class.java), 0)
        assertFalse(keepAlive.exported)
        assertEquals(context.applicationInfo.processName, keepAlive.processName)

        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, packages.getPermissionInfo(permission, 0).protection)
        val requested = packages.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!
        assertTrue(permission in requested)
    }
}
