// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.R
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskEditorComposeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @org.junit.Before fun prepareOrientation() = com.lavacrafter.notes.prepareUiPhase2Orientation()
    @org.junit.After fun verifyOrientation() = com.lavacrafter.notes.assertUiPhase2Orientation()
    private val time = TaskTime()
    private val presentations = TargetPresentations(emptyList())
    @Test fun legacyPlainDescriptionRendersMarkdownAndKeepsOriginalSource() {
        val raw = "# Rendered heading\n\n**Body** 📝"
        val legacy = state(TaskEditValues(description = raw, descriptionFormat = TextFormat.PLAIN)).copy(editing = false)
        compose.setContent {
            TaskEditorScreen(legacy, emptyList(), emptyList(), presentations, time,
                onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { _, _, _ -> }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onAllNodesWithText(compose.activity.getString(R.string.task_editor_markdown)).assertCountEquals(0)
        compose.onNodeWithText("Rendered heading").assertIsDisplayed()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val screenshots = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "ui-phase3").apply { mkdirs() }
        check(androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(java.io.File(screenshots, "legacy-markdown-preview.png")))
        compose.onNodeWithTag("task-editor-title").assertDoesNotExist()
        assertEquals(raw, legacy.session!!.value.description)
    }
    @Test fun sharedBrowserLinksNestedNoteAndSelectsFolderForCreationAndMaterials() {
        val folders = listOf(com.lavacrafter.notes.data.FolderEntity(1, "Root", uuid = "folder-1"),
            com.lavacrafter.notes.data.FolderEntity(2, "Second", 1, uuid = "folder-2"), com.lavacrafter.notes.data.FolderEntity(3, "Deep", 2, uuid = "folder-3"))
        val notes = listOf(com.lavacrafter.notes.data.NoteEntity(11, "Target", 3, uuid = "note-11"))
        // Choices name objects by UUID; the browser shows local IDs.
        val choices = listOf(ResolvedTarget(ObjectIdentity(ObjectKinds.NOTE, "note-11"), "Target", TargetAvailability.ACTIVE),
            ResolvedTarget(ObjectIdentity(ObjectKinds.FOLDER, "folder-3"), "Deep", TargetAvailability.ACTIVE))
        var linked: ObjectIdentity? = null
        var createdIn: Long? = null
        var creationCalls = 0
        compose.setContent {
            TaskEditorScreen(state(), choices, folders, presentations, time,
                onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { id, _, _ -> linked = id }, onRemoveLink = {}, onCreateLinkedNote = { _, folder, _ -> creationCalls++; createdIn = folder }, notes = notes)
        }
        compose.onNodeWithTag("task-editor-add-description").performScrollTo().performClick()
        compose.onNodeWithTag("note-browser-search").performTextInput("Target")
        compose.onNodeWithTag("note-browser-search").performImeAction()
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).waitForIdle(2_000)
        compose.onNodeWithText("Root / Second / Deep").assertIsDisplayed()
        compose.onNodeWithTag("note-browser-search:11").performClick()
        assertEquals(ObjectIdentity(ObjectKinds.NOTE, "note-11"), linked)
        compose.onNodeWithTag("task-editor-create-description").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_note_title)).performTextInput("New nested note")
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_note_title)).performImeAction()
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).waitForIdle(2_000)
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:1")
        com.lavacrafter.notes.captureUiPhase2Screenshot("task-create-root-ready")
        compose.onNodeWithTag("note-browser-toggle:1").assertIsDisplayed().performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:2")
        compose.onNodeWithTag("note-browser-toggle:2").performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:3")
        compose.onNodeWithTag("note-browser-select-folder:3").assertIsDisplayed().performClick()
        compose.onNodeWithTag("note-browser-select-folder:3").assertIsSelected()
        com.lavacrafter.notes.captureUiPhase2Screenshot("task-create-folder-selection")
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_create), substring = false).assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals("creation callback count", 1, creationCalls)
        assertEquals(3L, createdIn)
        compose.onNodeWithTag("task-editor-add-material").performScrollTo().performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:1")
        compose.onNodeWithTag("note-browser-toggle:1").assertIsDisplayed().performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:2")
        compose.onNodeWithTag("note-browser-toggle:2").performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToKey("folder:3")
        compose.onNodeWithTag("note-browser-select-folder:3").assertIsDisplayed().performClick()
        assertEquals(ObjectIdentity(ObjectKinds.FOLDER, "folder-3"), linked)
    }
    private fun state(value: TaskEditValues = TaskEditValues(description = "**raw**", materialsEnabled = true), links: List<EditorResolvedLink> = emptyList()) =
        TaskEditorUiState(TaskEditorSession("s", null, "c", value = value), TaskSnapshot(TaskRoles("status", "done", "default", "board")), loading = false, resolvedLinks = links)

    @Test fun markdownReadingAndWholeEditingKeepRawSourceWithoutManualSave() {
        val current = mutableStateOf(state().copy(editing = false))
        compose.setContent {
            TaskEditorScreen(current.value, emptyList(), emptyList(), presentations, time,
                onEdit = { transform -> current.value = current.value.copy(session = current.value.session!!.copy(value = transform(current.value.session!!.value))) },
                onBeginEdit = { current.value = current.value.copy(editing = true) },
                onFinishEdit = { current.value = current.value.copy(editing = false) },
                onRequestLeave = {}, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { _, _, _ -> }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onNodeWithText("raw").assertIsDisplayed()
        compose.onNodeWithTag("task-editor-description").assertDoesNotExist()
        compose.onNodeWithTag("task-editor-edit").performClick()
        compose.onNodeWithTag("task-editor-description").assertIsDisplayed()
        assertEquals("**raw**", current.value.session!!.value.description)
        compose.onNodeWithTag("task-editor-done").performClick()
        compose.onNodeWithText("raw").assertIsDisplayed()
        compose.onNodeWithTag("task-editor-save").assertDoesNotExist()
        compose.onNodeWithTag("task-editor-leave-save").assertDoesNotExist()
    }

    @Test fun invalidatedLinkCannotOpenButCanBeRemovedOrReconnected() {
        val link = EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, "n"), role = TaskLinkRoles.DESCRIPTION, invalidated = true)
        var opened = false
        var removed = false
        compose.setContent {
            TaskEditorScreen(state(links = listOf(EditorResolvedLink(link, ResolvedTarget(link.target, "Gone", TargetAvailability.MISSING)))), emptyList(), emptyList(), presentations, time,
                onEdit = {}, onRequestLeave = { if (it is EditorAction.OpenTarget) opened = true }, onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> }, onRemoveLink = { removed = true }, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onNodeWithText("Gone · ${ObjectKinds.NOTE} · ${compose.activity.getString(R.string.task_editor_missing)}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_open)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_reconnect)).performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_choose_target)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_cancel)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_remove)).performScrollTo().performClick()
        assertFalse(opened)
        assertTrue(removed)
    }

    @Test fun cancellingNewLinkedNoteDoesNotCallCreation() {
        var createCalls = 0
        compose.setContent {
            TaskEditorScreen(state(), emptyList(), emptyList(), presentations, time,
                onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { _, _, _ -> }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> createCalls++ })
        }
        compose.onNodeWithTag("task-editor-create-description").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_note_title)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.task_editor_cancel)).performClick()
        assertEquals(0, createCalls)
    }

    @Test fun descriptionSelectorOffersOnlyActiveRoleSupportedTargets() {
        val choices = listOf(
            ResolvedTarget(ObjectIdentity(ObjectKinds.NOTE, "live"), "Active note", TargetAvailability.ACTIVE),
            ResolvedTarget(ObjectIdentity(ObjectKinds.FOLDER, "folder"), "Active folder", TargetAvailability.ACTIVE),
            ResolvedTarget(ObjectIdentity(ObjectKinds.NOTE, "trash"), "Trash note", TargetAvailability.IN_TRASH),
        )
        var selected: ObjectIdentity? = null
        compose.setContent {
            TaskEditorScreen(state(), choices, emptyList(), presentations, time,
                onEdit = {}, onRequestLeave = {}, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { identity, _, _ -> selected = identity }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onNodeWithTag("task-editor-add-description").performScrollTo().performClick()
        compose.onNodeWithText("Active folder", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Active note", substring = true).performClick()
        assertEquals(choices.first().identity, selected)
    }
}
