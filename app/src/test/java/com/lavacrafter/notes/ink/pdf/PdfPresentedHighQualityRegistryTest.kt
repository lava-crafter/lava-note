package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPresentedHighQualityRegistryTest {
    private val identity = PdfPageIdentity(7L, "page.pdf", 3)
    private val leaseKey = PdfDisplayLeaseKey(11L, identity)
    private val revision = PdfSourceRevision("/tmp/page.pdf", 10L, 20L)

    @Test
    fun partialPresentedHighKeysRemainAvailableAcrossAdjacentScaleBuckets() {
        val registry = PdfPresentedHighQualityRegistry()
        val oldScaleKey = highKey(left = 0f, scale = 1f)
        val visible = PdfPageTileRect(0f, 0f, 200f, 100f)

        registry.recordPresented(leaseKey, revision, visible, setOf(oldScaleKey))

        val retained = registry.retainedKeys(leaseKey, revision, visible)
        val coverage = PdfPageTileCoverageResolver.resolveAnyScale(visible, retained)

        assertEquals(setOf(oldScaleKey), retained)
        assertTrue(coverage.coveredRegions.isNotEmpty())
        assertTrue(coverage.uncoveredRegions.isNotEmpty())
    }

    @Test
    fun presentedNearHighKeyRemainsAvailableForMovingOverlap() {
        val registry = PdfPresentedHighQualityRegistry()
        val nearKey = highKey(left = 0f).copy(quality = PdfRenderQuality.NEAR_HIGH)
        val visible = PdfPageTileRect(0f, 0f, 100f, 100f)

        registry.recordPresented(leaseKey, revision, visible, setOf(nearKey))

        assertEquals(setOf(nearKey), registry.retainedKeys(leaseKey, revision, visible))
    }

    @Test
    fun keysOutsideCurrentVisibleRegionArePruned() {
        val registry = PdfPresentedHighQualityRegistry()
        val left = highKey(left = 0f)
        val right = highKey(left = 100f)
        registry.recordPresented(
            leaseKey,
            revision,
            PdfPageTileRect(0f, 0f, 200f, 100f),
            setOf(left, right),
        )

        assertEquals(
            setOf(left),
            registry.retainedKeys(leaseKey, revision, PdfPageTileRect(0f, 0f, 100f, 100f)),
        )
        assertTrue(
            registry.retainedKeys(leaseKey, revision, PdfPageTileRect(200f, 0f, 300f, 100f)).isEmpty(),
        )
    }

    @Test
    fun sourceRevisionChangeClearsPresentedKeys() {
        val registry = PdfPresentedHighQualityRegistry()
        val key = highKey(left = 0f)
        val visible = PdfPageTileRect(0f, 0f, 100f, 100f)
        registry.recordPresented(leaseKey, revision, visible, setOf(key))

        val changedRevision = revision.copy(lastModified = 21L)

        assertTrue(registry.retainedKeys(leaseKey, changedRevision, visible).isEmpty())
        assertTrue(registry.retainedKeys(leaseKey, revision, visible).isEmpty())
    }

    @Test
    fun generationHandoffConvergesToCurrentAndRetainedPresentedKeys() {
        val oldRequest = highKey(left = 0f)
        val retained = highKey(left = 100f).copy(quality = PdfRenderQuality.NEAR_HIGH)
        val current = highKey(left = 200f)
        val generationN = protectedViewport(
            generation = 10L,
            frameId = 40L,
            current = setOf(oldRequest),
            retained = setOf(retained),
        )

        val handoff = PdfHighQualityProtectionPolicy.handoff(generationN, noteId = 7L, generation = 11L)
        val converged = PdfHighQualityProtectionPolicy.protect(
            previous = handoff,
            noteId = 7L,
            generation = 11L,
            frameId = 41L,
            requestKeys = setOf(current),
            retainedPresentedKeys = setOf(retained),
        )

        assertTrue(handoff.currentRequestKeys.isEmpty())
        assertEquals(setOf(oldRequest, retained), handoff.retainedPresentedKeys)
        assertEquals(setOf(oldRequest, retained), handoff.keys)
        assertEquals(setOf(current), converged.currentRequestKeys)
        assertEquals(setOf(oldRequest, retained), converged.retainedPresentedKeys)
        assertEquals(setOf(oldRequest, current, retained), converged.keys)

        val nextFrame = PdfHighQualityProtectionPolicy.protect(
            previous = converged,
            noteId = 7L,
            generation = 11L,
            frameId = 42L,
            requestKeys = setOf(current),
            retainedPresentedKeys = setOf(retained),
        )
        val afterGrace = PdfHighQualityProtectionPolicy.protect(
            previous = nextFrame,
            noteId = 7L,
            generation = 11L,
            frameId = 43L,
            requestKeys = setOf(current),
            retainedPresentedKeys = setOf(retained),
        )
        assertEquals(setOf(current, retained), afterGrace.keys)
    }

    @Test
    fun presentedNearHighIsRemovedWhenDisjointAndNotRenewed() {
        val registry = PdfPresentedHighQualityRegistry()
        val near = highKey(left = 0f).copy(quality = PdfRenderQuality.NEAR_HIGH)
        registry.recordPresented(leaseKey, revision, PdfPageTileRect(0f, 0f, 100f, 100f), setOf(near))

        assertTrue(registry.retainedKeys(leaseKey, revision, PdfPageTileRect(200f, 0f, 300f, 100f)).isEmpty())
        assertTrue(registry.retainedKeys(leaseKey, revision, PdfPageTileRect(0f, 0f, 100f, 100f)).isEmpty())
    }

    @Test
    fun retainedLargeTileWaitsForLastHigherScaleCurrentTile() {
        val retained = highKey(left = 0f, width = 200f, scale = 1f)
        val leftReplacement = highKey(left = 0f, width = 100f, scale = 2f)
        val rightReplacement = highKey(left = 100f, width = 100f, scale = 2f)
        val viewport = protectedViewport(current = setOf(leftReplacement, rightReplacement), retained = setOf(retained))

        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = leftReplacement,
                cachedHighKeys = setOf(retained),
                protectedViewports = listOf(viewport),
            ).isEmpty(),
        )
        assertEquals(
            setOf(retained),
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = rightReplacement,
                cachedHighKeys = setOf(retained, leftReplacement),
                protectedViewports = listOf(viewport),
            ),
        )
    }

    @Test
    fun retainedTileIsNotReleasedForPartialOrNonVisibleReplacementCoverage() {
        val retained = highKey(left = 0f, width = 200f, scale = 1f)
        val visibleLeft = highKey(left = 0f, width = 100f, scale = 2f)
        val visibleRight = highKey(left = 100f, width = 100f, scale = 2f)

        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = visibleLeft,
                cachedHighKeys = setOf(retained),
                protectedViewports = listOf(
                    protectedViewport(current = setOf(visibleLeft, visibleRight), retained = setOf(retained)),
                ),
            ).isEmpty(),
        )
        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = visibleRight,
                cachedHighKeys = setOf(retained),
                protectedViewports = listOf(
                    protectedViewport(current = setOf(visibleLeft), retained = setOf(retained)),
                ),
            ).isEmpty(),
        )
    }

    @Test
    fun retainedReplacementRequiresMatchingIdentityAndRevision() {
        val retained = highKey(left = 0f, width = 100f, scale = 1f)
        val differentIdentity = highKey(
            left = 0f,
            width = 100f,
            scale = 2f,
            keyIdentity = identity.copy(pageIndex = identity.pageIndex + 1),
        )
        val differentRevision = highKey(left = 0f, width = 100f, scale = 2f, keyRevision = revision.copy(lastModified = 21L))

        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = differentIdentity,
                cachedHighKeys = setOf(retained),
                protectedViewports = listOf(protectedViewport(current = setOf(differentIdentity), retained = setOf(retained))),
            ).isEmpty(),
        )
        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = differentRevision,
                cachedHighKeys = setOf(retained),
                protectedViewports = listOf(protectedViewport(current = setOf(differentRevision), retained = setOf(retained))),
            ).isEmpty(),
        )
    }

    @Test
    fun currentRequestKeyIsNeverAReplacementVictim() {
        val currentAndRetained = highKey(left = 0f, width = 200f, scale = 1f)
        val leftReplacement = highKey(left = 0f, width = 100f, scale = 2f)
        val rightReplacement = highKey(left = 100f, width = 100f, scale = 2f)

        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = rightReplacement,
                cachedHighKeys = setOf(currentAndRetained, leftReplacement),
                protectedViewports = listOf(
                    protectedViewport(
                        current = setOf(currentAndRetained, leftReplacement, rightReplacement),
                        retained = setOf(currentAndRetained),
                    ),
                ),
            ).isEmpty(),
        )
    }

    @Test
    fun replacementPolicyRemainsHighOnlyWhenNearHighIsProtected() {
        val retainedHigh = highKey(left = 0f)
        val incomingNear = highKey(left = 0f, scale = 2f).copy(quality = PdfRenderQuality.NEAR_HIGH)
        val protectedNear = highKey(left = 100f).copy(quality = PdfRenderQuality.NEAR_HIGH)

        assertTrue(
            PdfRetainedHighQualityReplacementPolicy.replacementVictims(
                incomingKey = incomingNear,
                cachedHighKeys = setOf(retainedHigh, protectedNear),
                protectedViewports = listOf(protectedViewport(current = emptySet(), retained = setOf(retainedHigh, protectedNear))),
            ).isEmpty(),
        )
    }

    @Test
    fun nearHighIsDisplayProtectionNotCurrentHighDemand() {
        val near = highKey(left = 0f).copy(quality = PdfRenderQuality.NEAR_HIGH)
        val protected = PdfHighQualityProtectionPolicy.protect(
            previous = null,
            noteId = identity.noteId,
            generation = 1L,
            frameId = 1L,
            requestKeys = setOf(near),
            retainedPresentedKeys = setOf(near),
        )

        assertTrue(protected.currentRequestKeys.isEmpty())
        assertEquals(setOf(near), protected.retainedPresentedKeys)
    }

    private fun protectedViewport(
        generation: Long = 11L,
        frameId: Long = 41L,
        current: Set<PdfBitmapCacheKey>,
        retained: Set<PdfBitmapCacheKey>,
    ) = PdfProtectedHighQualityViewport(
        noteId = 7L,
        generation = generation,
        frameId = frameId,
        currentRequestKeys = current,
        retainedPresentedKeys = retained,
    )

    private fun highKey(
        left: Float,
        width: Float = 100f,
        scale: Float = 1f,
        keyIdentity: PdfPageIdentity = identity,
        keyRevision: PdfSourceRevision = revision,
    ): PdfBitmapCacheKey = PdfBitmapCacheKey(
        identity = keyIdentity,
        sourceRevision = keyRevision,
        widthPx = (width * scale).toInt(),
        heightPx = (100f * scale).toInt(),
        quality = PdfRenderQuality.HIGH,
        scaleBucket = scale,
        isWholePage = false,
        offsetX = -left * scale,
        offsetY = 0f,
    )
}
