// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PdfSourceInspector
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Restores a real backup archive (version 5) and opens every branch of it as the app does, then checks
 * that nothing changed and nothing was repaired: every page's metadata, strokes, images and math are
 * compared with what the branch held before, read from a copy of its files; no note gained a
 * `quarantine/` entry; every page store agrees with a repair from its own files.
 *
 * Skipped unless an archive is given: `./gradlew testDebugUnitTest --rerun
 * --tests '*RealBackupRehearsalTest' -PrehearsalZip=<archive> [-PrehearsalReport=<file>]`. The
 * report names notes, branches, pages and items by ID and differing fields by name, never their
 * content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class RealBackupRehearsalTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** `BranchPageStore.MANIFEST_VERSION`, which is private: every manifest is written at it. */
    private val CURRENT_MANIFEST_VERSION = 2

    /** A real PDF cannot be inspected on the host (Pdfium is device-only); no write here imports one. */
    private val noPdfInspector = PdfSourceInspector { null }

    private class PageDigest(
        val page: PageContentData,
        val strokes: Map<Int, StrokeData>,
        val images: Map<Long, ImageObjectData>,
        val math: Map<Long, MathWidget>,
    )

    /** A branch's pages in order. */
    private class BranchDigest(val pages: List<PageDigest>)

    private class Census {
        var notes = 0
        var notesWithoutDirectory = 0
        var branches = 0
        var pages = 0
        var strokes = 0
        var images = 0
        var math = 0
        val manifestVersions = sortedMapOf<Int, Int>()
        var openSeconds = 0.0
        var slowestBranchMillis = 0L
        val failures = mutableListOf<String>()
        val notices = mutableListOf<String>()
    }

    @Test
    fun everyBranchOfARealBackupOpensWithNothingChangedOrRepaired() {
        val archive = System.getProperty("lava.rehearsalZip")?.takeIf(String::isNotBlank)
        assumeTrue("no archive given (-PrehearsalZip=<file>)", archive != null)
        val reportFile = System.getProperty("lava.rehearsalReport")?.takeIf(String::isNotBlank)?.let(::File)
        val census = Census()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
            })
            .build()
        val fileStore = NoteContentFileStore(context)
        val started = System.nanoTime()
        try {
            val imported = runBlocking {
                FileInputStream(checkNotNull(archive)).buffered(1 shl 20).use { input ->
                    NoteLibraryBackupService(context, database, fileStore).importFrom(input)
                }
            }
            census.notices += "imported ${imported.noteCount} notes, ${imported.folderCount} folders, " +
                "${imported.notesWithoutFiles} without files, in %.1f s".format((System.nanoTime() - started) / 1e9)
            val noteIds = runBlocking { database.noteDao().getAllNotesSnapshot() }.map { it.id }.sorted()
            val before = noteIds.mapNotNull { noteId ->
                census.notes++
                if (!fileStore.noteDir(noteId).isDirectory) {
                    census.notesWithoutDirectory++
                    null
                } else {
                    noteId to digestBefore(fileStore, noteId, census)
                }
            }.toMap()

            // Every branch opened as the app opens it, each timed.
            val repository = NoteContentRepository(context, StrokeManager(), noPdfInspector)
            val openStarted = System.nanoTime()
            runBlocking {
                before.forEach { (noteId, branches) ->
                    branches.keys.forEach { branch ->
                        val branchStarted = System.nanoTime()
                        runCatching { repository.readAllPages(noteId, branch) }.onFailure { failure ->
                            census.failures += "note=$noteId branch=$branch: opening failed: ${describe(failure)}"
                        }
                        census.slowestBranchMillis = maxOf(census.slowestBranchMillis, (System.nanoTime() - branchStarted) / 1_000_000)
                    }
                }
            }
            census.openSeconds = (System.nanoTime() - openStarted) / 1e9

            before.forEach { (noteId, branches) -> checkAfter(fileStore, noteId, branches, census) }
        } finally {
            database.close()
            val text = report(census, (System.nanoTime() - started) / 1e9)
            println(text)
            reportFile?.let { file ->
                file.parentFile?.mkdirs()
                file.writeText(text)
            }
            fileStore.notesRootDir().deleteRecursively()
        }
        assertTrue("${census.failures.size} failures, first: ${census.failures.take(5)}", census.failures.isEmpty())
    }

    /** What each branch holds, read from a copy so that reading changes nothing here. */
    private fun digestBefore(fileStore: NoteContentFileStore, noteId: Long, census: Census): Map<String, BranchDigest?> {
        val branches = fileStore.existingBranchIds(noteId).sorted()
        census.branches += branches.size
        return withCopy(fileStore, noteId) { copyId ->
            val copyStore = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
            branches.associateWith { branch ->
                try {
                    pageStoreDigest(copyStore, copyId, branch)
                } catch (failure: Throwable) {
                    census.failures += "note=$noteId branch=$branch: page store unreadable before: ${describe(failure)}"
                    null
                }
            }
        }
    }

    private fun checkAfter(fileStore: NoteContentFileStore, noteId: Long, before: Map<String, BranchDigest?>, census: Census) {
        fileStore.noteDir(noteId).resolve("quarantine").list().orEmpty().forEach { entry ->
            census.failures += "note=$noteId: quarantined $entry"
        }
        val afterStore = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
        before.forEach { (branch, digest) ->
            val where = "note=$noteId branch=$branch"
            val version = afterStore.readManifest(noteId, branch).version
            census.manifestVersions[version] = (census.manifestVersions[version] ?: 0) + 1
            if (version != CURRENT_MANIFEST_VERSION) census.failures += "$where: manifest version $version"
            val after = try {
                pageStoreDigest(afterStore, noteId, branch)
            } catch (failure: Throwable) {
                census.failures += "$where: page store unreadable after: ${describe(failure)}"
                return@forEach
            }
            census.pages += after.pages.size
            census.strokes += after.pages.sumOf { it.strokes.size }
            census.images += after.pages.sumOf { it.images.size }
            census.math += after.pages.sumOf { it.math.size }
            digest?.let { census.failures += compare("$where (before → after opening)", it, after) }
        }
        val lab = StorageLab(context, noteId)
        try {
            lab.pageStoreDifferencesFromRepair().forEach { census.failures += "note=$noteId: differs from a repair from its own files: $it" }
        } finally {
            lab.close()
        }
    }

    private fun <T> withCopy(fileStore: NoteContentFileStore, noteId: Long, block: (Long) -> T): T {
        val copyId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        val copyDir = fileStore.noteDir(copyId)
        try {
            fileStore.noteDir(noteId).copyRecursively(copyDir, overwrite = true)
            return block(copyId)
        } finally {
            copyDir.deleteRecursively()
        }
    }

    private fun pageStoreDigest(store: BranchPageStore, noteId: Long, branch: String): BranchDigest {
        val data = store.readAggregateData(noteId, branch)
        return BranchDigest(
            data.pages.sortedBy { it.page.pageIndex }.mapIndexed { index, read ->
                PageDigest(
                    page = read.page.copy(pageIndex = index),
                    strokes = read.strokes.associate { it.id to it.copy(pageId = read.page.pageId, pageIndex = index) },
                    images = read.imageObjects.associate { it.id to it.copy(pageId = read.page.pageId, pageIndex = index) },
                    math = read.mathWidgets.associateBy { it.id },
                )
            },
        )
    }

    /** Differences by page and item ID, with the names of the fields that differ. */
    private fun compare(where: String, before: BranchDigest, after: BranchDigest): List<String> {
        val out = mutableListOf<String>()
        val beforeIds = before.pages.map { it.page.pageId }
        val afterIds = after.pages.map { it.page.pageId }
        if (beforeIds != afterIds) {
            out += "$where: page list ${beforeIds.size} → ${afterIds.size} pages, " +
                "missing ${(beforeIds - afterIds.toSet()).take(10)}, added ${(afterIds - beforeIds.toSet()).take(10)}, " +
                "same set in another order: ${beforeIds.toSet() == afterIds.toSet()}"
        }
        val afterById = after.pages.associateBy { it.page.pageId }
        before.pages.forEach { page ->
            val other = afterById[page.page.pageId] ?: return@forEach
            val at = "$where page=${page.page.pageId}"
            fieldsThatDiffer(page.page, other.page).takeIf { it.isNotEmpty() }?.let { out += "$at: page metadata differs in $it" }
            out += compareItems("$at strokes", page.strokes, other.strokes)
            out += compareItems("$at images", page.images, other.images)
            out += compareItems("$at math", page.math, other.math)
        }
        return out
    }

    private fun <K, V : Any> compareItems(where: String, before: Map<K, V>, after: Map<K, V>): List<String> {
        val out = mutableListOf<String>()
        val missing = before.keys - after.keys
        val added = after.keys - before.keys
        if (missing.isNotEmpty() || added.isNotEmpty()) {
            out += "$where: ${before.size} → ${after.size}, missing ${missing.take(10)}, added ${added.take(10)}"
        }
        val changed = before.keys.intersect(after.keys).mapNotNull { id ->
            fieldsThatDiffer(before.getValue(id), after.getValue(id)).takeIf { it.isNotEmpty() }?.let { id to it }
        }
        if (changed.isNotEmpty()) {
            out += "$where: ${changed.size} changed, fields ${changed.flatMap { it.second }.toSortedSet()}, e.g. ${changed.take(5).map { it.first }}"
        }
        return out
    }

    private fun fieldsThatDiffer(a: Any, b: Any): List<String> {
        if (a == b) return emptyList()
        val fields = generateSequence(a.javaClass as Class<*>) { it.superclass }.takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .toList()
        return fields.filter { field ->
            field.isAccessible = true
            field.get(a) != field.get(b)
        }.map { it.name }.ifEmpty { listOf("<equals>") }
    }

    private fun describe(failure: Throwable): String = "${failure::class.qualifiedName}: ${failure.message?.take(300)}"

    private fun report(census: Census, seconds: Double): String = buildString {
        appendLine("# Real backup rehearsal")
        appendLine()
        appendLine("notes ${census.notes} (without directory ${census.notesWithoutDirectory}), branches ${census.branches}")
        appendLine("opened in %.1f s, slowest branch ${census.slowestBranchMillis} ms".format(census.openSeconds))
        appendLine("pages ${census.pages}, strokes ${census.strokes}, images ${census.images}, math ${census.math}, " +
            "manifest versions ${census.manifestVersions}")
        appendLine("total %.1f s".format(seconds))
        census.notices.forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Failures (${census.failures.size})")
        census.failures.forEach { appendLine("- $it") }
    }
}
