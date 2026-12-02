// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.hardware.HardwareBuffer
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pinned graphics-core 1.0.4 behavior, not proof of a runtime GPU leak. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileGraphicsBufferPoolContractTest {
    private fun observe(returnBeforeClose: Boolean): Pair<Int, Boolean> {
        val poolClass = Class.forName("androidx.hardware.BufferPool")
        val providerClass = Class.forName("androidx.hardware.BufferPool\$BufferProvider")
        val fenceClass = Class.forName("androidx.hardware.SyncFenceCompat")
        val buffer = HardwareBuffer.create(8, 8, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
        val releases = AtomicInteger()
        val provider = Proxy.newProxyInstance(providerClass.classLoader, arrayOf(providerClass)) { self, method, args ->
            when (method.name) {
                "getHardwareBuffer" -> buffer
                "release" -> { releases.incrementAndGet(); buffer.close(); Unit }
                "equals" -> self === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "DiagnosticBufferProvider"
                else -> error("Unexpected method ${method.name}")
            }
        }
        // A size-one pool is deliberately always available; use the real multi-buffer branch.
        val pool = poolClass.getConstructor(Int::class.javaPrimitiveType).newInstance(2)
        val factory: () -> Any = { provider }
        val release = poolClass.getMethod("release", HardwareBuffer::class.java, fenceClass)
        try {
            assertSame(provider, poolClass.getMethod("obtain", kotlin.jvm.functions.Function0::class.java).invoke(pool, factory))
            if (returnBeforeClose) release.invoke(pool, buffer, null)
            poolClass.getMethod("close").invoke(pool)
            assertEquals(true, poolClass.getMethod("isClosed").invoke(pool))
            if (!returnBeforeClose) release.invoke(pool, buffer, null)
            return releases.get() to buffer.isClosed
        } finally {
            poolClass.getMethod("close").invoke(pool)
            buffer.close()
        }
    }

    @Test fun returnedAvailableProviderReceivesReleaseOnPoolClose() {
        assertEquals(1 to true, observe(returnBeforeClose = true))
    }

    @Test fun lateReturnClosesBufferWithoutProviderReleaseEvenThoughPoolIsClosed() {
        // Records actual dependency behavior. The real V34 provider.release()
        // also closes its HardwareBufferRenderer, unlike HardwareBuffer.close().
        // This alone says nothing about GC/native lifetime or the measured workload.
        assertEquals(0 to true, observe(returnBeforeClose = false))
    }
}
