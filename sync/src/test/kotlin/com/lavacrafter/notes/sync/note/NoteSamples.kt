// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

/** SYNC_RANDOM_SEEDS=<n> runs n times as many seeds, for a longer search. */
internal fun forSeeds(count: Int, body: (Int) -> Unit) {
    for (seed in 1..count * (System.getenv("SYNC_RANDOM_SEEDS")?.toIntOrNull() ?: 1)) {
        try {
            body(seed)
        } catch (e: Throwable) {
            throw AssertionError("seed $seed: ${e.message}", e)
        }
    }
}

/** What an element of a test page is: [mark] stays with it for life, and an edit changes [version]. */
internal data class Drawn(val mark: Int, val version: Int = 0)

/** A stroke of [points], one per 8 ms as in every recognized shape: like the real ones, its times do not tell it from others. */
internal fun strokeOf(id: Long, vararg points: Pair<Float, Float>): PageElement {
    fun column(value: (Int) -> Float) = FloatArray(points.size, value)
    val columns = StrokeColumns(
        column { points[it].first }, column { points[it].second }, column { 1f }, LongArray(points.size) { it * 8L }, column { StrokeColumns.NONE }, column { StrokeColumns.NONE },
    )
    return PageElement(id, NoteObjectCodec.encode(StrokePayload(StrokeStyle(width = 1f), columns)))
}

/** A line whose slope is its mark; an edit moves it. */
internal fun stroke(id: Long, drawn: Drawn) = drawn.version.toFloat().let { x -> strokeOf(id, x to 0f, x + 10 to drawn.mark.toFloat()) }

internal fun stroke(id: Long, mark: Int, version: Int = 0) = stroke(id, Drawn(mark, version))

internal fun PageElement.strokeDrawn(): Drawn =
    NoteObjectCodec.decodeStroke(payload).columns.let { Drawn(it.y.last().toInt(), it.x.first().toInt()) }

internal fun image(id: Long, drawn: Drawn) =
    PageElement(id, NoteObjectCodec.encode(ImagePayload("images/${drawn.mark}", x = drawn.version.toFloat())))

internal fun PageElement.imageDrawn(): Drawn =
    NoteObjectCodec.decodeImage(payload).let { Drawn(it.sourcePath.removePrefix("images/").toInt(), it.x.toInt()) }

/**
 * A math widget for tests. [sources] are the IDs of the widgets it was made from and [group] its construction;
 * [sourceMarks] and [groupMark] say which ones are meant, whatever IDs they have.
 */
internal data class Widget(
    val drawn: Drawn, val sources: List<Long> = emptyList(), val sourceMarks: List<Int> = emptyList(), val group: Long? = null, val groupMark: Int? = null,
    val operation: Int = 0,
) {
    fun element(id: Long) = PageElement(
        id, listOf(drawn.mark, drawn.version, sources.joinToString(","), sourceMarks.joinToString(","), group ?: "", groupMark ?: "", operation).joinToString("|").toByteArray(),
    )
}

internal fun PageElement.widget(): Widget {
    val fields = String(payload).split('|')
    if (fields.size != 7) throw NoteObjectFormatException("not a test widget")
    fun numbers(field: String) = field.split(',').filter(String::isNotEmpty)
    return Widget(
        Drawn(fields[0].toInt(), fields[1].toInt()), numbers(fields[2]).map(String::toLong), numbers(fields[3]).map(String::toInt),
        fields[4].toLongOrNull(), fields[5].toIntOrNull(), fields[6].toInt(),
    )
}

internal object TestMath : MathPayloads {
    override fun groupOf(payload: ByteArray): Long? = PageElement(0, payload).widget().group

    override fun operationOf(payload: ByteArray): String? = PageElement(0, payload).widget().let { if (it.group == null) null else "${it.operation}" }

    override fun widgetsIn(payload: ByteArray): Set<Long> = PageElement(0, payload).widget().sources.toSet()

    override fun withIds(payload: ByteArray, widgets: Map<Long, Long>, groups: Map<Long, Long>): ByteArray {
        val widget = PageElement(0, payload).widget()
        return widget.copy(sources = widget.sources.map { widgets[it] ?: it }, group = widget.group?.let { groups[it] ?: it }).element(0).payload
    }
}

/** Counts up from the greatest ID it was told about. */
internal class TestIds(private var strokes: Long = 0, private var images: Long = 0, private var widgets: Long = 0, private var groups: Long = 0) : NewIds {
    override fun stroke() = ++strokes
    override fun image() = ++images
    override fun math() = ++widgets
    override fun mathGroup() = ++groups
    fun copy() = TestIds(strokes, images, widgets, groups)

    /** What the app does when it opens a note after a restart: an ID whose stroke is erased is given again. */
    fun restartStrokes(pages: List<PageObject>) {
        strokes = pages.flatMap(PageObject::strokes).maxOfOrNull(PageElement::id) ?: 0
    }

    /** The same for constructions, while the numbers of widgets go on, as when the last widget is still there. */
    fun restartGroups(page: PageObject) {
        groups = page.math.mapNotNull { TestMath.groupOf(it.payload) }.maxOrNull() ?: 0
    }

    fun raiseAbove(page: PageObject) {
        strokes = maxOf(strokes, page.strokes.maxOfOrNull(PageElement::id) ?: 0)
        images = maxOf(images, page.images.maxOfOrNull(PageElement::id) ?: 0)
        widgets = maxOf(widgets, page.math.maxOfOrNull(PageElement::id) ?: 0)
        groups = maxOf(groups, page.math.mapNotNull { TestMath.groupOf(it.payload) }.maxOrNull() ?: 0)
    }
}

/** Every ID is as [use] says. */
internal class TestUse(private val use: (kind: String, id: Long) -> IdUse = { _, _ -> IdUse.FREE }) : BranchIds {
    override fun stroke(id: Long) = use("stroke", id)
    override fun image(id: Long) = use("image", id)
    override fun math(id: Long) = use("math", id)
    override fun mathGroup(id: Long) = use("group", id)
}
