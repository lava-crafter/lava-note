// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.HardwareBufferRenderer
import android.hardware.HardwareBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Calls the pinned library's actual V34/provider code; framework close is counted, not GPU bytes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ProfileGraphicsV34ProviderRetirementTest.RendererStateShadow::class])
class ProfileGraphicsV34ProviderRetirementTest {
    @Implements(HardwareBufferRenderer::class, minSdk = 34)
    class RendererStateShadow {
        private var closed = false
        @Implementation fun __constructor__(buffer: HardwareBuffer) { check(!buffer.isClosed) }
        @Implementation fun close() { closed = true }
        @Implementation fun isClosed(): Boolean = closed
    }

    private fun verify(returnBeforeClose: Boolean): List<Boolean> {
        val implClass = Class.forName("androidx.graphics.CanvasBufferedRendererV34")
        val monitorClass = Class.forName("androidx.graphics.SharedFileDescriptorMonitor")
        val ctor = implClass.getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType, monitorClass)
        ctor.isAccessible = true
        val impl = ctor.newInstance(8, 8, HardwareBuffer.RGBA_8888, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT, 2, null)
        val obtain = implClass.getDeclaredMethod("obtainBufferEntry").apply { isAccessible = true }
        val first = requireNotNull(obtain.invoke(impl))
        val second = requireNotNull(obtain.invoke(impl))
        assertNotSame(first, second)
        // draw() assigns the returned entry as current. No native draw is simulated here.
        implClass.getDeclaredField("mCurrentBufferProvider").apply { isAccessible = true }.set(impl, second)
        fun buffer(provider: Any) = provider.javaClass.getDeclaredMethod("getHardwareBuffer").apply { isAccessible = true }
            .invoke(provider) as HardwareBuffer
        fun renderer(provider: Any) = provider.javaClass.getDeclaredMethod("getRenderer").apply { isAccessible = true }
            .invoke(provider) as HardwareBufferRenderer
        val firstBuffer = buffer(first)
        val secondBuffer = buffer(second)
        val firstRenderer = renderer(first)
        val secondRenderer = renderer(second)
        val fenceClass = Class.forName("androidx.hardware.SyncFenceCompat")
        val release = implClass.getDeclaredMethod("releaseBuffer", HardwareBuffer::class.java, fenceClass).apply { isAccessible = true }
        val close = implClass.getDeclaredMethod("close").apply { isAccessible = true }
        try {
            assertFalse(firstRenderer.isClosed)
            assertFalse(secondRenderer.isClosed)
            if (returnBeforeClose) {
                release.invoke(impl, firstBuffer, null)
                release.invoke(impl, secondBuffer, null)
            }
            close.invoke(impl)
            assertEquals(true, implClass.getDeclaredMethod("isClosed").apply { isAccessible = true }.invoke(impl))
            if (!returnBeforeClose) {
                release.invoke(impl, firstBuffer, null)
                release.invoke(impl, secondBuffer, null)
            }
            assertTrue(firstBuffer.isClosed)
            assertTrue(secondBuffer.isClosed)
            return listOf(firstRenderer.isClosed, secondRenderer.isClosed)
        } finally {
            close.invoke(impl)
            // Test-only cleanup, after observing the actual dependency's calls.
            firstRenderer.close()
            secondRenderer.close()
            firstBuffer.close()
            secondBuffer.close()
        }
    }

    @Test fun availableProvidersBothCloseTheirFrameworkRenderers() {
        assertEquals(listOf(true, true), verify(returnBeforeClose = true))
    }

    @Test fun nonCurrentLateReturnedProviderHasNoFrameworkRendererCloseCall() {
        assertEquals(listOf(false, true), verify(returnBeforeClose = false))
    }

    @Test fun pinnedInkSingleBufferConfigurationHasNoNonCurrentOutstandingProvider() {
        val implClass = Class.forName("androidx.graphics.CanvasBufferedRendererV34")
        val monitorClass = Class.forName("androidx.graphics.SharedFileDescriptorMonitor")
        val ctor = implClass.getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType, monitorClass)
            .apply { isAccessible = true }
        val impl = ctor.newInstance(8, 8, HardwareBuffer.RGBA_8888, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT, 1, null)
        val obtain = implClass.getDeclaredMethod("obtainBufferEntry").apply { isAccessible = true }
        val provider = requireNotNull(obtain.invoke(impl))
        assertSame(provider, obtain.invoke(impl))
        val renderer = provider.javaClass.getDeclaredMethod("getRenderer").apply { isAccessible = true }
            .invoke(provider) as HardwareBufferRenderer
        val buffer = provider.javaClass.getDeclaredMethod("getHardwareBuffer").apply { isAccessible = true }
            .invoke(provider) as HardwareBuffer
        val close = implClass.getDeclaredMethod("close").apply { isAccessible = true }
        try {
            assertFalse(renderer.isClosed)
            close.invoke(impl)
            assertTrue(renderer.isClosed)
            assertTrue(buffer.isClosed)
        } finally { close.invoke(impl); renderer.close(); buffer.close() }
    }
}
