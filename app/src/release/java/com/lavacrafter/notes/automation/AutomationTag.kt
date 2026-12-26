// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.Modifier

/** Release builds intentionally expose no test-only semantics. */
@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
internal inline fun Modifier.automationTag(tag: String?): Modifier = this

@Suppress("UNUSED_PARAMETER", "NOTHING_TO_INLINE")
internal object AutomationTags {
    inline val appNavRail: String? get() = null
    inline val appNavBar: String? get() = null
    inline val appNavRecent: String? get() = null
    inline val appNavHome: String? get() = null
    inline val appNavTasks: String? get() = null
    inline val appNavSettings: String? get() = null
    inline val recentRoot: String? get() = null
    inline val homeRoot: String? get() = null
    inline val homeFolder: String? get() = null
    inline val homeAllNotes: String? get() = null
    inline val homeToggleSidebar: String? get() = null
    inline val homeNewNote: String? get() = null
    inline val homeFolderList: String? get() = null
    inline val settingsRoot: String? get() = null
    inline val settingsBack: String? get() = null
    inline val settingsStylusOnly: String? get() = null
    inline val settingsPostStrokeCorrection: String? get() = null
    inline val settingsStrokePrediction: String? get() = null
    inline val settingsThemeMode: String? get() = null
    inline val settingsHomeLanding: String? get() = null
    inline val settingsUiShape: String? get() = null
    inline val settingsToolbarDocking: String? get() = null
    inline val settingsToolbarReset: String? get() = null
    inline val settingsToolbarPreview: String? get() = null
    inline val settingsToolbarSize: String? get() = null
    inline val settingsToolbarIconSize: String? get() = null
    inline val settingsToolbarActiveTools: String? get() = null
    inline val settingsToolbarAvailableTools: String? get() = null
    inline val settingsLanguage: String? get() = null
    inline val settingsPaperStyle: String? get() = null
    inline val settingsColorFamily: String? get() = null
    inline val settingsDefaultCanvas: String? get() = null
    inline val settingsCustomizeToolbar: String? get() = null
    inline val settingsExportBackup: String? get() = null
    inline val settingsImportBackup: String? get() = null
    inline val settingsCategoryInput: String? get() = null
    inline val settingsCategoryDisplay: String? get() = null
    inline val settingsCategoryCanvas: String? get() = null
    inline val settingsCategoryToolbar: String? get() = null
    inline val settingsCategoryBackup: String? get() = null
    inline val settingsCategoryAbout: String? get() = null
    inline val canvasToolbar: String? get() = null
    inline val canvasActionPen: String? get() = null
    inline val canvasActionHighlighter: String? get() = null
    inline val canvasActionPenIndicator: String? get() = null
    inline val canvasActionHighlighterIndicator: String? get() = null
    inline val canvasActionEraser: String? get() = null
    inline val canvasToolPanel: String? get() = null
    inline val canvasPenPanel: String? get() = null
    inline val canvasHighlighterPanel: String? get() = null
    inline val canvasEraserPanel: String? get() = null
    inline val canvasShapePanel: String? get() = null
    inline val canvasActionAddPage: String? get() = null
    inline val canvasActionImportPdf: String? get() = null
    inline val canvasActionLasso: String? get() = null
    inline val canvasActionMathPage: String? get() = null
    inline val canvasActionShapes: String? get() = null
    inline val canvasActionUndo: String? get() = null
    inline val canvasActionRedo: String? get() = null
    inline val canvasActionTwoFingerScroll: String? get() = null
    inline val canvasActionMore: String? get() = null
    inline val canvasActionToggleSidebar: String? get() = null
    inline val canvasSidebar: String? get() = null
    inline val canvasSidebarHandle: String? get() = null
    inline val canvasSidebarNoteTitle: String? get() = null
    inline val canvasSidebarFolderColor: String? get() = null
    inline val canvasSidebarShowBranches: String? get() = null
    inline val canvasSidebarBackToPages: String? get() = null
    inline val canvasActionApplyPageDefaults: String? get() = null
    inline val workspaceActionCollapseTabs: String? get() = null
    inline val workspaceActionExpandTabs: String? get() = null
    inline val workspaceSaveExternalPdf: String? get() = null
    inline val workspaceBackDialog: String? get() = null
    inline val workspaceBackCloseTab: String? get() = null
    inline val workspaceBackCloseWorkspace: String? get() = null
    inline val workspaceBackCancel: String? get() = null
    inline val readingSurface: String? get() = null
    inline val readingExit: String? get() = null
    inline val readingPageIndicator: String? get() = null
    inline val readingScreenOnStatus: String? get() = null
    inline val readingFit: String? get() = null
    inline val readingJumpToPage: String? get() = null
    inline val workspaceRoot: String? get() = null
    inline val canvasSurface: String? get() = null
    inline val fastScrollThumb: String? get() = null

    inline fun workspaceTab(id: String): String? = null
    inline fun workspaceTabClose(id: String): String? = null
    inline fun folderItem(id: Long): String? = null
    inline fun workspaceCard(id: String): String? = null
    inline fun workspacePane(id: String): String? = null
    inline fun workspaceTabDuplicate(id: String): String? = null
    inline fun homeFolderCard(id: Long): String? = null
    inline fun canvasPageDefaultsTemplate(kind: String): String? = null
}
