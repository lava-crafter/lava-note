// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.data.sync

import android.graphics.RectF
import com.lavacrafter.notes.data.MathWidgetData
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageStoreReadPage
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.MathScalarInput
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetDependencySpec
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.sync.note.NoteObjectFormatException
import com.lavacrafter.notes.sync.note.PageElement
import com.lavacrafter.notes.sync.note.PageObject
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageMathPayloadsTest {
    private val point = GeoObject.Point(x = 1.0, y = 2.0, constraintLineWidgetId = 11)
    private val line = GeoObject.LineSegment(0.0, 0.0, 3.0, 4.0)
    private val dependency = MathWidgetDependencySpec(
        groupId = 3, operation = MathEditorOperation.entries.first(), centerX = 1.0, centerY = 2.0, pointConstraintWidgetId = 12,
        selectedWidgetId = 13, selectedWidgetIds = listOf(14, 15), sourceWidgetIds = listOf(16, 11, 17),
        scalarInputs = mapOf("b" to MathScalarInput("2", 2.0), "a" to MathScalarInput("1", 1.0)),
    )

    private fun page(vararg widgets: MathWidget): PageObject =
        PageStoreReadPage(1, "main", PageContentData(pageId = 4, pageIndex = 0, createdAt = 5), emptyList(), widgets.toList(), emptyList()).toPageObject()

    private fun widget(dependency: MathWidgetDependencySpec?, vararg shapes: GeoObject) = MathWidget(
        id = 6, geoObjects = shapes.toList(), bounds = RectF(1f, 2f, 30f, 40f), storageRole = MathWidgetStorageRole.NOTE_PAGE,
        notePageId = 4, pageIndex = 1, dependency = dependency, pagePlacement = MathPagePlacement(0f, 0f, RectF(1f, 2f, 30f, 40f)),
    )

    private fun payload(widget: MathWidget) = page(widget).math.single().payload

    @Test
    fun everyIdIsFoundAndReplaced() {
        val payload = payload(widget(dependency, line, point))
        assertEquals(3L, PageMathPayloads.groupOf(payload))
        assertEquals(dependency.operation.name, PageMathPayloads.operationOf(payload))
        assertEquals((11L..17L).toSet(), PageMathPayloads.widgetsIn(payload))

        // Two IDs that change places, too.
        val widgets = mapOf(11L to 12L, 12L to 11L) + (13L..17L).associateWith { it + 100 }
        val expected = widget(
            dependency.copy(groupId = 30, pointConstraintWidgetId = 11, selectedWidgetId = 113, selectedWidgetIds = listOf(114, 115), sourceWidgetIds = listOf(116, 12, 117)),
            line, point.copy(constraintLineWidgetId = 12),
        )
        val renamed = PageMathPayloads.withIds(payload, widgets, mapOf(3L to 30L))
        assertArrayEquals(payload(expected), renamed)
        assertArrayEquals(payload, PageMathPayloads.withIds(renamed, widgets.entries.associate { it.value to it.key }, mapOf(30L to 3L)))
        // It can be stored: this refuses what is not in the canonical encoding.
        PageObject(meta = page().meta, math = listOf(PageElement(6, renamed))).toPageContent(pageId = 4, pageIndex = 0)
    }

    @Test
    fun withoutAChangeThePayloadStaysAsItIs() {
        val payload = payload(widget(dependency, line, point))
        assertSame(payload, PageMathPayloads.withIds(payload, emptyMap(), emptyMap()))
        assertSame(payload, PageMathPayloads.withIds(payload, mapOf(99L to 100L), mapOf(99L to 100L)))
        val alone = payload(widget(null, line))
        assertNull(PageMathPayloads.groupOf(alone))
        assertNull(PageMathPayloads.operationOf(alone))
        assertEquals(emptySet<Long>(), PageMathPayloads.widgetsIn(alone))
        assertThrows(NoteObjectFormatException::class.java) { PageMathPayloads.groupOf(byteArrayOf(1)) }
    }

    /** A new field that names a widget must be handled there, or it will name another one after a merge. */
    @Test
    fun noOtherFieldNamesAWidget() {
        val seen = HashSet<String>()
        val fields = sortedSetOf<String>()
        fun visit(descriptor: SerialDescriptor) {
            if (!seen.add(descriptor.serialName + descriptor.elementDescriptors.joinToString { it.serialName })) return
            for (name in descriptor.elementNames) if (Regex("(widget|group)Ids?$", RegexOption.IGNORE_CASE).containsMatchIn(name)) fields += "${descriptor.serialName.substringAfterLast('.').removeSuffix("?")}.$name"
            descriptor.elementDescriptors.forEach(::visit)
        }
        visit(MathWidgetData.serializer().descriptor)
        assertEquals(
            listOf(
                // Not in the payload: the older copies are cleared.
                "LegacyMathWidgetDependencySpec.groupId", "LegacyMathWidgetDependencySpec.pointConstraintWidgetId", "LegacyMathWidgetDependencySpec.selectedWidgetId",
                "LegacyMathWidgetDependencySpec.selectedWidgetIds", "LegacyMathWidgetDependencySpec.sourceWidgetIds",
                // Cleared as well.
                "MathObjectMetadata.widgetId",
                // In the workspace.
                "MathWidgetData.embedSourceWidgetIds",
                "MathWidgetDependencySpec.groupId", "MathWidgetDependencySpec.pointConstraintWidgetId", "MathWidgetDependencySpec.selectedWidgetId",
                "MathWidgetDependencySpec.selectedWidgetIds", "MathWidgetDependencySpec.sourceWidgetIds",
                // Of both the older and the exact points.
                "Point.constraintLineWidgetId",
            ),
            fields.toList(),
        )
    }
}
