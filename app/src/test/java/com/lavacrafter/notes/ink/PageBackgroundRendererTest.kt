package com.lavacrafter.notes.ink

import android.graphics.RectF
import android.graphics.Bitmap
import android.util.Size
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.PdfBaseKey
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRasterizer
import com.lavacrafter.notes.ink.pdf.PdfRasterRequest
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketPolicy
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfStableScaleBucket
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageBackgroundRendererTest {
    @Test
    fun sharedRasterTargetSelectsActualPdfHighDemandDespiteStableOneX() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.cacheDir, "pdf-shared-raster-target").apply { deleteRecursively(); mkdirs() }
        val store = NoteContentFileStore(context, root)
        val source = File(store.noteDir(7L), "pdf/source.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val coordinator = PdfRenderCoordinator(
            rasterizer = object : PdfRasterizer {
                override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                    return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
                }
            },
            baseCacheBytes = 8L * 1024L * 1024L,
            highCacheBytes = 8L * 1024L * 1024L,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        val renderer = PageBackgroundRenderer(context) { _, _ -> coordinator }
        val identity = PdfPageIdentity(7L, "pdf/source.pdf", 0)
        val layout = com.lavacrafter.notes.model.PageLayout.build(
            pageContents = listOf(PageContentData(
                pageIndex = 0,
                type = PageContentType.PDF,
                sourcePath = "pdf/source.pdf",
                sourcePageWidth = 612f,
                sourcePageHeight = 792f,
            )),
            defaultPageWidthPx = 612f,
            defaultPageHeightPx = 792f,
            pageGapPx = 0f,
        )
        val state = InkHistoryRenderState(
            drawingData = null,
            hiddenStrokeIds = emptySet(),
            canvasConfig = com.lavacrafter.notes.model.CanvasConfig(),
            canvasDimensions = Size(100, 100),
            pageLayout = layout,
            pageGapPx = 0f,
            viewportTransform = com.lavacrafter.notes.model.CanvasViewportTransform(10f, 0f, 0f),
            renderScaleBucket = 1f,
            viewportRect = RectF(0f, 0f, 10f, 10f),
            stableRenderScale = 1f,
            rasterTargetScale = 10f,
            contentRevision = 1L,
            noteId = 7L,
            activeBranchId = "main",
            noteContentFileStore = store,
            pageBackgroundRenderer = renderer,
        )
        try {
            renderer.scheduleViewport(state)
            val highKeys = coordinator.visibleHighKeys(identity)
            assertTrue("actual PDF visible HIGH demand must be present", highKeys.isNotEmpty())
            assertTrue("every visible PDF HIGH key must use shared 10x target: $highKeys",
                highKeys.all { it.scaleBucketId.rasterScale == 10f })
            assertEquals(1, coordinator.snapshot().visibleHighRequiredCount)

            renderer.scheduleViewport(state.copy(rasterTargetScale = 1f))
            val returnedKeys = coordinator.visibleHighKeys(identity)
            assertTrue("target returning to 1x must replace 10x demand: $returnedKeys",
                returnedKeys.isNotEmpty() && returnedKeys.all { it.scaleBucketId.rasterScale == 1f })
        } finally {
            renderer.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun subTileViewportSamplesDoNotChangePdfRasterWork() {
        val source = File("/notes/7/pdf/document.pdf")
        val revision = PdfSourceRevision(source.absolutePath, 1_024L, 200L)
        val request = PdfRasterRequest.base(
            PdfBaseKey(PdfPageIdentity(7L, "pdf/document.pdf", 3), revision),
            source,
            1_000f,
            1_400f,
        )
        val signature = PageBackgroundRenderer.PdfDemandSignature(
            viewportId = 8L,
            viewportGeneration = 12L,
            motionState = PdfViewportMotionState.SETTLED,
            selectedBucket = PdfScaleBucketId(2_000),
            visibleBase = listOf(request),
            visibleHigh = emptyList(),
            guardHigh = emptyList(),
            nearPageBase = emptyList(),
        )

        assertTrue(signature.sameRasterWorkAs(signature.copy(viewportGeneration = 13L)))
        assertFalse(signature.sameRasterWorkAs(signature.copy(viewportId = 9L)))
        assertFalse(signature.sameRasterWorkAs(signature.copy(selectedBucket = PdfScaleBucketId(1_600))))
        assertFalse(signature.sameRasterWorkAs(signature.copy(visibleBase = emptyList())))
    }

    @Test
    fun pressureOverridePersistsAcrossOrdinarySchedulesAtSameNormalBucket() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val stableBucket = PdfStableScaleBucket()
        assertEquals(normalBucket, stableBucket.selectForScheduling(requiredScale, holdStableBucket = false))

        val pressureBucket: PdfScaleBucketId? = lowerBucket

        assertEquals(
            lowerBucket,
            stableBucket.selectForScheduling(
                requiredPhysicalScale = requiredScale,
                holdStableBucket = false,
                pressureBucket = pressureBucket,
            ),
        )
        // Convergence does not change the fallback; later ordinary schedules retain it.
        assertEquals(
            lowerBucket,
            pdfPressureOverrideForNormalBucket(pressureBucket, normalBucket, normalBucket),
        )
    }

    @Test
    fun pressureOverrideClearsWhenNormalBucketChanges() {
        val requiredScale = 2.1f
        val normalBucket = PdfScaleBucketPolicy.select(requiredScale)
        val lowerBucket = lowerBucket(normalBucket)
        val newNormalBucket = PdfScaleBucketPolicy.DEFAULT_BUCKETS.first { it > normalBucket }

        assertNull(pdfPressureOverrideForNormalBucket(lowerBucket, normalBucket, newNormalBucket))
        assertEquals(newNormalBucket, PdfStableScaleBucket().selectForScheduling(
            requiredPhysicalScale = newNormalBucket.rasterScale,
            holdStableBucket = false,
        ))
    }

    @Test
    fun secondPressureAtSameOriginLowersFallbackWithoutChangingOrigin() {
        val origin = PdfScaleBucketId(4_760)
        val firstFallback = PdfScaleBucketId(3_810)
        val secondFallback = PdfScaleBucketId(3_050)

        assertEquals(
            origin,
            pdfPressureOriginBucketForReplan(firstFallback, origin, secondFallback),
        )
        assertEquals(
            secondFallback,
            pdfPressureOverrideForNormalBucket(secondFallback, origin, origin),
        )
    }

    @Test
    fun zoomUnsettledDoesNotPrematurelyClearPressureOrigin() {
        val stableBucket = PdfStableScaleBucket()
        val origin = PdfScaleBucketId(4_760)
        val fallback = PdfScaleBucketId(3_810)
        assertEquals(origin, stableBucket.selectForScheduling(origin.rasterScale, holdStableBucket = false))

        val normalBucket = stableBucket.selectForScheduling(
            requiredPhysicalScale = PdfScaleBucketId(6_750).rasterScale,
            holdStableBucket = true,
        )
        assertEquals(origin, normalBucket)
        assertEquals(fallback, pdfPressureOverrideForNormalBucket(fallback, origin, normalBucket))
    }

    @Test
    fun bucketChangePromotesPreviousTargetToPresentationFallback() {
        val previousTarget = PdfScaleBucketId(3_810)
        val newTarget = PdfScaleBucketId(4_760)

        assertEquals(
            previousTarget,
            pdfPresentationFallbackForTargetTransition(previousTarget, newTarget, null),
        )
    }

    @Test
    fun sameBucketDoesNotCreateOrReplacePresentationFallback() {
        val target = PdfScaleBucketId(4_760)
        val existingFallback = PdfScaleBucketId(3_810)

        assertEquals(
            existingFallback,
            pdfPresentationFallbackForTargetTransition(target, target, existingFallback),
        )
    }

    @Test
    fun secondBucketChangeReplacesOlderPresentationFallback() {
        val previousTarget = PdfScaleBucketId(4_760)
        val newTarget = PdfScaleBucketId(5_950)
        val olderFallback = PdfScaleBucketId(3_810)

        assertEquals(
            previousTarget,
            pdfPresentationFallbackForTargetTransition(previousTarget, newTarget, olderFallback),
        )
    }

    @Test
    fun presentationDrawOrderPlacesFallbackBeforeTarget() {
        val fallback = PdfScaleBucketId(3_810)
        val target = PdfScaleBucketId(4_760)

        assertEquals(listOf(target), pdfPresentationDrawBuckets(target, null))
        assertEquals(listOf(fallback, target), pdfPresentationDrawBuckets(target, fallback))
        assertEquals(listOf(target), pdfPresentationDrawBuckets(target, target))
    }

    @Test
    fun pressureReplanPromotesFailedTargetToPresentationFallback() {
        val failedTarget = PdfScaleBucketId(4_760)
        val pressureTarget = PdfScaleBucketId(3_810)

        assertEquals(
            failedTarget,
            pdfPresentationFallbackForTargetTransition(failedTarget, pressureTarget, null),
        )
    }

    private fun lowerBucket(bucket: PdfScaleBucketId): PdfScaleBucketId {
        return PdfScaleBucketPolicy.DEFAULT_BUCKETS
            .last { it < bucket }
    }
}
