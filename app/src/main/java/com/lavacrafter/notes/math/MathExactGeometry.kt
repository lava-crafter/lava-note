// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathValueNode
import kotlin.math.abs
import kotlin.math.max

/**
 * Exact values for constructed objects and measurements. The host keeps its Double geometry for
 * drawing and interaction; the math plugin (math2/5 evaluateGeometry) computes exact values from
 * exact operands. This file only decides which operands are exact and stores finished answers.
 */
enum class MathExactKind(val operands: Int, val arity: Int) {
    MIDPOINT(4, 2), DIVISION(6, 2), LINE_LINE(8, 2), CIRCLE_3P(6, 3), LINE_CIRCLE(7, 2), CIRCLE_CIRCLE(6, 2),
    ROTATE(5, 2), MIRROR_LINE(6, 2), PROJECT(6, 2), PARALLEL(7, 4), PERPENDICULAR(7, 4), PERPENDICULAR_BISECTOR(5, 4),
    EXTEND(5, 4), TANGENT(6, 4), ANGLE_BISECTOR(7, 4), LENGTH(4, 1), ANGLE(4, 1), CIRCLE_MEASURES(1, 3),
}

sealed class MathExactOperand {
    data class Raw(val input: String) : MathExactOperand()
    data class Exact(val value: MathValueNode) : MathExactOperand()
    data class Approximate(val value: Double) : MathExactOperand()
}

data class MathExactItem(val kind: MathExactKind, val operands: List<MathExactOperand>) {
    init { require(operands.size == kind.operands) }
    val hasExactOperand get() = operands.any { it !is MathExactOperand.Approximate }
}

data class MathExactOutcome(val status: MathSolveStatus, val candidates: List<List<MathCalculation>> = emptyList())

/** Returns a finished outcome, or null while the item has not been computed yet. */
fun interface MathExactSolver {
    fun solve(item: MathExactItem): MathExactOutcome?
}

/** Records the items a pass could not answer yet. */
class MathExactRecorder(private val known: (MathExactItem) -> MathExactOutcome?) : MathExactSolver {
    private val misses = linkedSetOf<MathExactItem>()
    val missing: Set<MathExactItem> get() = synchronized(misses) { misses.toSet() }
    override fun solve(item: MathExactItem): MathExactOutcome? = known(item) ?: run { synchronized(misses) { misses += item }; null }
}

internal const val LARGE_CONSTRUCTION_LINE_LENGTH = 10_000.0

/** The Double value of a field of [this] object, for coordinates and measurements alike. */
internal fun GeoObject.exactFieldValue(key: String): Double? = when (this) {
    is GeoObject.Point -> when (key) { "x" -> x; "y" -> y; else -> null }
    is GeoObject.LineSegment -> when (key) { "startX" -> startX; "startY" -> startY; "endX" -> endX; "endY" -> endY; else -> null }
    is GeoObject.Circle -> when (key) { "centerX" -> centerX; "centerY" -> centerY; "radius" -> radius; else -> null }
    is GeoObject.FunctionGraph, is GeoObject.Curve -> null
} ?: measurements().firstOrNull { it.label.substringAfterLast('.') == key }?.value

internal fun GeoObject.exactCoordinateKeys(): List<String> = when (this) {
    is GeoObject.Point -> listOf("x", "y")
    is GeoObject.LineSegment -> listOf("startX", "startY", "endX", "endY")
    is GeoObject.Circle -> listOf("centerX", "centerY", "radius")
    is GeoObject.FunctionGraph, is GeoObject.Curve -> emptyList()
}

/** A currently valid exact value of [key], typed or derived; null when only the Double is known. */
fun GeoObject.exactValue(key: String): MathCalculation? {
    val current = exactFieldValue(key) ?: return null
    val metadata = metadata ?: return null
    metadata.scalarInputs[key]?.takeIf { it.projection.toBits() == current.toBits() }?.calculation()?.let { return it }
    return metadata.derivedValues[key]?.calculationFor(current)
}

private fun GeoObject.withDerived(values: Map<String, MathDerivedValue>): GeoObject {
    if (values.isEmpty()) return this
    val base = metadata ?: MathObjectMetadata(java.util.UUID.randomUUID().toString())
    val merged = base.copy(derivedValues = base.derivedValues + values)
    return when (this) {
        is GeoObject.Point -> copy(metadata = merged)
        is GeoObject.LineSegment -> copy(metadata = merged)
        is GeoObject.Circle -> copy(metadata = merged)
        is GeoObject.FunctionGraph, is GeoObject.Curve -> this
    }
}

private fun GeoObject.hasExactValue(key: String) = exactValue(key)?.status == MathCalculationStatus.EXACT
private fun MathDerivedValue.isExact() = calculationFor(projection)?.status == MathCalculationStatus.EXACT

/** Exact sources for Doubles, limited to the widgets a value can legitimately come from. */
internal class MathExactIndex(widgets: Collection<MathWidget>) {
    private class Source(val raw: String?, val calculation: MathCalculation?)
    private val sources = hashMapOf<Long, MutableList<Source>>()

    init {
        for (widget in widgets) {
            // A typed value is a source only while it is still in effect: a current field or recipe
            // operand of its widget. After a drag it is history, and matching it by Double alone
            // would be guessing.
            val live = widget.liveValueBits()
            fun typed(input: MathScalarInput) {
                if (input.projection.toBits() in live) add(input.projection, Source(input.raw, input.calculation()))
            }
            widget.dependency?.scalarInputs?.values?.forEach(::typed)
            for (shape in widget.geoObjects) {
                val metadata = shape.metadata ?: continue
                metadata.scalarInputs.values.forEach(::typed)
                metadata.derivedValues.forEach { (key, derived) ->
                    val current = shape.exactFieldValue(key) ?: return@forEach
                    derived.calculationFor(current)?.let { add(current, Source(null, it)) }
                }
            }
        }
    }

    private fun add(value: Double, source: Source) { sources.getOrPut(value.toBits()) { mutableListOf() } += source }

    /** The exact meaning of [value]; ambiguous or approximate sources leave it approximate. */
    fun operand(value: Double): MathExactOperand {
        val found = sources[value.toBits()].orEmpty()
        val exact = found.mapNotNull { it.calculation?.takeIf { c -> c.status == MathCalculationStatus.EXACT }?.value }.distinct()
        if (exact.size == 1) return MathExactOperand.Exact(exact.single())
        if (exact.isEmpty() && found.isNotEmpty() && found.all { it.calculation == null && it.raw != null }) {
            found.mapNotNull { it.raw }.distinct().singleOrNull()?.let { return MathExactOperand.Raw(it) }
        }
        return MathExactOperand.Approximate(value)
    }

    fun calculation(value: Double): MathCalculation? = (operand(value) as? MathExactOperand.Exact)?.let { exact ->
        sources[value.toBits()].orEmpty().firstNotNullOfOrNull { it.calculation?.takeIf { c -> c.value == exact.value } }
    }

    /**
     * Core's approximate result for [value] when every source agrees it is one (a typed decimal such
     * as 0.1): labels then mark it, while as an operand it stays [MathExactOperand.Approximate].
     */
    fun approximateCalculation(value: Double): MathCalculation? {
        val found = sources[value.toBits()].orEmpty()
        val calculations = found.mapNotNull { it.calculation }
        if (calculations.isEmpty() || calculations.size != found.size) return null
        return calculations.takeIf { list -> list.none { it.status == MathCalculationStatus.EXACT } }
            ?.distinctBy { it.value to it.status }?.singleOrNull()?.takeIf { it.status == MathCalculationStatus.APPROXIMATE }
    }
}

private fun MathWidget.liveValueBits(): Set<Long> = geoObjects.flatMapTo(hashSetOf()) { shape ->
    shape.exactCoordinateKeys().mapNotNull { shape.exactFieldValue(it)?.toBits() } +
        shape.metadata?.exactRecipes.orEmpty().flatMap { recipe -> recipe.operands.map(Double::toBits) }
}

/**
 * Gives the point at [pointIndex], which is constrained to a line, a new guess (typed in its
 * settings): the point is the guess projected onto the line, its exact recipe is that projection,
 * and the dependency keeps the guess so a rebuild after the line moves projects from it.
 * [guessInputs] replaces typed guess components ("pointX"/"pointY"); null removes one.
 */
internal fun MathWidget.withConstrainedPointGuess(
    pointIndex: Int,
    guess: MathPoint,
    guessInputs: Map<String, MathScalarInput?>,
): MathWidget {
    val point = geoObjects.getOrNull(pointIndex) as? GeoObject.Point ?: return this
    val line = point.constraintLineOrNull() ?: return this
    val projected = projectPointToLine(guess, line)
    val base = point.metadata ?: MathObjectMetadata(java.util.UUID.randomUUID().toString())
    // The point's own field inputs no longer describe it: its coordinates are the projection.
    val metadata = base.copy(scalarInputs = base.scalarInputs - "x" - "y", exactRecipes = listOf(recipe(MathExactKind.PROJECT,
        listOf(guess.x, guess.y, line.start.x, line.start.y, line.end.x, line.end.y), listOf("x", "y"))))
    val objects = geoObjects.toMutableList().also { it[pointIndex] = point.copy(x = projected.x, y = projected.y, metadata = metadata) }
    val spec = dependency?.takeIf { it.operation == MathEditorOperation.POINT }?.let { current ->
        var inputs = current.scalarInputs
        guessInputs.forEach { (key, input) -> inputs = if (input == null) inputs - key else inputs + (key to input) }
        current.copy(pointX = guess.x, pointY = guess.y, scalarInputs = inputs)
    } ?: dependency
    return copy(geoObjects = objects, dependency = spec)
}

/** Picks the candidate whose approximations match the Doubles the host already computed. */
internal fun matchingCandidate(candidates: List<List<MathCalculation>>, expected: List<Double>): List<MathCalculation>? =
    candidates.firstOrNull { candidate ->
        candidate.size == expected.size && candidate.zip(expected).all { (calculation, value) ->
            val approximation = calculation.approximation?.toDoubleOrNull() ?: return@all false
            abs(approximation - value) <= 1e-7 * max(1.0, abs(value))
        }
    }

/**
 * One enrichment pass over [widgets]: copies typed exact values onto object fields, computes
 * recipe outputs and measurements through [solver], and returns widgets whose geometry is unchanged
 * but whose objects carry the newly known exact values. Unanswered items are left for a later pass.
 */
fun exactGeometryPass(widgets: List<MathWidget>, solver: MathExactSolver): List<MathWidget> {
    val byId = widgets.associateBy { it.id }
    return widgets.map { widget ->
        val related = listOf(widget) + (widget.dependency?.let { it.sourceWidgetIds + it.selectedWidgetIds + listOfNotNull(it.selectedWidgetId) }
            .orEmpty().mapNotNull(byId::get))
        val relatedIndex = MathExactIndex(related)
        val ownIndex = MathExactIndex(listOf(widget))
        val objects = widget.geoObjects.map { shape ->
            if (shape.isPlotted()) return@map shape
            val updates = linkedMapOf<String, MathDerivedValue>()
            val recipes = shape.metadata?.exactRecipes.orEmpty()
            val computedKeys = recipes.flatMap { it.outputKeys }.toSet()
            // Fields no recipe computes keep the exact value they were given or copied from: typed
            // values of this widget, or an unchanged source field (e.g. the radius of a rotated circle).
            for (key in shape.exactCoordinateKeys()) {
                if (key in computedKeys || shape.hasExactValue(key)) continue
                val value = shape.exactFieldValue(key) ?: continue
                (ownIndex.calculation(value) ?: relatedIndex.calculation(value) ?: ownIndex.approximateCalculation(value)
                    ?: relatedIndex.approximateCalculation(value))?.let { updates[key] = MathDerivedValue.of(value, it) }
            }
            // Construction outputs.
            for (recipe in recipes) {
                val kind = runCatching { MathExactKind.valueOf(recipe.kind) }.getOrNull() ?: continue
                if (recipe.operands.size != kind.operands || recipe.outputKeys.size != kind.arity) continue
                val expected = recipe.outputKeys.map { shape.exactFieldValue(it) ?: Double.NaN }
                // Only exact values are final: an approximate answer (an operand was not exact yet,
                // e.g. earlier in a chain) is replaced once the operands are exact.
                if (recipe.outputKeys.all { key -> updates[key]?.isExact() == true || shape.hasExactValue(key) }) continue
                val item = MathExactItem(kind, recipe.operands.map(relatedIndex::operand))
                if (!item.hasExactOperand) continue
                val outcome = solver.solve(item) ?: continue
                if (outcome.status != MathSolveStatus.READY) continue
                val chosen = matchingCandidate(outcome.candidates, expected) ?: continue
                recipe.outputKeys.zip(chosen).forEachIndexed { index, (key, calculation) ->
                    updates[key] = MathDerivedValue.of(expected[index], calculation)
                }
            }
            val withFields = shape.withDerived(updates)
            withFields.withDerived(measurementUpdates(withFields, solver))
        }
        if (objects == widget.geoObjects) widget else widget.copy(geoObjects = objects)
    }
}

private fun measurementUpdates(shape: GeoObject, solver: MathExactSolver): Map<String, MathDerivedValue> {
    fun operand(key: String): MathExactOperand {
        val exact = shape.exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.value
        return exact?.let(MathExactOperand::Exact) ?: MathExactOperand.Approximate(shape.exactFieldValue(key)!!)
    }
    val (kind, inputs, outputs) = when (shape) {
        is GeoObject.LineSegment -> return listOf("length" to MathExactKind.LENGTH, "angle" to MathExactKind.ANGLE)
            .fold(emptyMap()) { acc, (key, kind) -> acc + measure(shape, kind, listOf("startX", "startY", "endX", "endY"), listOf(key), solver, ::operand) }
        is GeoObject.Circle -> Triple(MathExactKind.CIRCLE_MEASURES, listOf("radius"), listOf("diameter", "circumference", "area"))
        else -> return emptyMap()
    }
    return measure(shape, kind, inputs, outputs, solver, ::operand)
}

private fun measure(shape: GeoObject, kind: MathExactKind, inputs: List<String>, outputs: List<String>, solver: MathExactSolver,
    operand: (String) -> MathExactOperand): Map<String, MathDerivedValue> {
    if (outputs.all { shape.hasExactValue(it) }) return emptyMap()
    val item = MathExactItem(kind, inputs.map(operand))
    if (!item.hasExactOperand) return emptyMap()
    val outcome = solver.solve(item) ?: return emptyMap()
    if (outcome.status != MathSolveStatus.READY) return emptyMap()
    val expected = outputs.map { shape.exactFieldValue(it) ?: return emptyMap() }
    val chosen = matchingCandidate(outcome.candidates, expected) ?: return emptyMap()
    return outputs.zip(chosen).mapIndexed { index, (key, calculation) -> key to MathDerivedValue.of(expected[index], calculation) }.toMap()
}

/** Attaches [recipe] to every object of [this] widget. */
internal fun MathWidget.withExactRecipes(recipes: (GeoObject) -> List<MathExactRecipe>): MathWidget = copy(geoObjects = geoObjects.map { shape ->
    val list = recipes(shape)
    if (list.isEmpty() || shape.isPlotted()) return@map shape
    val base = shape.metadata ?: MathObjectMetadata(java.util.UUID.randomUUID().toString())
    val metadata = base.copy(exactRecipes = list)
    when (shape) {
        is GeoObject.Point -> shape.copy(metadata = metadata)
        is GeoObject.LineSegment -> shape.copy(metadata = metadata)
        is GeoObject.Circle -> shape.copy(metadata = metadata)
        is GeoObject.FunctionGraph, is GeoObject.Curve -> shape
    }
})

internal fun recipe(kind: MathExactKind, operands: List<Double>, outputKeys: List<String>) =
    MathExactRecipe(kind.name, operands, outputKeys)

/** The object without caches or storage identity: what must be equal for a value to still apply. */
private fun GeoObject.withoutDerived(): GeoObject {
    val stripped = (metadata ?: MathObjectMetadata("")).copy(id = "", sourceId = "", widgetId = 0, derivedValues = emptyMap())
    return when (this) {
        is GeoObject.Point -> copy(metadata = stripped)
        is GeoObject.LineSegment -> copy(metadata = stripped)
        is GeoObject.Circle -> copy(metadata = stripped)
        is GeoObject.FunctionGraph -> copy(metadata = stripped)
        is GeoObject.Curve -> copy(metadata = stripped)
    }
}

/**
 * Copies newly known exact values from [enriched] into [current], but only into objects whose
 * geometry and inputs are still identical: an edit made while values were computed is never given
 * an older answer. Returns the replaced widgets by index, or an empty map when nothing changed.
 */
fun mergeExactValues(current: List<MathWidget>, enriched: List<MathWidget>): Map<Int, MathWidget> {
    val byId = enriched.associateBy { it.id }
    val changes = linkedMapOf<Int, MathWidget>()
    current.forEachIndexed { index, widget ->
        val source = byId[widget.id] ?: return@forEachIndexed
        if (source.geoObjects.size != widget.geoObjects.size) return@forEachIndexed
        val objects = widget.geoObjects.zip(source.geoObjects).map { (now, computed) ->
            if (now.withoutDerived() != computed.withoutDerived()) now
            else {
                val known = now.metadata?.derivedValues.orEmpty()
                val added = computed.metadata?.derivedValues.orEmpty()
                // An object stored without metadata adopts the enriched copy, whose geometry is identical.
                if (added == known) now else if (now.metadata == null) computed else now.withDerived(added)
            }
        }
        if (objects != widget.geoObjects) changes[index] = widget.copy(geoObjects = objects)
    }
    return changes
}
