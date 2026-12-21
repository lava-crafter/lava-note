// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.state.SyncStateStoreContract
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The store contract of :sync on the real database and ancestor files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersistentSyncStateStoreContractTest : SyncStateStoreContract() {
    private val context = RuntimeEnvironment.getApplication()
    private val stores = ArrayList<PersistentSyncStateStore>()
    private val directories = ArrayList<File>()

    override fun newStore(): SyncStateStore {
        val directory = Files.createTempDirectory(context.noBackupFilesDir.apply { mkdirs() }.toPath(), "sync").toFile()
        directories += directory
        return PersistentSyncStateStore.open(context, directory, "fingerprint", allowMainThreadQueries = true).also { stores += it }
    }

    override fun storedAncestorContents(store: SyncStateStore): Int = (store as PersistentSyncStateStore).storedAncestorContents()

    @After fun tearDown() {
        stores.forEach { it.close() }
        directories.forEach { it.deleteRecursively() }
    }
}
