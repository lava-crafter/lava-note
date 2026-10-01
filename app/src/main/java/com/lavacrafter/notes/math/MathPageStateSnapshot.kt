package com.lavacrafter.notes.math

import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
class MathPageStateSnapshot internal constructor(
    val noteId: Long,
    val workspaceId: Long,
    val pageId: Long,
    val revision: Long,
    val widgets: List<MathWidget>,
    val viewport: MathPageViewportSnapshot?,
)
