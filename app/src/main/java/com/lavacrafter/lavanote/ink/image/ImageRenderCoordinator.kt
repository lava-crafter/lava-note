package com.lavacrafter.notes.ink.image

class ImageRenderCoordinator private constructor() {
    private val onSnapshotCachedListeners = LinkedHashSet<() -> Unit>()

    fun setOnSnapshotCachedListener(listener: (() -> Unit)?) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners.clear()
            if (listener != null) {
                onSnapshotCachedListeners += listener
            }
        }
    }

    fun addOnSnapshotCachedListener(listener: () -> Unit) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners += listener
        }
    }

    fun removeOnSnapshotCachedListener(listener: () -> Unit) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners -= listener
        }
    }

    fun notifySnapshotCached() {
        val listeners = synchronized(onSnapshotCachedListeners) { onSnapshotCachedListeners.toList() }
        listeners.forEach { listener -> listener() }
    }

    companion object {
        private val instance = ImageRenderCoordinator()

        fun shared(): ImageRenderCoordinator = instance
    }
}
