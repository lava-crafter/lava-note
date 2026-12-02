// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.*
import android.os.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.plugin.api.*
import com.lavacrafter.plugin.math.*
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MathPluginComputeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun independentReferencesAndUnsupportedSyntaxUseCore() {
        Client().use { client ->
            var generation = 0L
            for ((expression, expected) in listOf("1/3" to 1.0 / 3, "Pi" to Math.PI,
                "E" to Math.E, "sin(Pi/2)" to 1.0, "log(E)" to 1.0,
                "(x^2-1)/(x-1)" to 1.0, "log(2,8)" to 3.0, "sqrt(4)" to 2.0, "exp(0)" to 1.0, "abs(x)" to 0.0)) {
                client.evaluate(++generation, expression)
                val result = client.await(generation)
                assertEquals("$expression: ${result.error}", "", result.error)
                val batch = requireNotNull(result.batch)
                assertTrue(batch.engine.startsWith("symja-core-3.2.0/"))
                assertEquals(expression, expected, batch.points.minBy { kotlin.math.abs(it.x) }.y, 1e-10)
                if (expression == "(x^2-1)/(x-1)") {
                    val hole = batch.points.single { it.x == 1.0 }
                    assertTrue("Original excluded point must remain undefined", hole.y.isNaN())
                    assertFalse(hole.connected)
                }
            }
            for (expression in listOf("unknown(x)", "x=4", "{1,2}", "")) {
                client.evaluate(++generation, expression)
                val result = client.await(generation)
                assertNull(result.batch)
                assertTrue("Unsupported input must fail explicitly: $expression", result.error.isNotEmpty())
            }
            client.evaluate(++generation, "x+1")
            assertEquals(1.0, client.await(generation).batch!!.points.minBy { kotlin.math.abs(it.x) }.y, 1e-10)
        }
    }

    @Test fun burstReplacesPendingClosesFdsAndKeepsOnlyCurrentResult() {
        Client().use { client ->
            val fdBefore = File("/proc/self/fd").list()!!.size
            repeat(500) { client.evaluate(it + 1L, "x+${it + 1}", revision = 17) }
            val final = client.await(500)
            assertEquals("", final.error)
            assertEquals(17L, final.batch!!.revision)
            assertEquals(500.0, final.batch.points.minBy { kotlin.math.abs(it.x) }.y, 1e-10)
            val fdAfter = File("/proc/self/fd").list()!!.size
            assertTrue("FD growth $fdBefore -> $fdAfter", fdAfter <= fdBefore + 8)
            val directory = File(context.getExternalFilesDir(null), "plugin-p5a").apply { mkdirs() }
            File(directory, "compute-burst.json").writeText(JSONObject().put("requests", 500)
                .put("callbacks", client.callbacks.get()).put("hostFdBefore", fdBefore).put("hostFdAfter", fdAfter)
                .put("finalGeneration", final.generation).toString(2))
        }
    }

    @Test fun cancelCloseAndPluginDeathReclaimOutputWithoutDocumentAccess() {
        Client().use { client ->
            val saved = File(context.cacheDir, "source-not-shared").apply { writeText("host authority") }
            try {
                repeat(50) { client.evaluate(it + 1L, "sin(x)+cos(x)+exp(x)") }
                client.remote.cancel(client.id, 51)
                client.evaluate(52, "x+2")
                assertEquals("", client.await(52).error)
                client.remote.closeSession(client.id)
                assertEquals("host authority", saved.readText())
                UiDevice.getInstance(instrumentation).executeShellCommand("am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
                assertEquals("host authority", saved.readText())
                assertFalse(IMathPlugin::class.java.methods.any { it.name.contains("Save") || it.name.contains("Write") })
            } finally { saved.delete() }
        }
    }

    @Test fun invalidOutputDescriptorReportsErrorAndNextComputationStillWorks() {
        Client().use { client ->
            val fds = File("/proc/self/fd").list()!!.size
            client.failOutput(1)
            assertTrue(client.await(1).error.isNotEmpty())
            client.evaluate(2, "x+3")
            assertEquals("", client.await(2).error)
            assertTrue(File("/proc/self/fd").list()!!.size <= fds + 4)
        }
    }

    private data class Result(val generation: Long, val batch: CurveBatch?, val error: String)
    private data class Output(val generation: Long, val file: File)
    private inner class Client : AutoCloseable {
        val id = UUID.randomUUID().toString()
        val remote: IMathPlugin
        private lateinit var serviceBinder: IBinder
        private val connected = CountDownLatch(1)
        private val opened = CountDownLatch(1)
        private val results = LinkedBlockingQueue<Result>()
        private val output = AtomicReference<Output?>()
        val callbacks = AtomicInteger()
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                serviceBinder = binder; connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        private val events = object : IMathEvents.Stub() {
            override fun onOpened(id: String, pid: Int, engine: String) { opened.countDown() }
            override fun onEvaluated(id: String, generation: Long, error: String) {
                callbacks.incrementAndGet()
                val pending = output.get()?.takeIf { it.generation == generation } ?: return
                val result = runCatching {
                    check(error.isEmpty()) { error }
                    pending.file.inputStream().use(CurveBatch::read)
                }
                output.compareAndSet(pending, null)
                pending.file.delete()
                results.add(Result(generation, result.getOrNull(), error.ifEmpty { result.exceptionOrNull()?.toString().orEmpty() }))
            }
            override fun onExactEvaluated(id: String, generation: Long, error: String) {}
            override fun onError(id: String, code: String, error: String) { results.add(Result(-1, null, "$code: $error")) }
        }
        init {
            assertTrue(context.bindService(Intent().setComponent(ComponentName(MathPluginConfig.PLUGIN_PACKAGE, MathPluginConfig.SERVICE))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES), connection, Context.BIND_AUTO_CREATE))
            assertTrue(connected.await(10, TimeUnit.SECONDS))
            val base = ILavaPlugin.Stub.asInterface(serviceBinder)
            assertEquals(-1, base.negotiate(1, 0)); assertEquals(-1, base.negotiate(2, 0))
            assertEquals(0, base.negotiate(PluginProtocol.MAJOR, 0))
            assertNull(base.getCapability("example.unknown", 1, 0))
            assertNull(base.getCapability(MathProtocol.CAPABILITY, 1, 0))
            assertNull(base.getCapability(MathProtocol.CAPABILITY, MathProtocol.MAJOR, MathProtocol.MINOR + 1))
            assertEquals(-1, base.negotiate(99, 0))
            remote = MathPluginConfig.connect(serviceBinder)
            remote.openSession(id, events)
            assertTrue(opened.await(10, TimeUnit.SECONDS))
        }
        fun evaluate(generation: Long, expression: String, revision: Long = 0) {
            val pending = Output(generation, File.createTempFile("test-compute-", ".bin", context.cacheDir))
            output.getAndSet(pending)?.file?.delete()
            ParcelFileDescriptor.open(pending.file, ParcelFileDescriptor.MODE_WRITE_ONLY).use {
                remote.evaluate(id, generation, revision, expression, -5.0, 5.0, -4.0, 4.0, 201, it)
            }
        }
        fun failOutput(generation: Long) {
            val pending = Output(generation, File.createTempFile("failed-compute-", ".bin", context.cacheDir))
            output.getAndSet(pending)?.file?.delete()
            val pipe = ParcelFileDescriptor.createPipe()
            pipe[0].close()
            pipe[1].use { remote.evaluate(id, generation, 0, "x", -1.0, 1.0, -1.0, 1.0, 201, it) }
        }
        fun await(generation: Long): Result {
            val end = SystemClock.uptimeMillis() + 20_000
            while (SystemClock.uptimeMillis() < end) {
                val result = results.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (result.generation == generation || result.generation == -1L) return result
            }
            throw AssertionError("No curve generation $generation")
        }
        override fun close() {
            runCatching { remote.closeSession(id) }
            context.unbindService(connection)
            output.getAndSet(null)?.file?.delete()
        }
    }
}
