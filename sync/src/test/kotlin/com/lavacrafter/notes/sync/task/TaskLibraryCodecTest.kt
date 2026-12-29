// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.task

import com.lavacrafter.notes.sync.schemaDeclarations
import java.io.File
import kotlin.random.Random
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class TaskLibraryCodecTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun onlyAnOrderThatIsShownMatters() {
        for (seed in 0 until 200) {
            val random = Random(seed)
            val editor = TaskLibraryEditor(random, "x")
            val library = (0 until 30).fold(STARTER) { state, i -> editor.edit(state, 1000L + i) }
            val shuffled = library.copy(
                tasks = library.tasks.shuffled(random).map { task ->
                    task.copy(tagIds = task.tagIds.shuffled(random), links = task.links.shuffled(random), reminders = task.reminders.shuffled(random), boardIds = task.boardIds.shuffled(random))
                },
                boards = library.boards.shuffled(random).map { board -> board.copy(layouts = board.layouts.shuffled(random).map { it.copy(orders = it.orders.shuffled(random)) }) },
            )
            assertArrayEquals(TaskLibraryCodec.encode(library), TaskLibraryCodec.encode(shuffled))
            assertEquals(library, TaskLibraryCodec.decode(TaskLibraryCodec.encode(shuffled)))
        }
        for (other in listOf(STARTER.copy(groups = STARTER.groups.reversed()), STARTER.editGroup("status") { it.copy(tags = it.tags.reversed()) })) {
            assertFalse(TaskLibraryCodec.encode(STARTER).contentEquals(TaskLibraryCodec.encode(other)))
            assertEquals(other, TaskLibraryCodec.decode(TaskLibraryCodec.encode(other)))
        }
    }

    /** Fails when the bytes change by accident: that would make every device send its library again. */
    @Test
    fun theBytesAreFixed() {
        val library = TaskLibraryObject(
            roles = SyncRoles("s", "d", "i", "g"),
            groups = listOf(SyncTagGroup("s", "S", tags = listOf(SyncTag("i", "I"), SyncTag("d", "D", color = "")))),
            tasks = listOf(SyncTask("t", "T", 1, 2, dueAt = 0, dueReminderLeadMinutes = -1, tagIds = listOf("i"), links = listOf(SyncLink("l", "r", "k", "n")))),
            boards = listOf(SyncBoard("g", "G", "dates", BoardSort.TITLE, listOf(SyncBoardLayout("dates", orders = listOf(SyncColumnOrder("undated", listOf("t"))))))),
        )
        assertEquals(
            "0801" + "120c0a0173120164" + "1a01692201" + "67" +
                "1a18" + "0a0173120153" + "2206" + "0a0169120149" + "2208" + "0a0164120144" + "2200",
            hex(TaskLibraryCodec.encode(library.copy(tasks = emptyList(), boards = emptyList()))),
        )
        assertEquals(library.let(TaskLibraryCodec::normalized), TaskLibraryCodec.decode(TaskLibraryCodec.encode(library)))
        assertEquals("4800" + "58ffffffffffffffffff01", hex(TaskLibraryCodec.encode(library)).substringAfter("18012002").take(26))
    }

    @Test
    fun whatIsNotCanonicalOrIsNewerIsRefused() {
        val bytes = TaskLibraryCodec.encode(STARTER)
        assertThrows(TaskLibraryFormatException::class.java) { TaskLibraryCodec.decode(bytes + byteArrayOf(0x7a, 0)) }
        assertThrows(TaskLibraryFormatException::class.java) { TaskLibraryCodec.decode(bytes.copyOf(bytes.size - 1)) }
        assertThrows(TaskLibraryFormatException::class.java) { TaskLibraryCodec.decode(ByteArray(0)) }
        val unsorted = STARTER.copy(tasks = listOf("b", "a").map { SyncTask(it, it, 1, 1) })
        assertThrows(TaskLibraryFormatException::class.java) {
            TaskLibraryCodec.decode(ProtoBuf.encodeToByteArray(TaskLibraryObject.serializer(), unsorted))
        }
        val newer = ProtoBuf.encodeToByteArray(TaskLibraryObject.serializer(), STARTER.copy(format = 2))
        assertEquals(2, assertThrows(NewerTaskLibraryFormatException::class.java) { TaskLibraryCodec.decode(newer) }.format)
    }

    @Test
    fun damagedBytesAreRefused() {
        val bytes = TaskLibraryCodec.encode(STARTER.with(SyncTask("t", "a longer title", 1, 2, tagIds = listOf("ideas"))))
        val random = Random(1)
        repeat(20_000) {
            val damaged = bytes.copyOf(if (random.nextBoolean()) bytes.size else random.nextInt(bytes.size))
            if (damaged.isNotEmpty()) repeat(random.nextInt(3)) { damaged[random.nextInt(damaged.size)] = random.nextInt().toByte() }
            try {
                TaskLibraryCodec.decode(damaged)
            } catch (_: TaskLibraryFormatException) {
            }
        }
    }

    @Test
    fun publishedSchemaMatchesTheObjectClasses() {
        val generated = ProtoBufSchemaGenerator.generateSchemaText(TaskLibraryObject.serializer().descriptor, "lavanote.tasks.v1")
        val path = System.getProperty("lava.sync.taskSchema") ?: error("lava.sync.taskSchema is not set")
        assertEquals(
            "docs/sync-tasks.proto does not match the object classes. Generated:\n$generated",
            schemaDeclarations(generated),
            schemaDeclarations(File(path).readText()),
        )
    }
}
