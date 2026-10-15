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
}
