package com.lavacrafter.notes.automation

/** Bounds diagnostic work without treating a short native sample as a completed production run. */
internal data class ProfileMemoryDiagnosticWindow(
    val wireName: String,
    val firstCycle: Int,
    val endExclusive: Int,
    val warmupCycles: Int,
) {
    companion object {
        fun resolve(
            requested: String?,
            mode: ProfileMemoryDiagnosticMode,
            appDebuggable: Boolean,
        ): ProfileMemoryDiagnosticWindow = when (requested) {
            null, "none" -> ProfileMemoryDiagnosticWindow("none", -2, 30, 2)
            "single-cycle" -> {
                require(mode == ProfileMemoryDiagnosticMode.MEMORY_ONLY) {
                    "Single-cycle window requires memory-only diagnostics"
                }
                require(appDebuggable) { "Single-cycle window requires a debuggable app" }
                ProfileMemoryDiagnosticWindow("single-cycle", 0, 1, 0)
            }
            else -> throw IllegalArgumentException("Unknown memory diagnostic window: $requested")
        }
    }
}
