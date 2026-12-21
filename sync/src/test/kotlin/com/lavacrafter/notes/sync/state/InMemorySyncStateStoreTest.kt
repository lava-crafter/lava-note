// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.state

class InMemorySyncStateStoreTest : SyncStateStoreContract() {
    override fun newStore(): SyncStateStore = InMemorySyncStateStore(1, 2)

    override fun storedAncestorContents(store: SyncStateStore): Int = (store as InMemorySyncStateStore).storedAncestorContents
}
