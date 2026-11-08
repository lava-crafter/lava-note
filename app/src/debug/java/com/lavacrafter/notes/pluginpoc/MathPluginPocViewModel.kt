package com.lavacrafter.notes.pluginpoc

import android.app.Application
import android.content.*
import android.os.*
import androidx.lifecycle.AndroidViewModel
import com.lavacrafter.plugin.api.*
import com.lavacrafter.plugin.math.*
import com.lavacrafter.plugin.api.document.IDocumentHost
import com.lavacrafter.plugin.math.MathEditorDraft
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
    val sourceFdCount: Int = 0, val evaluationCount: Int = 0,
    val document: MathEditorDraft = MathEditorDraft("sin(x)", 1.0, 1.0),
    val samples: List<PlotPoint> = emptyList(), val lastInput: String = "尚未拖动",
    val curve: PocCurveResult? = null, val stale: Boolean = true, val engine: String = "",
    val cacheHits: Int = 0, val cacheEntries: Int = 0, val cacheBytes: Int = 0,
    val roundTripNanos: Long = 0, val decodeNanos: Long = 0,
)

class MathPluginPocViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application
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
    private var savingDocument: MathEditorDraft? = null
    private var editSequence = 0L
    private data class DraftWrite(val session: String, val base: Long, val sequence: Long, val document: MathEditorDraft)
    private val pendingDraft = AtomicReference<DraftWrite?>()
    private val draftScheduled = AtomicBoolean(false)
    private var death: IBinder.DeathRecipient? = null
    private val compute = Runnable { evaluate() }

    private val bridge = object : IDocumentHost.Stub() {
        override fun beginWrite(id: String, base: Long, request: String): ParcelFileDescriptor {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            check(id == sessionId) { "Session closed" }
            return store.begin(id, base, request)
        }
        override fun finishWrite(id: String, base: Long, request: String, length: Int, sha256: String): Long {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            check(id == sessionId) { "Session closed" }
            return store.commit(id, base, request, length, sha256)
        }
    }

    private val events = object : IMathEvents.Stub() {
        override fun onOpened(id: String, revision: Long, pluginPid: Int, engineVersion: String, editorDraft: ParcelFileDescriptor) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            if (id != sessionId || cleared) { editorDraft.close(); return }
            try { io.execute {
                val result = runCatching {
                    ParcelFileDescriptor.AutoCloseInputStream(editorDraft).use { MathEditorDraft.decode(MathEditorDraft.readBytes(it)) }
                }
                main.post {
                    if (id != sessionId || cleared) return@post
                    result.onSuccess { draft ->
                        mutableState.update { it.copy(ready = true, revision = revision, pluginPid = pluginPid,
                            document = if (it.dirty) it.document else draft, hasDocument = true,
                            engine = engineVersion, status = if (it.dirty) "已连接 · 已恢复草稿" else "已连接") }
                        evaluate()
                    }.onFailure { error -> mutableState.update { it.copy(status = "编辑数据读取失败：${error.message}") } }
                }
            } } catch (_: RejectedExecutionException) { editorDraft.close() }
        }

        override fun onEvaluated(id: String, requestGeneration: Long, samples: ParcelFileDescriptor?, error: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            val ticket = publication.ticket?.takeIf { it.sessionId == id && it.generation == requestGeneration }
            if (ticket == null || id != sessionId || requestGeneration != generation || cleared) { samples?.close(); return }
            try { io.execute {
                val started = System.nanoTime()
                val result = runCatching {
                    check(error.isEmpty()) { error }
                    ParcelFileDescriptor.AutoCloseInputStream(requireNotNull(samples)).use { input ->
                        val batch = CurveBatch.read(input)
                        require(ticket.key.matches(batch)) { "Curve identity mismatch" }
                        PocCurveResult(ticket.key, batch)
                    }
                }
                samples?.close()
                val decodeNanos = System.nanoTime() - started
                main.post {
                    if (id != sessionId || requestGeneration != generation || cleared) return@post
                    result.onSuccess { curve ->
                        if (publication.accepts(ticket, curve.batch, state.value.revision)) {
                            cache.put(curve)
                            publish(curve, false, System.nanoTime() - requestStarted, decodeNanos)
                        }
                    }.onFailure { error -> mutableState.update { it.copy(samples = emptyList(), curve = null,
                        stale = true, computing = false, status = "计算失败：${error.message}") } }
                }
            } } catch (_: RejectedExecutionException) { samples?.close() }
        }
        override fun onSaveResult(id: String, request: String, revision: Long, error: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            if (id != sessionId || cleared) return
            try { io.execute {
                val committed = runCatching { store.committedRevision(request) }.getOrNull()
                val failure = if (committed != null) "" else error.ifEmpty { "提交回执缺失" }
                main.post {
                    if (id != sessionId || cleared || request != saveRequest) return@post
                    val unchanged = mutableState.value.document === savingDocument
                    val close = closeRequest == request && failure.isEmpty() && unchanged
                    closeRequest = null
                    saveRequest = null
                    savingDocument = null
                    mutableState.update { it.copy(saving = false, revision = committed ?: it.revision, closed = close,
                        dirty = if (failure.isEmpty()) !unchanged else it.dirty,
                        status = if (failure.isNotEmpty()) "保存失败：$failure"
                        else if (unchanged) "保存成功 · 版本 $committed" else "已保存版本 $committed；还有新修改") }
                    if (failure.isEmpty() && !close) scheduleEvaluation()
                }
            } } catch (_: RejectedExecutionException) { }
        }
        override fun onError(id: String, code: String, message: String) {
            PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE)
            main.post {
                if (id == sessionId) mutableState.update { it.copy(status = "$code：$message", ready = false, saving = false) }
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
                    plugin = remote
                    val snapshot = store.snapshot()
                    withSource(snapshot.source) {
                        if (it != null) mutableState.update { value -> value.copy(sourceFdCount = value.sourceFdCount + 1) }
                        remote.openSession(id, PocDocumentStore.DOCUMENT_ID, it, snapshot.revision, bridge, events)
                    }
                }.onFailure { error ->
                    main.post {
                        if (id == sessionId) mutableState.update { it.copy(ready = false,
                            status = if (error.message == "PROTOCOL_UNSUPPORTED") "协议不兼容；源文件未授予" else "连接失败：${error.message}") }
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
            runCatching { store.snapshot() }.onSuccess { snapshot ->
                main.post {
                    if (cleared) return@post
                    loaded = true
                    editSequence = snapshot.sequence
                    mutableState.update { it.copy(document = snapshot.document, revision = snapshot.revision,
                        dirty = snapshot.dirty, hasDocument = snapshot.hasProjection) }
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
        mutableState.update { it.copy(status = "正在连接", ready = false, closed = false, saving = false, hasDocument = false) }
        io.execute {
            runCatching {
                store.open(id)
                val projection = store.snapshot()
                main.post {
                    if (id != sessionId || cleared) return@post
                    mutableState.update { it.copy(hasDocument = projection.hasProjection) }
                    runCatching {
                        PeerIdentity.requireTrustedPackage(context, MathPluginConfig.PLUGIN_PACKAGE)
                        val intent = Intent().setComponent(ComponentName(MathPluginConfig.PLUGIN_PACKAGE, MathPluginConfig.SERVICE))
                            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                        bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                        check(bound) { "Service unavailable" }
                    }.onFailure { error -> mutableState.update { it.copy(status = "插件未安装或不受信任：${error.message}") } }
                }
            }.onFailure { error -> main.post {
                if (id == sessionId) mutableState.update { it.copy(hasDocument = false, status = "无法取得编辑租约：${error.message}") }
            } }
        }
    }

    fun changeExpression(expression: String) {
        if (expression.length > 128 || expression == state.value.document.expression) return
        val old = state.value.document
        mutableState.update { it.copy(document = MathEditorDraft(expression, old.pointX, old.pointY), dirty = true,
            status = if (it.ready) "正在计算" else "插件未连接；输入已保留") }
        scheduleEvaluation()
        persistDraft()
    }

    fun movePoint(x: Double, y: Double, input: String) {
        val old = state.value.document
        mutableState.update { it.copy(document = MathEditorDraft(old.expression, x.coerceIn(-1e6, 1e6), y.coerceIn(-1e6, 1e6)),
            dirty = true, status = if (it.ready) "未保存" else "插件未连接；输入已保留", lastInput = input) }
        persistDraft()
    }

    private fun persistDraft() {
        val id = sessionId ?: return
        val state = state.value
        pendingDraft.set(DraftWrite(id, state.revision, ++editSequence, state.document))
        scheduleDraft()
    }

    private fun scheduleDraft() {
        if (cleared || !draftScheduled.compareAndSet(false, true)) return
        io.execute {
            try {
                val draft = pendingDraft.getAndSet(null) ?: return@execute
                runCatching { store.draft(draft.session, draft.base, draft.sequence, draft.document) }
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
                                withDocument(document) { remote.evaluate(id, request, key.revision, it,
                                    key.minX, key.maxX, key.minY, key.maxY, key.count) }
                                mutableState.update { it.copy(evaluationCount = it.evaluationCount + 1) }
                            }.onFailure { main.post { if (id == sessionId) disconnected() } }
                        }
                    }
                }
            }.onFailure { main.post { if (id == sessionId) disconnected() } }
        }
    }

    private fun publish(curve: PocCurveResult, cached: Boolean, roundTrip: Long, decode: Long) {
        mutableState.update { it.copy(curve = curve, samples = curve.batch.points.map { point -> PlotPoint(point.x, point.y) },
            computing = false, stale = false, cacheHits = it.cacheHits + if (cached) 1 else 0,
            cacheEntries = cache.size, cacheBytes = cache.bytes, roundTripNanos = roundTrip, decodeNanos = decode,
            status = if (cached) "曲线已更新 · 缓存" else "曲线已更新") }
    }

    fun save(close: Boolean = false) {
        if (!state.value.ready) {
            if (close) {
                val id = sessionId ?: return
                val snapshot = state.value; val sequence = editSequence
                io.execute { runCatching { store.draft(id, snapshot.revision, sequence, snapshot.document) }
                    .onSuccess { main.post { if (id == sessionId) mutableState.update { it.copy(
                        closed = it.document === snapshot.document, status = "草稿已保存，正式源未提交") } } }
                    .onFailure { error -> main.post { mutableState.update { it.copy(status = "草稿保存失败：${error.message}") } } } }
            }
            return
        }
        if (state.value.saving) return
        val id = sessionId ?: return
        val remote = plugin ?: return
        val request = UUID.randomUUID().toString()
        val document = state.value.document
        val baseRevision = state.value.revision
        val sequence = editSequence
        savingDocument = document
        saveRequest = request
        if (close) closeRequest = request
        mutableState.update { it.copy(saving = true, status = "正在请求保存") }
        io.execute {
            runCatching {
                store.draft(id, baseRevision, sequence, document, request)
                withDocument(document) { remote.requestSave(id, request, it) }
            }
                .onFailure { main.post { if (id == sessionId) disconnected() } }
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

    private fun withDocument(document: MathEditorDraft, action: (ParcelFileDescriptor) -> Unit) {
        val source = File.createTempFile("math-poc-", ".json", context.cacheDir)
        try {
            source.writeBytes(document.encode())
            ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use(action)
        } finally { source.delete() }
    }

    private fun withSource(source: ByteArray?, action: (ParcelFileDescriptor?) -> Unit) {
        if (source == null) { action(null); return }
        val file = File.createTempFile("math-source-", ".bin", context.cacheDir)
        try {
            file.writeBytes(source)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(action)
        } finally { file.delete() }
    }

    private fun disconnected() {
        if (cleared) return
        plugin = null
        closeRequest = null
        saveRequest = null
        savingDocument = null
        generation++
        publication.select(null)
        sessionId?.let { id -> io.execute { store.cancel(id) } }
        mutableState.update { it.copy(ready = false, saving = false, computing = false, stale = true,
            status = "插件已断开；保留旧结果，可重新连接") }
    }

    private fun disconnect() {
        val id = sessionId
        val draft = pendingDraft.getAndSet(null)
        sessionId = null
        publication.select(null)
        closeRequest = null
        saveRequest = null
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
        if (id != null) io.execute {
            try { if (draft?.session == id) store.draft(id, draft.base, draft.sequence, draft.document) }
            finally { store.release(id) }
        }
    }

    override fun onCleared() {
        cleared = true
        disconnect()
        io.execute {
            runCatching { if (storeDelegate.isInitialized()) store.close() }
                .onSuccess { storageClosed.complete(Unit) }
                .onFailure { storageClosed.completeExceptionally(it) }
        }
        io.shutdown()
    }
}
