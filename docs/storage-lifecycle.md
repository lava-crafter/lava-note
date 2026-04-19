# Storage Contract

This document reflects the current note storage schema used by the app.

## Files

- `snapshot.bin`: compressed protobuf snapshot of the note state.
- `ops.bin`: append-only protobuf operation log.
- `preview.png`: generated preview image.

## Current Schema

The persisted stroke contract is additive and versioned.

```kotlin
@Serializable
data class PointData(
    val x: Float,
    val y: Float,
    val p: Float,
    val t: Long,
    val tiltRadians: Float = StrokeInput.NO_TILT,
    val orientationRadians: Float = StrokeInput.NO_ORIENTATION
)

@Serializable
data class StrokeData(
    val id: Int,
    val points: List<PointData>,
    val color: Int,
    val width: Float,
    val toolType: Int,
    val penMode: Int = PenMode.FOUNTAIN_PEN.storageValue,
    val epsilon: Float = 0.1f,
    val strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH,
    val pageIndex: Int
)

@Serializable
data class NoteSnapshot(
    val version: Int = 4,
    val strokes: List<StrokeData>,
    val viewportX: Float = 0f,
    val viewportY: Float = 0f,
    val zoom: Float = 1f
)
```

## Compatibility Rules

- Older snapshots continue to decode because every new field has a default value.
- Stylus-only dynamics stay optional through `NO_TILT` and `NO_ORIENTATION` sentinels.
- The note repository keeps using protobuf + GZIP for snapshots and append-only protobuf for operations.
- `epsilon` is stored with each stroke so AndroidX Ink can rebuild the same brush behavior on reload.
- `strokeUnitLengthCm` is stored with each stroke so stroke thickness and pressure replay with the same physical scale as the live Ink surface.

## Design Notes

- Keep geometry compact; do not store full meshes or rasterized stroke bitmaps in note files.
- Persist only the inputs needed to reconstruct the same Ink stroke on replay.
- Finger strokes pay no extra per-point cost for stylus texture fields unless those values are actually present.
