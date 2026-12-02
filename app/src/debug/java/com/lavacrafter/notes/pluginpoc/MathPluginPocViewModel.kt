// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.app.Application
import android.content.*
import android.os.*
import androidx.lifecycle.AndroidViewModel
import com.lavacrafter.plugin.api.*
import com.lavacrafter.plugin.math.*
import com.lavacrafter.notes.data.math.MathDocument
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.plugin.math.CurveBatch
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlotPoint(val x: Double, val y: Double)
data class PocHostState(
    val status: String = "准备连接", val revision: Long = 0, val pluginPid: Int = 0,
    val ready: Boolean = false, val saving: Boolean = false, val closed: Boolean = false,
    val hasDocument: Boolean = false, val dirty: Boolean = false, val computing: Boolean = false,
    val evaluationCount: Int = 0, val exactComputing: Boolean = false, val exactStale: Boolean = true,
    val document: MathDocument = MathDocument.create(PocDocumentStore.DOCUMENT_ID),
    val samples: List<PlotPoint> = emptyList(), val lastInput: String = "尚未拖动",
    val curve: PocCurveResult? = null, val stale: Boolean = true, val engine: String = "",
    val cacheHits: Int = 0, val cacheEntries: Int = 0, val cacheBytes: Int = 0,
    val roundTripNanos: Long = 0, val decodeNanos: Long = 0,
)

class MathPluginPocViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application
    private val writer = UUID.randomUUID().toString()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val storeDelegate = lazy { PocDocumentStore(application) }
    internal val store get() = storeDelegate.value
    internal val storageClosed = CompletableFuture<Unit>()
    private val mutableState = MutableStateFlow(PocHostState())
    val state = mutableState.asStateFlow()
    @Volatile private var sessionId: String? = null
    @Volatile private var generation = 0L
    @Volatile private var plugin: IMathPlugin? = null
    private var serviceBinder: IBinder? = null
    private var bound = false
    private var started = false
    private var loaded = false
    @Volatile private var cleared = false
    private var major = MathProtocol.MAJOR
    private var minX = -5.0
    private var maxX = 5.0
    private var minY = -3.0
    private var maxY = 3.0
    private var pixelWidth = 800
    private val cache = PocCurveCache()
    private val publication = PocCurvePublication()
    private var requestStarted = 0L
    private var closeRequest: String? = null
    private var saveRequest: String? = null
    private var savingSequence = -1L
    private var editSequence = 0L
    private data class DraftWrite(val base: Long, val sequence: Long, val document: MathDocument)
    private val pendingDraft = AtomicReference<DraftWrite?>()
    private val draftScheduled = AtomicBoolean(false)
    private var death: IBinder.DeathRecipient? = null
    private val compute = Runnable { evaluate() }
    @Volatile private var exactGeneration = 0L
    private val computeExact = Runnable { evaluateExact() }
    private data class ExactOutput(val session: String, val generation: Long, val revision: Long,
        val hash: String, val engine: String, val file: File)
    private val exactOutput = AtomicReference<ExactOutput?>()
    private val exactTimeout = Runnable {
        invalidateExact()
        mutableState.update { it.copy(status = "精确计算超时；输入已保留") }
    }

    private data class Output(val ticket: PocCurveTicket, val file: File)
    private val output = AtomicReference<Output?>()
    private val timeout = Runnable {
        output.getAndSet(null)?.file?.delete()
        generation++
        publication.select(null)
        runCatching { sessionId?.let { plugin?.cancel(it, generation) } }
        mutableState.update { it.copy(computing = false, stale = true, status = "计算超时；输入已保留") }
    }

    private val events = object : IMathEvents.Stub() {
        override fun onOpened(id: String, pluginPid: Int, engineVersion: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            main.post {
                if (id != sessionId || cleared) return@post
                mutableState.update { it.copy(ready = true, pluginPid = pluginPid,
                    engine = engineVersion, status = "计算插件已连接") }
                evaluate()
                evaluateExact()
            }
        }
        override fun onEvaluated(id: String, requestGeneration: Long, error: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            val pending = output.get()?.takeIf { it.ticket.sessionId == id && it.ticket.generation == requestGeneration } ?: return
            if (id != sessionId || requestGeneration != generation || cleared) return
            try { io.execute {
                val started = System.nanoTime()
                val result = runCatching {
                    check(error.isEmpty()) { error }
                    pending.file.inputStream().use { input ->
                        val batch = CurveBatch.read(input)
                        require(pending.ticket.key.matches(batch)) { "Curve identity mismatch" }
                        PocCurveResult(pending.ticket.key, batch)
                    }
                }
                output.compareAndSet(pending, null)
                pending.file.delete()
                val decodeNanos = System.nanoTime() - started
                main.post {
                    if (id != sessionId || requestGeneration != generation || cleared) return@post
                    main.removeCallbacks(timeout)
                    result.onSuccess { curve ->
                        if (publication.accepts(pending.ticket, curve.batch, state.value.revision)) {
                            cache.put(curve)
                            publish(curve, false, System.nanoTime() - requestStarted, decodeNanos)
                        }
                    }.onFailure { failure -> mutableState.update { it.copy(samples = emptyList(), curve = null,
                        stale = true, computing = false, status = "计算失败：${failure.message}") } }
                }
            } } catch (_: RejectedExecutionException) { pending.file.delete() }
        }
        override fun onExactEvaluated(id: String, requestGeneration: Long, error: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            val pending = exactOutput.get()?.takeIf { it.session == id && it.generation == requestGeneration } ?: return
            if (id != sessionId || requestGeneration != exactGeneration || cleared) return
            try { io.execute {
                val decoded = runCatching {
                    check(error.isEmpty()) { error }
                    pending.file.inputStream().use { MathResult.read(it) }.also {
                        require(it.revision == pending.revision && it.inputHash == pending.hash && it.engine == pending.engine) { "Exact identity mismatch" }
                    }.toHost()
                }
                exactOutput.compareAndSet(pending, null)
                pending.file.delete()
                main.post {
                    if (id != sessionId || requestGeneration != exactGeneration || cleared ||
                        pending.hash != MathCalculation.hash(state.value.document.expression) || pending.engine != state.value.engine) return@post
                    main.removeCallbacks(exactTimeout)
                    decoded.onSuccess { calculation -> mutableState.update {
                        it.copy(document = it.document.copy(calculation = calculation.copy(revision = it.revision)),
                            exactComputing = false, exactStale = false)
                    } }.onFailure { failure -> mutableState.update {
                        it.copy(exactComputing = false, exactStale = true, status = "精确结果读取失败：${failure.message}")
                    } }
                }
            } } catch (_: RejectedExecutionException) { pending.file.delete() }
        }
        override fun onError(id: String, code: String, message: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            main.post {
                if (id == sessionId) mutableState.update { it.copy(status = "$code：$message", ready = false) }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val id = sessionId ?: return
            serviceBinder = binder
            val recipient = IBinder.DeathRecipient {
                main.post { if (!cleared && id == sessionId && serviceBinder === binder) disconnected() }
            }
            death = recipient
            try { binder.linkToDeath(recipient, 0) }
            catch (_: RemoteException) { disconnected(); return }
            io.execute {
                runCatching {
                    PeerIdentity.requireTrustedPackage(context, MathPluginConfig.PLUGIN_PACKAGE)
                    val remote = MathPluginConfig.connect(binder, major)
                    if (id != sessionId || cleared) return@execute
                    plugin = remote
                    remote.openSession(id, events)
                }.onFailure { error ->
                    main.post {
                        if (id == sessionId) mutableState.update { it.copy(ready = false,
                            status = if (error.message == "PROTOCOL_UNSUPPORTED") "计算协议不兼容；仍可编辑保存" else "连接失败：${error.message}") }
                    }
                }
            }
        }
        override fun onServiceDisconnected(name: ComponentName) = disconnected()
        override fun onBindingDied(name: ComponentName) = disconnected()
        override fun onNullBinding(name: ComponentName) = disconnected()
    }

    fun start(protocolMajor: Int = MathProtocol.MAJOR) {
        if (started) return
        started = true
        major = protocolMajor
        io.execute {
            runCatching { store.open(writer) }.onSuccess { snapshot ->
                main.post {
                    if (cleared) return@post
                    loaded = true
                    editSequence = snapshot.sequence
                    mutableState.update { it.copy(document = snapshot.document, revision = snapshot.revision,
                        dirty = snapshot.dirty, hasDocument = true) }
                    reconnect()
                }
            }.onFailure { error -> main.post { mutableState.update { it.copy(status = "源读取失败：${error.message}") } } }
        }
    }

    fun reconnect() {
        if (!loaded || cleared) return
        disconnect()
        sessionId = UUID.randomUUID().toString()
        val id = sessionId!!
        mutableState.update { it.copy(status = "正在连接计算插件", ready = false) }
        runCatching {
            PeerIdentity.requireTrustedPackage(context, MathPluginConfig.PLUGIN_PACKAGE)
            val intent = Intent().setComponent(ComponentName(MathPluginConfig.PLUGIN_PACKAGE, MathPluginConfig.SERVICE))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            check(bound) { "Service unavailable" }
        }.onFailure { error -> mutableState.update { it.copy(status = "插件不可用；仍可编辑保存：${error.message}") } }
    }

    fun changeExpression(expression: String) {
        if (!state.value.hasDocument || expression.length > 128 || expression == state.value.document.expression) return
        val old = state.value.document
        mutableState.update { it.copy(document = old.copy(expression = expression), dirty = true,
            status = if (it.ready) "正在计算" else "插件未连接；输入已保留") }
        scheduleEvaluation()
        scheduleExact()
        persistDraft()
    }

    fun movePoint(x: Double, y: Double, input: String) {
        val old = state.value.document
        mutableState.update { it.copy(document = old.copy(pointX = x.coerceIn(-1e6, 1e6), pointY = y.coerceIn(-1e6, 1e6)),
            dirty = true, status = if (it.ready) "未保存" else "插件未连接；输入已保留", lastInput = input) }
        persistDraft()
    }

    fun toggleWidth() {
        if (!state.value.hasDocument) return
        mutableState.update { it.copy(document = it.document.copy(narrow = !it.document.narrow), dirty = true) }
        persistDraft()
    }
    fun toggleGraph() {
        if (!state.value.hasDocument) return
        mutableState.update { it.copy(document = it.document.copy(graphVisible = !it.document.graphVisible), dirty = true) }
        persistDraft()
    }

    private fun persistDraft() {
        if (!state.value.hasDocument) return
        val state = state.value
        pendingDraft.set(DraftWrite(state.revision, ++editSequence, state.document))
        scheduleDraft()
    }

    private fun scheduleDraft() {
        if (cleared || !draftScheduled.compareAndSet(false, true)) return
        io.execute {
            try {
                val draft = pendingDraft.getAndSet(null) ?: return@execute
                runCatching { store.draft(draft.base, draft.sequence, draft.document) }
                    .onFailure { error -> main.post { if (!cleared) mutableState.update { it.copy(status = "草稿写入失败：${error.message}") } } }
            } finally {
                draftScheduled.set(false)
                if (pendingDraft.get() != null) scheduleDraft()
            }
        }
    }

    fun viewport(left: Double, right: Double, bottom: Double = -3.0, top: Double = 3.0, width: Int = 800) {
        if (kotlin.math.abs(left - minX) < .001 && kotlin.math.abs(right - maxX) < .001 &&
            kotlin.math.abs(bottom - minY) < .001 && kotlin.math.abs(top - maxY) < .001 && width == pixelWidth) return
        minX = left; maxX = right; minY = bottom; maxY = top; pixelWidth = width
        scheduleEvaluation()
    }

    private fun scheduleEvaluation() {
        generation++
        publication.select(null)
        output.getAndSet(null)?.file?.delete()
        main.removeCallbacks(timeout)
        runCatching { sessionId?.let { plugin?.cancel(it, generation) } }
        mutableState.update { it.copy(computing = it.ready, stale = true) }
        main.removeCallbacks(compute)
        main.postDelayed(compute, 150)
    }

    private fun evaluate() {
        val id = sessionId ?: return
        val remote = plugin ?: return
        if (!state.value.ready) return
        val request = ++generation
        val document = state.value.document
        val snapshot = state.value
        val left = minX; val right = maxX; val bottom = minY; val top = maxY; val width = pixelWidth
        mutableState.update { it.copy(computing = true) }
        io.execute {
            runCatching {
                if (id != sessionId || request != generation) return@execute
                val key = PocCurveKey.create(snapshot.revision, document.expression, snapshot.engine,
                    left, right, bottom, top, width)
                val cached = cache[key]
                main.post {
                    if (id != sessionId || request != generation || cleared || snapshot.revision != state.value.revision) return@post
                    val ticket = PocCurveTicket(id, request, key)
                    publication.select(ticket)
                    if (cached != null) {
                        publish(cached, true, 0, 0)
                    } else {
                        requestStarted = System.nanoTime()
                        io.execute {
                            runCatching {
                                if (publication.ticket != ticket || cleared) return@execute
                                val pending = Output(ticket, File.createTempFile("math-output-", ".bin", context.cacheDir))
                                output.getAndSet(pending)?.file?.delete()
                                ParcelFileDescriptor.open(pending.file, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE).use {
                                    remote.evaluate(id, request, key.revision, document.expression,
                                        key.minX, key.maxX, key.minY, key.maxY, key.count, it)
                                }
                                main.post {
                                    if (output.get() === pending && id == sessionId && request == generation)
                                        main.postDelayed(timeout, 15_000)
                                }
                                mutableState.update { it.copy(evaluationCount = it.evaluationCount + 1) }
                            }.onFailure { main.post { if (id == sessionId) disconnected() } }
                        }
                    }
                }
            }.onFailure { main.post { if (id == sessionId) disconnected() } }
        }
    }

    private fun invalidateExact() {
        exactGeneration++
        exactOutput.getAndSet(null)?.file?.delete()
        main.removeCallbacks(exactTimeout)
        main.removeCallbacks(computeExact)
        runCatching { sessionId?.let { plugin?.cancelExact(it, exactGeneration) } }
        mutableState.update { it.copy(exactComputing = false, exactStale = true) }
    }

    private fun scheduleExact() {
        invalidateExact()
        mutableState.update { it.copy(exactComputing = it.ready) }
        main.postDelayed(computeExact, 150)
    }

    private fun evaluateExact() {
        val id = sessionId ?: return
        val remote = plugin ?: return
        val snapshot = state.value
        if (!snapshot.ready) return
        val request = ++exactGeneration
        mutableState.update { it.copy(exactComputing = true, exactStale = true) }
        io.execute {
            var pending: ExactOutput? = null
            runCatching {
                if (id != sessionId || request != exactGeneration || cleared) return@execute
                val ticket = ExactOutput(id, request, snapshot.revision, MathCalculation.hash(snapshot.document.expression),
                    snapshot.engine, File.createTempFile("math-exact-", ".bin", context.cacheDir))
                pending = ticket
                exactOutput.getAndSet(ticket)?.file?.delete()
                ParcelFileDescriptor.open(ticket.file, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE).use {
                    remote.evaluateExact(id, request, snapshot.revision, snapshot.document.expression, 2000, it)
                }
                main.post {
                    if (exactOutput.get() === ticket && id == sessionId && request == exactGeneration)
                        main.postDelayed(exactTimeout, 15_000)
                }
            }.onFailure { failure ->
                pending?.let { exactOutput.compareAndSet(it, null); it.file.delete() }
                main.post { if (id == sessionId && request == exactGeneration) mutableState.update {
                    it.copy(exactComputing = false, exactStale = true, status = "精确计算不可用：${failure.message}")
                } }
            }
        }
    }

    private fun publish(curve: PocCurveResult, cached: Boolean, roundTrip: Long, decode: Long) {
        mutableState.update { it.copy(curve = curve, samples = curve.batch.points.map { point -> PlotPoint(point.x, point.y) },
            computing = false, stale = false, cacheHits = it.cacheHits + if (cached) 1 else 0,
            cacheEntries = cache.size, cacheBytes = cache.bytes, roundTripNanos = roundTrip, decodeNanos = decode,
            status = if (cached) "曲线已更新 · 缓存" else "曲线已更新") }
    }

    fun save(close: Boolean = false) {
        val snapshot = state.value
        if (!snapshot.hasDocument || snapshot.saving) return
        val request = UUID.randomUUID().toString()
        val sequence = editSequence
        savingSequence = sequence
        saveRequest = request
        closeRequest = if (close) request else null
        mutableState.update { it.copy(saving = true, status = "正在保存") }
        io.execute {
            val result = runCatching { store.save(snapshot.revision, request, sequence, snapshot.document) }
            main.post {
                if (cleared || saveRequest != request) return@post
                val unchanged = editSequence == savingSequence
                val shouldClose = closeRequest == request && result.isSuccess && unchanged
                closeRequest = null; saveRequest = null; savingSequence = -1L
                result.onSuccess { revision ->
                    mutableState.update { it.copy(saving = false, revision = revision, dirty = !unchanged, closed = shouldClose,
                        document = it.document.copy(calculation = it.document.calculation?.copy(revision = revision)),
                        status = if (unchanged) "保存成功 · 版本 $revision" else "已保存版本 $revision；还有新修改") }
                    if (!shouldClose) scheduleEvaluation()
                }.onFailure { error -> mutableState.update { it.copy(saving = false, status = "保存失败：${error.message}") } }
            }
        }
    }

    fun export() {
        val snapshot = state.value
        io.execute {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    PocRenderScene.export(context, snapshot, File(context.cacheDir, "plugin-poc-export"))
                }
            }.onSuccess { main.post { mutableState.update { it.copy(status = "PDF 与预览已导出到开发测试目录") } } }
                .onFailure { error -> main.post { mutableState.update { it.copy(status = "导出失败：${error.message}") } } }
        }
    }

    private fun disconnected() {
        if (cleared) return
        invalidateExact()
        plugin = null
        generation++
        publication.select(null)
        output.getAndSet(null)?.file?.delete()
        main.removeCallbacks(timeout)
        mutableState.update { it.copy(ready = false, computing = false, stale = true,
            status = "插件已断开；保留旧结果，可重新连接") }
    }

    private fun disconnect() {
        invalidateExact()
        val id = sessionId
        sessionId = null
        publication.select(null)
        main.removeCallbacks(compute)
        runCatching {
            if (id != null) plugin?.closeSession(id)
            death?.let { serviceBinder?.unlinkToDeath(it, 0) }
        }
        death = null
        plugin = null
        serviceBinder = null
        if (bound) context.unbindService(connection)
        bound = false
        output.getAndSet(null)?.file?.delete()
        main.removeCallbacks(timeout)
    }

    override fun onCleared() {
        cleared = true
        disconnect()
        val draft = pendingDraft.getAndSet(null)
        io.execute {
            runCatching {
                if (storeDelegate.isInitialized()) {
                    try { draft?.let { store.draft(it.base, it.sequence, it.document) } }
                    finally { store.close() }
                }
            }
                .onSuccess { storageClosed.complete(Unit) }
                .onFailure { storageClosed.completeExceptionally(it) }
        }
        io.shutdown()
    }
}
