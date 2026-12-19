// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.BranchContentMutationCoordinator
import com.lavacrafter.notes.data.BranchMathEmbedStore
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageBranchStore
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteStorageFormat
import com.lavacrafter.notes.data.NoteStorageUpgrade
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PdfSourceInspector
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.CANVAS_PAGE_GAP_DP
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
 * Restores a real backup archive and runs the one-time storage upgrade over it as the app does at start
 * ([NoteStorageUpgrade]), then checks that every branch is in the final format (the upgrade's own check,
 * and the page store agreeing with a repair from its own files), that the marker was written, and that
 * no page changed: every page's metadata, strokes, images and math are compared with what the branch held
 * before, read from a copy of its files. Math an older version saved in document coordinates is placed
 * on its page by the upgrade: on such branches a math difference is reported, not failed.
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

    private val pageGapPx = CANVAS_PAGE_GAP_DP * context.resources.displayMetrics.density

    private class PageDigest(
        val page: PageContentData,
        val strokes: Map<Int, StrokeData>,
        val images: Map<Long, ImageObjectData>,
        val math: Map<Long, MathWidget>,
    )

    /** A branch's pages in order. */
    private class BranchDigest(val pages: List<PageDigest>)

    /** What a note's branches held before the upgrade. */
    private class NoteBefore(
        val branches: List<String>,
        val hadPageStore: Map<String, Boolean>,
        val legacy: Map<String, BranchDigest>,
        val pageStore: Map<String, BranchDigest>,
        val olderParts: Map<String, List<String>>,
    )

    private class Census {
        var notes = 0
        var notesWithoutDirectory = 0
        var branches = 0
        var pageStoreBefore = 0
        var legacyOnlyBefore = 0
        var transactionFilesBefore = 0
        var commitLogBefore = 0
        /** Branches by the kind of older part the upgrade's check found before it ran. */
        val olderPartsBefore = sortedMapOf<String, Int>()
        var pages = 0
        var strokes = 0
        var images = 0
        var math = 0
        var retired = 0
        val manifestVersionsAfter = sortedMapOf<Int, Int>()
        var slowestBranchMillis = 0L
        var upgradeSeconds = 0.0
        val failures = mutableListOf<String>()
        val notices = mutableListOf<String>()
    }

    @Test
    fun theStorageUpgradeBringsEveryBranchOfARealBackupToTheFinalFormatWithNoPageChanged() {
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
        val format = NoteStorageFormat(fileStore)
        format.clear()
        val started = System.nanoTime()
        try {
            val imported = runBlocking {
                FileInputStream(checkNotNull(archive)).buffered(1 shl 20).use { input ->
                    NoteLibraryBackupService(context, database, fileStore).importFrom(input)
                }
            }
            val importSeconds = (System.nanoTime() - started) / 1e9
            census.notices += "imported ${imported.noteCount} notes, ${imported.folderCount} folders, " +
                "${imported.notesWithoutFiles} without files, in %.1f s".format(importSeconds)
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

            // The upgrade as the app runs it at start, each branch timed.
            val repository = NoteContentRepository(context, StrokeManager(), noPdfInspector)
            val upgrade = NoteStorageUpgrade(
                format = format,
                noteIds = { noteIds },
                branchIds = { noteId -> repository.loadNoteBranches(noteId).map { it.branchId } },
                upgradeBranch = { noteId, branchId ->
                    val branchStarted = System.nanoTime()
                    try {
                        repository.upgradeBranchToFinalFormat(noteId, branchId, pageGapPx)
                    } finally {
                        census.slowestBranchMillis = maxOf(census.slowestBranchMillis, (System.nanoTime() - branchStarted) / 1_000_000)
                    }
                },
                checkBranch = { noteId, branchId -> repository.finalFormatProblems(noteId, branchId, pageGapPx) },
                noteExists = { noteId -> fileStore.noteDir(noteId).isDirectory },
            )
            val upgradeStarted = System.nanoTime()
            val upgradeFailures = runBlocking { upgrade.run() }
            census.upgradeSeconds = (System.nanoTime() - upgradeStarted) / 1e9
            upgradeFailures.forEach { census.failures += "note=${it.noteId} branch=${it.branchId}: not upgraded: ${it.reason}" }
            if (!format.isFinal()) census.failures += "the marker was not written"

            before.forEach { (noteId, noteBefore) -> checkAfter(fileStore, noteId, noteBefore, census) }
        } finally {
            database.close()
            val text = report(census, (System.nanoTime() - started) / 1e9)
            println(text)
            reportFile?.let { file ->
                file.parentFile?.mkdirs()
                file.writeText(text)
            }
            fileStore.notesRootDir().deleteRecursively()
            format.clear()
        }
        assertTrue("${census.failures.size} failures, first: ${census.failures.take(5)}", census.failures.isEmpty())
    }

    /** What each branch holds, read from a copy so that reading changes nothing here, and what the check finds. */
    private fun digestBefore(fileStore: NoteContentFileStore, noteId: Long, census: Census): NoteBefore {
        val branches = fileStore.existingBranchIds(noteId).sorted()
        val store = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
        val legacyBefore = mutableMapOf<String, BranchDigest>()
        val pageStoreBefore = mutableMapOf<String, BranchDigest>()
        val hadPageStore = branches.associateWith { store.isActive(noteId, it) }
        branches.forEach { branch ->
            census.branches++
            if (hadPageStore.getValue(branch)) census.pageStoreBefore++ else census.legacyOnlyBefore++
            if (fileStore.branchPageTransactionsDir(noteId, branch).isDirectory) census.transactionFilesBefore++
            if (fileStore.branchPageCommitLogFile(noteId, branch).exists()) census.commitLogBefore++
        }
        val olderParts = mutableMapOf<String, List<String>>()
        withCopy(fileStore, noteId) { copyId ->
            val copyStore = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
            val coordinator = legacyCoordinator(fileStore)
            val copyRepository = NoteContentRepository(context, StrokeManager(), noPdfInspector)
            branches.forEach { branch ->
                val where = "note=$noteId branch=$branch"
                try {
                    legacyBefore[branch] = legacyDigest(coordinator.loadAndReconcile(copyId, branch))
                } catch (failure: Throwable) {
                    // Legacy files are only the reference for a branch without a page store.
                    val message = "$where: legacy files unreadable before: ${describe(failure)}"
                    if (hadPageStore.getValue(branch)) census.notices += message else census.failures += message
                }
                if (hadPageStore.getValue(branch)) {
                    try {
                        pageStoreBefore[branch] = pageStoreDigest(copyStore, copyId, branch)
                    } catch (failure: Throwable) {
                        census.failures += "$where: page store unreadable before: ${describe(failure)}"
                    }
                }
                // The check reads only, but on the copy all the same.
                val parts = runBlocking { copyRepository.finalFormatProblems(copyId, branch, pageGapPx) }
                olderParts[branch] = parts
                parts.map(::kindOf).distinct().forEach { census.olderPartsBefore[it] = (census.olderPartsBefore[it] ?: 0) + 1 }
            }
        }
        return NoteBefore(branches, hadPageStore, legacyBefore, pageStoreBefore, olderParts)
    }

    /** "older log pages/12/g1/strokes.ops" counts as "older log strokes.ops", "legacy file x" as "legacy file". */
    private fun kindOf(part: String): String = when {
        part.startsWith("older log") -> "older log " + part.removePrefix("older log ").substringAfterLast('/')
        part.startsWith("legacy file") -> "legacy file"
        part.startsWith("marker") -> "marker"
        part.startsWith("unreadable") -> "unreadable"
        else -> part
    }

    private fun checkAfter(fileStore: NoteContentFileStore, noteId: Long, before: NoteBefore, census: Census) {
        // In a new process.
        runBlocking {
            val next = NoteContentRepository(context, StrokeManager(), noPdfInspector)
            before.branches.forEach { branch ->
                runCatching { next.readAllPages(noteId, branch) }.onFailure { failure ->
                    census.failures += "note=$noteId branch=$branch: reading again failed: ${describe(failure)}"
                }
                runCatching { next.finalFormatProblems(noteId, branch, pageGapPx) }.fold(
                    onSuccess = { problems -> if (problems.isNotEmpty()) census.failures += "note=$noteId branch=$branch: not final after: $problems" },
                    onFailure = { failure -> census.failures += "note=$noteId branch=$branch: check failed: ${describe(failure)}" },
                )
            }
        }
        val afterStore = BranchPageStore(fileStore, StrokeManager(), ProtoBuf)
        before.branches.forEach { branch ->
            val where = "note=$noteId branch=$branch"
            if (!afterStore.isActive(noteId, branch)) {
                census.failures += "$where: no page store after the upgrade"
                return@forEach
            }
            val retired = fileStore.branchLegacyRetiredDir(noteId, branch).listFiles().orEmpty().map(File::getName)
            if (retired.isNotEmpty()) census.retired++
            val version = afterStore.readManifest(noteId, branch).version
            census.manifestVersionsAfter[version] = (census.manifestVersionsAfter[version] ?: 0) + 1
            if (version != CURRENT_MANIFEST_VERSION) census.failures += "$where: manifest version $version after the upgrade"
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
            // Placing math in document coordinates on its page is what the upgrade does to it.
            // The check does not look at the math of a branch without a page store: its legacy math tells.
            val mathPlaced = "math in document coordinates" in before.olderParts[branch].orEmpty() ||
                (!before.hadPageStore.getValue(branch) &&
                    before.legacy[branch]?.pages.orEmpty().any { page -> page.math.values.any { it.pagePlacement == null } })
            fun record(differences: List<String>) = differences.forEach { difference ->
                if (mathPlaced && difference.contains(" math:")) census.notices += "placed: $difference" else census.failures += difference
            }
            if (before.hadPageStore.getValue(branch)) {
                before.pageStore[branch]?.let { record(compare("$where (page store before → after)", it, after)) }
                // Both were written together until the page store became the only copy; a difference predates the upgrade.
                before.legacy[branch]?.let { legacy ->
                    compare("$where (legacy files before → after)", legacy, after).forEach { census.notices += "pre-existing: $it" }
                }
            } else {
                before.legacy[branch]?.let { record(compare("$where (legacy files before → after)", it, after)) }
            }
        }
        val lab = StorageLab(context, noteId)
        try {
            lab.pageStoreDifferencesFromRepair().forEach { census.failures += "note=$noteId: differs from a repair from its own files: $it" }
        } finally {
            lab.close()
        }
    }

    private fun legacyCoordinator(fileStore: NoteContentFileStore): BranchContentMutationCoordinator {
        val pageMetadata = PageMetadataStore(fileStore, ProtoBuf)
        return BranchContentMutationCoordinator(
            BranchPageContentStore(context, fileStore, pageMetadata, ProtoBuf),
            StrokeBranchStore(fileStore, StrokeManager(), ProtoBuf),
            ImageBranchStore(fileStore, ProtoBuf),
            BranchMathEmbedStore(fileStore, ProtoBuf),
            quarantine = null,
        )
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

    private fun legacyDigest(snapshot: BranchContentMutationCoordinator.Snapshot): BranchDigest {
        val pages = snapshot.pages.sortedBy { it.pageIndex }
        return BranchDigest(
            pages.mapIndexed { index, page ->
                PageDigest(
                    page = page.copy(pageIndex = index),
                    strokes = snapshot.strokes.filter { it.pageId == page.pageId }
                        .associate { it.id to it.copy(pageId = page.pageId, pageIndex = index) },
                    images = snapshot.images.filter { it.pageId == page.pageId }
                        .associate { it.id to it.copy(pageId = page.pageId, pageIndex = index) },
                    math = snapshot.mathWidgets.filter { it.notePageId == page.pageId }.associateBy { it.id },
                )
            },
        )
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
        appendLine("before: page store ${census.pageStoreBefore}, legacy only ${census.legacyOnlyBefore}, " +
            "page_transactions ${census.transactionFilesBefore}, commit.log ${census.commitLogBefore}")
        appendLine("older parts before (branches): ${census.olderPartsBefore}")
        appendLine("upgrade %.1f s, slowest branch ${census.slowestBranchMillis} ms".format(census.upgradeSeconds))
        appendLine("after: pages ${census.pages}, strokes ${census.strokes}, images ${census.images}, math ${census.math}, " +
            "branches with legacy_retired ${census.retired}, manifest versions ${census.manifestVersionsAfter}")
        appendLine("total %.1f s".format(seconds))
        census.notices.filterNot { it.startsWith("pre-existing") }.forEach { appendLine("- $it") }
        appendLine()
        appendLine("## Failures (${census.failures.size})")
        census.failures.forEach { appendLine("- $it") }
        appendLine()
        val preExisting = census.notices.filter { it.startsWith("pre-existing") }
        appendLine("## Legacy files differing from the page store before this version (${preExisting.size})")
        preExisting.forEach { appendLine("- $it") }
    }
}
