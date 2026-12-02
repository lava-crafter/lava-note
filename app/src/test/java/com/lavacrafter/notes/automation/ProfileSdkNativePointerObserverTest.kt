// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileSdkNativePointerObserverTest {
    class FakeObserver {
        var onAlloc: ((Long) -> Unit)? = null
        var onCleanup: ((Long) -> Unit)? = null
    }

    class ThrowingAllocObserver {
        var onCleanup: ((Long) -> Unit)? = null
        fun getOnAlloc(): ((Long) -> Unit)? = null
        fun setOnAlloc(@Suppress("UNUSED_PARAMETER") value: ((Long) -> Unit)?) {
            throw IllegalStateException("alloc hook installation failed")
        }
    }

    @Test fun allocAndCleanupAreObservationsAndOnlySampledAllocReadsCaller() {
        val fake = FakeObserver()
        val probe = ProfileSdkNativePointerProbe(sampleStride = 2)
        var callerReads = 0
        val hook = ProfileSdkNativePointerObserver.install(probe, { fake }) { callerReads++; "sdk.Stroke" }
        hook.verifyInstalled()
        fake.onAlloc!!(1)
        fake.onAlloc!!(2)
        fake.onAlloc!!(3)
        fake.onCleanup!!(1)
        assertEquals(2, callerReads)
        hook.close()
        assertNull(fake.onAlloc)
        assertNull(fake.onCleanup)
    }

    @Test fun existingObserverIsPreservedWithoutInstallingOtherHook() {
        val fake = FakeObserver()
        val existing: (Long) -> Unit = {}
        fake.onCleanup = existing
        assertThrows(IllegalStateException::class.java) {
            ProfileSdkNativePointerObserver.install(ProfileSdkNativePointerProbe(), { fake })
        }
        assertNull(fake.onAlloc)
        assertSame(existing, fake.onCleanup)
    }

    @Test fun missingPublicSdkApiFailsInsteadOfFabricatingZeroCounts() {
        assertThrows(NoSuchMethodException::class.java) {
            ProfileSdkNativePointerObserver.install(ProfileSdkNativePointerProbe(), { Any() })
        }
    }

    @Test fun overwrittenHookInvalidatesEvidenceAndIsNotClobberedOnClose() {
        val fake = FakeObserver()
        val hook = ProfileSdkNativePointerObserver.install(ProfileSdkNativePointerProbe(), { fake })
        val other: (Long) -> Unit = {}
        fake.onAlloc = other
        assertThrows(IllegalStateException::class.java) { hook.verifyInstalled() }
        hook.close()
        assertSame(other, fake.onAlloc)
        assertNull(fake.onCleanup)
    }

    @Test fun labelReaderFailureDoesNotThrowIntoSdkAllocation() {
        val fake = FakeObserver()
        val hook = ProfileSdkNativePointerObserver.install(ProfileSdkNativePointerProbe(), { fake }) {
            throw IllegalStateException("no stack")
        }
        fake.onAlloc!!(1)
        fake.onCleanup!!(1)
        hook.close()
    }

    @Test fun failedAllocHookInstallationRollsBackAlreadyInstalledCleanupHook() {
        val fake = ThrowingAllocObserver()
        assertThrows(java.lang.reflect.InvocationTargetException::class.java) {
            ProfileSdkNativePointerObserver.install(ProfileSdkNativePointerProbe(), { fake })
        }
        assertNull(fake.onCleanup)
    }

    @Test fun fullCapacityDoesNotInvokeCallerReaderOrLabelUntrackedAllocation() {
        val fake = FakeObserver()
        val probe = ProfileSdkNativePointerProbe(capacity = 0)
        var callerReads = 0
        val hook = ProfileSdkNativePointerObserver.install(probe, { fake }) { callerReads++; "sdk.Mesh" }
        fake.onAlloc!!(1)
        assertEquals(0, callerReads)
        assertEquals(1L, probe.snapshot()["droppedSamples"])
        assertEquals(false, probe.snapshot()["pairingEvidenceComplete"])
        hook.close()
    }
}
