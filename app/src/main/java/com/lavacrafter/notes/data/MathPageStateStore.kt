package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathPageStateSnapshot
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.workspace.MathNavigationSnapshot
import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import com.lavacrafter.notes.workspace.WorkspaceRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MathPageStateStore(
    private val content: DocumentSource,
    private val navigation: WorkspaceRepository,
) {
    private data class PageKey(val noteId: Long, val workspaceId: Long, val pageId: Long)
    private class PageWrites {
        val revision = AtomicLong()
        val mutex = Mutex()
        var persistedRevision = 0L
    }
    private val pages = ConcurrentHashMap<PageKey, PageWrites>()

    fun capture(noteId: Long, workspaceId: Long, pageId: Long, widgets: List<MathWidget>, viewport: MathPageViewportSnapshot?): MathPageStateSnapshot {
        require(viewport == null || viewport.pageId == pageId)
        val writes = pages.getOrPut(PageKey(noteId, workspaceId, pageId)) { PageWrites() }
        return MathPageStateSnapshot(noteId, workspaceId, pageId, writes.revision.incrementAndGet(), widgets.toList(), viewport)
    }

    suspend fun saveMathPageState(snapshot: MathPageStateSnapshot): Boolean {
        val writes = checkNotNull(pages[PageKey(snapshot.noteId, snapshot.workspaceId, snapshot.pageId)])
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
