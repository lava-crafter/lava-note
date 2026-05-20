# Storage Format

This document describes the long-term storage model for lava_note.

Goals:

- stable persistence
- large document scalability
- backward compatibility
- efficient migrations
- PDF annotation support
- future synchronization support

## Storage layers

Recommended structure:

```text
Room metadata
 -> protobuf payloads
 -> runtime decoded objects
```

Room stores indexed/queryable metadata.

Large payloads such as strokes or annotation pages should use protobuf blobs.

## Room schema

## NoteEntity

```text
noteId
createdAt
updatedAt
title
noteType
viewportState
```

`noteType` examples:

- free_canvas
- pdf_annotation

## PdfDocumentEntity

```text
documentId
sourceUri
localCopyPath
fingerprint
pageCount
createdAt
updatedAt
```

## PdfAnnotationSetEntity

```text
annotationSetId
documentId
name
visible
active
createdAt
updatedAt
```

## PageEntity

Represents a logical annotation page.

```text
pageId
ownerId
ownerType
pageIndex
payloadPath
updatedAt
```

`ownerType`:

- note
- pdf_annotation_set

`payloadPath` points to protobuf payload storage.

## StrokeEntity (optional future normalization)

A future optimization may split heavy pages into chunked stroke storage.

## Protobuf schema

Recommended direction:

```protobuf
message StrokePoint {
  float x = 1;
  float y = 2;
  float pressure = 3;
  float tilt = 4;
  int64 time = 5;
}

message Stroke {
  string stroke_id = 1;
  repeated StrokePoint points = 2;
  int32 color = 3;
  float width = 4;
  float opacity = 5;
  string brush_type = 6;
}

message Shape {
  string shape_id = 1;
  string type = 2;
}

message AnnotationPagePayload {
  repeated Stroke strokes = 1;
  repeated Shape shapes = 2;
}
```

Important rules:

- preserve unknown protobuf fields
- avoid reusing field numbers
- append new optional fields instead of breaking old fields

## Coordinate systems

## Free-canvas coordinate system

Recommended:

```text
origin: top-left
x: right positive
y: down positive
unit: logical canvas units
```

Coordinates should remain independent from screen DPI.

Viewport transforms convert:

```text
canvas space <-> screen space
```

## PDF page coordinate system

PDF annotation coordinates should be normalized to page space.

Recommended:

```text
origin: top-left of PDF page
x/y normalized to page dimensions
```

Benefits:

- stable across zoom levels
- stable across device sizes
- easier export/import

Recommended normalized format:

```text
0.0 -> 1.0 range per page axis
```

Alternative:

store PDF-native point units.

Whichever approach is used, it must remain stable across renders.

## Object identity

Every persisted object should have a stable UUID.

Examples:

- strokeId
- shapeId
- textBoxId
- annotationSetId

This is important for:

- undo/redo
- synchronization
- selection
- incremental saves

## Versioning strategy

## Database versioning

Use Room migrations.

Rules:

1. Never silently destroy user notes.
2. Prefer additive migrations.
3. Avoid giant monolithic tables.
4. Keep metadata separate from heavy payloads.

## Payload versioning

Each protobuf payload should contain:

```text
payloadVersion
```

This allows:

- independent payload upgrades
- lazy migration
- partial rebuilds

## Migration strategy

Recommended order:

1. migrate metadata tables
2. validate payload versions
3. lazily migrate heavy payloads when opened

Large documents should not require full eager migration during app startup.

## Backward compatibility

Requirements:

- old notes should continue loading
- unknown fields should be preserved
- future versions should tolerate missing optional fields

Rules:

1. never reuse protobuf field ids
2. never change semantic meaning of an existing field
3. prefer adding optional fields
4. preserve unknown protobuf fields whenever possible

## Future synchronization considerations

The storage model should support future sync.

Recommended future properties:

- append-friendly history
- page-level incremental updates
- object-level UUIDs
- conflict resolution at object granularity

## Performance considerations

Storage should:

- avoid loading all pages simultaneously
- lazily decode protobuf payloads
- support chunked persistence
- debounce frequent saves
- separate transient overlays from committed content

Large PDFs and large stroke collections should remain navigable without full memory residency.
