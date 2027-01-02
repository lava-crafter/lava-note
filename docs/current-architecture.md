# Current Architecture

This document describes the implemented architecture. This file and the production
code are the source of truth for current ownership.

## Application shell

The app requires Android 7.0 (API 24) or newer, with compileSdk 37.2 and targetSdk 37.

The Debug-only `pluginpoc` entry verifies an independent math compute APK using the sibling
`lava_plugin_api` composite build. Native editing, IME, gestures and graph drawing remain in
the host; the plugin returns bounded sample batches through FD. It uses a separate test
document and does not replace the production math workspace. Release/Profile do not include
the PoC entry or its API dependency.

The project currently ships as one Android `:app` module. A second module, `:sync`, is a
plain Kotlin/JVM library with the sync protocol and engine ([sync-protocol.md](./sync-protocol.md));
`:app` depends on it and implements its state store (`data/sync/`, stored as described in
[storage-format.md](./storage-format.md#sync-state)), its connection to other devices
([Sync transport](#sync-transport)), the conversion of notes to sync objects
([sync-objects.md](./sync-objects.md)) and the encoding, merging and writing of the task library
([sync-tasks.md](./sync-tasks.md)). No object type is registered yet, so nothing syncs. `MainActivity` hosts the
Compose application; canvas sessions create the AndroidX Ink backend when needed.

Navigation has four top-level destinations, recent, home, tasks and settings, and two destinations
opened on top of them:

```text
recent | home | tasks | settings          top level, each with its own back stack
tasks or workspace -> task folder         a library folder opened from a task
recent, home, tasks or task folder -> workspace -> canvas or math page per pane
```

At 600dp and wider `AppNavigationChrome` shows a navigation rail at the start, with recent, home
and tasks at the top and settings at the bottom. Narrower windows show a bottom bar with the three,
and the top-level screens put settings at their top end. Neither shows in the workspace. The chrome
sits outside the screens, so it stays still while they switch. The app opens on recent when the
default home setting is Recent Notes and on home otherwise; that destination is the start
destination.

The destinations are `AppKey` keys. Each top-level destination (`TopLevel`) has its own Navigation 3
back stack (`NavBackStack<AppKey>`) starting at its root, which never leaves it. Every navigation
goes through `AppNavigator`. Selecting a top-level destination shows its stack as it was left;
selecting the one already shown goes back to its root and its screen back to its start. The display
shows the start destination's stack followed by the current destination's: back from the root of
another destination goes to the start destination, and back at the start destination's root leaves
the app. A screen can register a leave guard for its destination: Tasks closes an open editor,
saving it or keeping the draft, before another destination is selected. A shortcut, widget, tile
or reminder opens Tasks at its root without the guard.

A destination appears at most once across all stacks: opening one that is already on a stack moves
it to the top of the current stack with its state. A task folder moved this way goes back to the
folder it was opened for. `AppNavHost` shows the stacks through `LavaNavDisplay`, which decorates
the keys of all stacks together and shows only the displayed ones. Each entry keeps its saved state
and ViewModel store while its key is on any stack, also when its destination is not shown or its
key moves to another stack. The stacks and the top-level state are saved with their serializers, so
they survive process death. Switching top-level destinations fades one screen over the other,
which stays opaque below it; the workspace switches in and out without animation, and the back gesture uses the back transition. The workspace is one
destination; its tabs and panes are `WorkspaceViewModel` state.

Dependencies are assembled manually. There is no Hilt or Koin container.
`AppContainer` owns application-scoped dependencies and `AppViewModelFactory`
injects them into root and route-level ViewModels.

## Library metadata

Room owns folder and note metadata through `AppDatabase` and `NoteDao`. This
includes title, folder, deletion state, preview path, and legacy/default canvas
dimensions. Heavy note content is not stored in Room.

App code writes this metadata through `LibraryStore.transaction`, except the canvas size cache.
It hands each transaction's net row changes to its listeners before the commit, and keeps the
modification times of folders and notes and the sync marks: whether a folder syncs, does not, or
follows its parent, and whether the library root syncs (by default it does not). Nothing reads the
marks yet. See [storage-format.md](storage-format.md).

`LibraryRepository` centralizes folder/note queries, note initialization,
copy/move/delete operations, and is shared by the home and workspace library
ViewModels.

Retention is fixed at seven days and not configurable. `RetentionCleanup` runs once
in the background per process, started by `MainActivity` (never by a widget or tile
process that only builds `AppContainer`). It permanently deletes note and
folder Trash (`LibraryRepository.purgeExpiredTrash`), task Trash
(`TaskRepository.purgeTrashedBefore`) and task drafts (`TaskDraftStore.purgeOlderThan`).
A folder tree is deleted only when every folder and note in it has expired, and each
candidate is re-read and re-checked inside its own transaction; folders and notes trashed
in the same batch as a surviving parent folder are left to that folder. Drafts carry no
timestamp, so their file `lastModified` is the age; drafts expire
whether or not they hold unsaved edits, and drafts of open editors are kept. File cleanup that
failed after the rows were removed is retried once in the same sweep, and note directories
with no note that nothing touched since the cutoff are removed. The cutoff clock may advance
at most one day past the previous sweep (persisted in the `retention_cleanup` preferences),
and a clock that moved backwards skips the sweep, so a wrong device clock cannot expire
everything at once. Each step fails independently. The task Trash view shows the same retention notice as the library.

DataStore-backed `AppPreferences` owns app preferences, brush settings, toolbar
configuration, and the remembered workspace back action.

`AppContainer` owns one `CanvasBrushController` and its shared `CanvasBrushState`.
All canvas pane sessions use that same brush state. `WorkspaceRoute` binds loading
and persistence once, so opening or disposing a pane does not reload or save brush
preferences. Leaving the workspace flushes the current shared settings.

## Task reminders

`tasks/reminders/TaskReminderEngine` shows task reminders as notifications. A task has a due
reminder, at the app's lead (`AppPreferences.taskDueReminderLeadMinutes`, one hour by default,
`-1` for off) unless the task sets its own, and any number of reminders the user set, each with
an optional message. A task with only a date is reminded at 9:00 on its due date, or whole days
before it for a lead of a day or more. Completed tasks and tasks in Trash have no reminders.
`TaskReminderPlanner` derives every reminder from the task snapshot; nothing about a reminder
having been shown is stored per reminder.

The engine instead keeps the time it has shown reminders through, with any snoozed reminders,
in the device-local `task_reminders` preferences. Each `sync()` shows the reminders after that
time and up to now (at most a day old), moves the time to now, cancels notifications whose
reminder is gone (the task was completed, deleted or moved, or the reminder removed) and sets one
`AlarmManager` alarm for the next reminder. The alarm is exact when the user allows alarms and
reminders (always below Android 12) and inexact otherwise; a late alarm still shows what it was
set for. A reminder set for a time before the last sync is never shown, and a clock moved
backwards moves the shown-through time back with it.

`AppContainer.startTaskReminders()`, started with the container, syncs whenever tasks or the app
lead change. `TaskReminderReceiver` (the alarm) and `TaskReminderSystemReceiver` (boot, app
update, time and time zone changes, and a change of the exact alarm permission) sync too.
Notifications are posted only while the app may show them; the settings screen shows when
notifications or exact alarms are not allowed, and the task editor asks for the notification
permission when the first reminder is set. Due reminders and set reminders have separate
notification channels.

Tapping a reminder opens the task board through the same path as the recent board shortcut
(`TaskOpenRequest` from `MainActivity` to `AppNavHost`, which first flushes open editors and then
calls `AppNavigator.openTasks`), with
the task's ID: `TasksViewModel.openRecentBoard` opens the task's editor on the recent board when
the task is on it and on the global board otherwise, and says so when the task is gone or in
Trash. The notification's Done button completes the task through `TaskRepository.complete`;
its snooze button hides the reminder and shows it again ten minutes later.

## Workspace

`WorkspaceController` is the tab, pane, split-layout, focus, and per-pane view
state state machine. `WorkspaceViewModel` publishes controller state and handles
Android-facing concerns such as note title loading and saved preferences.

`WorkspaceRoute` hosts one active canvas or math page per visible pane through
focused layout, pane, tab, drag, and back-handler composables. Runtime document
and pane sessions live in `WorkspaceSessionRegistry`, outside the pure
`WorkspaceState`/`WorkspaceController` model.

Retained documents have explicit `Active`, `Idle`, `Evicting`, and `Unloaded`
states. Active panes, writing, selection, dirty journal work, undo/redo, export,
and load jobs pin a document. Memory-class limits and Android memory pressure
evict unpinned idle documents by LRU only after the journal barrier; viewport and
branch identity remain in lightweight workspace state.

## Canvas runtime

`CanvasScreen` is the Compose coordinator. It creates or connects these major
boundaries:

- `CanvasSession` for document, persistence, history, viewport, page, branch,
  image, math, PDF, selection, brush, and input controllers.
- `CanvasSurfaceLayer` for Android drawing views and low-latency input overlays.
- `CanvasOverlayLayer` and toolbar/dialog layers for Compose chrome.
- `CanvasDocumentLoadCoordinator` for retained/shared loading.
- `CanvasLifecyclePersistenceBridge` for pause, stop, back, and disposal flushes.

High-frequency stylus and viewport state is mutable session state by design. It
must not be converted to a Flow emission per pointer sample.

## Note storage ownership

Room stores metadata. `NoteContentFileStore` owns note-local paths. The current
layout is:

```text
notes/<noteId>/
  branches.bin
  page_id_allocator.bin
  page_defaults.bin
  preview.png
  math/
    math_snapshot.bin
  pdf/
  images/
  branches/<branchId>/
    manifest.bin
    pages/<pageId>/g<generation>/...
    global/g<generation>/...
    commit.log
```

Ownership rules:

- Branch metadata is note-level.
- Ordered note pages, strokes, image placements, and note-page math embeds are
  branch-owned.
- Math workspaces and math workspace pages are note-owned shared source data.
- PDF and image binaries are immutable note-owned assets referenced by branches.
- Page IDs are stable within a note; page indexes are current visual order only.
- `BranchPageStore` publishes the page manifest and independently readable
  stable-page-ID shards. A generation/manifest publication protocol and committed
  transaction records cover compaction and cross-page crash recovery. The page
  store is the only copy of a branch; older formats are no longer read (see
  [storage-format.md](storage-format.md#older-formats)). Damage is repaired from the page
  store's own files, and the canvas asks first when the page list itself is
  unreadable (see [storage-format.md](storage-format.md#damage-and-quarantine)).
- Page-list changes (inserting, moving and deleting pages, PDF imports, saving the
  whole list) start from the page store's list and write only the manifest.

`NoteContentRepository` implements the broad compatibility-facing
`DocumentSource` API and coordinates the smaller stores. New persistence work
should be added to a focused store or service rather than directly expanding the
repository.

Canvas strokes are saved through `saveStrokes`. A batch that cannot be written (no space, an
I/O error) stays in `UnsavedStrokes`, owned by the repository, and is retried in order per branch
until it is on disk or the process ends. Meanwhile loads and page demands include those strokes,
and the app shows a notice. Operations that would copy or move them (page and branch copies, page moves, imports,
copying the note) are refused; deleting a page or branch drops its unsaved strokes, and a library
backup reports the notes it has incompletely. `appendMutations` is the plain write without any of this.

`NotePageService`, `MathWorkspaceService`, and `StrokeMutationService` own page,
math-workspace, and stroke-mutation behavior behind focused `DocumentSource`
interfaces. The repository remains the IO/locking/preview facade.
A new standard page takes the size of the page before it, so pages added after PDF
pages match them: the document is as wide as its widest page. Only a page inserted
first, or the page of an empty note, uses the note's default page size. Its
background always comes from the note's page defaults.

`NotePreviewGenerator` owns preview bounds, bitmap rendering, and `preview.png`
writing. `NoteContentRepository` only decides when a document mutation should
request a new preview.
A preview shows the first page with its images, in the page's proportions, 1024
pixels on its longer side. Older versions drew a 512 × 512 square with transparent
margins and no images: such a file is read without its margins and drawn again
when its note is opened.
A change to the first page, strokes included, marks the preview stale with a file in
the note's directory. It is drawn again when the note is left or the app is stopped,
and otherwise when the note is opened next.

`NoteDocumentLoader` owns branch load/reconciliation, current page-index
resolution, pending-operation reporting, and runtime stroke-ID advancement.
`NoteContentRepository` retains coroutine dispatching and per-note locking around
that loader.

The Canvas path uses a shared `DocumentSession` per note/branch instead of the
aggregate loader. It merges 1/2/3-pane viewport demand, exposes explicit page
states (`Unloaded`, `Loading`, `Ready`, `Failed`), and materializes only
visible/adjacent or explicitly pinned pages. `loadNote()` remains an explicit
aggregate compatibility adapter. Preview reads the first page shard, PDF export
loads one selected page at a time, and page-store compaction processes one shard
at a time.
Page snapshots contain embeds resolved against the note-owned math workspace;
they do not carry workspace source widgets. Presentation must not re-resolve a
page's embeds as if those absent source widgets meant that the source was deleted.
On return from the math workspace, resolved embeds are refreshed in retained
page snapshots without replacing their ink or image data. Confirming an embed
selection waits for workspace content persistence before returning to Canvas.
Note-page math is stored relative to its page. `CanvasDocumentState` keeps it in
document coordinates of the current page layout (`MathWidget.pagePlacement`
records the page origin it was placed at) and moves it with its page whenever
the layout changes; PDF export and previews place it on their own layout.

`NoteBranchService` coordinates complete branch creation, duplication, loading,
renaming, deletion, active selection, page-ID remapping, and branch-directory
cleanup. `NoteBranchStore` remains responsible only for the `branches.bin`
registry, and reports as active the branch `LocalActiveBranches` records for the
note on this device.

`ImageImportService` validates image sources, copies immutable assets into the
note under content-hash names (reusing one the note already has), computes fitted placement size, allocates an object ID across branches,
and writes the branch-local image placement. The repository retains locking and
IO dispatch around the import.

`PdfImportService` copies immutable PDF assets, delegates page inspection to a
`PdfSourceInspector`, allocates stable page IDs, and commits branch-local PDF
page metadata. A newly copied asset is retained only after the page-list
visibility commit succeeds; a reused one always stays.
The app's PDF imports go through a page-selection step: `stagePreview` copies the PDF
outside any note for `PdfImportPreviewScreen`, and `adopt` moves that copy into the note
before the commit, which then takes only the chosen source pages.

## Rendering

Persistent document content is published through one immutable
`CanvasSceneSnapshot`. The snapshot contains instance-level image and math
nodes plus fixed background and ink-history bands. `CanvasPersistentLayerHost`
owns the physical Android View order and dispatches its background, document
content, and history children from one host:

```text
page/PDF background
-> ordered image and math body nodes
-> committed ink history (BASE + HIGH)
-> active realtime ink
-> selection and prediction overlays
```

PDF/background and committed history retain separate `HistoryCanvasView`
renderers and caches, but they are no longer separate Compose `AndroidView`
hosts. `CanvasDocumentContentView` composes each image and math body from the
scene order. Math interaction chrome remains in the UI overlay above realtime
ink. History renderers only draw committed strokes; image changes do not
invalidate history tiles.

`HistoryCanvasView` adapts Android View composition to `InkHistoryRenderer`.
`BaseHighInkHistoryRenderer` publishes immutable, page-anchored demand from the
shared render-coordinator cycle. One history worker produces transparent BASE
page bitmaps and fixed-grid HIGH tiles. Same-content scale changes retain the
previous HIGH bucket while current-bucket tiles take ownership progressively;
BASE is clipped out under both, and fallback HIGH is clipped out under current
HIGH so translucent ink is composed once. A verified pure stroke append rekeys
unaffected HIGH tiles and rebuilds only padded tiles intersecting the appended
stroke bounds. During that rebuild, the history View draws appended strokes as an
exact vector tail over retained tiles. Its draw confirmation releases the realtime
copy; the same history View later replaces the vector tail and dirty HIGH tiles
atomically. There is no third handoff View. A verified removal retains preceding
BASE/HIGH only outside conservative removed-stroke bounds; the dirty region is
drawn from the current BASE or immutable vector scene until replacement HIGH is
ready. Replace, hidden-set, geometry, and unknown mutations reject preceding
snapshots. A bounded scratch-backed transition allowance prevents the
dirty handoff from deadlocking under normal cache pressure, and target planning
selects a lower resident HIGH bucket instead of permanently suppressing HIGH.
Settled HIGH scale buckets cover the canvas zoom range through `10x`; motion
continues to reproject the last presented HIGH and requests only continuity BASE
work, without starting moving HIGH/guard work. Battery saver and elevated thermal
states also suppress settled guard and adjacent-page speculation while retaining
visible coverage.
Realtime-input expiry and final scale settling publish explicit render events so
HIGH convergence does not depend on another pointer or draw. `PdfRenderCoordinator` independently owns
asynchronous PDF rendering and multi-quality bitmap caches. Predicted strokes
are transient and never enter history or storage. Layer order is currently
runtime-only: storage, layer controls, and export migration remain future work.

History and PDF retain separate queue, cache, and bitmap-retirement ownership.
History draw passes only compose ready snapshots or the current immutable vector
fallback; they never rasterize cache misses synchronously. Android View callback
timing remains in `HistoryCanvasView`.

Committed-content redraw requests retain `HistoryRedrawScheduler` input-idle
coalescing, but its bridge publishes `CanvasSceneCoordinator` invalidation rather
than directly rebuilding the history View. Scene publication, viewport motion,
history/PDF resource readiness, and frame invalidation therefore converge on the
shared `CanvasRenderCoordinator`; resource-specific demand and caches remain
separate.

## Module boundary decision

The project intentionally remains a single `:app` module for now. Workspace,
storage, and rendering now have clearer package/API seams, but Android and model
dependencies still cross the proposed module boundaries. Creating
`:core:workspace`, `:core:storage`, or `:core:rendering` before those APIs are
fully platform-neutral would add cyclic or implementation dependencies rather
than enforce architecture. Re-evaluate modules after these package seams remain
stable through device regression and performance testing.

`:sync` is not one of these splits: it has no Android or app dependency and only
knows a byte stream, an object repository and a state store. The app implements the
state store (`PersistentSyncStateStore`) and the byte stream (`SyncChannel`); the
repositories are still to come.

## Sync transport

`connect/` joins the engine in `:sync` to Lava Connect, a separate app that pairs devices and carries
byte streams between them. The contract is the `sync` artifact of `lava_plugin_api`. Each app binds a
service of the other, both guarded by the signature permission `${applicationId}.permission.SYNC`,
which both declare; the two apps must be signed with the same key.

- `ConnectTransport` binds Lava Connect while the app is on screen or a session runs, checks its
  signature and version, and follows its devices. Lava Connect missing, stopped by the user,
  incompatible, dead or hanging only shows as a `TransportState`.
- `SyncReceiverService` takes the streams other devices open. Lava Connect can start the app this way.
- `SyncCoordinator` runs one session at a time. The app opens sessions only while it is on screen,
  and for a minute after so that the last changes go out:
  when a device becomes ready, a few seconds after local changes, and after a growing delay when one
  failed (`SyncScheduler`). When two devices open a stream to each other at once, the one opened by
  the smaller device ID stays (`SyncSlot`).
- `SyncKeepAliveService` keeps the process running for a session the app opened. For one it received,
  Lava Connect keeps `SyncReceiverService` bound.

The control thread owns the transport and all decisions. The session thread owns the state store, the
index and the repositories. Binder threads only check the caller and ask for the session slot. Local
changes made while no session runs are kept and recorded in the index before the next one. Before the
first session of a process, and after a session threw, the index is instead compared with an inventory
of every registered type, before the app opens a stream; an inventory that cannot be read completely
stops the session, because an object missing from it would be deleted on the other devices. After an
error the state store is also closed and opened again, which is when a damaged one is found.

The content of object types this version does not know is not fetched. They sync once it does.

An object type implements `SyncObjectType` and is passed to `SyncCoordinator.create` in
`AppContainer`; local changes are reported with `localChanged`. With no type registered, the app
starts no thread, binds nothing, writes no sync state, and offers Lava Connect no sync capability.

## Dependency direction

New code should follow this direction:

```text
Compose/UI -> session or controller -> storage/rendering API -> implementation
```

Storage code must not reach into Compose state. Rendering policy should remain
independent from navigation and screen state. Android `Uri` handling belongs at
asset import/export boundaries rather than general document APIs.

## Refactoring rules

1. Preserve the current on-disk format unless a migration or destructive reset
   is explicitly planned.
2. Do not combine package moves, behavior changes, and performance changes in
   one change.
3. Characterize renderer behavior before extracting cache or scheduling code.
4. Keep controllers testable without Compose where practical.
5. Keep Compose at the application and feature UI edge.
