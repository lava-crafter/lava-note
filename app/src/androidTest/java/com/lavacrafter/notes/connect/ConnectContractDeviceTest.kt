// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Bundle
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.plugin.api.ILavaPlugin
import com.lavacrafter.plugin.api.PeerIdentity
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.sync.ISyncTransport
import com.lavacrafter.plugin.sync.SyncProtocol
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * What Lava Note and Lava Connect need from each other, checked on the two installed apps:
 *
 *   ./gradlew deviceAcceptance -Psuite=connect-contract -PconnectApk=<debug APK of Lava Connect>
 *
 * The suite runs this after every order of installing, updating and removing them. The tests run as
 * Lava Note, so of a call by Lava Connect only what the system asks for can be checked.
 */
class ConnectContractDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val packages get() = context.packageManager
    private val permission get() = SyncProtocol.permission(context.packageName)

    @Before fun onlyInItsSuite() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("connectContract") == "true")
    }

    @Test fun bothAppsHoldTheSyncPermission() {
        val info = packages.getPermissionInfo(permission, 0)
        // Either app may own it; which one goes into the report only.
        instrumentation.sendStatus(0, Bundle().apply { putString("syncPermissionDeclaredBy", info.packageName) })
        assertTrue("declared by ${info.packageName}", info.packageName in setOf(context.packageName, CONNECT_PACKAGE))
        @Suppress("DEPRECATION")
        val protection = info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
        assertEquals("a signature permission", PermissionInfo.PROTECTION_SIGNATURE, protection)
        for (app in listOf(context.packageName, CONNECT_PACKAGE)) {
            assertEquals("$app holds it", PackageManager.PERMISSION_GRANTED, packages.checkPermission(permission, app))
        }
        assertGuarded(SyncProtocol.ACTION_RECEIVER, context.packageName)
        assertGuarded(SyncProtocol.ACTION_TRANSPORT, CONNECT_PACKAGE)
    }

    private fun assertGuarded(action: String, app: String) {
        val service = packages.resolveService(Intent(action).setPackage(app), 0)?.serviceInfo
        assertNotNull("$app has a service for $action", service)
        assertTrue("${service!!.name} is exported", service.exported)
        assertEquals("${service.name} asks for the permission", permission, service.permission)
    }

    @Test(timeout = 60_000) fun connectAnswersLavaNote() {
        PeerIdentity.requireTrustedPackage(context, CONNECT_PACKAGE)
        val connected = CompletableFuture<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
                connected.complete(binder)
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit

            override fun onNullBinding(name: ComponentName?) {
                connected.completeExceptionally(AssertionError("$name returned no binder"))
            }
        }
        // Without FLAG_EXCLUDE_STOPPED_PACKAGES: an app just installed through adb was never opened, so it is still stopped.
        val intent = Intent(SyncProtocol.ACTION_TRANSPORT).setPackage(CONNECT_PACKAGE)
        try {
            assertTrue("Lava Connect can be bound", context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
            val plugin = ILavaPlugin.Stub.asInterface(connected.get(30, TimeUnit.SECONDS))
            assertNotEquals("the plugin protocol fits", -1, plugin.negotiate(PluginProtocol.MAJOR, PluginProtocol.MINOR))
            val capability = plugin.getCapability(SyncProtocol.CAPABILITY, SyncProtocol.MAJOR, SyncProtocol.MINOR)
            assertNotNull("Lava Connect offers sync", capability)
            val transport = ISyncTransport.Stub.asInterface(capability)
            assertNotNull("the devices", transport.peers())
            val id = try {
                transport.localDeviceId()
            } catch (_: IllegalStateException) {
                // Its core does not run, which is how a freshly installed Lava Connect answers.
                return
            }
            assertTrue("device ID $id", SyncProtocol.isValidDeviceId(id))
        } finally {
            runCatching { context.unbindService(connection) }
        }
    }
}
