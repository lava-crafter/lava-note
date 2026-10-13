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
    private val time = TaskTime()
    private val presentations = TargetPresentations(emptyList())
    private fun state(value: TaskEditValues = TaskEditValues(description = "**raw**"), pending: EditorAction? = null, links: List<EditorResolvedLink> = emptyList()) =
        TaskEditorUiState(TaskEditorSession("s", null, "c", value = value), TaskSnapshot(TaskRoles("status", "done", "default", "board")), loading = false, resolvedLinks = links, pendingAction = pending)

    @Test fun formatToggleKeepsRawSourceAndLeaveChoicesDispatch() {
        val current = mutableStateOf(state())
        var choice: LeaveChoice? = null
        compose.setContent {
            TaskEditorScreen(current.value, emptyList(), emptyList(), presentations, time,
                onEdit = { transform -> current.value = current.value.copy(session = current.value.session!!.copy(value = transform(current.value.session!!.value))) },
                onSave = {}, onRequestLeave = {}, onResolveLeave = { choice = it }, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { _, _, _ -> }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onAllNodesWithText(compose.activity.getString(R.string.task_editor_markdown)).onFirst().performClick()
        assertEquals("**raw**", current.value.session!!.value.description)
        assertEquals(TextFormat.MARKDOWN, current.value.session!!.value.descriptionFormat)
        compose.onNodeWithTag("task-editor-preview").performClick()
        compose.waitForIdle()
        assertEquals("**raw**", current.value.session!!.value.description)
        compose.onNodeWithTag("task-editor-source").performClick()
        assertEquals("**raw**", current.value.session!!.value.description)
        compose.runOnIdle { current.value = current.value.copy(pendingAction = EditorAction.Close) }
        compose.onNodeWithTag("task-editor-leave-stay").performClick()
        assertEquals(LeaveChoice.STAY, choice)
        compose.onNodeWithTag("task-editor-leave-discard").performClick()
        assertEquals(LeaveChoice.DISCARD, choice)
        compose.onNodeWithTag("task-editor-leave-save").performClick()
        assertEquals(LeaveChoice.SAVE, choice)
    }

    @Test fun invalidatedLinkCannotOpenButCanBeRemovedOrReconnected() {
        val link = EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, "n"), role = TaskLinkRoles.DESCRIPTION, invalidated = true)
        var opened = false
        var removed = false
        compose.setContent {
            TaskEditorScreen(state(links = listOf(EditorResolvedLink(link, ResolvedTarget(link.target, "Gone", TargetAvailability.MISSING)))), emptyList(), emptyList(), presentations, time,
                onEdit = {}, onSave = {}, onRequestLeave = { if (it is EditorAction.OpenTarget) opened = true }, onResolveLeave = {}, onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> }, onRemoveLink = { removed = true }, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onNodeWithText("Gone · note.v1 · ${compose.activity.getString(R.string.task_editor_missing)}").performScrollTo().assertIsDisplayed()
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
                onEdit = {}, onSave = {}, onRequestLeave = {}, onResolveLeave = {}, onReloadLatest = {}, onDismissError = {},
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
                onEdit = {}, onSave = {}, onRequestLeave = {}, onResolveLeave = {}, onReloadLatest = {}, onDismissError = {},
                onAddTarget = { identity, _, _ -> selected = identity }, onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
        }
        compose.onNodeWithTag("task-editor-add-description").performScrollTo().performClick()
        compose.onNodeWithText("Active folder", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Active note", substring = true).performClick()
        assertEquals(choices.first().identity, selected)
    }
}
