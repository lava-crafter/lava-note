// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import android.content.*
import android.os.*
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.plugin.api.PeerIdentity
import com.lavacrafter.plugin.math.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One bounded call per computation lane; sessions and output files live only for that call, the binding is shared ([MathPluginBinding]). */
internal class MathInputClient(context: Context) {
    private val context = context.applicationContext
    private val scalarRequests = Mutex()
    private val graphRequests = Mutex()
    private companion object {
        val initializedDirectories = mutableSetOf<String>()
    }

    suspend fun evaluate(inputs: List<String>, revision: Long, budgetMillis: Int = 2000): List<MathCalculation> {
        val snapshot = inputs.toTypedArray()
        MathProtocol.validateInputs(snapshot)
        require(revision >= 0 && budgetMillis in 0..2000)
        return compute(requiredMinor = 2, exact = true,
            send = { remote, id, fd -> remote.evaluateInputs(id, 1, revision, snapshot, budgetMillis, fd) },
            decode = { output, engine -> output.inputStream().use { ScalarBatch.read(it) }.toHostCalculations(snapshot.toList(), revision, engine) })
    }

    suspend fun evaluateGraph(query: MathGraphQuery): MathFunctionResult {
        query.validate()
        return compute(requiredMinor = 3, exact = false,
            send = { remote, id, fd -> remote.evaluateGraph(id, 1, query.revision, query.input, query.defaultVariable,
                query.minAxis, query.maxAxis, query.minValue, query.maxValue, query.domainMin, query.domainMax,
                query.sampleCount, query.budgetMillis, fd) },
            decode = { output, engine -> output.inputStream().use { GraphResult.read(it) }.toHostFunction(query, engine) })
    }

    /** One bounded math2/4 batch of function solving; outcomes are in request order. */
    suspend fun solveGraphs(problems: List<com.lavacrafter.notes.math.MathSolveProblem>, budgetMillis: Int = 2000): List<com.lavacrafter.notes.math.MathSolveOutcome> {
        require(budgetMillis in 0..2000)
        val request = GraphSolve.Request(problems.map { requireNotNull(it.toWireOrNull()) { "Unsendable solve problem" } })
        val encoded = request.encode()
        val revision = nextSolveRevision()
        return compute(requiredMinor = 4, exact = false,
            send = { remote, id, fd -> remote.solveGraphs(id, 1, revision, encoded, budgetMillis, fd) },
            decode = { output, engine -> output.inputStream().use { GraphSolve.Result.read(it) }.toHostOutcomes(request, revision, engine) })
    }

    /** A batch from [MathConstructionSolver]: a lone derivative (math2/8) or exact solution set (math2/9), or function solving (math2/4). */
    suspend fun solve(problems: List<com.lavacrafter.notes.math.MathSolveProblem>): List<com.lavacrafter.notes.math.MathSolveOutcome> {
        val single = problems.singleOrNull()
        return when {
            single?.kind == com.lavacrafter.notes.math.MathSolveKind.DERIVATIVE -> listOf(differentiate(single))
            single?.exact == true -> listOf(solveExact(single))
            else -> solveGraphs(problems)
        }
    }

    /** math2/9 on the exact lane: the exact solution set of a zero, extremum or crossing on its range. */
    suspend fun solveExact(problem: com.lavacrafter.notes.math.MathSolveProblem, budgetMillis: Int = 2000): com.lavacrafter.notes.math.MathSolveOutcome {
        require(budgetMillis in 0..2000)
        val request = requireNotNull(problem.toSolveRequestOrNull()) { "Unsendable exact solve problem" }
        val encoded = request.encode()
        val revision = nextSolveRevision()
        return compute(requiredMinor = 9, exact = true,
            send = { remote, id, fd -> remote.solveExact(id, 1, revision, encoded, budgetMillis, fd) },
            decode = { output, engine -> output.inputStream().use { SolveEval.read(it) }.toHostOutcome(request, revision, engine) })
    }

    /** math2/8 on the exact lane: the derivative's raw text and the value and slope at each position. */
    suspend fun differentiate(problem: com.lavacrafter.notes.math.MathSolveProblem, budgetMillis: Int = 2000): com.lavacrafter.notes.math.MathSolveOutcome {
        require(budgetMillis in 0..2000)
        val request = requireNotNull(problem.toDerivativeRequestOrNull()) { "Unsendable derivative problem" }
        val encoded = request.encode()
        val revision = nextSolveRevision()
        return compute(requiredMinor = 8, exact = true,
            send = { remote, id, fd -> remote.differentiate(id, 1, revision, encoded, budgetMillis, fd) },
            decode = { output, engine -> output.inputStream().use { DerivativeEval.read(it) }.toHostOutcome(request, revision, engine) })
    }

    /** One bounded math2/5 batch of exact geometry on the exact lane; outcomes are in item order. */
    suspend fun evaluateGeometry(items: List<com.lavacrafter.notes.math.MathExactItem>, budgetMillis: Int = 2000): List<com.lavacrafter.notes.math.MathExactOutcome> {
        require(budgetMillis in 0..2000)
        val request = GeometryEval.Request(items.map { requireNotNull(it.toWireOrNull()) { "Unsendable geometry item" } })
        val encoded = request.encode()
        val revision = nextGeometryRevision()
        return compute(requiredMinor = 5, exact = true,
            send = { remote, id, fd -> remote.evaluateGeometry(id, 1, revision, encoded, budgetMillis, fd) },
            decode = { output, engine -> output.inputStream().use { GeometryEval.Result.read(it) }.toHostOutcomes(request, revision, engine) })
    }

    /** math2/6 on the exact lane: the function's real-domain conditions and removable holes. */
    suspend fun analyzeGraph(input: String, defaultVariable: String, budgetMillis: Int = 2000): MathFunctionAnalysis? {
        require(input.isNotEmpty() && input.length <= MathProtocol.MAX_INPUT_CHARS && budgetMillis in 0..2000)
        val revision = nextSolveRevision()
        return compute(requiredMinor = 6, exact = true,
            send = { remote, id, fd -> remote.analyzeGraph(id, 1, revision, input, defaultVariable, budgetMillis, fd) },
            decode = { output, engine ->
                output.inputStream().use { com.lavacrafter.plugin.math.GraphAnalysis.read(it) }.also {
                    it.requireMatches(input, defaultVariable, revision)
                    require(it.engine == engine) { "Analysis engine mismatch" }
                }.toHostAnalysis()
            })
    }

    /** math2/7, plot lane: the plugin recognizes a parametric, polar or implicit curve and samples it for the view. */
    suspend fun evaluateCurve(query: MathCurveQuery): MathCurveResult {
        query.validate()
        return compute(requiredMinor = 7, exact = false,
            send = { remote, id, fd -> remote.evaluateCurve(id, 1, query.revision, query.input, query.parameterMin, query.parameterMax,
                query.minX, query.maxX, query.minY, query.maxY, query.unitsPerPixelX, query.unitsPerPixelY, query.maxPoints,
                query.budgetMillis, fd) },
            decode = { output, engine ->
                val result = output.inputStream().use { com.lavacrafter.plugin.math.CurveResult.read(it) }
                result.requireMatches(query.input, query.revision, query.parameterMin, query.parameterMax, query.minX, query.maxX, query.minY, query.maxY)
                require(result.engine == engine) { "Curve engine mismatch" }
                result.toHostCurve(query)
            })
    }

    private suspend fun <T> compute(requiredMinor: Int, exact: Boolean,
        send: (IMathPlugin, String, ParcelFileDescriptor) -> Unit, decode: (File, String) -> T): T = (if (exact) scalarRequests else graphRequests).withLock {
        // A plugin that does not answer is an ordinary failure. withTimeout's TimeoutCancellationException is a
        // CancellationException, which callers rethrow as their own cancellation: live drawing stopped for good
        // and editors stayed on "Calculating…".
        withContext(Dispatchers.IO) { withPluginTimeout(COMPUTE_TIMEOUT_MILLIS) { boundComputation(requiredMinor, exact, send, decode) } }
    }

    private suspend fun <T> boundComputation(requiredMinor: Int, exact: Boolean,
        send: (IMathPlugin, String, ParcelFileDescriptor) -> Unit, decode: (File, String) -> T): T = coroutineScope {
        PeerIdentity.requireTrustedPackage(context, MathComputeConfig.PLUGIN_PACKAGE)
        val directory = File(context.cacheDir, "math-compute").apply { check(isDirectory || mkdirs()) }
        synchronized(initializedDirectories) {
            if (initializedDirectories.add(directory.canonicalPath)) {
                directory.listFiles()?.filter { it.name.endsWith(".pending") }?.forEach { it.delete() }
            }
        }
        val output = File.createTempFile("result-", ".pending", directory)
        val id = UUID.randomUUID().toString()
        val opened = CompletableDeferred<String>()
        val finished = CompletableDeferred<Unit>()
        val lifecycle = Any()
        var closed = false
        var remote: IMathPlugin? = null
        var serviceBinder: IBinder? = null
        fun fail(error: Throwable) { opened.completeExceptionally(error); finished.completeExceptionally(error) }
        val death = IBinder.DeathRecipient { fail(DeadObjectException()) }
        val events = object : IMathEvents.Stub() {
            private fun accepts(session: String): Boolean {
                PeerIdentity.requireCaller(context, MathComputeConfig.PLUGIN_PACKAGE)
                return session == id
            }
            override fun onOpened(session: String, pluginPid: Int, engineVersion: String) {
                if (accepts(session)) opened.complete(engineVersion)
            }
            override fun onExactEvaluated(session: String, generation: Long, error: String) {
                if (!accepts(session) || generation != 1L || !exact) return
                if (error.isEmpty()) finished.complete(Unit) else fail(IllegalStateException(error))
            }
            override fun onError(session: String, code: String, message: String) {
                if (accepts(session)) fail(IllegalStateException("$code: $message"))
            }
            override fun onEvaluated(session: String, generation: Long, error: String) {
                if (!accepts(session) || generation != 1L || exact) return
                if (error.isEmpty()) finished.complete(Unit) else fail(IllegalStateException(error))
            }
        }
        // Review: a bind that failed threw here and left the result file behind until the next app start.
        val binding = try { MathPluginBinding.acquire(context) } catch (failure: Throwable) { output.delete(); throw failure }
        try {
            val binder = binding.binder.await()
            val capability = MathComputeConfig.connect(binder, requiredMinor)
            synchronized(lifecycle) {
                if (!closed) {
                    serviceBinder = binder
                    binder.linkToDeath(death, 0)
                    remote = capability
                    capability.openSession(id, events)
                }
            }
            val engine = opened.await()
            ensureActive()
            ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE).use { fd ->
                synchronized(lifecycle) { send(checkNotNull(remote), id, fd) }
            }
            finished.await()
            ensureActive()
            val decoded = decode(output, engine)
            ensureActive()
            decoded
        } finally {
            synchronized(lifecycle) {
                closed = true
                runCatching { if (exact) remote?.cancelExact(id, Long.MAX_VALUE) else remote?.cancel(id, Long.MAX_VALUE) }
                runCatching { remote?.closeSession(id) }
                runCatching { serviceBinder?.unlinkToDeath(death, 0) }
            }
            try { MathPluginBinding.release(binding) }
            finally { output.delete() }
        }
    }
}

/**
 * One process-wide binding to the math service, shared by every call and kept for [LINGER_MILLIS] after
 * the last one ends. Binding and unbinding around each call cost a bind per function per view and left
 * the plugin unbound between calls, where a vendor freezer could stop it (a call then waited out its
 * 15 s timeout). Sessions stay per call; the binding ends after the linger or when the service dies.
 */
internal object MathPluginBinding {
    const val LINGER_MILLIS = 15_000L
    internal class Bound(val context: Context) {
        val binder = CompletableDeferred<IBinder>()
        var users = 0
        var ended = false
        lateinit var connection: ServiceConnection
    }
    private var current: Bound? = null
    /**
     * Counts bindings made and ended. A plugin update kills the plugin's process and so ends the binding:
     * answers that depend on what the installed plugin offers are asked again under a later binding (review
     * H3). Counting the end too matters: a cached "unsupported" answer sends nothing, so nothing would bind
     * again to move the count, and the answer would outlive the update.
     */
    @Volatile var epoch = 0L
        private set
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val unbindLater = Runnable { synchronized(this) { current?.takeIf { it.users == 0 }?.let(::end) } }

    @Synchronized fun acquire(context: Context): Bound {
        handler.removeCallbacks(unbindLater)
        val bound = current ?: Bound(context.applicationContext).also { bound ->
            bound.connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) { bound.binder.complete(binder) }
                override fun onServiceDisconnected(name: ComponentName) = died(bound)
                override fun onBindingDied(name: ComponentName) = died(bound)
                override fun onNullBinding(name: ComponentName) = died(bound, IllegalStateException("Math service returned no Binder"))
            }
            val bound0 = bound.context.bindService(Intent().setComponent(ComponentName(MathComputeConfig.PLUGIN_PACKAGE, MathComputeConfig.SERVICE))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES), bound.connection, Context.BIND_AUTO_CREATE)
            if (!bound0) {
                runCatching { bound.context.unbindService(bound.connection) }
                throw IllegalStateException("Math service unavailable")
            }
            current = bound
            epoch++
        }
        bound.users++
        return bound
    }

    @Synchronized fun release(bound: Bound) {
        bound.users--
        if (bound === current && bound.users == 0) handler.postDelayed(unbindLater, LINGER_MILLIS)
    }

    /** The service died or the binding broke: calls in flight fail, the next call binds again. */
    @Synchronized private fun died(bound: Bound, error: Throwable = DeadObjectException()) {
        bound.binder.completeExceptionally(error)
        end(bound)
    }

    private fun end(bound: Bound) {
        if (bound.ended) return
        bound.ended = true
        epoch++
        if (current === bound) current = null
        bound.binder.completeExceptionally(DeadObjectException())
        runCatching { bound.context.unbindService(bound.connection) }
    }

    /** Ends an idle binding now (tests that replace or remove the plugin). */
    @Synchronized fun endIdle() { current?.takeIf { it.users == 0 }?.let(::end) }
}

private const val COMPUTE_TIMEOUT_MILLIS = 15_000L

/** The plugin did not answer a computation in time; not a cancellation of the caller. */
internal class MathPluginTimeoutException(millis: Long) : java.io.IOException("Math plugin did not answer within ${millis}ms")

private class Answer<T>(val value: T)

/** [block] within [millis], or [MathPluginTimeoutException]: an ordinary failure, unlike withTimeout's cancellation. */
internal suspend fun <T> withPluginTimeout(millis: Long, block: suspend CoroutineScope.() -> T): T =
    (withTimeoutOrNull(millis) { Answer(block()) } ?: throw MathPluginTimeoutException(millis)).value
