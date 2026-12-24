// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.task

import com.lavacrafter.notes.sync.model.compareUnsigned
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber

/** Bytes that are not the canonical encoding of a task library. */
open class TaskLibraryFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A task library that needs format version [format], above the one this app knows. It must be left alone. */
class NewerTaskLibraryFormatException(val format: Int) :
    TaskLibraryFormatException("task library format $format is newer than ${TaskLibraryCodec.FORMAT}")

/**
 * The canonical encoding of the task library: the same content gives the same bytes on every device,
 * because sync compares hashes. Decoding refuses anything it would not have encoded itself.
 */
object TaskLibraryCodec {
    /** The newest format this version writes and reads. */
    const val FORMAT = 1

    /** Orders IDs by their UTF-8 bytes, which every platform can reproduce. */
    val ID_ORDER: Comparator<String> = Comparator { a, b -> compareUnsigned(a.toByteArray(), b.toByteArray()) }

    /** The library as decoding its bytes returns it: everything without an order of its own is sorted. */
    fun normalized(library: TaskLibraryObject): TaskLibraryObject = library.copy(
        format = FORMAT,
        groups = library.groups.map { group -> group.copy(tags = group.tags.sortedDistinct("tag", SyncTag::id)) }
            .sortedDistinct("group", SyncTagGroup::id),
        tasks = library.tasks.map { task ->
            task.copy(
                tagIds = task.tagIds.sortedDistinct("tag of a task") { it },
                links = task.links.sortedDistinct("link", SyncLink::id),
                reminders = task.reminders.sortedDistinct("reminder", SyncReminder::id),
                boardIds = task.boardIds.sortedDistinct("board of a task") { it },
            )
        }.sortedDistinct("task", SyncTask::id),
        boards = library.boards.map { board ->
            board.copy(
                layouts = board.layouts.map { layout ->
                    layout.columns.requireDistinct("column", SyncColumn::tagId)
                    layout.orders.forEach { order -> order.taskIds.requireDistinct("ordered task") { it } }
                    layout.copy(
                        orders = layout.orders.filter { it.taskIds.isNotEmpty() }.sortedDistinct("column order", SyncColumnOrder::columnKey),
                    )
                }.sortedDistinct("layout", SyncBoardLayout::scope),
            )
        }.sortedDistinct("board", SyncBoard::id),
    )

    fun encode(library: TaskLibraryObject): ByteArray =
        ProtoBuf.encodeToByteArray(TaskLibraryObject.serializer(), normalized(library))

    fun decode(bytes: ByteArray): TaskLibraryObject {
        try {
            val format = ProtoBuf.decodeFromByteArray(Format.serializer(), bytes).format
            if (format > FORMAT) throw NewerTaskLibraryFormatException(format)
            if (format < 1) throw TaskLibraryFormatException("task library format $format")
            val library = ProtoBuf.decodeFromByteArray(TaskLibraryObject.serializer(), bytes)
            if (!encode(library).contentEquals(bytes)) throw TaskLibraryFormatException("not in the canonical encoding")
            return library
        } catch (e: IllegalArgumentException) {
            // SerializationException is one too.
            throw TaskLibraryFormatException("malformed task library: ${e.message}", e)
        } catch (e: IndexOutOfBoundsException) {
            // The protobuf library does not check lengths.
            throw TaskLibraryFormatException("cut off task library: ${e.message}", e)
        }
    }

    private fun <T> List<T>.requireDistinct(what: String, id: (T) -> String) {
        val seen = HashSet<String>(size * 2)
        forEach { require(seen.add(id(it))) { "$what ${id(it)} is there twice" } }
    }

    private fun <T> List<T>.sortedDistinct(what: String, id: (T) -> String): List<T> {
        requireDistinct(what, id)
        return sortedWith { a, b -> ID_ORDER.compare(id(a), id(b)) }
    }

    @Serializable
    private class Format(@ProtoNumber(1) val format: Int = 0)
}
