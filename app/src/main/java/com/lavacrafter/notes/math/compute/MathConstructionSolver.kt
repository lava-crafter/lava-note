package com.lavacrafter.notes.math.compute

import android.content.Context
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.math.*
import com.lavacrafter.plugin.math.DerivativeEval
import com.lavacrafter.plugin.math.GeometryEval
import com.lavacrafter.plugin.math.GraphResult
import com.lavacrafter.plugin.math.MathResult
import com.lavacrafter.plugin.math.GraphSolve
import com.lavacrafter.plugin.math.MathProtocol
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicLong

/**
 * Resolves the function solving that constructions and dependency rebuilds ask for. Builds stay
 * synchronous and side-effect free: they record what is missing, this computes it in the plugin,
 * and the same build runs again against the filled cache.
 */
internal class MathConstructionSolver(private val solve: suspend (List<MathSolveProblem>) -> List<MathSolveOutcome>) {
    constructor(client: MathInputClient) : this({ problems -> client.solve(problems) })

    val cache = MathSolveCache()

    /** P7-C2: the installed plugin has no math2/8, so derivatives are answered as unsupported. */
    @Volatile var derivativesUnavailable = false
        private set

    /**
     * Computes [problems]; deterministic outcomes go to the shared cache. Timeouts and transport
     * failures are returned only for the caller's current attempt so a later edit retries them.
     */
    suspend fun resolve(problems: Collection<MathSolveProblem>): Map<MathSolveProblem, MathSolveOutcome> {
        val transient = linkedMapOf<MathSolveProblem, MathSolveOutcome>()
        val sendable = mutableListOf<MathSolveProblem>()
        for (problem in problems.distinct()) {
            if (cache.get(problem) != null) continue
            val expressible = if (problem.kind == MathSolveKind.DERIVATIVE) problem.toDerivativeRequestOrNull() != null else problem.toWireOrNull() != null
            if (!expressible) cache.put(problem, MathSolveOutcome(MathSolveStatus.UNSUPPORTED)) else sendable += problem
        }
        for (batch in sendable.batches()) {
            try {
                val outcomes = solve(batch)
                check(outcomes.size == batch.size) { "Solve outcome count mismatch" }
                batch.zip(outcomes).forEach { (problem, outcome) ->
                    cache.put(problem, outcome)
                    if (outcome.status == MathSolveStatus.TIMEOUT) transient[problem] = outcome
                }
            } catch (cancel: CancellationException) { throw cancel
            } catch (error: Exception) {
                // An older plugin without the method (P7-C2 derivatives need math2/8) cannot answer, ever.
                if (error.isCapabilityUnsupported()) {
                    batch.forEach { cache.put(it, MathSolveOutcome(MathSolveStatus.UNSUPPORTED)) }
                    if (batch.any { it.kind == MathSolveKind.DERIVATIVE }) derivativesUnavailable = true
                }
                else batch.forEach { transient[it] = MathSolveOutcome(MathSolveStatus.UNAVAILABLE) }
            }
        }
        return transient
    }

    /** Runs [build] until it no longer asks for unsolved functions (at most [rounds] resolutions). */
    suspend fun <T> build(rounds: Int = 4, debounceMillis: Long = 0, build: (MathGraphSolver) -> T): T {
        val transient = linkedMapOf<MathSolveProblem, MathSolveOutcome>()
        repeat(rounds) { round ->
            val recorder = cache.recorder(transient)
            val value = build(recorder)
            if (recorder.missing.isEmpty()) return value
            // Pure geometry never waits; only a construction that needs the plugin coalesces edits.
            if (round == 0 && debounceMillis > 0) kotlinx.coroutines.delay(debounceMillis)
            transient += resolve(recorder.missing)
        }
        // Whatever is still missing is reported as unavailable rather than guessed.
        val recorder = cache.recorder(transient)
        val value = build(recorder)
        if (recorder.missing.isEmpty()) return value
        return build(cache.recorder(transient + recorder.missing.associateWith { MathSolveOutcome(MathSolveStatus.UNAVAILABLE) }))
    }

    companion object {
        fun from(context: Context): MathConstructionSolver =
            (context.applicationContext as? LavaNoteApplication)?.appContainer?.mathConstructionSolver
                ?: MathConstructionSolver(MathInputClient(context))
    }
}

private fun List<MathSolveProblem>.batches(): List<List<MathSolveProblem>> {
    val batches = mutableListOf<MutableList<MathSolveProblem>>()
    var chars = 0
    for (problem in this) {
        val size = problem.input.length + problem.secondInput.length
        val current = batches.lastOrNull()
        // A derivative is its own request (math2/8 differentiate), never part of a solveGraphs batch.
        if (current == null || current.size == GraphSolve.MAX_PROBLEMS || chars + size > MathProtocol.MAX_TOTAL_INPUT_CHARS ||
            problem.kind == MathSolveKind.DERIVATIVE || current.first().kind == MathSolveKind.DERIVATIVE) {
            batches += mutableListOf(problem); chars = size
        } else { current += problem; chars += size }
    }
    return batches
}

/** The bounded wire problem, or null when the request cannot be expressed (e.g. out of range). */
internal fun MathSolveProblem.toWireOrNull(): GraphSolve.Problem? = try {
    GraphSolve.Problem(when (kind) {
        MathSolveKind.ZEROS -> GraphSolve.ZEROS
        MathSolveKind.MINIMA -> GraphSolve.MINIMA
        MathSolveKind.MAXIMA -> GraphSolve.MAXIMA
        MathSolveKind.LINE -> GraphSolve.LINE
        MathSolveKind.CIRCLE -> GraphSolve.CIRCLE
        MathSolveKind.FUNCTION -> GraphSolve.FUNCTION
        MathSolveKind.VALUES -> GraphSolve.VALUES
        MathSolveKind.DERIVATIVE -> return null
    }, input, variable, secondInput, secondVariable, minAxis, maxAxis, params.toDoubleArray())
} catch (_: IllegalArgumentException) { null }

/** P7-C2: the math2/8 request of a derivative problem; typed positions are sent as typed, others as doubles. */
internal fun MathSolveProblem.toDerivativeRequestOrNull(): DerivativeEval.Request? = try {
    require(kind == MathSolveKind.DERIVATIVE)
    DerivativeEval.Request(input, variable, params.mapIndexed { index, value ->
        positionInputs.getOrNull(index)?.takeIf { it.isNotBlank() }?.let { GeometryEval.Operand.raw(it) }
            ?: GeometryEval.Operand.approximate(value)
    })
} catch (_: IllegalArgumentException) { null }

internal fun DerivativeEval.toHostOutcome(request: DerivativeEval.Request, revision: Long, expectedEngine: String): MathSolveOutcome {
    require(engine == expectedEngine) { "Math engine changed during derivative" }
    requireMatches(request, revision)
    return when (status) {
        DerivativeEval.READY -> {
            val values = points.map { MathDerivativeValues(it.position.toHostCalculation(), it.value.toHostCalculation(), it.slope.toHostCalculation()) }
            fun MathResult.number() = approximation?.toDoubleOrNull()?.takeIf { status == MathResult.Status.EXACT || status == MathResult.Status.APPROXIMATE } ?: Double.NaN
            MathSolveOutcome(MathSolveStatus.READY, if (orientation == GraphResult.X_OF_Y) GraphOrientation.X_OF_Y else GraphOrientation.Y_OF_X,
                points.map { MathPoint(it.value.number(), it.slope.number()) }, derivative, values)
        }
        DerivativeEval.TIMEOUT -> MathSolveOutcome(MathSolveStatus.TIMEOUT)
        else -> MathSolveOutcome(MathSolveStatus.UNSUPPORTED)
    }
}

private val solveRevisions = AtomicLong()

internal fun nextSolveRevision(): Long = solveRevisions.incrementAndGet()

internal fun GraphSolve.Result.toHostOutcomes(request: GraphSolve.Request, revision: Long, expectedEngine: String): List<MathSolveOutcome> {
    require(engine == expectedEngine) { "Math engine changed during solve" }
    requireMatches(request, revision)
    return solutions.map { solution ->
        when (solution.status) {
            GraphSolve.READY -> MathSolveOutcome(MathSolveStatus.READY,
                if (solution.orientation == GraphResult.X_OF_Y) GraphOrientation.X_OF_Y else GraphOrientation.Y_OF_X,
                solution.points.map { MathPoint(it.x, it.y) })
            GraphSolve.TIMEOUT -> MathSolveOutcome(MathSolveStatus.TIMEOUT)
            else -> MathSolveOutcome(MathSolveStatus.UNSUPPORTED)
        }
    }
}
