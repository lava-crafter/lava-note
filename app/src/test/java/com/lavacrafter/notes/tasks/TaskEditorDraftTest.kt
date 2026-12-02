// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.domain.TextFormat
import com.lavacrafter.notes.references.*
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.serialization.json.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TaskEditorDraftTest {
    private val root = Files.createTempDirectory("task-editor-draft").toFile()
    private val store = FileTaskDraftStore(root)
    private fun session(revision: Long = 0) = TaskEditorSession("../../unsafe/session", creationId = "creation",
        value = TaskEditValues(title = "Draft", description = "# Unicode 📝\n".repeat(10_000), descriptionFormat = TextFormat.MARKDOWN,
            links = listOf(EditorLink(target = ObjectIdentity("attachment.future", "identity"), role = "future.role"))), revision = revision)
    private fun cleanSession(id: String) = session().let { it.copy(sessionId = id, baseline = it.value) }
    @After fun after() { root.deleteRecursively() }
    private fun removeVisibilityFromOldWire() {
        val file = root.listFiles()!!.single()
        val fields = Json.parseToJsonElement(file.readText()).jsonObject
        fun oldValue(value: JsonElement) = JsonObject(value.jsonObject - "materialsEnabled" +
            ("descriptionFormat" to JsonPrimitive("PLAIN")))
        file.writeText(JsonObject(fields + ("value" to oldValue(fields.getValue("value"))) +
            fields["baseline"]?.takeUnless { it == JsonNull }?.let { mapOf("baseline" to oldValue(it)) }.orEmpty()).toString())
    }

    @Test fun oldDraftInfersBodyAndMaterialLinksForValueAndBaselineWithoutChangingText() = runBlocking {
        val raw = "# old plain text\n**preserved** 📝  \n"
        val baseline = TaskEditValues(title = "Old", links = listOf(EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, "9"),
            role = com.lavacrafter.notes.tasks.domain.TaskLinkRoles.MATERIAL, invalidated = true)))
        val legacy = TaskEditorSession("legacy", creationId = "c", baseline = baseline,
            value = TaskEditValues(title = "Draft", description = raw, materials = "guide"), revision = 7)
        store.save(legacy)
        removeVisibilityFromOldWire()
        val restored = FileTaskDraftStore(root).load("legacy")!!
        assertTrue(restored.value.materialsEnabled)
        assertTrue(restored.baseline!!.materialsEnabled)
        assertEquals(TextFormat.MARKDOWN, restored.value.descriptionFormat)
        assertEquals(TextFormat.MARKDOWN, restored.baseline!!.descriptionFormat)
        assertEquals(raw, restored.value.description)
        assertEquals(7L, restored.revision)
        assertEquals(baseline.links, restored.baseline!!.links)
    }

    @Test fun oldDraftWithoutMaterialsStaysDisabledAndExplicitFalseIsNeverReinferred() = runBlocking {
        val original = TaskEditorSession("legacy", creationId = "c", value = TaskEditValues(title = "Old",
            links = listOf(EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, "1"), role = "description"))))
        store.save(original)
        removeVisibilityFromOldWire()
        assertFalse(FileTaskDraftStore(root).load("legacy")!!.value.materialsEnabled)
        val hidden = original.copy(revision = 1, value = original.value.copy(materials = "retained body", materialsEnabled = false,
            links = listOf(EditorLink(target = ObjectIdentity(ObjectKinds.NOTE, "1"), role = "material"))))
        store.save(hidden)
        assertEquals(hidden, FileTaskDraftStore(root).load("legacy"))
    }
    @Test fun longDraftBaselineAndExtensibleIdentitySurviveIndependentStoreRecreation() = runBlocking {
        val initial = session().copy(baseline = TaskEditValues(title = "Original"))
        store.save(initial)
        assertEquals(initial, FileTaskDraftStore(root).load(initial.sessionId))
        assertEquals(1, root.listFiles()!!.size)
        assertEquals(root.canonicalFile, root.listFiles()!!.single().parentFile.canonicalFile)
    }
    @Test fun oldQueuedWritesCannotOverwriteLatestOrResurrectClearedDraft() = runBlocking {
        val latest = session(10)
        store.save(latest)
        store.save(session(2))
        assertEquals(latest, store.load(latest.sessionId))
        store.clear(latest.sessionId, 3)
        assertEquals(latest, store.load(latest.sessionId))
        store.clear(latest.sessionId, 10)
        FileTaskDraftStore(root).save(session(9))
        assertNull(store.load(latest.sessionId))
        store.save(session(11))
        assertEquals(11, store.load(latest.sessionId)!!.revision.toInt())
    }
    @Test fun corruptedAndUnknownVersionDraftsAreReportedNotSilentlyReplaced() = runBlocking {
        val original = session()
        store.save(original)
        val file = root.listFiles()!!.single()
        file.writeText("not json")
        assertTrue(runCatching { store.load(original.sessionId) }.isFailure)
        assertTrue(runCatching { store.save(original.copy(revision = 1)) }.isFailure)
        assertEquals("not json", file.readText())
        store.clear(original.sessionId, Long.MAX_VALUE)
        val unknown = original.copy(sessionId = "different-session")
        FileTaskDraftStore(root).save(unknown)
        val unknownFile = root.listFiles()!!.single()
        unknownFile.writeText(unknownFile.readText().replace("\"schemaVersion\":1", "\"schemaVersion\":99"))
        assertTrue(runCatching { store.load(unknown.sessionId) }.isFailure)
    }
    @Test fun unfinishedAtomicWriteRecoversPreviousCompleteDraft() = runBlocking {
        val original = session()
        store.save(original)
        val file = root.listFiles()!!.single()
        val backup = java.io.File(file.path + ".bak")
        assertTrue(file.renameTo(backup))
        file.writeText("incomplete")
        assertEquals(original, FileTaskDraftStore(root).load(original.sessionId))
    }
    @Test fun freshEntryDiscoveryKeepsBoardAndPrefilledTargetContextsSeparate() = runBlocking {
        val board = TaskEditorSession("board", creationId = "board-creation", boardId = "b", value = TaskEditValues(description = "unfinished"))
        val prefill = ObjectIdentity(ObjectKinds.NOTE, "42")
        val sidebar = board.copy(sessionId = "sidebar", creationId = "sidebar-creation", prefillTarget = prefill)
        val existing = board.copy(sessionId = "existing", taskId = "task", baseline = TaskEditValues(title = "Old"))
        store.save(board); store.save(sidebar); store.save(existing)
        val fresh = FileTaskDraftStore(root)
        assertEquals(board, fresh.recover(null, "b", null))
        assertEquals(sidebar, fresh.recover(null, "b", prefill))
        assertEquals(existing, fresh.recover("task", "different-board", null))
        assertNull(fresh.recover(null, "other-board", null))
    }
    @Test fun freshEntryDiscoveryRecoversInterruptedAtomicFileAndRejectsUnknownSchema() = runBlocking {
        val original = session().copy(boardId = "b")
        store.save(original)
        val file = root.listFiles()!!.single()
        assertTrue(file.renameTo(java.io.File(file.path + ".bak")))
        file.writeText("incomplete")
        assertEquals(original, FileTaskDraftStore(root).recover(null, "b", null))
        file.writeText(file.readText().replace("\"schemaVersion\":1", "\"schemaVersion\":99"))
        assertTrue(runCatching { FileTaskDraftStore(root).recover(null, "b", null) }.isFailure)
        assertTrue(file.readText().contains("\"schemaVersion\":99"))
    }

    @Test fun freshEntryDiscoveryKeepsColumnsApartAndSkipsLiveSessions() = runBlocking {
        val columnA = TaskEditorSession("a", creationId = "a-creation", boardId = "b", columnKey = "A", value = TaskEditValues(description = "in A"))
        val existing = TaskEditorSession("live", taskId = "task", creationId = "c", baseline = TaskEditValues(title = "Old"),
            value = TaskEditValues(title = "Edited"))
        store.save(columnA); store.save(existing)
        val fresh = FileTaskDraftStore(root)
        assertEquals(columnA, fresh.recover(null, "b", null, columnKey = "A"))
        assertNull(fresh.recover(null, "b", null, columnKey = "B"))
        assertNull(fresh.recover(null, "b", null))
        assertNull(fresh.recover("task", null, null, excluding = setOf("live")))
        assertEquals(existing, fresh.recover("task", null, null))
    }

    @Test fun unreadableUnrelatedDraftDoesNotBlockFreshEntryDiscovery() = runBlocking {
        val original = session().copy(boardId = "b")
        store.save(original)
        java.io.File(root, "0".repeat(64) + ".json").writeText("not json")
        java.io.File(root, "1".repeat(64) + ".json").writeText("""{"sessionId":{"nested":true}}""")
        assertEquals(original, FileTaskDraftStore(root).recover(null, "b", null))
        assertNull(FileTaskDraftStore(root).recover(null, "other", null))
    }

    @Test fun newerCleanLegacySessionCannotHideAnUnfinishedDraft() = runBlocking {
        val baseline = TaskEditValues(title = "Formal")
        val dirty = TaskEditorSession("unfinished", taskId = "task", creationId = "c", baseline = baseline, value = baseline.copy(description = "Keep me"))
        store.save(dirty)
        store.save(dirty.copy(sessionId = "newer-clean", value = baseline))
        assertEquals(dirty, FileTaskDraftStore(root).recover("task", null, null))
    }

    private fun draftFile(sessionId: String, suffix: String = "") = java.io.File(root, java.security.MessageDigest.getInstance("SHA-256")
        .digest(sessionId.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) } + ".json" + suffix)

    @Test fun purgeOlderThanRemovesWholeStaleDraftsIncludingBackupFilesAndKeepsFreshOnes() = runBlocking {
        store.save(cleanSession("stale")); store.save(cleanSession("fresh"))
        val staleFiles = listOf(draftFile("stale"), draftFile("stale", ".bak"), draftFile("stale", ".new"))
        staleFiles.drop(1).forEach { it.writeText("leftover") }
        staleFiles.forEach { assertTrue(it.setLastModified(1_000)) }
        assertEquals(0, store.purgeOlderThan(999))
        assertEquals(1, store.purgeOlderThan(1_000))
        assertTrue(staleFiles.none { it.exists() })
        assertNull(store.load("stale"))
        assertEquals("fresh", store.load("fresh")!!.sessionId)
    }

    @Test fun purgeOlderThanKeepsDraftsHeldByOpenEditors() = runBlocking {
        store.save(cleanSession("open")); store.save(cleanSession("closed"))
        listOf(draftFile("open"), draftFile("closed")).forEach { assertTrue(it.setLastModified(1_000)) }
        assertEquals(1, store.purgeOlderThan(2_000) { setOf("open") })
        assertEquals("open", store.load("open")!!.sessionId)
        assertNull(store.load("closed"))
    }

    @Test fun purgeOlderThanRemovesStaleDraftsWithUnsavedEdits() = runBlocking {
        val clean = cleanSession("edited")
        store.save(clean.copy(value = clean.value.copy(title = "Unsaved change")))
        store.save(session().copy(sessionId = "uncreated"))
        listOf(draftFile("edited"), draftFile("uncreated")).forEach { assertTrue(it.setLastModified(1_000)) }
        assertEquals(2, store.purgeOlderThan(2_000))
        assertNull(store.load("edited"))
        assertNull(store.load("uncreated"))
    }

    @Test fun purgeOlderThanRemovesStaleDraftsThatCannotBeRead() = runBlocking {
        draftFile("broken").writeText("{ not json")
        assertTrue(draftFile("broken").setLastModified(1_000))
        assertEquals(1, store.purgeOlderThan(2_000))
        assertFalse(draftFile("broken").exists())
    }

    @Test fun aRecentBackupKeepsTheWholeDraft() = runBlocking {
        store.save(cleanSession("mixed"))
        draftFile("mixed", ".bak").writeText("recent")
        assertTrue(draftFile("mixed").setLastModified(1_000))
        assertEquals(0, store.purgeOlderThan(2_000))
        assertTrue(draftFile("mixed").exists())
        assertTrue(draftFile("mixed", ".bak").exists())
    }
}
