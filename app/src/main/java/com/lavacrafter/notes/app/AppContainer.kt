// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.data.tasks.upgradeLegacyIdentity
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.LocalActiveBranches
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.DocumentLibraryPdfImportGateway
import com.lavacrafter.notes.library.ExternalPdfOpenCoordinator
import com.lavacrafter.notes.library.LibraryPdfImportCoordinator
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.workspace.WorkspaceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val LAST_SWEEP_KEY = "last_sweep_at"

/** Application-scoped dependencies assembled without a DI framework. */
class AppContainer(context: Context) {
    private val applicationContext = context.applicationContext
    private val database = AppDatabase.getDatabase(applicationContext)
    val noteDao = database.noteDao()
    val targetResolvers = com.lavacrafter.notes.data.tasks.libraryTargetResolvers(noteDao)
    val taskDraftStore = com.lavacrafter.notes.tasks.editor.FileTaskDraftStore(
        java.io.File(applicationContext.noBackupFilesDir, "tasks/drafts"),
        upgradeIdentity = { noteDao.upgradeLegacyIdentity(it) },
    )
    val targetPresentations = com.lavacrafter.notes.references.TargetPresentations(listOf(
        presentation(com.lavacrafter.notes.references.ObjectKinds.NOTE, com.lavacrafter.notes.R.string.reference_kind_note),
        presentation(com.lavacrafter.notes.references.ObjectKinds.FOLDER, com.lavacrafter.notes.R.string.reference_kind_folder),
        // Always missing; still shown as a note or folder that is gone.
        presentation(com.lavacrafter.notes.references.ObjectKinds.LEGACY_NOTE, com.lavacrafter.notes.R.string.reference_kind_note),
        presentation(com.lavacrafter.notes.references.ObjectKinds.LEGACY_FOLDER, com.lavacrafter.notes.R.string.reference_kind_folder),
    ))
    private fun presentation(kind: String, label: Int) = object : com.lavacrafter.notes.references.TargetPresentationAdapter {
        override val kind = kind
        override fun present(target: com.lavacrafter.notes.references.ResolvedTarget) = com.lavacrafter.notes.references.PresentedTarget(
            // The ID of a missing object (a UUID, or a local ID) means nothing to the reader.
            target.title ?: applicationContext.getString(com.lavacrafter.notes.R.string.reference_unknown_title),
            applicationContext.getString(label), target.availability,
        )
    }
    val taskRepository = com.lavacrafter.notes.tasks.domain.TaskRepository(
        com.lavacrafter.notes.data.tasks.RoomTaskStore(database),
        targets = targetResolvers,
    )
    private val localActiveBranches = LocalActiveBranches(
        java.io.File(applicationContext.noBackupFilesDir, LocalActiveBranches.FILE_NAME),
        noteUuid = noteDao::getNoteUuid,
    )
    val targetLifecycle = com.lavacrafter.notes.references.TargetLifecycles(
        listOf(com.lavacrafter.notes.data.tasks.TaskTargetLifecycle(database), localActiveBranches),
    )
    private val workspaceRepository = WorkspaceRepository(database.workspaceDao())
    val taskViewPreferences = com.lavacrafter.notes.tasks.DataStoreTaskViewPreferences(applicationContext)
    private val contentFileStore = NoteContentFileStore(applicationContext)
    val appPreferences = AppPreferences(applicationContext)
    internal val canvasBrushController = CanvasBrushController(CanvasBrushState(), appPreferences)
    val strokeManager = StrokeManager()
    /** The only instance in the process: its per-note locks are what backups and copies wait for. */
    val noteContentRepository = NoteContentRepository(
        applicationContext, strokeManager, pdfSourceInspector = null, localActiveBranches = localActiveBranches,
        noteUuid = noteDao::getNoteUuid,
    )
    private val backupService = NoteLibraryBackupService(
        context = applicationContext,
        database = database,
        fileStore = contentFileStore,
        noteFiles = noteContentRepository,
    )
    val libraryRepository = LibraryRepository(
        noteDao = noteDao,
        contentFileStore = contentFileStore,
        appPreferences = appPreferences,
        database = database,
        targetLifecycle = targetLifecycle,
        noteFiles = noteContentRepository,
    )
    val mathPageStateStore = com.lavacrafter.notes.data.MathPageStateStore(noteContentRepository, workspaceRepository)
    internal val mathInputClient by lazy { com.lavacrafter.notes.math.compute.MathInputClient(applicationContext) }
    internal val mathConstructionSolver by lazy { com.lavacrafter.notes.math.compute.MathConstructionSolver(mathInputClient) }
    internal val mathExactGeometrySolver by lazy { com.lavacrafter.notes.math.compute.MathExactGeometrySolver(mathInputClient) }
    /** No object type is registered yet, so it does nothing. */
    internal val syncCoordinator by lazy { com.lavacrafter.notes.connect.SyncCoordinator.create(applicationContext, emptyList()) }
    val libraryPdfImportCoordinator = LibraryPdfImportCoordinator(
        store = libraryRepository,
        gateway = DocumentLibraryPdfImportGateway(
            branchGateway = noteContentRepository,
            assetImportService = noteContentRepository,
            pageOperations = noteContentRepository,
            previewOperations = noteContentRepository,
        ),
        displayNameForUri = { uri -> com.lavacrafter.notes.data.queryDisplayName(applicationContext, uri) },
    )
    val targetChoiceSources = com.lavacrafter.notes.references.libraryTargetChoices(
        noteDao, libraryPdfImportCoordinator.importingNoteIds,
    )
    val externalPdfOpenCoordinator = ExternalPdfOpenCoordinator(
        libraryRepository = libraryRepository,
        pdfImportCoordinator = libraryPdfImportCoordinator,
    )
    val viewModelFactory = AppViewModelFactory(
        libraryRepository = libraryRepository,
        noteDao = noteDao,
        appPreferences = appPreferences,
        backupService = backupService,
        workspaceRepository = workspaceRepository,
        mathPageStateStore = mathPageStateStore,
        taskRepository = taskRepository,
        taskViewPreferences = taskViewPreferences,
        taskTimeSignals = com.lavacrafter.notes.tasks.taskTimeSignals(applicationContext, taskRepository.time),
        taskDraftStore = taskDraftStore,
        targetResolvers = targetResolvers,
        targetChoiceSources = targetChoiceSources,
        importingNoteIds = libraryPdfImportCoordinator.importingNoteIds,
        targetPresentations = targetPresentations,
        // Outlives the screen that unloaded the note; a cancelled run leaves its marker for the next unload.
        onDocumentUnloaded = { noteId, saved ->
            backgroundScope.launch {
                // The canvas persistence runs on the main thread. If its writes cannot be confirmed,
                // keep the marker: an asset a queued write still references must not be collected.
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { saved() }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Log.w("LavaNote", "Asset GC deferred: canvas writes not confirmed noteId=$noteId", error)
                    return@launch
                }
                noteContentRepository.collectPendingAssetGarbage(noteId)
            }
        },
    )

    private val backgroundScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
        kotlinx.coroutines.CoroutineExceptionHandler { _, error -> Log.e("LavaNote", "Background app task stopped", error) })
    fun startTaskShortcuts() {
        backgroundScope.launch { com.lavacrafter.notes.tasks.shortcuts.observeTaskShortcuts(applicationContext, this@AppContainer) }
    }

    val taskReminders = com.lavacrafter.notes.tasks.reminders.TaskReminderEngine(
        snapshot = taskRepository::snapshot,
        appLeadMinutes = { appPreferences.taskDueReminderLeadMinutes.first() },
        time = taskRepository.time,
        state = com.lavacrafter.notes.tasks.reminders.SharedPreferencesReminderState(applicationContext),
        alarm = com.lavacrafter.notes.tasks.reminders.AlarmManagerReminderAlarm(applicationContext),
        notifications = com.lavacrafter.notes.tasks.reminders.SystemReminderNotifications(applicationContext, taskRepository.time),
    )

    /** Shows due reminders and sets the next alarm whenever tasks or the reminder setting change. */
    fun startTaskReminders() {
        backgroundScope.launch {
            kotlinx.coroutines.flow.combine(taskRepository.observe(), appPreferences.taskDueReminderLeadMinutes) { _, _ -> Unit }.collect {
                // One failed sync must not end the observer; the next change or alarm retries it.
                try { taskReminders.sync() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { Log.e("TaskReminders", "Reminder sync failed", failure) }
            }
        }
    }

    /** Started once per process by [com.lavacrafter.notes.LavaNoteApplication] when the app UI opens; deliberately not part of construction. */
    /**
     * Started once per process by [com.lavacrafter.notes.LavaNoteApplication] when the app UI opens:
     * deletes the legacy files older versions retired, note by note. A note that fails is tried again
     * by the next process.
     */
    fun startRetiredLegacyCleanup() {
        backgroundScope.launch {
            noteDao.getAllNotesSnapshot().forEach { note ->
                try {
                    noteContentRepository.deleteRetiredLegacyFiles(note.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w("AppContainer", "Retired legacy files not deleted noteId=${note.id}", failure)
                }
            }
        }
    }

    fun startRetentionCleanup() {
        val prefs = applicationContext.getSharedPreferences("retention_cleanup", Context.MODE_PRIVATE)
        backgroundScope.launch {
            RetentionCleanup(libraryRepository, taskRepository, taskDraftStore,
                lastSweepAt = { if (prefs.contains(LAST_SWEEP_KEY)) prefs.getLong(LAST_SWEEP_KEY, 0L) else null },
                saveSweepAt = { prefs.edit().putLong(LAST_SWEEP_KEY, it).apply() },
            ).run()
        }
    }

    suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
        try {
            database.libraryStore.transaction { it.publishPreview(noteId, result) }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            Log.e("LavaNote", "Failed to publish preview for noteId=$noteId", error)
        }
    }
}
