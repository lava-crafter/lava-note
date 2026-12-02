// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

/** Set only by the explicit Profile A/B before any canvas opens; false in normal workloads and Release. */
internal object ScreenVectorRenderingDiagnostics {
    @Volatile var forcePathRendering: Boolean = false
}
