// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** One counted, independent setup PID; exports HOME identity, never baseline samples. */
class ProfileLibraryBaselinePreparationActivity : ProfileLibraryMemoryBaselineActivity() {
    override val preparationOnly: Boolean = true
}
