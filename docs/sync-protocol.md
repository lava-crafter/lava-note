# Sync Protocol

This document describes the sync protocol implemented by the `:sync` module: what two replicas
send each other over one byte stream, and how each side decides what to fetch, write and merge.
The message schema is [`sync-protocol.proto`](./sync-protocol.proto).

`:sync` is plain Kotlin/JVM with no Android dependency, so that a non-Android build can reuse it
or implement this document in another language. The app implements its state store but does
not sync yet. Until a release
syncs with it, the wire format can still change without a version bump; after that, changes
follow the compatibility rules below.

## Scope

- The engine needs one ordered, reliable byte stream per session, and the transport is trusted
  to authenticate the peer: the stream only reaches devices the user paired. The engine checks
  that the peer's device ID is the one the transport names, if the transport names one.
- The engine knows objects only as keys and bytes. An object repository (one per object type, in
  the app) reads, writes and merges content; a state store keeps the index and the per-peer state
  between sessions.
- Sessions are pairwise. Changes spread to a third replica through whichever replica syncs with
  it next; version vectors keep that correct.

## Identities

| Name | Type | Meaning |
| --- | --- | --- |
| Device ID | string | The transport's identity of a device. Used to find the peer's state and to break ties. |
| Instance ID | fixed64 | Identity of one replica's data. Regenerated whenever the data may have gone back in time (backup restored, app reinstalled, sync state lost). Version vectors count changes per instance, so a counter is never reused for different content. |
| Index ID | fixed64 | Identity of one numbering of a replica's index. A new instance always gets a new index ID; rebuilding the index can change the index ID alone. |
| Object key | (type, id) | Names one object. Both strings are opaque to the engine; the type selects the repository. |
| Content hash | 32 bytes | SHA-256 of the object's canonical bytes. Repositories must encode an object the same way every time. |
| Version vector | list of (instance, counter) | For each instance, how many of its changes the version includes. Counters are positive; a missing instance counts as 0. On the wire, entries are sorted by instance ID. |

Device IDs are ordered by their UTF-8 bytes compared as unsigned values.

What an implementation must keep about identities in its state store:

- The state must never go back in time once a peer may have seen it. Store every change durably
  (surviving a power loss, not only a crash) before sending a frame that reports it: a counter or a
  sequence number the peer saw and this side then forgot would be used again for something else, and
  the two sides would agree on a version while holding different content, without any error.
- Wherever the state may come back older than what a peer saw (a backup restored, the app
  reinstalled, the state database lost, damaged or of another version, the data copied to another
  device), start over: a new instance ID, a new index ID, and no index, peer state or ancestors.
  Keeping sync state out of backups makes a restore look like the first case.
- Never clear the index while keeping the instance ID: versions counted again from 1 repeat versions
  peers already hold. A rebuilt index that keeps the instance ID keeps every version vector and only
  numbers the records again, under a new index ID.

## Index

Every replica keeps an index: for each object key, the version it holds (a `Record`):

| Field | Meaning |
| --- | --- |
| `type`, `id` | Object key. |
| `version` | Version vector, never empty. |
| `hash` | Content hash; empty for a deleted object (a tombstone, kept so that the deletion spreads). |
| `size` | Content length in bytes; 0 when deleted. |
| `sequence` | Position in the sender's index. Every change to the index (local edit, received version, merge result) stores the record again with the next sequence number. |
| `modified_at_millis`, `modified_by` | When and on which device this version was made (wall clock, device ID). Used only to break ties. |

A local change increments the replica's own counter in the object's version vector. A version
received from a peer is stored with the peer's version vector unchanged.

## Framing

Each frame is an unsigned varint length followed by that many bytes of one encoded `Frame`. A
frame is at most 4 MiB; a longer length is a protocol error. The stream carries nothing else.

## Session

Both sides run the same steps; there is no client or server.

1. **Hello.** Each side sends `Hello` first: protocol version, device ID, instance ID, index ID.
   If the versions differ, the receiver sends `Close(UNSUPPORTED_VERSION)` and ends the session.
   A peer with an empty device ID, the receiver's own device ID, or not the device the transport
   named is refused with `Close(WRONG_PEER)`.
2. **Peer state.** The receiver compares the `Hello` with what it stored for that device:
   - unknown device, or a different instance ID: it forgets the peer's index and the common
     ancestors shared with it (the peer's data may have gone back in time, so what the two once
     agreed on is no longer a common ancestor);
   - same instance, different index ID: it forgets the peer's index but keeps the ancestors.
3. **IndexRequest.** Each side then sends `IndexRequest` with the peer's index ID and the highest
   sequence it holds of that index (0 after forgetting it).
4. **IndexUpdate.** On `IndexRequest`, a side sends the records of its index with a higher
   sequence, in increasing sequence order, in batches. If the request names another index ID, or
   a sequence beyond the end of its index, it sends its whole index instead and sets `reset` on
   the first batch (sent even if the index is empty); the receiver then forgets the sender's index
   before storing the batch. Records changed during the session are sent as further batches.
   Each received batch is stored, together with the highest sequence received, before the next
   frame is processed, so a session cut off midway resumes from there.
5. **Settling objects.** For every object the peer has a record of, the receiver compares its own
   record with the peer's:

   | Versions | Action |
   | --- | --- |
   | Equal | Nothing to fetch. The content becomes the common ancestor with this peer. |
   | Own is newer | Nothing; the peer fetches it. |
   | Peer's is newer | If the hashes are equal (or both deleted), store the peer's record. If the peer's is a deletion, delete. Otherwise request the content by hash and write it. The write is a compare-and-set against the local hash; if the local content moved on meanwhile, nothing is written and the next local change decides, unless the local content already is the peer's (written before the record was stored), in which case the record is stored. |
   | Concurrent, same hash | Store the element-wise maximum of both version vectors, with no new counter. Both sides compute the same record. |
   | Concurrent, different hash | Only the side with the **smaller device ID** merges: it fetches the peer's content and asks the repository for a three-way merge of (common ancestor, own, peer's). The result is written with the version vector max(own, peer's) plus one change of its own instance, and announced like any other change; the other side then sees a newer version and fetches it. |

   The repository may defer a write or merge (for example, while the object is open in an
   editor); the object then stays as it is until a later session. Objects larger than the
   receiver's limit are not fetched and also stay for later.
6. **Request and Data.** `Request` names an object and the hash wanted. The reply is one or more
   `Data` frames with the same `request_id`, in order: `total_size` is the content length,
   `offset` the position of the chunk. The reply is complete when `offset` plus the chunk length
   reaches `total_size` (an empty object is one empty chunk). If the sender no longer holds that
   content, it replies once with `unavailable = true`; the requester waits for the next record
   of that object. The requester checks the SHA-256 of the assembled content against the
   requested hash and the size against the record; a mismatch is a protocol error.
7. **Assets.** The files notes refer to (PDFs and images) are not objects; see [Assets](#assets).
8. **Done.** A side that has nothing left to do (no open requests, nothing left to settle, every
   record of its index sent, no asset it still wants from the peer) sends `Done(local_sequence, peer_sequence)`: the newest sequence of
   its own index it has sent and the newest sequence of the peer's index it has stored. It sends
   a new `Done` whenever those change and it is idle again. When a side receives a `Done` that is
   the mirror image of a `Done` it sent (`local_sequence` and `peer_sequence` swapped), both sides
   were idle with the same view of each other's index: the session ends. The other side reaches
   the same point when it reads the mirrored `Done`, so neither waits for a frame that never
   comes. A local change made after that waits for the next session. A side that sent `Done` still
   answers requests until the session ends.
9. **Close.** Either side may send `Close` with a code and a reason on an error and then close
   the stream. Any frame that breaks these rules (a frame before `Hello`, a second `Hello` or
   `IndexRequest`, records out of order, data for an unknown request, an invalid asset request or reply, a malformed frame) is a
   protocol error: the receiver sends `Close(PROTOCOL_ERROR)` and stops.

A side whose session has ended sends its remaining frames, ends its direction of the stream, reads
the peer's direction to its end, dropping any frames that still arrive, and only then closes the
stream. Closing earlier, with unread bytes left, resets a socket, and the peer could lose the last
frames.

When the stream ends before the session has ended, the session fails. Everything stored up to
then stays valid; the next session continues from it.

## Assets

An asset is a file a note refers to, named by the note's UUID and its path in the note:
`pdf/<name>` or `images/<name>`. Assets have no records, versions or deletions. Each side finds for
itself which files its notes refer to and lack, asks the peer for those, and removes on its own the
files its notes no longer refer to. That one side removed a file says nothing to the other, which may
have a page that still needs it. So a page always arrives before the files it refers to.

- `AssetRequest` asks for up to `length` bytes (1 byte to 1 MiB) from `offset`. `hash` is the SHA-256 of the
  whole file. It is empty when the requester does not know it, which is only so when a file whose name
  does not have it is asked for from its start: assets are named `<sha256>.<extension>`, older ones are not.
- Each request gets exactly one `AssetData` with its `request_id`, in the order of the requests. It
  carries the SHA-256 and the size of the whole file, as the sender computed them, the requested `offset`, and
  `min(length, total_size - offset)` bytes; none when `offset` is at or past the end.
- `unavailable = true` is the only other reply: the sender does not have the file, does not offer it to this
  peer, cannot read it, or has one with another hash than requested. It does not say which. The
  requester does not ask for the file again in this session, with one exception: when it resumes a file
  whose name does not have the hash, the sender may have another file under that name, so it asks once more
  from the start, without a hash.
- The requester asks for the next part only as it gets the last ones, so neither side ever holds more
  than the parts in flight. Both keep answering and settling objects meanwhile. To resume a file that
  an earlier session left unfinished, it asks from the offset it has reached, with the hash.
- The requester checks the size and the SHA-256 of the complete file before it uses it. A complete
  file that does not match is dropped: the bytes may have been damaged on its own disk. A reply that
  does not match its request, or gives another hash or size than an earlier one for the file, is a protocol error.

## Merging

The engine passes the repository the common ancestor (or the fact that none is known), both
contents (null for a deleted object), when and where each was made, and a "newer wins"
preference for conflicts the merge cannot settle: the later `modified_at_millis` wins, then the
greater `modified_by` device ID, then the greater hash (a deletion counts as the smallest). The
module provides deterministic helpers for repositories to build their merges from:

| Helper | Rule |
| --- | --- |
| `mergeValue` | One value: a change on one side wins; changes on both sides are a conflict, settled by the preference and reported with the losing value. Without an ancestor, any difference is a conflict. |
| `mergeSet` | An element stays unless one side removed it; an element either side added is added. |
| `mergeMap` | Keys as in `mergeSet`, except that a key removed on one side and changed on the other is kept with the changed value; values present on both sides are merged by the caller. |
| `mergeOrderedList` | Membership as in `mergeSet`. The order of the side that reordered the shared elements wins (the preferred side if both did); elements only the other side has are placed right after their predecessor on that side. |
| `RecordMerge` | A record field by field with `mergeValue`, collecting each conflict with its field name. |

Each helper gives the same result when the two sides (and with them the preference) are
swapped, returns a value unchanged when both sides hold it, and takes a change made on one side
only as it is.

## Limits

Defaults of the current implementation:

| Limit | Default |
| --- | --- |
| Frame size | 4 MiB (fixed) |
| `Data` chunk | 1 MiB |
| Largest object fetched | 64 MiB |
| Requests in flight | 8, and 16 MiB of requested content (one larger object at a time is still fetched) |
| Records per `IndexUpdate` | 256, and about 1 MiB |
| `AssetData` chunk asked for | 256 KiB (at most 1 MiB, fixed) |
| Asset requests in flight | 8 |
| Disk space left free by fetching assets | 256 MiB |
| Unfinished assets kept for a later session | the 3 newest, for 7 days |

## Compatibility

- Every field has a default value and is left out when it holds it; a missing field reads as its
  default. Fields a receiver does not know are skipped, so later versions can add fields to
  existing messages.
- A frame type the receiver does not know is a protocol error. New frame types, and any change
  in meaning, need a new protocol version; both sides must send the same version.
- `docs/sync-protocol.proto` is checked against the message classes by `WireSchemaTest`.
