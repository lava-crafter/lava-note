package com.lavacrafter.notes.math

import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import java.util.concurrent.atomic.AtomicLong

class MathPageStateSnapshot private constructor(
    val revision: Long,
    val widgets: List<MathWidget>,
    val viewport: MathPageViewportSnapshot?,
) {
    companion object {
        private val revisions = AtomicLong()

        fun capture(widgets: List<MathWidget>, viewport: MathPageViewportSnapshot? = null) =
            MathPageStateSnapshot(revisions.incrementAndGet(), widgets.toList(), viewport)
    }
}
