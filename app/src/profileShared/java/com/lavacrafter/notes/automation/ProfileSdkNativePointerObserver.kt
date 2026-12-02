// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Public SDK observation hooks only. Never invokes native free, finalize, or GC. */
internal class ProfileSdkNativePointerObserver private constructor(
    private val sdkObserver: Any,
    private val allocations: (Long) -> Unit,
    private val cleanups: (Long) -> Unit,
    private val getAlloc: java.lang.reflect.Method,
    private val getCleanup: java.lang.reflect.Method,
    private val setAlloc: java.lang.reflect.Method,
    private val setCleanup: java.lang.reflect.Method,
) : AutoCloseable {
    fun verifyInstalled() {
        check(getAlloc.invoke(sdkObserver) === allocations && getCleanup.invoke(sdkObserver) === cleanups) {
            "SDK native pointer diagnostic hooks changed; evidence incomplete"
        }
    }

    override fun close() {
        // Do not overwrite an observer installed by someone else in the meantime.
        if (getAlloc.invoke(sdkObserver) === allocations) setAlloc.invoke(sdkObserver, null)
        if (getCleanup.invoke(sdkObserver) === cleanups) setCleanup.invoke(sdkObserver, null)
    }

    companion object {
        fun install(
            probe: ProfileSdkNativePointerProbe,
            sdkFactory: () -> Any = {
                Class.forName("androidx.ink.nativeloader.NativePointerObserver").getField("INSTANCE").get(null)
            },
            sampledCaller: () -> String = {
                Thread.currentThread().stackTrace.asSequence().take(64)
                    .firstOrNull { it.className.startsWith("androidx.ink.") &&
                        !it.className.startsWith("androidx.ink.nativeloader.") }
                    ?.let { "${it.className}.${it.methodName}" } ?: "unknown-sdk-caller"
            },
        ): ProfileSdkNativePointerObserver {
            val sdk = sdkFactory()
            val clazz = sdk.javaClass
            val getAlloc = clazz.getMethod("getOnAlloc")
            val getCleanup = clazz.getMethod("getOnCleanup")
            val setAlloc = clazz.getMethod("setOnAlloc", Function1::class.java)
            val setCleanup = clazz.getMethod("setOnCleanup", Function1::class.java)
            check(getAlloc.invoke(sdk) == null && getCleanup.invoke(sdk) == null) {
                "Refusing to replace existing SDK native pointer observers"
            }
            val allocations: (Long) -> Unit = { pointer ->
                val ticket = probe.onAlloc(pointer)
                if (ticket != null) {
                    // The stack reader is outside the collector's lock and retains
                    // no SDK objects. A label failure must not interrupt native alloc.
                    val label = try { sampledCaller() } catch (_: Exception) { "caller-observation-failed" }
                    probe.labelSample(ticket, label)
                }
            }
            val cleanups: (Long) -> Unit = { pointer -> probe.onCleanup(pointer) }
            val installed = ProfileSdkNativePointerObserver(sdk, allocations, cleanups,
                getAlloc, getCleanup, setAlloc, setCleanup)
            try {
                setCleanup.invoke(sdk, cleanups)
                // Observe cleanup first so an allocation seen during installation
                // cannot be retired before its cleanup hook is present. Older
                // frees before allocation-hook activation remain unmatched.
                setAlloc.invoke(sdk, allocations)
                installed.verifyInstalled()
                return installed
            } catch (failure: Exception) {
                try { installed.close() } catch (cleanupFailure: Exception) { failure.addSuppressed(cleanupFailure) }
                throw failure
            }
        }
    }
}
