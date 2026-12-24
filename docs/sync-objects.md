# Sync Objects

How the content of a note is cut into objects for sync, and how each object is encoded. The sync
engine ([sync-protocol.md](./sync-protocol.md)) moves these bytes and compares their SHA-256
hashes; it does not look into them. The schema is [`sync-objects.proto`](./sync-objects.proto). The
encoding is in `:sync` (`com.lavacrafter.notes.sync.note`), the conversion from and to the stored
note in `:app` (`data/sync/`).

Only finding and encoding the objects exists so far. Nothing in the app runs it, and merging objects
and writing them back into a note are not implemented. The format can still change without a new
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
