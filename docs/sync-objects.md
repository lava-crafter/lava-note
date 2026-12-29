# Sync Objects

How the content of a note is cut into objects for sync, and how each object is encoded. The sync
engine ([sync-protocol.md](./sync-protocol.md)) moves these bytes and compares their SHA-256
hashes; it does not look into them. The schema is [`sync-objects.proto`](./sync-objects.proto). The
encoding is in `:sync` (`com.lavacrafter.notes.sync.note`), the conversion from and to the stored
note in `:app` (`data/sync/`).

Only finding, encoding and merging the objects exists so far. Nothing in the app runs it, and writing
objects back into a note is not implemented. The format can still change without a new
version until notes sync in a released version.

## Objects

| Type | ID | Content | Absent when |
| --- | --- | --- | --- |
| `page` | `<note UUID>/<branch ID>/<page ID>` | Page properties, strokes, images, math | The page is not in the branch's page list |
| `page-list` | `<note UUID>/<branch ID>` | The pages in order, with their creation times | The branch is not in the note's registry |
| `note-meta` | `<note UUID>` | Size and background of new pages, the branches in order | The note is gone |
| `note-math` | `<note UUID>` | The whole math workspace | There is none, or it is as empty as a new one |

A blank page has an object too, so that an empty page and a deleted one differ. The page properties are
in the page rather than in the list, so that a page can be put back into the list from its own object.
A note's title is not here: it belongs to the note's row in the library.

These are left out because they differ between devices for the same content, or follow from
something else: page indexes, update times, which branch is active, and the page store's
generations, revisions and stroke index.

## Encoding

The same content must give the same bytes on every device, and an object written into a note and
encoded again must give the bytes it came from. Otherwise a device would take what it received
for a change of its own and send it back.

- Messages are protobuf, fields in increasing number order, each at most once except repeated ones.
  A field that holds its proto3 default (zero, empty, false) is left out; an `optional` field is left
  out only when it has no value. Element and `note-math` payloads are always written. There are no
  other defaults: a value the app uses as a default, such as the page width, is written like any other.
- Floats keep their bits, except that `-0.0` is written as `0.0` and every NaN as `0x7fc00000`.
- Name and value pairs are sorted by the UTF-8 bytes of the name.
- Strokes and math keep their order, which is their drawing order. Images are sorted by ID.
- An ID appears once within its kind on a page. Where stored content repeats one, the first counts, as
  it does when the note is loaded.
- The old `CORNELL` background is blank, as it is when a note is read.
- Nothing is compressed: what a compressor writes depends on its implementation.

A decoder refuses bytes that it would not have encoded itself, unknown fields included.

### Math

A math widget's payload is the app's `MathWidgetData`, and `note-math`'s payload its `MathSnapshot`,
encoded as in `math.bin` ([storage-format.md](./storage-format.md)), whose field numbers and defaults
are fixed by that format. Floats keep their bits, `-0.0` included. Before encoding, these are cleared:

- the widget's ID (it is in the element), and, for widgets on a page, the page they are on;
- the older single-precision copies of shapes and constructions, converted first if there is no
  precise one;
- the results of function expressions, and the exact values that loading a page computes again (see below);
- the revision of the calculations that stay;
- the identity and revision of the math source, and the source and widget an object says it belongs to;
- for an embed that names its workspace page: the shapes, grid, axes and background it shows and the
  widgets they came from, which are read from the workspace again whenever the page loads;
- in the workspace, whose widgets are sorted by workspace and page, keeping their order within a page: creation and update times, the page last opened, and the counters for new IDs.

Loading computes exact values from other exact values, but not the ones it starts from. These stay, or
another device would show rounded numbers: the calculation of a typed value; the slope of a tangent to a
function, which also marks the line as one, and its exact point of tangency; the solution set of a zero,
extremum or crossing point with its exact coordinates, unless a recipe gives them, as for a mirrored copy.

Computing them gives a shape without metadata an object ID, a random one. A shape on a page whose metadata
holds nothing but an ID is therefore encoded without metadata.

Bounds of a widget on a page and points of a stroke are relative to the page. Old versions also stored them in
document coordinates, which depend on the device's page gap and on the pages before it. No such content is
expected any more; a page that has some has no object and is reported as unreadable, rather than sent
to be shown in the wrong place.

A workspace equal to the one a note starts with after this has no object.

## Versions

`format` is the oldest format version that can represent the content of the object, not the version of
the app that wrote it. New content that needs a new field raises it only for objects that use it,
so the others keep their bytes and hashes. An object with a higher `format` than an app knows must be
left as it is and not merged. A change of the normalization rules also needs a new `format`.
`note-math` and pages with math also rely on the versions of the math files: a new math file version
needs a new `format`.

## Merging

`NoteObjectMerge` merges two versions of an object that both come from a common one, as the engine asks
for it. The common version can be unknown; then what is on either side stays. The newer side wins
where both changed the same value, a change beats a deletion, and lists keep the order of the side that changed
it. A version in a newer format, or a damaged one, leaves the object for later.

| Object | What is merged on its own | Reported when it loses |
| --- | --- | --- |
| `page` | Its size; its kind with its background; every stroke, image and math widget as a whole; the drawing order | |
| `page-list` | Every page; the order | |
| `note-meta` | The default size; the default background; each branch, field by field; the order | A branch name |
| `note-math` | The whole workspace | The workspace that lost |

What each side drew in a row stays together, the newer side's on top.

### IDs that clash

Devices number strokes, images, math widgets, constructions (`groupId`) and pages on their own, so two devices
that draw offline use the same IDs.

- **On one page.** An ID both sides added with different content is two elements, and both stay. The peer's keeps the ID
  and this side's gets a new one, along with every place in the math payloads that names it. An element
  whose ID changed is recognized by its content, so that a change the peer makes under the old ID still
  reaches it.
- **An ID used again.** After a restart a device gives the ID of an erased stroke or widget to the next one, so an ID of
  the common version can mean another element by now. When both sides changed what has the ID, it is taken for one element
  only if that is certain; when in doubt both stay. A stroke is certain to be the same if it was moved as it is (same times,
  pressure and shape, and more than a dot, since times count from the start of a stroke and are equal in many recognized
  shapes), an image if its file is the same. Neither is certain if the page has a copy of it under another ID. A math
  widget is certain to be the same if its construction is: same number, same operation, made from the same widgets.
  So a stroke that one side moved and the other resized is there twice, and so is a copy, a dot or a free point that
  both moved. What was made from such a point is there twice too if both sides changed it, once with each point.
  Results that only one side or none changed are there once, and those of one construction keep the same point.
  Two losses remain, since nothing tells the two apart. A construction that took both the widget ID and the `groupId` of an
  erased one made in the same way from the same widgets, or a function that took those of an erased function, counts as an edit
  of it, and the newer wins. And when only one side changed what has the ID, that is always taken for an edit: a point drawn
  under the ID of an erased one replaces it, also for what the other side made from the old point in the meantime.
- **Three devices.** What one device made can reach another through a third, so the latest common version of two devices can
  be one they never synced with each other. The engine looks for it among what each shares with others and says when it
  has only an older one or none (`ancestorIsLatest`); then a stroke or image under one ID on both sides that only
  moved is one, unless the page has a copy of it: each side can have pasted its own. If neither side nor the common
  version has the copied one, that does not show and only the newer paste stays. A math widget changed in the meantime
  stays twice, and so does a stroke that got a new ID and was changed before the change of the other side under the
  old one arrived.
- **On two pages.** A stroke, image, widget or construction has its ID once in a branch, and the page store takes a
  stroke off its old page when another page adds it. So before a page is written, `freeTakenIds` (for a merged page) or
  `receivePage` (for the peer's version) gives new IDs to what clashes with another page. Only the device with
  the smaller ID does so while the page that holds the ID still differs between the two devices. The other one leaves
  the page for the next session, by when that has settled: its other pages may just not have arrived, as when strokes
  moved between pages. Two pages that wait for each other are the exception.
- **Two pages.** `created_at` tells pages with the same ID apart. One key holds one page, so nothing can be merged:
  the result is `ChangeFirst(RenumberPages)`, and this device gives its page another ID before the next session.
  If another device has the page too and draws on it under the old ID, both pages stay: a merge sees one
  key only. Two pages of a branch with the same `created_at` are such copies.

New IDs are greater than all the device used in the branch and all that a math payload there names, so that none becomes the
missing source of a construction. A page that got new IDs differs from the peer's version and counts
as a change made here.

### Pages and their list

A page and the list it is in are merged apart, so the two are brought together before a list is written:

- `reconcilePageList` takes out the pages that are deleted and puts back those that are not, for example because one side
  drew on a page that the other deleted. It also names the pages in the list whose content has not
  arrived; until it has, the list must not be written, or the next scan would report them as deleted.
- `reconcileBranches` keeps the branches that still have pages. Only pages that were changed come back with a branch
  that the other side deleted.
- When each side deleted a different page and none would be left, the result is `ChangeFirst(AddPage)`: the
  deletions count, and the branch gets a blank page, as when its last page is deleted on one device.
  `AddBranch` is the same for branches.

## Finding changes

`NoteObjectScanner` lists the objects of a note with their hashes for `SyncIndex.scan`. A page is read,
encoded and hashed only if its fingerprint changed: the page store's generation and clear epoch, the
page properties, the last commit that wrote to the page, and the length and modification time of
each of the page's files. The manifest and commit log alone would not do: image and math saves do not
name the page they changed, compaction empties the commit log, and a crash can leave a page file newer
than the manifest. The hashes are kept in a cache
([storage-format.md](./storage-format.md#sync-state)) that only maps fingerprints to hashes. It says
nothing about what the index holds, so losing it, or a crash between writing it and the index, does no harm.

- A file modified less than two seconds before the scan, or in the future, could change again without
  its time changing. Such a page is not cached.
- A page beside whose files an interrupted write left a new version is always read, since reading
  completes that write.
- A commit log that lost commits makes the whole branch unreadable: a page whose first commit was lost
  would otherwise look empty.
- An object's change time, which decides conflicts, is that of the last write to its files or its branch: at
  times later than the change, never earlier. A deletion has none and counts as made when it is found, and
  so does the content of a page beside whose files an interrupted write left something: that counts as made
  when the page is read. Restoring a backup
  writes every file anew: what it restores counts as changed then, not when it was written.
- A note not written since its last scan in the same process is not looked at again.

What cannot be read is not deleted. A page, branch or note that is damaged or unreadable is left out
of the part the scan covers, and the index keeps its entries. So is a math workspace that opening the
note found unreadable and moved to quarantine, until a scan has found a new one; the cache remembers
that, and without the cache the workspace is only unknown again. A page store repaired with
losses is not told apart from an edit yet. A scan repairs nothing. It holds the
note's lock for reading, for at most 16 pages or about 20 ms at a time after reading the branch's manifest, and encodes and hashes
without the lock. Pages written during a scan may be listed as they were before; the scan says so, covers
only the objects it lists, so that a new one is not taken for deleted, and the next one corrects it.
