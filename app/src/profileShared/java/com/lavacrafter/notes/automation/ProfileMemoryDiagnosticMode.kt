// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Profile-only diagnostic selection; NONE must not invoke any diagnostic reader. */
internal enum class ProfileMemoryDiagnosticMode(val wireName: String) {
    NONE("none"), FULL("full"), MEMORY_ONLY("memory-only");

    val referencesEnabled: Boolean get() = this == FULL
    val gcProgressEnabled: Boolean get() = this == FULL
    val closeFrameEnabled: Boolean get() = this == FULL

    fun nativePointerObserverEnabled(requested: Boolean): Boolean {
        require(!requested || this == FULL) { "Native pointer observer diagnostics require full memory diagnostics" }
        return requested
    }

    fun graphicsRetirementEnabled(requested: Boolean): Boolean {
        require(!requested || this != NONE) { "Graphics retirement observation requires explicit memory diagnostics" }
        return requested
    }

    fun <T> captureReferences(kind: String, read: () -> T): T? =
        if (referencesEnabled && kind == "checkpoint") read() else null

    fun <T> captureMemory(kind: String, stage: String, read: () -> T): T? =
        if (kind == "checkpoint" && (this == FULL || this == MEMORY_ONLY && stage == "closed")) read() else null

    companion object {
        fun resolve(enabled: Boolean, requested: String?): ProfileMemoryDiagnosticMode {
            if (!enabled) {
                require(requested == null || requested == "none" || requested == "full")
                return NONE
            }
            return when (requested) {
                null, "full" -> FULL
                "memory-only" -> MEMORY_ONLY
                else -> throw IllegalArgumentException("Unknown memory diagnostic mode: $requested")
            }
        }
    }
}
