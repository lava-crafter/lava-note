# Documentation

This directory describes the architecture and formats of the code as it is now.
How to build, test and contribute is in [`../CONTRIBUTING.md`](../CONTRIBUTING.md).

- [`current-architecture.md`](./current-architecture.md) — ownership, runtime boundaries and data flow.
- [`storage-format.md`](./storage-format.md) — on-disk files and serialization formats.
- [`storage-lifecycle.md`](./storage-lifecycle.md) — note storage and PDF asset lifecycle.
- [`pdf-rendering.md`](./pdf-rendering.md) — PDF rendering pipeline and cache behaviour.
- [`ink-pdf-implementation.md`](./ink-pdf-implementation.md) — ink and PDF alignment and rendering contract.
- [`palm-rejection.md`](./palm-rejection.md) — touch navigation and palm rejection.
- [`math-implementation.md`](./math-implementation.md) — math module implementation.
- [`sync-protocol.md`](./sync-protocol.md) — sync protocol and wire format of the `:sync` module ([schema](./sync-protocol.proto)).
- [`sync-objects.md`](./sync-objects.md) — what a note is to sync: its objects and their encoding ([schema](./sync-objects.proto)).
- [`sync-tasks.md`](./sync-tasks.md) — the task library as a sync object, and how it merges ([schema](./sync-tasks.proto)).
