# PDF rendering

## Architecture

`CanvasRenderCoordinator` is the shared viewport-event and motion control plane.
`PdfRenderParticipant` is its thin PDF adapter. `PdfRenderCoordinator` owns PDF
demand, queueing, cache state, pressure replans, and bitmap retirement.
`PdfTilePlanner` owns page geometry; `PdfMotionPolicy` chooses scheduling behavior;
and `PdfRasterizer` performs Pdfium raster work.

## Raster model

The renderer has two resources: a BASE page bitmap and HIGH tiles. HIGH tiles use
a fixed 512px, page-anchored grid and stable scale buckets. Tile identity is bound
to the source revision, page identity, scale bucket, and tile coordinates.

Motion publishes demand changes rather than drawing synchronously. Queue priority
serves visible HIGH demand before guard work. Bitmap reads remain draw-pass safe,
and cache eviction/recycling follows `RenderMemoryCoordinator` pressure decisions.
Pressure replans publish a new demand; they do not change tile identity or grid size.

## Diagnostics and tests

Debug diagnostics expose visible, cached, missing, and guard tile counts; demand
revision; viewport generation; effective scale; queue/rendering state; pressure
replan and protected-eviction counts; BASE/HIGH cache bytes; and raster/draw metrics.
The device harness consumes this single contract without renderer-mode branches.

Host gates:

```bash
./gradlew verifyFast
./gradlew verifyStatic
./gradlew verifyReleaseIsolation
```

Device suites:

```bash
./gradlew deviceAcceptance -Pserial=<serial> -Psuite=pdf-regression
./gradlew deviceAcceptance -Pserial=<serial> -Psuite=pdf-motion-regression
./gradlew deviceAcceptance -Pserial=<serial> -Psuite=pdf-performance
```

## Measurement debt

The final performance representative may already be cached at observation start.
Uncached first-HIGH latency and runtime raster throughput are not yet precisely
measured by the final gate. This is non-blocking measurement debt.
