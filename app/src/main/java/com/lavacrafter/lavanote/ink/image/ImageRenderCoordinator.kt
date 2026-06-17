package com.lavacrafter.notes.ink.image

class ImageRenderCoordinator private constructor() {
    private var onSnapshotCachedListener: (() -> Unit)? = null

    fun setOnSnapshotCachedListener(listener: (() -> Unit)?) {
        onSnapshotCachedListener = listener
    }

    fun notifySnapshotCached() {
        onSnapshotCachedListener?.invoke()
    }

    companion object {
        private val instance = ImageRenderCoordinator()

        fun shared(): ImageRenderCoordinator = instance
    }
}
