package com.lavacrafter.notes.pluginpoc

import android.content.*
import android.os.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.plugin.api.*
import com.lavacrafter.plugin.math.*
import com.lavacrafter.plugin.api.document.IDocumentHost
import com.lavacrafter.plugin.math.CurveBatch
import com.lavacrafter.plugin.math.MathEditorDraft
import com.lavacrafter.notes.data.plugins.PluginDocumentStore
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MathPluginComputeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun independentReferencesAndUnsupportedSyntaxUseCore() {
        Client().use { client ->
            var generation = 0L
            for ((expression, expected) in listOf("1/3" to 1.0 / 3, "Pi" to Math.PI,
                "E" to Math.E, "sin(Pi/2)" to 1.0, "log(E)" to 1.0,
                "log(2,8)" to 3.0, "sqrt(4)" to 2.0, "exp(0)" to 1.0, "abs(x)" to 0.0)) {
                client.evaluate(++generation, expression)
                val result = client.await(generation)
                assertEquals("$expression: ${result.error}", "", result.error)
                val batch = requireNotNull(result.batch)
                assertTrue(batch.engine.startsWith("symja-core-3.2.0/"))
                assertEquals(expression, expected, batch.points.minBy { kotlin.math.abs(it.x) }.y, 1e-10)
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

    @Test fun blockedWorkerCoalescesBurstAndClosesHostFds() {
        Client(blockSave = true).use { client ->
            val fdBefore = File("/proc/self/fd").list()!!.size
            client.source("x") { client.remote.requestSave(client.id, UUID.randomUUID().toString(), it) }
            assertTrue(client.writeEntered.await(10, TimeUnit.SECONDS))
            try {
                repeat(500) { client.evaluate(it + 1L, "x+${it + 1}", revision = 1) }
                SystemClock.sleep(500)
            } finally { client.releaseWrite.countDown() }
            val final = client.await(500)
            assertEquals("", final.error)
            assertEquals(500.0, final.batch!!.points.minBy { kotlin.math.abs(it.x) }.y, 1e-10)
            val fdAfter = File("/proc/self/fd").list()!!.size
            assertTrue("FD growth $fdBefore -> $fdAfter", fdAfter <= fdBefore + 8)
            val directory = File(context.getExternalFilesDir(null), "plugin-p4").apply { mkdirs() }
            File(directory, "compute-burst.json").writeText(JSONObject().put("requests", 500)
                .put("callbacks", client.callbacks.get()).put("hostFdBefore", fdBefore).put("hostFdAfter", fdAfter)
                .put("finalGeneration", final.generation).toString(2))
        }
    }

    @Test fun killingPluginWithStagedSourceCannotPublishAndKeepsDraft() {
        Client(durable = true).use { client ->
            val store = requireNotNull(client.store)
            val lease = requireNotNull(client.lease)
            store.saveDraft(lease, 0, 1, "recover me".toByteArray())
            client.source("x+4") { client.remote.requestSave(client.id, UUID.randomUUID().toString(), it) }
            assertTrue(client.writeEntered.await(10, TimeUnit.SECONDS))
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand(
                "am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
            store.cancelWrites(lease)
            client.releaseWrite.countDown()
            assertEquals(0L, store.snapshot(client.documentId).revision)
            assertNull(store.snapshot(client.documentId).source)
            assertEquals("recover me", store.draft(client.documentId)!!.bytes.toString(Charsets.UTF_8))
        }
    }

    private data class Result(val generation: Long, val batch: CurveBatch?, val error: String)
    private inner class Client(private val blockSave: Boolean = false, private val durable: Boolean = false) : AutoCloseable {
        val id = UUID.randomUUID().toString()
        val documentId = UUID.randomUUID().toString()
        private val root = File(context.filesDir, "plugin-p4-killed-writer/$id")
        val store = if (durable) PluginDocumentStore(root) else null
        val lease = store?.acquire(documentId, MathProtocol.DOCUMENT_SCHEMA, id)
        lateinit var remote: IMathPlugin
        private lateinit var serviceBinder: IBinder
        private val connected = CountDownLatch(1)
        private val opened = CountDownLatch(1)
        private val results = LinkedBlockingQueue<Result>()
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(if (blockSave || durable) 1 else 0)
        val callbacks = AtomicInteger()
        private val sink = File.createTempFile("math-write-", ".json", context.cacheDir)
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                serviceBinder = binder; connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        private val bridge = object : IDocumentHost.Stub() {
            override fun beginWrite(id: String, base: Long, request: String): ParcelFileDescriptor {
                if (durable) return store!!.begin(lease!!, base, request)
                writeEntered.countDown()
                check(releaseWrite.await(20, TimeUnit.SECONDS)) { "Test barrier timeout" }
                return ParcelFileDescriptor.open(sink, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
            }
            override fun finishWrite(id: String, base: Long, request: String, length: Int, hash: String): Long {
                if (!durable) return base + 1
                writeEntered.countDown()
                check(releaseWrite.await(20, TimeUnit.SECONDS))
                return store!!.finish(lease!!, base, request, length, hash).revision
            }
        }
        private val events = object : IMathEvents.Stub() {
            override fun onOpened(id: String, revision: Long, pid: Int, engine: String, draft: ParcelFileDescriptor) {
                draft.close(); opened.countDown()
            }
            override fun onEvaluated(id: String, generation: Long, samples: ParcelFileDescriptor?, error: String) {
                callbacks.incrementAndGet()
                val result = runCatching { samples?.let { ParcelFileDescriptor.AutoCloseInputStream(it).use(CurveBatch::read) } }
                samples?.close()
                results.add(Result(generation, result.getOrNull(), error.ifEmpty { result.exceptionOrNull()?.toString().orEmpty() }))
            }
            override fun onSaveResult(id: String, request: String, revision: Long, error: String) {}
            override fun onError(id: String, code: String, error: String) { results.add(Result(-1, null, "$code: $error")) }
        }
        init {
            assertTrue(context.bindService(Intent().setComponent(ComponentName(MathPluginConfig.PLUGIN_PACKAGE, MathPluginConfig.SERVICE))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES), connection, Context.BIND_AUTO_CREATE))
            assertTrue(connected.await(10, TimeUnit.SECONDS))
            val base = ILavaPlugin.Stub.asInterface(serviceBinder)
            assertEquals(-1, base.negotiate(1, 0))
            assertEquals(-1, base.negotiate(2, 0))
            assertEquals(0, base.negotiate(PluginProtocol.MAJOR, 0))
            assertNull(base.getCapability("example.unknown", 1, 0))
            assertNull(base.getCapability(MathProtocol.CAPABILITY, MathProtocol.MAJOR, MathProtocol.MINOR + 1))
            assertNotNull(base.getCapability(MathProtocol.CAPABILITY, MathProtocol.MAJOR, MathProtocol.MINOR))
            assertEquals(-1, base.negotiate(99, 0))
            remote = MathPluginConfig.connect(serviceBinder)
            remote.openSession(id, documentId, null, 0, bridge, events)
            assertTrue(opened.await(10, TimeUnit.SECONDS))
        }
        fun source(expression: String, block: (ParcelFileDescriptor) -> Unit) {
            val file = File.createTempFile("math-draft-", ".json", context.cacheDir)
            try {
                file.writeBytes(MathEditorDraft(expression, 1.0, 1.0).encode())
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(block)
            } finally { file.delete() }
        }
        fun evaluate(generation: Long, expression: String, revision: Long = 0) = source(expression) {
            remote.evaluate(id, generation, revision, it, -5.0, 5.0, -4.0, 4.0, 201)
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
            releaseWrite.countDown()
            if (::remote.isInitialized) runCatching { remote.closeSession(id) }
            context.unbindService(connection)
            sink.delete()
            store?.close()
            root.deleteRecursively()
        }
    }
}
