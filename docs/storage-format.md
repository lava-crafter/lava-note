# Storage Format

This document describes the current on-disk storage layout.

## Current layers

```text
Room metadata
 -> note-local files
 -> protobuf / kotlinx.serialization payloads
```

Room stores note/folder/workspace metadata and the task domain (records, tags, roles,
boards, classification configuration, memberships, manual orders and references).
Heavy note content stays in the note directory owned by `NoteContentFileStore`.

The Room database is version **14**. Migration 13→14 adds `position` to `task_tag_groups` and
`task_tags`: groups and tags are shown by it, equal positions by `id`. Tags are counted over all
groups together. Only which position is smaller matters, so there can be gaps; a new group or tag
gets the largest plus one. The migration numbers existing rows in `rowid` order, which is the order
they were shown in before. A version 13 app cannot open a version 14 database.

Migration 12→13 adds what sync between devices will need;
nothing reads it yet. A version 12 app cannot open a version 13 database.

| Column | Meaning |
| --- | --- |
| `folders.syncMark` | 0 follows the parent folder (the library root for a top-level folder), 1 syncs, 2 does not sync. Any other value reads as 2. |
| `folders.syncMarkChangedAt` | When the mark was last set; NULL when nobody set it. |
| `folders.modifiedAt` | When anything but the mark last changed: name, parent, icon, Trash. |
| `notes.modifiedAt` | When title, folder or Trash state last changed. The preview and the canvas size do not count, and page content is not in Room. |
| `library_settings` | At most one row (`id` 0): `rootSyncMark`, 1 or 2, and `rootSyncMarkChangedAt`. Without a row the root does not sync. |

A NULL `modifiedAt` means unchanged since the row was created, or since the upgrade: existing rows
get no time, as their real one is unknown. All existing folders follow. `LibraryStore` sets the times
as part of each update, always later than the time before even when the clock was set back (a note
without one counts from `createdAt`), and leaves them alone for a row that ends its transaction as it
started. Notes that lose their folder because it was deleted keep their time. New folders follow;
rename, move, Trash and restore keep the mark. A copied folder keeps the marks of its whole tree, so
each copy syncs exactly when its original does, and copies of folders and notes start with no
`modifiedAt`.

Migration 11→12 adds task reminders: the nullable
`tasks.dueReminderLeadMinutes` (NULL follows the app's due reminder setting, `-1` turns the
task's due reminder off, any other value is the lead in minutes, at most one week) and the
`task_reminders` table (`id`, `taskId`, `atUtcMillis`, `message`; indexed by task and time),
one row per reminder the user set on a task. A blank message shows the task title. Existing
tasks keep following the app setting and have no reminders. Permanently deleting a task
deletes its reminders. A version 11 app cannot open a version 12 database.

Migration 10→11 gives every note and folder a
`uuid` (lower-case, hyphenated random UUID; `TEXT NOT NULL`, unique index), generated
row by row. It is the identity that is the same on every device and in every backup;
the Room `id` stays the local key, and note directories keep the name `notes/<id>/`.
Inserts abort on a clash instead of replacing the existing row. A copied or duplicated
note or folder, and a newly created one, gets a new UUID; rename, move, Trash and
restore keep it.

Task references name notes and folders as `note.v2` / `folder.v2` with the UUID. The
same migration rewrites each valid `note.v1` / `folder.v1` reference (Room ID) whose
object still exists; invalidated references and references to missing objects keep the
legacy kind, which always resolves as missing, and the valid ones among them are
invalidated (a backup refuses a valid reference to an object it does not contain). Task
drafts are not migrated: legacy identities in their valid links and prefill target are
converted the same way when a draft is read. A version 10 app cannot open a version 11 database.

Migration 9→10 adds `tasks.materialsEnabled`
with a default of `false`. Existing tasks with nonempty materials text or a material
reference (including an invalidated reference or a trashed task) are initialized to
`true`. Changing this flag preserves materials text and references. New tasks default
to `false`; the editor exposes a per-task visibility switch while retaining hidden content.

Task descriptions are interpreted and written as Markdown. Legacy `PLAIN` metadata
remains readable; migration and subsequent writes normalize the format marker without
rewriting the description text. Materials retain their existing format contract.

## Whole-library backup

The portable ZIP contains `manifest.pb` and `notes/<sourceNoteId>/...`. The writer emits manifest
version **5**, and only version 5 is restored: an older archive can hold notes in storage formats this
version no longer reads, so it is refused, with a message naming its format, before anything of it is
in place. Versions above 5 are refused too. Protobuf field numbers/types from the earlier versions are
frozen, with new fields appended rather than reordered.

Task archive version 1 appends optional protobuf field **14**, `materialsEnabled`.
Export always includes the task's explicit state, including `false`. When an old
archive omits the field, import infers it from nonempty materials text or material
references. Explicit `false` is preserved through import, identity remapping and
re-export.

Task archive version 1 also appends field **15**, `dueReminderLeadMinutes`, to each
archived task and field **16**, the list of reminders (`id`, `taskId`, `atUtcMillis`,
`message`), to the task library. Archives without them import as tasks that follow the
app setting and have no reminders. Import gives each reminder a new ID and maps it to its
task's new ID, like every other task object. Which reminders have already been shown,
and snoozed reminders, are kept per device and are not backed up.

The lists of tag groups and tags in the task archive are in display order; there is no position
field. Import numbers them by their place in the list, and puts the ones it adds to an existing
library after those already there.

Manifest version 4 adds the optional `uuid` to archived folders (field **8**) and notes
(field **11**). Import keeps an archived UUID unless this device already has it, or has an
invalidated reference to it (the object was deleted for good here), or it is not in the
canonical form; then, and for archives without one, it generates a new UUID.
Importing the same archive twice therefore gives two copies with different UUIDs. Within
the task archive, a reference to an exported note or folder is still written as
`note.v1` / `folder.v1` with the archive's note/folder ID, as in version 3; import maps
it to the imported object's `note.v2` / `folder.v2` identity. Only a reference whose
target is not exported (an invalidated one) can carry a `v2` identity in the archive. If such a
target is a `v1` identity, its ID is written as `missing:<ID>`: as a local ID of some device, it could
be the archive ID of another note or folder.

Manifest version 5 has the same fields as version 4 and promises that every note's files are in the
current storage format.

Manifest version 5 also appends the sync marks and modification times: `librarySettings` (field
**8**, with `rootSyncMark` and `rootSyncMarkChangedAt`; left out when nothing was set),
`syncMark`, `syncMarkChangedAt` and `modifiedAt` of a folder (fields **9** to **11**) and
`modifiedAt` of a note (field **12**). Archives without them restore as folders that follow and rows
without times. An older app restores an archive that has them and ignores them.

What a restore takes over depends on the library it goes into:

- A library with no folders, no notes and no `library_settings` row takes over every mark and its time.
- Any other library keeps its own root mark, and no restored folder starts to sync that did not sync
  where the backup was made. An archived "sync" becomes "follow"; "do not sync" stays; and when this
  library's root syncs and the archive's does not, top-level folders that follow become "do not sync".
  A mark changed this way has no time. Notes in no folder have no mark: like a new one, a restored one
  follows the root, so it does sync when this library's root syncs.

Modification times are restored in both cases. A time in the future becomes the time of the restore,
and one that is not positive is dropped.

Task draft schema version 1 also accepts the added visibility field. Old JSON drafts
without it infer visibility independently for their baseline and current values;
description markers normalize to Markdown while text, links and revisions remain
unchanged. New draft writes include explicit visibility and remain excluded from
whole-library backups.

The task UI discovers unfinished drafts by task identity, or by board and optional
prefilled target for an uncreated task. The additive `prefillTarget` draft field
keeps note-sidebar creation separate from ordinary board creation; draft schema
version remains 1. The creation UUID is written before the first Room commit and
reused on retry. A serial save updates the formal baseline while retaining input
from newer revisions. Dirty drafts survive close/navigation; clean and completely
blank uncreated drafts are cleared through their revision. Legacy clean drafts
reload current formal values instead of presenting an old snapshot.

Drafts whose files (including `.bak`/`.new`) were last modified more than seven days ago
are deleted by the startup retention cleanup unless an open editor holds them, including
drafts with unsaved edits. The period is fixed.

Each note's files are captured while the note's lock is held and packed after it is released:
files that writers only ever replace by rename or delete (snapshots, the preview, PDF
and image assets) are opened and held, so later writes cannot change what is read; everything else
(operation logs, `.new`/`.bak`/`.tmp` leftovers, quarantine, unknown files) is copied into
`no_backup/note-freeze/<uuid>/` under the lock. Hard links are not used: Android denies them to
apps. A page-store file's `.prev` is left out while the file itself is whole, by the checksum of
its compression; with the file damaged or missing (a crash between keeping the old file and installing
the new one) it is the copy recovery needs, and is kept. The capture is a crash-consistent state, so recovery files are kept. Backups include
`quarantine/`; copying a note leaves it out. The scratch directory is removed after each use and,
for captures a killed process left behind, once it is a day old.

A note directory that a copy or a restore creates is complete before its note row exists:

1. The files are written to `no_backup/note-staging/<uuid>/`, each fsynced; then an empty marker
   `staged.pending` is written and every directory of the tree fsynced.
2. One Room transaction inserts the row (a folder copy: every folder and note row; a restore:
   the whole library), renames each staging directory to `notes/<id>/` and fsyncs `notes/`; the
   first time in a process it also fsyncs `files/`, as the first note may just have created `notes/`.
3. After the commit the marker is deleted.

A crash therefore leaves no row, or a row with all its files. A directory under `notes/` that
still has the marker without a row is removed the next time the app is opened, or before the next restore;
with a row only the marker is removed. If a copy or a restore put a note directory in place while
the sweep looked up the row, it leaves the directory to the next sweep: the row may exist by then.
Staging directories no running operation owns are removed at the same time. Backups and copies
never include the marker.

Every insert of a note row first makes sure `notes/<id>/` does not exist. SQLite hands out the ID
of a rolled-back insert again, so a directory there was left by a crash; it is moved to
`no_backup/note-orphans/<id>-<epoch millis>/` and deleted by the retention cleanup seven days later.

Import refuses an archive that does not end with a ZIP end-of-central-directory record (ZIP64 when
present) whose central directory ends right before it and lists exactly the entries read; nothing is
written to the library then. An archive that is complete but has no `notes/<id>/` entry for a note
in its manifest restores that note empty and reports how many: every writer omits a note that had no
directory when it was exported.

Manifest metadata is read in one Room transaction before streaming files. It includes
task and directory recycle bins, directory deletion batches, and a versioned task
library whose references explicitly separate source identity, target kind/identity,
role and invalidation. Drafts under `noBackupFilesDir` are excluded. Unknown reference
kinds fail explicitly; attachment files and note-source relationships are not yet
implemented. Future protocol additions must use new numbered fields/ZIP namespaces.

Import appends new identities, reuses compatible named groups/tags without changing
local metadata, maps completion meaning to local roles, and protects existing global
configuration. Invalidated references receive missing identities and cannot reconnect
to local objects by numeric-ID coincidence.

## Current note directory layout

```text
notes/<noteId>/
  branches.bin
  page_id_allocator.bin
  page_defaults.bin
  preview.png
  quarantine/<epochMillis>-<reason>[-n]/
    reason.txt
    ...
  math/
    math_snapshot.bin
  pdf/
  images/
  branches/<branchId>/
    manifest.bin
    manifest.bin.prev
    pages/<pageId>/g<generation>/
      strokes.snapshot
      strokes.snapshot.prev
      strokes.ops
      objects.bin
      objects.bin.prev
      math.bin
      math.bin.prev
    global/g<generation>/
      strokes.snapshot
      strokes.snapshot.prev
      strokes.ops
    commit.log
    legacy_retired/   (older versions' legacy files; deleted, see Older formats)
```

Rules:

- Each branch is its page store, written when the note or branch is created: reads, writes and
  recovery from damage use it alone (see [Damage and quarantine](#damage-and-quarantine)). A branch
  without a readable `manifest.bin` is damaged.
- Page-list operations (inserting, moving and deleting a page, PDF imports, saving the whole page
  list) start from the manifest's page list and write the manifest. If that write fails, the
  operation fails; a PDF import whose write may have landed is not reported, and its PDF stays
  exactly when the page list names it.
- Copying a page reads the source page's strokes, images and math from the page store. The copy
  gets new IDs: stroke and math IDs from the counters that opening a note moves past every
  branch's content, and image IDs as for an imported image (below). A copy the page store would
  refuse fails before anything is written.
- Image and math changes (importing an image, saving images, saving math, deleting a math
  workspace or workspace page) read the pages they change from the page
  store, which gets the pages whose content changed.
- `page_id_allocator.bin` also holds the image ID counter, which is kept above every image ID saved
  in the note: it is written, with its directory fsynced, before an image with a new ID is
  written, whether the ID was allocated or chosen by a canvas. An imported or copied image's ID is
  also above every image of its page. A lost counter is recovered from every branch's page list and
  page directories.
- Creating or duplicating a branch copies the source branch's directory file by file, page store
  and commit log included; `legacy_retired/` is not copied, nor the page store's
  `.prev` files unless the file they belong to is damaged or missing.
  Page, stroke, image and math IDs stay as they are, so two branches of a note can have pages with
  the same ID. Only `manifest.bin`, which names its branch, is written again: the source's stored
  manifest naming the new branch, its version and transaction sequences unchanged, so the copied
  commit log applies to it. Every file and directory is fsynced before `branches.bin` names the
  branch.
- Opening a branch reads the math of every written page of each branch's page store once per
  process, to move the math ID counter past it.
- `pdf/` holds imported PDF assets, `images/` imported images; see
  [Imported assets](#imported-assets).
- `branches.bin` holds the branch list and a default active branch; the one in use is recorded on
  the device, see [Active branch](#active-branch).
- strokes, page ordering, image placement, and note-page math embeds are branch-local.
- page defaults and math workspace source data are note-owned and shared across branches.

## Imported assets

An import writes its asset to `import-<uuid>.tmp` in `pdf/` or `images/` without the note lock,
computing the SHA-256 of the stored bytes on the way. Under the lock it becomes
`pdf/<sha256>.pdf` or `images/<sha256>.<extension>` (lower-case hex). Pages and image placements
refer to it by that path.

- If the note already has a file of that name with the same bytes (length and SHA-256 are checked),
  the import uses it and deletes its staging file. The directory is fsynced either way. Notes do not
  share assets with each other.
- If the existing file has other bytes it is damaged: it is copied to `quarantine/` if possible, then
  replaced.
- An import that fails deletes only a file it created itself under a free name. A file that was
  already there may be in use by other pages or branches.

A PDF picked for import is first copied to `no_backup/pdf-import-preview/import-<uuid>.tmp`, so
the user can choose its pages before any note owns it. On import that copy is renamed into the
note's `pdf/` as its staging file and goes on as above; a cancelled choice deletes it. A copy no
process owns is a leftover and is removed when the next one is made. The whole PDF is stored either
way: a page list may reference only some of its pages, each by `pdfSourcePageIndex`.

Assets imported by older versions keep their names (`pdf/<source name>.pdf`,
`images/image_<uuid>.<extension>`). Nothing depends on the form of a name, so older versions read
the new ones too. Asset garbage collection goes by the references of every branch.

## Active branch

`no_backup/active_branches.bin` (gzip/protobuf, all notes in one file) maps a note's UUID to the
branch the note is on, on this device. It is not part of a backup or a note copy, and a note's entry
is removed when the note is permanently deleted.

A note with no entry, or with an entry naming a branch that no longer exists, uses `activeBranchId` in
its `branches.bin`. Switching, creating and deleting branches write both, so older versions, restored
backups and copied notes open on that branch. If the device file cannot be written it is deleted, so
that an old entry never overrides a newer `branches.bin`.

## Sync state

`no_backup/sync/` holds what sync remembers between sessions (see [sync-protocol.md](./sync-protocol.md)).
Like the active branch file, it is not part of a backup, a device-to-device transfer or a note copy.

```text
no_backup/sync/
  state.db (+ -wal, -shm or -journal)   SQLite (Room), its own database, version 1
  ancestors/<sha256 hex>                 common ancestor contents, one file per content
  page-hashes/<note UUID>.bin            hashes of a note's pages, a cache
```

`state.db` has one `meta` row (instance ID, index ID, newest local sequence, a SHA-256 of the
device's ANDROID_ID), the local index (`local_records`), and per peer device its state (`peers`), its
index as last received (`peer_records`) and the common ancestor of each object shared with it
(`ancestors`, a content hash or NULL for an object both sides deleted). A version vector is stored as
(instance, counter) pairs of two big-endian 64-bit integers, sorted by instance. Every change is one
SQLite transaction with `synchronous=FULL`, committed before the sync session sends anything that
depends on it. Room also keeps an empty lock file for the database under `cache/`.

An ancestor file is named by the SHA-256 of its content and never changed; peers that share an
ancestor share the file. A file is written and synced before a row refers to it, and deleted after the
last row referring to it is gone. Opening the state deletes files no row refers to (left by a crash) and
half-written `*.tmp-*` files. A file that is missing or does not match its name counts as no ancestor:
the next merge of that object is a two-way merge. A file that does not match is deleted when read, so
the next time both sides agree on that content it is written again; a session only checks that the
file is there, it does not read it, until a merge needs the content.

A `page-hashes` file is a gzip-compressed protobuf like the note snapshots. For each branch and page it
has the page's fingerprint (what the page depends on, see
[sync-objects.md](./sync-objects.md#finding-changes)) and the SHA-256 and size of the object the page
encodes to, and it names the quarantined math workspaces that a new one has followed. A file that is missing, damaged or made by other encoding rules only means that the note's
pages are read again. Nothing in the app writes these files yet.

The whole directory may be deleted at any time: the next open starts over with a new instance ID and
index ID, and the next session with each peer compares everything again. The same happens when the
database is missing, is damaged, has another version or schema (there are no migrations), or was
written on a device with another ANDROID_ID (the data directory was copied). Any other error opening
it (a full disk, an I/O error) is reported and the state is kept.

## Page content payload

Each branch-local `page_content.bin` stores `PageContentSnapshot` / `PageContentData` entries.

Current fields:

```text
pageId
pageIndex
pageKind
pageSize
background
createdAt
updatedAt
```

`pageKind` is currently:

- `STANDARD`
- `PDF`

`background` records the page template or asset binding. For PDF pages it includes
the copied asset path and source-page metrics. The legacy `type`, `sourcePath`, and
`sourcePage*` accessors are derived compatibility views, not serialized fields.

## Branch payloads

Branch metadata lives in `branches.bin` and the per-branch payloads live in `branches/<branchId>/`.

Math widgets on note pages (embeds and widgets drawn on a page) are written with their bounds
relative to their page's top-left corner, as ink and image placements are, and a page's `math.bin`
is labelled version **13** (`boundsOnPage`, the last widget field). Every writer ties a widget to its
page before saving it. A version 12 app refuses a version 13 file instead of drawing page bounds as
document coordinates. Math workspace widgets keep their own coordinates.

The payloads:

- `manifest.bin` (version 2) → stable page IDs, current order, generation, clear epoch, stroke-to-page
  index, pending operation count, transaction sequence, the pages never written, and
  `compactedThroughSequence`: the highest transaction already folded into the shard snapshots, set
  whenever `commit.log` is emptied (compaction, a new generation). It is as of the last transaction it
  names; later commits are applied to it when it is read. Manifests written before
  `compactedThroughSequence` existed lack it.
- `manifest.bin.prev` → the manifest the last manifest write replaced, copied before that write and
  not fsynced. A new generation, a duplicated branch and the first append of a branch without one
  copy the current manifest instead, as stroke batches do not write it.
  It is only read to recover from a damaged `manifest.bin`.
- `pages/<pageId>/g<generation>/` → independently readable ink, image, and math state.
- `global/g<generation>/` → document-global strokes.
- `commit.log` → one record per committed stroke transaction: its sequence and nonce, the stroke
  index changes, the resulting clear epoch, the pending-count change and the shards it wrote.
  It also says where each of those shards' logs ended, and holds no strokes.

The generation is published only after every new shard has been written and aggregate equivalence
has been checked; until then readers use the previous one.

A stroke batch appends its routed records to each affected shard's `strokes.ops`, each append
fsynced, then appends one record to `commit.log` (fsynced). It does not write the manifest. The commit
record is the only commit point: a shard record counts only when `commit.log` holds its
transaction's sequence with the same nonce, so the records of an attempt that died before its commit
stay dead even when the next attempt reuses the sequence with a new nonce. An append to an empty log
also fsyncs the log's directory, because nothing else holds a copy of a committed record. A batch whose
commit record would exceed the largest log record is committed as several transactions in order,
each a prefix of the batch. Reading the
manifest applies, in memory, every commit with a sequence above the last one it names; each counts as
one content revision. Everything else that writes the manifest (page operations, image and math
saves, compaction, a rebuild) writes it with those commits applied. Page operations, image and math saves
then fsync the branch directory, so that no later commit outlives the manifest it builds on. Before a
process first writes a manifest over a `commit.log` it did not write all of, it fsyncs that log: an
earlier process may have appended a commit and died before its fsync.

The commit record names, for each shard log it wrote, the log's run (see [Log records](#log-records))
and its length after the append. Anything missing from a log of that run before that length is
damage; anything after it was never committed and is dropped by the next append.

A clear starts a new epoch; its commit record carries no per-stroke removals, since the new epoch
starts the index empty.

Page-store compaction consumes one shard at a time. The snapshot it replaces is renamed to
`strokes.snapshot.prev` first. No log is emptied before the files that replace
it are durable: all new shard snapshots are installed and their directories fsynced, then the
manifest is written and the branch directory fsynced, and only then are the shard logs emptied.
Replay after interruption remains idempotent. A rebuild's new generation and manifest are fsynced before the old
generation's commits and files go. When no shard was skipped, `commit.log`
is truncated last; a power cut that undoes some of these truncations leaves records that read
either as already in their snapshot or as uncommitted. A shard that cannot be read is skipped; its
log and `commit.log` stay until the shard is repaired. A repair publishes a
new generation whose transaction sequences start above any on disk, then truncates `commit.log`.

Every page has `strokes.snapshot`, `objects.bin` and `math.bin` in the current generation, except
the pages in the manifest's `unwrittenPageIds`: pages that never had content of their own,
such as inserted blank pages and imported PDF pages. Their directory is not read, and files an
interrupted first write left there are ignored; their strokes in `global/` still count. The first
write to such a page writes all three files, then a transaction (strokes) or a manifest without
the page (images, math); a page that a commit names is no longer unwritten. A missing file of any
other page is damage, not an empty page. `strokes.ops` exists only once something was appended. An
operation log with a corrupt record refuses appends.

Page operations do not rebuild a generation: inserting, moving and importing PDF
pages write only the manifest; deleting a page publishes the manifest, then deletes
`pages/<pageId>/`. Deleting a page that global strokes belong to publishes a new generation without
them instead, so that they go together with the page. Saving a page's images or math renames the
file it replaces to `objects.bin.prev` or `math.bin.prev` first. Saving the whole page list writes only the
manifest when it keeps every page, and otherwise treats each page it drops as deleted; copying writes the copy's shard files and,
for global strokes, a transaction, then the manifest. Page directories of pages no longer in the
manifest are removed by compaction. Each page's images are stored in ID order.

A reader older than `unwrittenPageIds` ignores the field, finds an unwritten page's files missing
and treats that as damage.

## Log records

`strokes.ops` and `commit.log` are append-only logs of protobuf records. Each record
is a frame; integers are big-endian:

| Field | Bytes | |
| --- | --- | --- |
| magic | 4 | `CB 4C 4F 01`; the last byte is the version of this format |
| size | 4 | of the record, 1 byte to 2 MiB |
| batch offset | 4 | this frame's position minus that of the first frame of the same append |
| run | 8 | random, nonzero, the same in all frames of the log; a new one each time it is started empty |
| record CRC | 4 | CRC-32 |
| header CRC | 4 | CRC-32 of the fields above, then the frame's position in the file as 8 bytes |
| record | size | |

An emptied log is a file of length zero. Every append is fsynced before the next one starts, so
only the last append can be incomplete. The first frame that is not whole ends the readable log:

- In `strokes.ops`, the commit records decide, as described above.
- In `commit.log` it is damage if a whole frame of a later append follows
  it. Otherwise it is an interrupted append, which the next append or compaction drops after copying
  it to `quarantine/`. Damage within the last append is not told apart from that.
- A whole frame whose record cannot be decoded is damage.

Lost commits are found from the shard logs. A transaction's sequence is the manifest's next one, and
an attempt that dies before its commit leaves that sequence to the next attempt. So a shard-log record
above `compactedThroughSequence` whose sequence `commit.log` does not name, and that is not the next
sequence, had a commit that is gone: `commit.log` was damaged, emptied or deleted. The page store is
then repaired (below). One shard's log alone may not show the loss, so before an append takes the next
sequence, before a compaction empties any log and before a page delete removes one, all shard logs are checked, once for each
`commit.log` the process did not write itself. The loss of the last commit alone is not detected: its batch reads as never
committed. Without `compactedThroughSequence` nothing is concluded.

A log that does not start with a frame follows these rules too: bytes with no whole frame after them
are an interrupted append. Versions that predate frames read the magic as a negative size and refuse
the log.

## Older formats

Older versions stored a branch in five legacy files (`snapshot.bin`, `operation.bin`,
`page_content.bin`, `image_objects.bin`, `note_math_embeds.bin`) beside or instead of its page store,
kept transactions in `page_transactions/` beside a version 1 manifest, wrote logs without frames and
page math in document coordinates. A transitional version brought every branch to the current format
once and wrote the marker `note_storage_format` beside the notes directory; nothing reads it now, and
it is left in place. This version reads the current format only, and restores only version 5 backups
(see [Whole-library backup](#whole-library-backup)).

The legacy files that version moved into each branch's `legacy_retired/` are deleted: once per process
the user opens, in the background, note by note, each branch's directory under the note lock. A
deletion that fails is tried again by the next process. Until then backups and copies leave them out.

## Damage and quarantine

A damaged page-store file is repaired from the page store's own files: they are read, everything the
repair read is copied to a `quarantine/` entry, then a new generation is published with

- the page list of `manifest.bin`, else of `manifest.bin.prev` (one manifest write older: page
  directories it does not list are added at the end, listed pages whose directory is gone are
  dropped);
- each shard's snapshot, else its `strokes.snapshot.prev` (the strokes the last compaction folded in
  are lost), else none, with the records of its log that count: committed ones, and, when commits were
  lost, every record above `compactedThroughSequence` whose sequence `commit.log` does not name. A
  stroke found in several shards stays in the one whose record of it is newest; a removal counts only
  in its own shard, as the add that moved the stroke to another one may be folded there already. Strokes
  from a `.prev` that a readable manifest no longer lists were erased since and are left out. Every shard
  keeps the order of its strokes, which is the order they are drawn in;
- each page's `objects.bin` and `math.bin`, else their `.prev` (the last save is lost), without the
  items that another page's file has now and without images whose file is gone (asset cleanup does not
  count a `.prev` as a reference), else none. A page taken from `manifest.bin.prev` that was never
  written on and whose background file is gone is left out for the same reason.

A repair that may have lost content is reported to the user. One that fails keeps its quarantine copy for
the next attempt, which makes a new copy in its place when any file has changed since. A copy that
cannot be finished (no space) is removed: the attempt after the next write starts it again.

Without a readable `manifest.bin` the clear epoch is the newest one in the previous manifest, the
snapshots and the records.

The repair does not keep the unreadable manifest as `manifest.bin.prev`, so the previous one stays
until the new one is installed. A generation that could not be written whole is deleted. Its global
shard is written last, so without any manifest the newest generation that has one is used.

A file that a newer version of the app wrote, or that could not be opened or decoded for lack of
file descriptors or memory, is not damaged: its page fails to load, and nothing is repaired or replaced.

If neither `manifest.bin` nor `manifest.bin.prev` can be read, the app asks before it lists the pages
from their directories, in ID order and with default page settings (size, background, PDF binding),
each with its content. Pages that were never written on have no directory and are lost; with none left,
a blank page is added. Log tails an append drops go to `quarantine/` as `<log>.dropped-<offset>`. Nothing reads quarantine back, and only
a failed repair's copy is ever deleted, once a newer copy has replaced it.

## Current Room metadata

The app currently uses note/folder tables rather than a dedicated PDF document table.

Important note fields:

- `uuid`
- `title`
- `folderId`
- `deletedAt`
- `previewPath`
- `canvasWidth`
- `canvasHeight`
- `canvasPageHeight`

## Serialization rules

- keep payloads backward compatible
- preserve unknown fields where applicable
- prefer additive changes
- avoid reusing field ids or semantic meanings

## Performance considerations

Storage should:

- avoid loading all pages simultaneously
- lazily decode protobuf payloads
- support chunked persistence
- debounce frequent saves
- separate transient overlays from committed content

Large PDFs and large stroke collections should remain navigable without full memory residency.

`DocumentSession` implements the runtime L0–L3 boundary: the manifest stays resident, serialized
shards remain on disk, only demanded/pinned pages are materialized, and renderer resources remain
owned by viewport render coordinators. Settled demand includes one adjacent page; fast motion is
latest-wins for the predicted landing page; pinch retains existing materialization; power saver
requests visible pages only.
