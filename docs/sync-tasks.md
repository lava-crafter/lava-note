# Task Library Sync

The task library (tasks, tag groups, tags, boards, links and reminders) syncs as one object of type
`task-library` with the ID `main`. This file describes its encoding and how two versions of it merge. The sync
engine ([sync-protocol.md](./sync-protocol.md)) moves the bytes and compares their SHA-256 hashes; it does not
look into them. The schema is [`sync-tasks.proto`](./sync-tasks.proto). Encoding and merging are in `:sync`
(`com.lavacrafter.notes.sync.task`), the conversion from and to the app's tables in `:app` (`data/sync/`).

The app does not register the object type yet, so nothing syncs. The format can still change without a new version
until tasks sync in a released version.

## Encoding

The same content must give the same bytes on every device, and a library written into the tables and encoded again
must give the bytes it came from. Otherwise a device would take what it received for a change of its own.

- Messages are protobuf, fields in increasing number order. A field that holds its proto3 default is left out; an
  `optional` field is left out only when it has no value.
- Tag groups, the tags of a group, columns and the tasks in a column order are in the order they are shown in, so
  another order is another content. All other lists are sorted by the UTF-8 bytes of the ID, scope or column key. An
  empty column order is left out.
- A decoder refuses bytes that it would not have encoded itself, unknown fields included.
- `format` is the oldest format version that can represent the content. A library with a higher `format` than an app
  knows is left as it is and not merged.

What belongs to a record is inside it: tags in their group; the tags, links, reminders and boards of a task in the
task; layouts, columns and orders in the board. These are left out, because they follow from something else or
belong to one device:

- the numbers behind the positions of groups, tags, columns and tasks (writing a library numbers them from 0), and that
  every task is on the board of all tasks;
- whether a link is marked as broken because its note was deleted for good on this device. A link that names its
  target by the local ID of some device (`note.v1`, `folder.v1`) is broken everywhere;
- editor drafts, which reminders were shown or snoozed, and how the task list is filtered.

## Merging

`mergeTaskLibraries` is a pure function of the common ancestor and the two versions. Swapping the versions gives the
same result. Devices that have no recorded common ancestor use the library that every installation starts with:
a new device then takes over the library of the other without conflicts, and a starting tag that one device deleted
and the other never used is deleted.

- Records merge by ID and field. For a field both sides changed, the newer side wins. For a task that is the one with
  the later `updated_at`, for anything else the library that was changed last.
- A record one side deleted stays if the other side changed it or started to use it, with its uses there. What happens
  to a task or board because something else changed is no change of it: losing a tag or board that was deleted, or
  getting another completed tag. The app does not move `updated_at` for these either. Another order of its tags is no
  change of a group.
- A task one side put in the trash stays out of it if the other side changed the task.
- Due time and "date only" are one field, as are materials and their format. The status of a task, its completion
  history and the status before are one field too, and being completed counts as such: it follows a change of the
  completed tag, also for a task only one side has.
- The completed and the default tag merge on their own, unless that made one tag both: then the newer library decides.
  The tags they name stay.
- In a group that allows several tags per task, the tags both sides added stay. In others the group is one field.
- A task has one description link, and one link per role and target.
- Tag groups, the tags of a group, columns and column orders merge as ordered lists. If only one side reordered what was
  there before, its order counts, otherwise that of the library that was changed last. What only the other side has goes
  after what it follows there. So a tag or group that comes back is in its old place, and a different order is never
  reported as a conflict.
- A tag is in one group. If one side moved it by joining groups, it is in the group it was moved to, with what the
  other side changed of it.
- Where one side has a group or tag of the same name in place of one of the ancestor, it is the same one with a new ID:
  an earlier merge with a third device joined them, or the library was restored. A tag whose tasks did not get the
  new one was deleted and made again, and is another one.
- A default column that the other side hid is no default any more.
- Groups with the same name (ignoring case and surrounding spaces) become one, and so do tags of one group. The one the
  ancestor had stays, else the one with the smallest ID. Nothing is merged into the status group or the completed tag:
  the other one gets a number after its name. The one that stays takes the place of the first of them, and a joined group
  has its own tags first. If the joined group allows one tag per task, a task keeps that of the side
  where the task is newer.
- A library restored from a backup has its own IDs for the status group, the completed tag and the board of all tasks.
  If neither side has the other's, they count as the same.

The texts that lose (titles, descriptions, materials, names, reminder messages) are returned with the result.

## Writing

`TaskLibrarySyncType` writes a library in one transaction, and only if the tables still hold what the engine expects.
The result must pass `TaskRepository.validate` and encode to the same bytes again; otherwise nothing is written and
the object waits for a later session. So it does if one of the versions to merge contradicts itself. The library
always exists, so a deletion is never applied.

A write can give the board of all tasks another ID; `onGlobalBoardReplaced` reports it, for the view settings of that
board. A task draft made for a board, column or tag that is gone, hidden or turned off creates its task without it, on the
board of all tasks if the board is gone, and with the default status if it lost its status.

A link can name a note or folder this device does not have. A backup archives it as broken, since an import refuses
links to what is not in the archive.
