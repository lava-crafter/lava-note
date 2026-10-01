package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathPageStateSnapshot
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.workspace.MathNavigationSnapshot
import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import com.lavacrafter.notes.workspace.WorkspaceRepository
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Saves are serialized, but the content file and navigation database are separate commits. */
class MathPageStateStore(
    private val content: DocumentSource,
    private val navigation: WorkspaceRepository,
) {
    internal data class PageKey(val noteId: Long, val workspaceId: Long, val pageId: Long)
    private val pages = WeakHashMap<PageKey, WeakReference<PageSession>>()
    private val owner = Any()

    class PageSession internal constructor(internal val key: PageKey, internal val owner: Any) {
        internal val revision = AtomicLong()
        internal val mutex = Mutex()
        internal var persistedRevision = 0L

        fun capture(widgets: List<MathWidget>, viewport: MathPageViewportSnapshot?): MathPageStateSnapshot {
            require(viewport == null || viewport.pageId == key.pageId)
            return MathPageStateSnapshot(key.noteId, key.workspaceId, key.pageId, revision.incrementAndGet(), widgets.toList(), viewport, this)
        }
    }

    fun pageSession(noteId: Long, workspaceId: Long, pageId: Long): PageSession = synchronized(pages) {
        val key = PageKey(noteId, workspaceId, pageId)
        pages[key]?.get() ?: PageSession(key, owner).also {
            pages.remove(key)
            pages[key] = WeakReference(it)
        }
    }

    suspend fun saveMathPageState(snapshot: MathPageStateSnapshot): Boolean {
        val writes = snapshot.session
        require(writes.owner === owner)
        return writes.mutex.withLock {
            if (snapshot.revision != writes.revision.get() || snapshot.revision <= writes.persistedRevision) return@withLock false
            // Finish only the accepted save; cancellation still removes waiting callers.
            withContext(NonCancellable) {
                content.saveMathWorkspaceContent(snapshot.noteId, snapshot.workspaceId, snapshot.pageId, snapshot.widgets)
                snapshot.viewport?.let {
                    navigation.saveMathNavigation(snapshot.noteId, MathNavigationSnapshot(viewports = mapOf(it.pageId to it)))
                }
                writes.persistedRevision = snapshot.revision
            }
            true
        }
    }

    suspend fun loadNavigation(noteId: Long): MathNavigationSnapshot =
        navigation.loadNoteLastSession(noteId)?.mathNavigation ?: MathNavigationSnapshot()

    suspend fun selectPage(noteId: Long, pageId: Long) {
        navigation.saveMathNavigation(noteId, MathNavigationSnapshot(lastPageId = pageId))
    }
}
