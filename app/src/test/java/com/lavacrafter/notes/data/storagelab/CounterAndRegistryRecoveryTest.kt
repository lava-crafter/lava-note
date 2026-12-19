// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A lost branch registry or ID counter is recovered from the branches' page stores. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class CounterAndRegistryRecoveryTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
    }

    @After
    fun tearDown() {
        lab.close()
    }

    @Test
    fun aLostBranchRegistryIsRebuiltFromBranchesWithOnlyAPageStore() {
        lab.initializeNote()
        val other = runBlocking { lab.newRepository().createEmptyNoteBranch(lab.noteId, "other") }.branchId
        assertTrue(lab.fileStore.branchesFile(lab.noteId).delete())

        val branches = runBlocking { NoteBranchStore(lab.fileStore, ProtoBuf).ensureBranches(lab.noteId) }.map { it.branchId }.toSet()

        assertEquals(setOf(lab.branchId, other), branches)
    }

    @Test
    fun aLostImageCounterIsRecoveredFromThePageStore() {
        lab.initializeNote()
        val repository = lab.newRepository()
        val page = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        runBlocking {
            repository.saveImageObjectsForPages(
                lab.noteId, lab.branchId, setOf(page.pageId),
                listOf(ImageObjectData(id = 5L, pageIndex = 0, pageId = page.pageId, sourcePath = "images/a.png", xOnPage = 0f, yOnPage = 0f, width = 10f, height = 10f)),
            )
        }
        assertTrue(lab.fileStore.pageIdAllocatorFile(lab.noteId).delete())

        val floor = runBlocking { lab.newRepository().imageObjectIdFloor(lab.noteId) }

        assertTrue("$floor is past image 5", floor > 5L)
    }

    @Test
    fun aLostPageCounterIsRecoveredFromThePageStore() {
        lab.initializeNote()
        val pages = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }.pageContents.map { it.pageId }
        assertTrue(lab.fileStore.pageIdAllocatorFile(lab.noteId).delete())

        val added = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }.affectedPageId

        assertTrue("$added is past $pages", added > pages.max())
    }
}
