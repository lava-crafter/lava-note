// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.library.FolderRootScope
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.NoteBatchFailure
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
        viewModel.selectFolder(RECENT_FOLDER_ID)
        awaitNavigation(viewModel, LibraryBackNavigation.Select(HOME_FOLDER_ID))

        preferences.setHomeLanding(HomeLanding.RECENT_NOTES)
        settleMain()

        assertEquals(RECENT_FOLDER_ID, viewModel.selectedFolderId.value)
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
        viewModel.selectFolder(RECENT_FOLDER_ID)
        awaitNavigation(viewModel, LibraryBackNavigation.Select(null))

        preferences.setHomeLanding(HomeLanding.HOME_FOLDER)
        settleMain()

        assertEquals(RECENT_FOLDER_ID, viewModel.selectedFolderId.value)
        assertEquals(LibraryBackNavigation.Select(null), viewModel.homeBackNavigation.value)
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
            RECENT_FOLDER_ID,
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
        viewModel.openNoteBatch(NoteBatchAction.TRASH)
        viewModel.trashSelectedNotes()
        val state = viewModel.noteSelection.value
        assertEquals(NoteBatchFailure.NOTE_UNAVAILABLE, state.error)
        assertEquals(setOf(Long.MAX_VALUE), state.noteIds)
        assertEquals(NoteBatchAction.TRASH, state.pendingAction)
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
        assertEquals(NoteBatchEvent.Failed(NoteBatchFailure.NOTE_UNAVAILABLE), withTimeout(5_000L) { viewModel.noteBatchEvents.first() })
    }

    private fun createViewModel(): LibraryViewModel = LibraryViewModel(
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
