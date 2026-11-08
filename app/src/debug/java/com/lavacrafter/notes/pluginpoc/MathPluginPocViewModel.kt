package com.lavacrafter.notes.pluginpoc

import android.app.Application
import android.content.*
import android.os.*
import androidx.lifecycle.AndroidViewModel
import com.lavacrafter.plugin.api.*
import com.lavacrafter.plugin.api.poc.PocMathDocument
import java.io.DataInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlotPoint(val x: Double, val y: Double)
data class PocHostState(
    val status: String = "准备连接", val revision: Long = 0, val pluginPid: Int = 0,
    val ready: Boolean = false, val saving: Boolean = false, val closed: Boolean = false,
    val hasDocument: Boolean = false, val dirty: Boolean = false, val computing: Boolean = false,
    val sourceFdCount: Int = 0, val evaluationCount: Int = 0,
    val document: PocMathDocument = PocMathDocument("sin(x)", 1.0, 1.0),
    val samples: List<PlotPoint> = emptyList(), val lastInput: String = "尚未拖动",
)

class MathPluginPocViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    internal val store by lazy { PocDocumentStore(application) }
    private val mutableState = MutableStateFlow(PocHostState())
    val state = mutableState.asStateFlow()
    @Volatile private var sessionId: String? = null
    @Volatile private var generation = 0L
    private var plugin: ILavaPlugin? = null
    private var bound = false
    private var started = false
    private var loaded = false
    @Volatile private var cleared = false
    private var major = PluginProtocol.MAJOR
    private var minX = -5.0
    private var maxX = 5.0
    private var closeRequest: Long? = null
    private var saveRequest: Long? = null
    private var savingDocument: PocMathDocument? = null
    private var death: IBinder.DeathRecipient? = null
    private val compute = Runnable { evaluate() }

    private val bridge = object : IHostBridge.Stub() {
        override fun beginWrite(id: String, base: Long, request: Long): ParcelFileDescriptor {
            PeerIdentity.requireCaller(context, PluginProtocol.PLUGIN_PACKAGE)
            check(id == sessionId) { "Session closed" }
            return store.begin(base, request)
        }
        override fun finishWrite(id: String, base: Long, request: Long, length: Int, sha256: String): Long {
            PeerIdentity.requireCaller(context, PluginProtocol.PLUGIN_PACKAGE)
            check(id == sessionId) { "Session closed" }
            return store.commit(base, request, length, sha256)
        }
    }

    private val events = object : IPluginEvents.Stub() {
        override fun onOpened(id: String, revision: Long, pluginPid: Int) {
            PeerIdentity.requireCaller(context, PluginProtocol.PLUGIN_PACKAGE)
            main.post {
                if (id != sessionId || cleared) return@post
                mutableState.update { it.copy(ready = true, revision = revision, pluginPid = pluginPid, status = "已连接") }
                evaluate()
            }
        }
        override fun onEvaluated(id: String, requestGeneration: Long, samples: ParcelFileDescriptor?, error: String) {
            PeerIdentity.requireCaller(context, PluginProtocol.PLUGIN_PACKAGE)
            if (id != sessionId || requestGeneration != generation || cleared) { samples?.close(); return }
            io.execute {
                val result = runCatching {
                    check(error.isEmpty()) { error }
                    DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(requireNotNull(samples))).use { input ->
                        require(input.readInt() == 1)
                        val count = input.readInt()
                        require(count in 2..PluginProtocol.MAX_SAMPLES)
                        val points = List(count) { PlotPoint(input.readDouble(), input.readDouble()) }
                        require(points.all { it.x.isFinite() })
                        require(input.read() == -1)
                        points
                    }
                }
                samples?.close()
                main.post {
                    if (id != sessionId || requestGeneration != generation || cleared) return@post
                    result.onSuccess { points -> mutableState.update { it.copy(samples = points, computing = false, status = "曲线已更新") } }
                        .onFailure { error -> mutableState.update { it.copy(samples = emptyList(), computing = false, status = "计算失败：${error.message}") } }
                }
            }
        }
        override fun onSaveResult(id: String, request: Long, revision: Long, error: String) {
            PeerIdentity.requireCaller(context, PluginProtocol.PLUGIN_PACKAGE)
            main.post {
                if (id != sessionId || cleared || request != saveRequest) return@post
                val unchanged = mutableState.value.document === savingDocument
                val close = closeRequest == request && error.isEmpty() && unchanged
                closeRequest = null
                saveRequest = null
                savingDocument = null
                mutableState.update { it.copy(saving = false, revision = revision, closed = close,
                    dirty = if (error.isEmpty()) !unchanged else it.dirty,
                    status = if (error.isNotEmpty()) "保存失败：$error"
                    else if (unchanged) "保存成功 · 版本 $revision" else "已保存版本 $revision；还有新修改") }
            }
        }
        override fun onError(id: String, code: String, message: String) {
            PeerIdentity.requireCaller(context, PluginProtocol.PLUGIN_PACKAGE)
            main.post {
                if (id == sessionId) mutableState.update { it.copy(status = "$code：$message", ready = false, saving = false) }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val id = sessionId ?: return
            val remote = ILavaPlugin.Stub.asInterface(binder)
            plugin = remote
            val recipient = IBinder.DeathRecipient {
                main.post { if (!cleared && id == sessionId && plugin?.asBinder() === binder) disconnected() }
            }
            death = recipient
            try { binder.linkToDeath(recipient, 0) }
            catch (_: RemoteException) { disconnected(); return }
            io.execute {
                runCatching {
                    PeerIdentity.requireTrustedPackage(context, PluginProtocol.PLUGIN_PACKAGE)
                    require(remote.negotiate(major, PluginProtocol.MINOR) >= 0) { "PROTOCOL_UNSUPPORTED" }
                    val snapshot = store.snapshot()
                    withDocument(snapshot.document) {
                        mutableState.update { value -> value.copy(sourceFdCount = value.sourceFdCount + 1) }
                        remote.openSession(id, it, snapshot.revision, bridge, events)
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

    fun start(protocolMajor: Int = PluginProtocol.MAJOR) {
        if (started) return
        started = true
        major = protocolMajor
        io.execute {
            runCatching { store.snapshot() }.onSuccess { snapshot ->
                main.post {
                    if (cleared) return@post
                    loaded = true
                    mutableState.update { it.copy(document = snapshot.document, revision = snapshot.revision, hasDocument = true) }
                    reconnect()
                }
            }.onFailure { error -> main.post { mutableState.update { it.copy(status = "源读取失败：${error.message}") } } }
        }
    }

    fun reconnect() {
        if (!loaded || cleared) return
        disconnect()
        sessionId = UUID.randomUUID().toString()
        mutableState.update { it.copy(status = "正在连接", ready = false, closed = false, saving = false) }
        runCatching {
            PeerIdentity.requireTrustedPackage(context, PluginProtocol.PLUGIN_PACKAGE)
            val intent = Intent().setComponent(ComponentName(PluginProtocol.PLUGIN_PACKAGE, PluginProtocol.SERVICE))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            check(bound) { "Service unavailable" }
        }.onFailure { error -> mutableState.update { it.copy(status = "插件未安装或不受信任：${error.message}") } }
    }

    fun changeExpression(expression: String) {
        if (expression.length > 128 || expression == state.value.document.expression) return
        val old = state.value.document
        mutableState.update { it.copy(document = PocMathDocument(expression, old.pointX, old.pointY), dirty = true,
            status = if (it.ready) "正在计算" else "插件未连接；输入已保留") }
        scheduleEvaluation()
    }

    fun movePoint(x: Double, y: Double, input: String) {
        val old = state.value.document
        mutableState.update { it.copy(document = PocMathDocument(old.expression, x.coerceIn(-1e6, 1e6), y.coerceIn(-1e6, 1e6)),
            dirty = true, status = if (it.ready) "未保存" else "插件未连接；输入已保留", lastInput = input) }
    }

    fun viewport(left: Double, right: Double) {
        if (kotlin.math.abs(left - minX) < .001 && kotlin.math.abs(right - maxX) < .001) return
        minX = left; maxX = right
        scheduleEvaluation()
    }

    private fun scheduleEvaluation() {
        generation++
        mutableState.update { it.copy(computing = it.ready) }
        main.removeCallbacks(compute)
        main.postDelayed(compute, 150)
    }

    private fun evaluate() {
        val id = sessionId ?: return
        val remote = plugin ?: return
        if (!state.value.ready) return
        val request = ++generation
        val document = state.value.document
        val left = minX; val right = maxX
        mutableState.update { it.copy(computing = true) }
        io.execute {
            runCatching {
                if (id != sessionId || request != generation) return@execute
                withDocument(document) { remote.evaluate(id, request, it, left, right, 401) }
                mutableState.update { it.copy(evaluationCount = it.evaluationCount + 1) }
            }.onFailure { main.post { if (id == sessionId) disconnected() } }
        }
    }

    fun save(close: Boolean = false) {
        if (!state.value.ready) {
            if (close) mutableState.update { it.copy(closed = !it.dirty,
                status = if (it.dirty) "插件未连接；未保存输入仍保留" else it.status) }
            return
        }
        if (state.value.saving) return
        val id = sessionId ?: return
        val remote = plugin ?: return
        val request = SystemClock.elapsedRealtimeNanos()
        val document = state.value.document
        savingDocument = document
        saveRequest = request
        if (close) closeRequest = request
        mutableState.update { it.copy(saving = true, status = "正在请求保存") }
        io.execute {
            runCatching { withDocument(document) { remote.requestSave(id, request, it) } }
                .onFailure { main.post { if (id == sessionId) disconnected() } }
        }
    }

    private fun withDocument(document: PocMathDocument, action: (ParcelFileDescriptor) -> Unit) {
        val source = File.createTempFile("math-poc-", ".json", context.cacheDir)
        try {
            source.writeBytes(document.encode())
            ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use(action)
        } finally { source.delete() }
    }

    private fun disconnected() {
        if (cleared) return
        plugin = null
        closeRequest = null
        saveRequest = null
        savingDocument = null
        generation++
        io.execute { store.cancelPending() }
        mutableState.update { it.copy(ready = false, saving = false, computing = false, status = "插件已断开；可重新连接") }
    }

    private fun disconnect() {
        val id = sessionId
        sessionId = null
        closeRequest = null
        saveRequest = null
        main.removeCallbacks(compute)
        runCatching {
            if (id != null) plugin?.closeSession(id)
            death?.let { plugin?.asBinder()?.unlinkToDeath(it, 0) }
        }
        death = null
        plugin = null
        if (bound) context.unbindService(connection)
        bound = false
        io.execute { store.cancelPending() }
    }

    override fun onCleared() {
        cleared = true
        disconnect()
        io.shutdown()
    }
}
