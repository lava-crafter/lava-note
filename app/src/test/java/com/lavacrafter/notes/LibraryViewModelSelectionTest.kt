// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.FolderAddResult
import com.lavacrafter.notes.library.FolderRootScope
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.library.NoteBatchFailure
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryViewModelSelectionTest {
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var preferences: AppPreferences
    private lateinit var notesRoot: File

    @Before
    fun setUp() {
        context = isolatedContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = AppPreferences(context)
        notesRoot = Files.createTempDirectory("library-view-model-notes").toFile()
    }

    @After
    fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    @Test
    fun sessionLandingRemainsHomeAfterPreferenceChanges() = runBlocking {
        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        val viewModel = createViewModel()

        awaitNavigation(viewModel, LibraryBackNavigation.Exit)
        viewModel.selectFolder(TRASH_FOLDER_ID)
        awaitNavigation(viewModel, LibraryBackNavigation.Select(HOME_FOLDER_ID))

        preferences.setHomeLanding(HomeLanding.ALL_NOTES)
        settleMain()

        assertEquals(TRASH_FOLDER_ID, viewModel.selectedFolderId.value)
        assertEquals(
            LibraryBackNavigation.Select(HOME_FOLDER_ID),
            viewModel.homeBackNavigation.value,
        )
    }

    @Test
    fun sessionLandingRemainsAllNotesAfterPreferenceChanges() = runBlocking {
        preferences.setHomeLanding(HomeLanding.ALL_NOTES)
        val viewModel = createViewModel()

        awaitNavigation(viewModel, LibraryBackNavigation.Exit)
        viewModel.selectFolder(TRASH_FOLDER_ID)
        awaitNavigation(viewModel, LibraryBackNavigation.Select(null))

        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        settleMain()

        assertEquals(TRASH_FOLDER_ID, viewModel.selectedFolderId.value)
        assertEquals(LibraryBackNavigation.Select(null), viewModel.homeBackNavigation.value)
    }

    /** Reported as failed, the user would make it again. */
    @Test
    fun aNoteIsMadeAlsoWhenItCannotBeRecordedAsOpened() = runBlocking {
        val stored = object : DataStore<Preferences> {
            override val data = flowOf(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = throw IOException("full")
        }
        preferences = AppPreferences(context, stored)
        val made = createViewModel().createNote("Plan", null).toList()
        assertEquals(listOf("Plan"), made.map { database.noteDao().getNoteById(it)?.title })
    }

    @Test
    fun allNotesIsListedByItsSettingOrAsTheStartPage() = runBlocking {
        suspend fun awaitListed(viewModel: LibraryViewModel, expected: Boolean) = coroutineScope {
            val job = launch(start = CoroutineStart.UNDISPATCHED) { viewModel.showAllNotes.collect {} }
            awaitNavigation(viewModel, LibraryBackNavigation.Exit)
            awaitMain { viewModel.showAllNotes.value == expected }
            job.cancel()
        }
        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        val home = createViewModel()
        awaitListed(home, false)
        preferences.setShowAllNotes(true)
        awaitListed(home, true)

        preferences.setShowAllNotes(false)
        preferences.setHomeLanding(HomeLanding.ALL_NOTES)
        awaitListed(createViewModel(), true)
    }

    @Test
    fun aFolderIsAddedAlsoWhenItsParentCannotBeExpanded() = runBlocking {
        val parent = database.noteDao().insertFolder(FolderEntity(name = "Parent"))
        preferences = AppPreferences(context, object : DataStore<Preferences> {
            override val data = flowOf(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = throw IOException("No space left")
        })
        val result = createViewModel().createFolder("Child", parent)
        assertEquals("Child", database.noteDao().getFolderById((result as FolderAddResult.Added).folderId)?.name)
    }

    @Test
    fun openingAFolderExpandsTheFoldersAboveItAndTheTreeIsRemembered() = runBlocking {
        val dao = database.noteDao()
        val root = dao.insertFolder(FolderEntity(name = "Root"))
        val child = dao.insertFolder(FolderEntity(name = "Child", parentId = root))
        val leaf = dao.insertFolder(FolderEntity(name = "Leaf", parentId = child))
        suspend fun awaitExpanded(viewModel: LibraryViewModel, expected: Set<Long>) = coroutineScope {
            val job = launch(start = CoroutineStart.UNDISPATCHED) { viewModel.expandedFolderIds.collect {} }
            awaitMain { viewModel.expandedFolderIds.value == expected }
            job.cancel()
        }
        val viewModel = createViewModel()
        awaitNavigation(viewModel, LibraryBackNavigation.Exit)
        viewModel.selectFolder(leaf)
        awaitExpanded(viewModel, setOf(root, child))

        // The open folder does not expand it again.
        viewModel.setFolderExpanded(root, false)
        awaitExpanded(viewModel, setOf(child))
        settleMain()
        awaitExpanded(createViewModel(), setOf(child))
    }

    @Test
    fun aNewFolderAndTheMovedOpenFolderShowInTheTree() = runBlocking {
        val dao = database.noteDao()
        val open = dao.insertFolder(FolderEntity(name = "Open"))
        val inside = dao.insertFolder(FolderEntity(name = "Inside", parentId = open))
        val target = dao.insertFolder(FolderEntity(name = "Target"))
        val other = dao.insertFolder(FolderEntity(name = "Other"))
        val viewModel = createViewModel()
        suspend fun awaitExpanded(vararg ids: Long) {
            val uuids = dao.getAllFolders().first().filter { it.id in ids }.mapTo(hashSetOf()) { it.uuid }
            withTimeout(5_000) { while (preferences.expandedFolderUuids.first() != uuids) { settleMain(); delay(10) } }
        }
        viewModel.selectFolder(inside)
        awaitExpanded(open)
        viewModel.addFolder("New", inside)
        awaitExpanded(open, inside)
        viewModel.moveFolder(open, target)
        awaitExpanded(open, inside, target)

        // Moved from another screen, which has its own view model and another folder open.
        val further = dao.insertFolder(FolderEntity(name = "Further"))
        createViewModel().moveFolder(target, further)
        awaitExpanded(open, inside, target, further)

        // A folder that is not open leaves the tree as it is.
        val elsewhere = dao.insertFolder(FolderEntity(name = "Elsewhere"))
        viewModel.moveFolder(other, elsewhere)
        withTimeout(5_000) { while (dao.getAllFolders().first().single { it.id == other }.parentId != elsewhere) { settleMain(); delay(10) } }
        settleMain()
        awaitExpanded(open, inside, target, further)
    }

    @Test
    fun openingTheOpenFolderAgainShowsItInTheTree() = runBlocking {
        val dao = database.noteDao()
        val parent = dao.insertFolder(FolderEntity(name = "Parent"))
        val child = dao.insertFolder(FolderEntity(name = "Child", parentId = parent))
        val uuid = dao.getAllFolders().first().single { it.id == parent }.uuid
        suspend fun awaitExpanded(uuids: Set<String>) =
            withTimeout(5_000) { while (preferences.expandedFolderUuids.first() != uuids) { settleMain(); delay(10) } }
        val viewModel = createViewModel()
        viewModel.selectFolder(child)
        awaitExpanded(setOf(uuid))
        viewModel.setFolderExpanded(parent, false)
        awaitExpanded(emptySet())
        val opening = viewModel.folderOpening.value
        viewModel.selectFolder(child)
        awaitExpanded(setOf(uuid))
        assertTrue(viewModel.folderOpening.value > opening)
    }

    @Test
    fun aDeletedFolderIsForgottenByTheTree() = runBlocking {
        val dao = database.noteDao()
        val kept = dao.insertFolder(FolderEntity(name = "Kept"))
        preferences.updateExpandedFolderUuids { setOf("gone") }
        val viewModel = createViewModel()
        viewModel.setFolderExpanded(kept, true)
        val uuid = dao.getAllFolders().first().single().uuid
        withTimeout(5_000) { while (preferences.expandedFolderUuids.first() != setOf(uuid)) { settleMain(); delay(10) } }
    }

    @Test
    fun rootFolderBackReturnsToAllNotesInsteadOfSessionLanding() = runBlocking {
        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        val rootFolderId = database.noteDao().insertFolder(FolderEntity(name = "Root"))
        val viewModel = createViewModel()

        awaitNavigation(viewModel, LibraryBackNavigation.Exit)
        viewModel.selectFolder(null)
        viewModel.selectFolder(rootFolderId)
        awaitNavigation(viewModel, LibraryBackNavigation.Select(null))

        viewModel.navigateBackInLibrary()

        assertEquals(null, viewModel.selectedFolderId.value)
    }

    @Test
    fun selectedFolderAfterDeletionReturnsHomeForDeletedDescendantFromHome() {
        assertEquals(
            HOME_FOLDER_ID,
            selectedFolderAfterDeletion(
                selectedFolderId = 3L,
                deletedFolderIds = setOf(1L, 2L, 3L),
                folderRootScope = FolderRootScope.HOME_FOLDER,
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionReturnsAllForDeletedDescendantFromAll() {
        assertEquals(
            null,
            selectedFolderAfterDeletion(
                selectedFolderId = 3L,
                deletedFolderIds = setOf(1L, 2L, 3L),
                folderRootScope = FolderRootScope.ALL_NOTES,
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionKeepsUnrelatedSelection() {
        assertEquals(
            9L,
            selectedFolderAfterDeletion(
                selectedFolderId = 9L,
                deletedFolderIds = setOf(1L, 2L, 3L),
                folderRootScope = FolderRootScope.HOME_FOLDER,
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionKeepsNullSelection() {
        assertEquals(
            null,
            selectedFolderAfterDeletion(
                selectedFolderId = null,
                deletedFolderIds = setOf(1L, 2L, 3L),
                folderRootScope = FolderRootScope.HOME_FOLDER,
            ),
        )
    }

    @Test
    fun selectedFolderAfterDeletionKeepsSyntheticSelections() {
        setOf(HOME_FOLDER_ID, RECENT_FOLDER_ID, TRASH_FOLDER_ID).forEach { selection ->
            assertEquals(
                selection,
                selectedFolderAfterDeletion(
                    selectedFolderId = selection,
                    deletedFolderIds = setOf(1L, 2L, 3L),
                    folderRootScope = FolderRootScope.HOME_FOLDER,
                ),
            )
        }
    }

    @Test
    fun initialLandingSelectsTheConfiguredScopeUntilTheUserSelectsOne() {
        assertEquals(
            HOME_FOLDER_ID,
            selectionAfterInitialLanding(
                currentSelection = HOME_FOLDER_ID,
                hasExplicitSelection = false,
                landing = HomeLanding.HOME_FOLDER,
            ),
        )
        assertEquals(
            null,
            selectionAfterInitialLanding(
                currentSelection = HOME_FOLDER_ID,
                hasExplicitSelection = false,
                landing = HomeLanding.ALL_NOTES,
            ),
        )
        assertEquals(
            HOME_FOLDER_ID,
            selectionAfterInitialLanding(
                currentSelection = HOME_FOLDER_ID,
                hasExplicitSelection = false,
                landing = HomeLanding.RECENT_NOTES,
            ),
        )
        assertEquals(
            42L,
            selectionAfterInitialLanding(
                currentSelection = 42L,
                hasExplicitSelection = true,
                landing = HomeLanding.RECENT_NOTES,
            ),
        )
    }

    @Test
    fun recentShowsRecentOnlyAndLeavesBackToTheNavigation() = runBlocking {
        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        val viewModel = createViewModel(LibraryRoot.Recent)
        settleMain()
        assertEquals(RECENT_FOLDER_ID, viewModel.selectedFolderId.value)
        assertEquals(LibraryBackNavigation.Exit, viewModel.homeBackNavigation.value)
        viewModel.returnToRoot()
        assertEquals(RECENT_FOLDER_ID, viewModel.selectedFolderId.value)
    }

    @Test
    fun homeWithTheRecentNotesSettingStartsAtHomeFolder() = runBlocking {
        preferences.setHomeLanding(HomeLanding.RECENT_NOTES)
        val viewModel = createViewModel()
        awaitNavigation(viewModel, LibraryBackNavigation.Exit)
        assertEquals(HOME_FOLDER_ID, viewModel.selectedFolderId.value)
    }

    @Test
    fun homeReturnsToItsRootWhenSelectedAgain() = runBlocking {
        preferences.setHomeLanding(HomeLanding.ALL_NOTES)
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Root"))
        val viewModel = createViewModel()
        awaitNavigation(viewModel, LibraryBackNavigation.Exit)
        viewModel.selectFolder(folderId)
        viewModel.returnToRoot()
        assertEquals(null, viewModel.selectedFolderId.value)
    }

    @Test
    fun aTaskFolderStartsAtItsFolderAndReturnsThere() = runBlocking {
        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Root"))
        val childId = database.noteDao().insertFolder(FolderEntity(name = "Child", parentId = folderId))
        val viewModel = createViewModel(LibraryRoot.Folder(folderId))
        settleMain()
        // The setting does not move it away from the folder it was opened for.
        assertEquals(folderId, viewModel.selectedFolderId.value)
        viewModel.selectFolder(childId)
        viewModel.returnToRoot()
        assertEquals(folderId, viewModel.selectedFolderId.value)
    }

    @Test
    fun noteSelectionSurvivesRecreatedRouteAndResetsWhenScopeChanges() {
        val viewModel = createViewModel()
        viewModel.syncNoteSelectionScope(HOME_FOLDER_ID, "")
        viewModel.startNoteSelection(setOf(1L, 2L))
        viewModel.syncNoteSelectionScope(HOME_FOLDER_ID, "")
        assertEquals(setOf(1L, 2L), viewModel.noteSelection.value.noteIds)
        viewModel.retainSelectableNotes(setOf(2L, 3L))
        assertEquals(setOf(2L), viewModel.noteSelection.value.noteIds)
        viewModel.syncNoteSelectionScope(HOME_FOLDER_ID, "query")
        assertEquals(NoteSelectionState(), viewModel.noteSelection.value)
    }

    @Test
    fun failedBatchKeepsSelectionAndShowsTypedErrorInSameScope() = runBlocking {
        val viewModel = createViewModel()
        viewModel.syncNoteSelectionScope(HOME_FOLDER_ID, "")
        viewModel.startNoteSelection(setOf(Long.MAX_VALUE))
        viewModel.setChoosingDestination(true)
        viewModel.trashSelectedNotes()
        val state = viewModel.noteSelection.value
        assertEquals(NoteBatchFailure.NOTE_UNAVAILABLE, state.error)
        assertEquals(setOf(Long.MAX_VALUE), state.noteIds)
        assertEquals(true, state.choosingDestination)
        assertEquals(false, state.busy)
    }

    @Test
    fun batchFailingAfterScopeChangeIsReportedAsEventInsteadOfStaleError() = runBlocking {
        val viewModel = createViewModel()
        viewModel.syncNoteSelectionScope(HOME_FOLDER_ID, "")
        viewModel.startNoteSelection(setOf(Long.MAX_VALUE))
        val batch = launch(start = CoroutineStart.UNDISPATCHED) { viewModel.trashSelectedNotes() }
        assertEquals(true, viewModel.noteSelection.value.busy)
        viewModel.syncNoteSelectionScope(RECENT_FOLDER_ID, "")
        batch.join()
        assertEquals(NoteSelectionState(), viewModel.noteSelection.value)
        assertEquals(LibraryMessage.NotesFailed(NoteBatchFailure.NOTE_UNAVAILABLE), withTimeout(5_000L) { viewModel.messages.first() })
    }

    @Test
    fun undoingADeletedOpenFolderOpensItAgain() = runBlocking {
        val dao = database.noteDao()
        val parent = dao.insertFolder(FolderEntity(name = "Parent"))
        val child = dao.insertFolder(FolderEntity(name = "Child", parentId = parent))
        val viewModel = createViewModel()
        viewModel.selectFolder(child)
        viewModel.deleteFolder(requireNotNull(dao.getFolderById(parent)))
        awaitMain { viewModel.selectedFolderId.value == HOME_FOLDER_ID }
        awaitMain { viewModel.trashFolders.value.size == 2 }
        val done = withTimeout(5_000L) { viewModel.messages.first() } as LibraryMessage.Done
        assertEquals(LibraryAction.TRASH_FOLDER, done.action)

        viewModel.undo(done)
        awaitMain { viewModel.selectedFolderId.value == child }
        assertEquals(null, dao.getFolderById(parent)?.deletedAt)

        viewModel.undo(done)
        settleMain()
        assertEquals("a second undo", LibraryMessage.NothingUndone, withTimeout(5_000L) { viewModel.messages.first() })
    }

    @Test
    fun aMoveThatWouldGetTooDeepSaysSo() = runBlocking {
        val dao = database.noteDao()
        var deepest: Long? = null
        repeat(10) { level -> deepest = dao.insertFolder(FolderEntity(name = "Level $level", parentId = deepest)) }
        val folder = dao.insertFolder(FolderEntity(name = "Folder"))
        val viewModel = createViewModel()
        viewModel.moveFolder(folder, deepest)
        settleMain()
        assertEquals(LibraryMessage.FolderNotMoved, withTimeout(5_000L) { viewModel.messages.first() })
        assertEquals(null, dao.getFolderById(folder)?.parentId)
    }

    private fun createViewModel(root: LibraryRoot = LibraryRoot.Home): LibraryViewModel = LibraryViewModel(
        root = root,
        repository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = NoteContentFileStore(context, notesRoot),
            appPreferences = preferences,
            database = database,
            targetLifecycle = TaskTargetLifecycle(database),
        ),
        appPreferences = preferences,
    )

    private suspend fun awaitMain(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                shadowOf(Looper.getMainLooper()).idleFor(50L, TimeUnit.MILLISECONDS)
                delay(1L)
            }
        }
    }

    private suspend fun awaitNavigation(
        viewModel: LibraryViewModel,
        expected: LibraryBackNavigation,
    ) = coroutineScope {
        val awaitingNavigation = async(start = CoroutineStart.UNDISPATCHED) {
            viewModel.homeBackNavigation.first { it == expected }
        }
        awaitMain { awaitingNavigation.isCompleted }
        awaitingNavigation.await()
    }

    private suspend fun settleMain() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(25L)
        }
    }

    private fun isolatedContext(): Context {
        val base = RuntimeEnvironment.getApplication()
        return object : ContextWrapper(base) {
            private val dataStoreFiles = File(base.cacheDir, "library-view-model-${UUID.randomUUID()}")
                .apply(File::mkdirs)

            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = dataStoreFiles
        }
    }
}
