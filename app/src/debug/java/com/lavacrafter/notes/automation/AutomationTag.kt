package com.lavacrafter.notes.automation

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/** Debug-only semantics used by deterministic device automation. */
internal fun Modifier.automationTag(tag: String?): Modifier = if (tag == null) this else testTag(tag)

internal object AutomationTags {
    const val readingSurface = "reading-surface"
    const val readingExit = "reading-exit"
    const val readingPageIndicator = "reading-page-indicator"
    const val readingFit = "reading-fit"
    const val readingPrevious = "reading-previous"
    const val readingNext = "reading-next"
    const val readingEnter = "reading-enter"
    const val workspaceRoot = "workspace-root"
    const val canvasSurface = "canvas-surface"
    const val fastScrollThumb = "fast-scroll-thumb"

    fun workspaceTab(id: String): String = "workspace-tab:$id"
    fun workspaceTabClose(id: String): String = "workspace-tab-close:$id"
    fun noteCard(id: Long): String = "note-card:$id"
    fun folderItem(id: Long): String = "folder-item:$id"
    fun workspaceCard(id: String): String = "workspace-card:$id"
    fun workspacePane(id: String): String = "workspace-pane:$id"
    fun workspaceTabDuplicate(id: String): String = "workspace-tab-duplicate:$id"
}
