Project Context

    App: clean_white_board (Android Kotlin-only project).

    Goal: Implement high-performance, low-storage-footprint handwriting persistence.

    Current Stack: AndroidX Ink (Rendering) -> Canvas (History Layer) -> Storage.

Core Architectural Decisions

    Format: Binary Protobuf (via kotlinx.serialization).

        Strict Rule: DO NOT use JSON or XML for stroke data.

    Strategy: Snapshot + Append-only Log (WAL).

        Base state is stored in a compressed snapshot.

        New strokes are appended incrementally to a log file to ensure zero-latency writing.

    Brush preset settings are stored separately from note content in DataStore. The current implementation uses a protobuf snapshot encoded as Base64, so brush state can be restored without touching note files.

    Separation of Concerns:

        Room DB: Stores Metadata only (ID, Title, Date, CoverPath).

        File System: Stores Content (Stroke Data, Preview Images).

1. Directory Structure & File Formats

Storage root: context.filesDir/notes/{noteId}/
File Name	Format	Purpose	Strategy
snapshot.bin	Protobuf + GZIP	The full board state up to the last "save".	Overwrite on save/compact.
ops.bin	Protobuf (Delimited)	Incremental operations (Add Stroke, Undo, Clear).	Append immediately after drawing.
preview.png	Bitmap	Thumbnail for the grid view.	Overwrite on exit.
2. Data Models (The Contract)

Use kotlinx.serialization with Protobuf. Precision is optimized for size.
Kotlin

import kotlinx.serialization.Serializable

// 1. The smallest unit: A point on the screen
@Serializable
data class PointData(
    val x: Float, // Absolute X
    val y: Float, // Absolute Y
    val p: Float, // Pressure (0.0 - 1.0)
    val t: Long   // Relative timestamp (ms) from stroke start
)

// 2. A complete stroke
@Serializable
data class StrokeData(
    val id: String,        // UUID
    val points: List<PointData>,
    val color: Int,        // ARGB Int
    val width: Float,      // Brush size
    val toolType: Int      // Enum: PEN=0, MARKER=1, ERASER=2
)

// 3. Operation Wrapper for the Log (ops.bin)
@Serializable
data class NoteOperation(
    val type: OpType,
    val stroke: StrokeData? = null, // Present if type is ADD
    val targetId: String? = null    // Present if type is REMOVE
)

enum class OpType { ADD, REMOVE, CLEAR }

// 4. The Full Board State (snapshot.bin)
@Serializable
data class NoteSnapshot(
    val version: Int = 1,
    val strokes: List<StrokeData>,
    val viewportX: Float = 0f,
    val viewportY: Float = 0f,
    val zoom: Float = 1f
)

3. Implementation Logic
A. Dependencies

Add to libs.versions.toml or build.gradle.kts:
Kotlin

implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.6.3")

B. The Repository Layer (NoteContentRepository)
1. Loading a Note (loadNote(noteId))

    Check if files/notes/{noteId} exists.

    Read Snapshot: Decode snapshot.bin (Gunzip -> Protobuf Decode).

    Replay Log: Read ops.bin stream. Since it is appended data, read object-by-object using decodeFromStream.

    Merge: Apply operations to the snapshot state in memory.

    Return: A complete list of Stroke objects ready for the Canvas.

2. Writing (Runtime)

    Trigger: When StrokeManager finishes a stroke (user lifts finger).

    Action:

        Convert Stroke to NoteOperation(ADD, strokeData).

        Open ops.bin in APPEND mode (FileOutputStream(file, true)).

        Write the Protobuf bytes immediately.

        Note: This must be non-blocking (Dispatchers.IO) but serial (Mutex might be needed if strokes are very fast).

3. Saving / Compacting (compact(noteId))

    Trigger: onPause, onStop, or when ops.bin exceeds 50 entries.

    Action:

        Take the current full state from memory (merged strokes).

        Create a NoteSnapshot object.

        Serialize to Protobuf -> GZIP -> Write to snapshot.bin.tmp.

        Atomic Rename: snapshot.bin.tmp -> snapshot.bin.

        Delete or Clear ops.bin.

4. Performance Optimizations (Required)

    Coordinate Precision:

        When saving PointData, round Float to 1 or 2 decimal places if possible before serialization to aid compression (optional, but recommended).

    GZIP:

        ALWAYS use GZIPOutputStream for snapshot.bin.

        DO NOT use GZIP for ops.bin (it complicates appending).

    Buffering:

        Use BufferedOutputStream for file writes.

5. Migration Strategy (Future Proofing)

    If version in NoteSnapshot increments, create a migration mapping function in the Repository before loading into the UI.

    For now, strictly use version = 1.