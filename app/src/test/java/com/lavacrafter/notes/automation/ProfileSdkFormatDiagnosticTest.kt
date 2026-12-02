// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileSdkFormatDiagnosticTest {
    private fun resolve(actual: String? = "control-v1", requested: String? = actual,
        app: String = "com.lavacrafter.notes.profile", debug: Boolean = true, kind: String? = "memory",
        references: Boolean = true, mode: String? = "memory-only", panes: Int = 3, density: Int = 5000,
        acceptance: String? = "phase41c-lifecycle", calibration: String? = null, window: String? = null,
        interference: Boolean = false) = ProfileSdkFormatDiagnostic.resolve(actual, requested, app, debug,
            kind, references, mode, panes, density, acceptance, calibration, window, interference)

    private fun rejected(call: () -> Unit) {
        try { call(); fail("invalid SDK diagnostic was accepted") } catch (_: IllegalArgumentException) { }
    }

    @Test fun ordinaryProfileWithoutVariantKeepsExistingWorkloads() {
        assertNull(resolve(actual = null, requested = null, debug = false, kind = "unrelated", references = false, mode = null))
    }
    @Test fun missingActualVariantCannotBeClaimedByIntent() { rejected { resolve(actual = null, requested = "reuse-v1") } }
    @Test fun exactRolesAndSeparateFrozenImportAreAllowed() {
        assertEquals("control-v1", resolve())
        assertEquals("reuse-v1", resolve(actual = "reuse-v1", kind = "memory-fixture-import"))
    }
    @Test fun changedOrMissingRoleIsRejected() {
        rejected { resolve(requested = null) }; rejected { resolve(requested = "reuse-v1") }
        rejected { resolve(actual = "unknown") }
    }
    @Test fun productionAndNonDebuggableAreRejected() {
        rejected { resolve(app = "com.lavacrafter.notes") }; rejected { resolve(debug = false) }
    }
    @Test fun OtherQuestionsAndPdfAuthoringCannotConsumeNewBudget() {
        for (kind in listOf(null, "memory-fixture-prep", "native-model-isolation-v2", "native-mesh-format-copy-probe", "fling")) {
            rejected { resolve(kind = kind) }
        }
    }
    @Test fun diagnosticOnlyAndOriginalWorkloadAreRequired() {
        rejected { resolve(references = false) }; rejected { resolve(mode = "none") }; rejected { resolve(mode = "full") }
        rejected { resolve(panes = 2) }; rejected { resolve(density = 1000) }; rejected { resolve(acceptance = "joint") }
    }
    @Test fun noCalibrationShortWindowOrInterventionMixing() {
        assertEquals("control-v1", resolve(calibration = "none", window = "none"))
        rejected { resolve(calibration = "checkpoints-only") }; rejected { resolve(window = "single-cycle") }
        rejected { resolve(interference = true) }
    }
}
