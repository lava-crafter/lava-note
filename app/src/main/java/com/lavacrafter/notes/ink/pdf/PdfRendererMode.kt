package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.BuildConfig

/**
 * Temporary Phase 6 renderer selection. Debug builds can switch between the established renderer
 * and Simple Tile v2; release builds always use Simple Tile so there is no release A/B setting.
 */
internal enum class PdfRendererMode {
    LEGACY,
    SIMPLE,
}

internal object PdfRendererModeSelector {
    @Volatile
    private var debugMode: PdfRendererMode = PdfRendererMode.SIMPLE

    fun current(): PdfRendererMode = if (BuildConfig.DEBUG) debugMode else PdfRendererMode.SIMPLE

    /** Debug/test control only. Phase 10 removes this temporary A/B seam with the legacy path. */
    fun setDebugMode(mode: PdfRendererMode) {
        debugMode = mode
    }
}
