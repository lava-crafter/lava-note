package com.lavacrafter.notes.performance

/** Set only by the explicit Profile A/B before any canvas opens; false in normal workloads and Release. */
internal object ScreenVectorRenderingDiagnostics {
    @Volatile var forcePathRendering: Boolean = false
}
