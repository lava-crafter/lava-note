# Documentation

This directory contains documentation for the currently implemented application
and the active, scoped PDF/ink optimization roadmap below. Historical plans are
not current execution requirements. The staged UI optimization plan and
acceptance records are indexed under [`plans`](./archive/plans/README.md).

## Active optimization roadmap

- [`performance/canvas-joint-optimization-plan.md`](./performance/canvas-joint-optimization-plan.md) — the single sequential execution plan, including prerequisites, scope, validation, and stop conditions for each phase.
- [`performance/README.md`](./performance/README.md) — evidence and historical-method index; it does not define a second execution contract.
- [`storage-optimization-plan.md`](./storage-optimization-plan.md) — phased PR plan for storage durability, page operations and imports (#141).

## Math plugin migration proposal

- [`ARCHITECTURE_AND_MIGRATION_PLAN.md`](./ARCHITECTURE_AND_MIGRATION_PLAN.md) — proposed cross-process math plugin architecture and confirmed API 30 minimum; phase execution plans live in the sibling `lava_math_plugin/plan/` repository. This is not a description of implemented functionality.

## Current system documentation

- [`current-architecture.md`](./current-architecture.md) — implemented ownership, runtime boundaries, and data flow.
- [`storage-format.md`](./storage-format.md) — current on-disk files and serialization formats.
- [`pdf-rendering.md`](./pdf-rendering.md) — implemented PDF rendering pipeline and cache behavior.
- [`tools.md`](./tools.md) — currently available drawing and editing tools.
- [`performance.md`](./performance.md) — performance constraints and measurement guidance.
- [`testing.md`](./testing.md) — test strategy and coverage boundaries.
- [`test-guide.md`](./test-guide.md) — executable local and device-test commands.
- [`ui-semantic-naming.md`](./ui-semantic-naming.md) — stable UI automation naming contract.
- [`tasks-phase6.md`](./tasks-phase6.md) — note Tasks sidebar, reverse references and validation boundaries (#109).
- [`tasks-phase7.md`](./tasks-phase7.md) — v3 whole-library backup, legacy compatibility and identity-safe append import (#109).
- [`tasks-phase8.md`](./tasks-phase8.md) — scale/device acceptance, cross-process draft recovery and explicit release gate (#109).

## Detailed manuals

- [`../manual/README.md`](../manual/README.md) — manual index.
- [`../storage.md`](../storage.md) — storage and PDF asset lifecycle.

## Historical material

Completed plans, superseded designs, investigations, and development notes live under
[`archive/`](./archive/). They are retained for traceability and are not current requirements.
