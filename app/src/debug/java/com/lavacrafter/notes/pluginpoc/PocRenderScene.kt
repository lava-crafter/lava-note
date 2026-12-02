// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.NotePdfPagePainter
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import java.io.File

internal object PocRenderScene {
    fun plot(state: PocHostState, bounds: RectF, viewport: RectF, id: Long = 1): MathWidget = MathWidget(
        id = id, bounds = bounds, contentViewport = viewport, storageRole = MathWidgetStorageRole.EMBED,
        notePageId = 1, showMeasurements = false, gridSpacingPx = 1f, gridSubdivisions = 1,
        backgroundColor = Color.rgb(249, 251, 255),
        geoObjects = listOf(GeoObject.Point(state.document.pointX, state.document.pointY, color = Color.rgb(217, 75, 54))),
    )

    fun content(state: PocHostState): MathComputedContent = MathComputedContent(state.curve?.geometry, state.stale,
        calculation = state.document.calculation, calculationStale = state.exactStale)

    fun requireExportable(state: PocHostState) {
        val exact = requireNotNull(state.document.calculation) { "缺少精确计算结果，请先计算" }
        check(!state.exactStale && !state.exactComputing && exact.revision == state.revision &&
            exact.inputHash == com.lavacrafter.notes.data.math.MathCalculation.hash(state.document.expression) &&
            exact.engine == state.engine) { "精确计算结果已过期，请等待重新计算" }
        val curve = requireNotNull(state.curve) { "缺少计算结果，请先计算" }
        check(state.ready && !state.stale && !state.computing && curve.key.revision == state.revision &&
            curve.key.inputHash == com.lavacrafter.plugin.math.CurveBatch.hashExpression(state.document.expression) &&
            curve.key.engine == state.engine) { "计算结果已过期，请重连并等待计算完成" }
    }

    data class Export(val pdf: File, val preview: File, val elapsedNanos: Long)

    suspend fun export(context: Context, state: PocHostState, directory: File): Export {
        requireExportable(state)
        val started = System.nanoTime()
        directory.mkdirs()
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        val store = NoteContentFileStore(isolated)
        val pages = listOf(PageContentData(pageId = 1, pageIndex = 0, pageSize = PageSizeData(512f, 512f)))
        val layout = PageLayout.build(pages, 512f, 512f, 0f)
        val viewport = RectF(-5f, -3f, 5f, 3f)
        val first = plot(state, RectF(20f, 30f, 492f, 250f), viewport)
        val second = plot(state, RectF(50f, 295f, 462f, 475f), viewport, 2).copy(rotationDegrees = 12f)
        val widgets = listOf(first, second)
        val frames = widgets.associate { it.id to content(state) }
        val pdf = File(directory, "computed-math.pdf")
        NotePdfExporter(isolated, frames).exportToUri(Uri.fromFile(pdf), 1, DrawingData(), widgets,
            layout, CanvasConfig(), pages, emptyList(), store, NotePdfExportOptions(listOf(0), dpi = 96))
        val preview = NotePreviewGenerator(isolated, store,
            pagePainter = NotePdfPagePainter(isolated, retainInkCacheBetweenPages = false, computedMathContent = frames),
            renderConfigProvider = { MathRenderConfig.Default })
            .generate(1, NotePreviewContent(emptyList(), pages, widgets))
        check(preview is NotePreviewGenerationResult.Generated) { "预览生成失败：$preview" }
        return Export(pdf, File(preview.path), System.nanoTime() - started)
    }
}
