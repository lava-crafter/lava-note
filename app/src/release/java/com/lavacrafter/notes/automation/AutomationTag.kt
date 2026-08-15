package com.lavacrafter.notes.automation

import androidx.compose.ui.Modifier

/** Release builds intentionally expose no test-only semantics. */
@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
internal inline fun Modifier.automationTag(tag: String?): Modifier = this

@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
internal object AutomationTags {
    inline val readingSurface: String? get() = null
    inline val readingExit: String? get() = null
    inline val readingPageIndicator: String? get() = null
    inline val readingFit: String? get() = null
    inline val readingPrevious: String? get() = null
    inline val readingNext: String? get() = null
    inline val readingEnter: String? get() = null
    inline val workspaceRoot: String? get() = null
    inline val canvasSurface: String? get() = null
    inline val fastScrollThumb: String? get() = null

    inline fun workspaceTab(id: String): String? = null
    inline fun workspaceTabClose(id: String): String? = null
    inline fun noteCard(id: Long): String? = null
    inline fun folderItem(id: Long): String? = null
    inline fun workspaceCard(id: String): String? = null
    inline fun workspacePane(id: String): String? = null
    inline fun workspaceTabDuplicate(id: String): String? = null
}
