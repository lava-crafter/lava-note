// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import com.lavacrafter.notes.data.MathPageStateStore

class MathPageStateSnapshot internal constructor(
    val noteId: Long,
    val workspaceId: Long,
    val pageId: Long,
    internal val revision: Long,
    val widgets: List<MathWidget>,
    val viewport: MathPageViewportSnapshot?,
    internal val session: MathPageStateStore.PageSession,
)
