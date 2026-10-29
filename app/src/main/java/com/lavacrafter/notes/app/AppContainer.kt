package com.lavacrafter.notes.app

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.publishPreview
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
import kotlinx.coroutines.launch

/** Application-scoped dependencies assembled without a DI framework. */
class AppContainer(context: Context) {
    private val applicationContext = context.applicationContext
    private val database = AppDatabase.getDatabase(applicationContext)
    val noteDao = database.noteDao()
    val targetResolvers = com.lavacrafter.notes.data.tasks.libraryTargetResolvers(noteDao)
    val taskDraftStore = com.lavacrafter.notes.tasks.editor.FileTaskDraftStore(
        java.io.File(applicationContext.noBackupFilesDir, "tasks/drafts"),
    )
    val targetChoiceSources = com.lavacrafter.notes.references.libraryTargetChoices(noteDao)
    val targetPresentations = com.lavacrafter.notes.references.TargetPresentations(listOf(
        presentation(com.lavacrafter.notes.references.ObjectKinds.NOTE, com.lavacrafter.notes.R.string.reference_kind_note),
        presentation(com.lavacrafter.notes.references.ObjectKinds.FOLDER, com.lavacrafter.notes.R.string.reference_kind_folder),
    ))
    private fun presentation(kind: String, label: Int) = object : com.lavacrafter.notes.references.TargetPresentationAdapter {
        override val kind = kind
        override fun present(target: com.lavacrafter.notes.references.ResolvedTarget) = com.lavacrafter.notes.references.PresentedTarget(
            target.title ?: target.identity.id, applicationContext.getString(label), target.availability,
        )
    }
    val taskRepository = com.lavacrafter.notes.tasks.domain.TaskRepository(
        com.lavacrafter.notes.data.tasks.RoomTaskStore(database),
        targets = targetResolvers,
    )
    val targetLifecycle = com.lavacrafter.notes.references.TargetLifecycles(
        listOf(com.lavacrafter.notes.data.tasks.TaskTargetLifecycle(database)),
    )
    private val workspaceRepository = WorkspaceRepository(database.workspaceDao())
    val taskViewPreferences = com.lavacrafter.notes.tasks.DataStoreTaskViewPreferences(applicationContext)
    private val contentFileStore = NoteContentFileStore(applicationContext)
    val appPreferences = AppPreferences(applicationContext)
    internal val canvasBrushController = CanvasBrushController(CanvasBrushState(), appPreferences)
    private val backupService = NoteLibraryBackupService(
        context = applicationContext,
        database = database,
        fileStore = contentFileStore,
    )
    private val libraryRepository = LibraryRepository(
        noteDao = noteDao,
        contentFileStore = contentFileStore,
        appPreferences = appPreferences,
        database = database,
        targetLifecycle = targetLifecycle,
    )

    val strokeManager = StrokeManager()
    val noteContentRepository = NoteContentRepository(applicationContext, strokeManager)
    val mathPageStateStore = com.lavacrafter.notes.data.MathPageStateStore(noteContentRepository, workspaceRepository)
    val libraryPdfImportCoordinator = LibraryPdfImportCoordinator(
        store = libraryRepository,
        gateway = DocumentLibraryPdfImportGateway(
            branchGateway = noteContentRepository,
            assetImportService = noteContentRepository,
            pageOperations = noteContentRepository,
            previewOperations = noteContentRepository,
        ),
        displayNameForUri = { uri ->
            runCatching {
                applicationContext.contentResolver.query(
                    uri,
                    arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val displayNameColumn = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    cursor.takeIf { displayNameColumn >= 0 && it.moveToFirst() }
                        ?.getString(displayNameColumn)
                }
            }.getOrNull()
        },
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
        targetPresentations = targetPresentations,
    )

    private val shortcutScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
        kotlinx.coroutines.CoroutineExceptionHandler { _, error -> Log.e("LavaNote", "Task shortcut observer stopped", error) })
    fun startTaskShortcuts() {
        shortcutScope.launch { com.lavacrafter.notes.tasks.shortcuts.observeTaskShortcuts(applicationContext, this@AppContainer) }
    }

    private val cleanupScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
        kotlinx.coroutines.CoroutineExceptionHandler { _, error -> Log.e("LavaNote", "Retention cleanup stopped", error) })
    fun startRetentionCleanup() {
        cleanupScope.launch { RetentionCleanup(libraryRepository, taskRepository, taskDraftStore).run() }
    }

    suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
        try {
            noteDao.publishPreview(noteId, result)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            Log.e("LavaNote", "Failed to publish preview for noteId=$noteId", error)
        }
    }
}
