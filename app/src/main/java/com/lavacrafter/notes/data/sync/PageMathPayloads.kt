// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.sync

import com.lavacrafter.notes.data.MathWidgetData
import com.lavacrafter.notes.data.PreciseMathGeoObjectData
import com.lavacrafter.notes.sync.note.MathPayloads
import com.lavacrafter.notes.sync.note.NoteObjectFormatException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

/**
 * The IDs in the math payload of a page object. The source widgets of an embed are left out: they are
 * in the workspace, not on the page.
 */
internal object PageMathPayloads : MathPayloads {
    override fun groupOf(payload: ByteArray): Long? = read(payload).preciseDependency?.groupId

    override fun operationOf(payload: ByteArray): String? = read(payload).preciseDependency?.operation?.name

    override fun widgetsIn(payload: ByteArray): Set<Long> {
        val ids = LinkedHashSet<Long>()
        read(payload).mapWidgets { id -> id.also(ids::add) }
        return ids
    }

    override fun withIds(payload: ByteArray, widgets: Map<Long, Long>, groups: Map<Long, Long>): ByteArray {
        if (widgets.isEmpty() && groups.isEmpty()) return payload
        val data = read(payload)
        val renamed = data.mapWidgets { widgets[it] ?: it }.let { changed ->
            changed.copy(preciseDependency = changed.preciseDependency?.let { it.copy(groupId = groups[it.groupId] ?: it.groupId) })
        }
        return if (renamed == data) payload else ProtoBuf.encodeToByteArray(MathWidgetData.serializer(), renamed)
    }

    private fun MathWidgetData.mapWidgets(id: (Long) -> Long) = copy(
        preciseGeoObjects = preciseGeoObjects.map { shape ->
            if (shape is PreciseMathGeoObjectData.Point) shape.copy(constraintLineWidgetId = shape.constraintLineWidgetId?.let(id)) else shape
        },
        preciseDependency = preciseDependency?.let {
            it.copy(
                pointConstraintWidgetId = it.pointConstraintWidgetId?.let(id),
                selectedWidgetId = it.selectedWidgetId?.let(id),
                selectedWidgetIds = it.selectedWidgetIds.map(id),
                sourceWidgetIds = it.sourceWidgetIds.map(id),
            )
        },
    )

    private fun read(payload: ByteArray): MathWidgetData = try {
        ProtoBuf.decodeFromByteArray(MathWidgetData.serializer(), payload)
    } catch (e: IllegalArgumentException) {
        // SerializationException is one too.
        throw NoteObjectFormatException("malformed math: ${e.message}", e)
    } catch (e: IndexOutOfBoundsException) {
        throw NoteObjectFormatException("math is cut short", e)
    }
}
