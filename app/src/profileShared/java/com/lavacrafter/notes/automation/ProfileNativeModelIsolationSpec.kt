package com.lavacrafter.notes.automation

internal enum class ProfileNativeModelIsolationArm(val wireName: String) {
    DECODED_DATA("decoded-data"), MATERIALIZED_MODEL("materialized-model")
}

internal data class ProfileNativeModelIsolationSpec(
    val arm: ProfileNativeModelIsolationArm,
    val runId: String,
    val density: Int = 5000
) {
    val fileName: String = "phase6-native-model-isolation-$runId-${arm.wireName}.json"

    companion object {
        const val CONTRACT = "phase6-native-model-isolation-v1"

        fun resolve(
            arm: String?,
            runId: String,
            mode: ProfileMemoryDiagnosticMode,
            debuggable: Boolean,
            density: Int,
            calibration: String?,
            window: String?,
            healthRequested: Boolean
        ): ProfileNativeModelIsolationSpec {
            require(mode == ProfileMemoryDiagnosticMode.MEMORY_ONLY) { "Native model isolation requires memory-only diagnostics" }
            require(debuggable) { "Native model isolation requires a debuggable build" }
            require(density == 5000) { "Native model isolation requires density 5000" }
            require(calibration == null || calibration == "none") { "Native model isolation cannot use calibration" }
            require(window == null || window == "none") { "Native model isolation cannot use a diagnostic window" }
            require(!healthRequested) { "Native model isolation cannot request health diagnostics" }
            require(runId.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}"))) { "Invalid native model isolation run ID" }
            val selectedArm = ProfileNativeModelIsolationArm.entries.singleOrNull { it.wireName == arm }
                ?: throw IllegalArgumentException("Unknown native model isolation arm: $arm")
            return ProfileNativeModelIsolationSpec(selectedArm, runId)
        }
    }
}
