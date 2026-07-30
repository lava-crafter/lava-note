package com.lavacrafter.notes.canvas.viewport

/** Gives each asynchronous fling exclusive ownership of viewport animation cleanup. */
internal class ViewportFlingLifecycle {
    private var generation = 0L

    fun start(): Long = ++generation

    fun invalidate() {
        ++generation
    }

    fun isCurrent(token: Long): Boolean = token == generation
}
