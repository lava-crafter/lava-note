// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.storagelab.KnownStorageIssues.expectAllReproduced
import com.lavacrafter.notes.data.storagelab.KnownStorageIssues.expectOnly
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageCrashMatrixTest {
    private lateinit var lab: StorageLab

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /**
     * [reproduces] lists the open issues this script is known to hit. Once one is fixed (removed
     * from [KnownStorageIssues.OPEN]) it is no longer required; while it is open, a run that stops
     * reproducing it fails, so the fix PR has to update the registry.
     */
    private fun runScript(script: Script, reproduces: Set<String>): MatrixResult {
        val result = CrashMatrix(lab).run(script)
        println("MATRIX ${script.name}: events=${result.eventCount} crashPoints=${result.crashPoints} " +
            "truncationRollbacks=${result.truncationRollbacks} lostRenames=${result.lostRenames} divergences=" + result.byIssue.mapValues { it.value.size })
        result.byIssue.forEach { (issue, list) -> list.take(2).forEach { println("   $issue $it") } }
        assertEquals("model disagrees with the code even without a crash", emptyList<String>(), result.baselineProblems)
        expectOnly(result.byIssue.mapValues { (_, list) -> list.map(Divergence::toString) }, script.name)
        expectAllReproduced(reproduces.filter(KnownStorageIssues::isOpen).toSet(), result.byIssue.keys, script.name)
        return result
    }

    // A1 and A6 were reproduced by these scripts until they were fixed; no open issue is reachable now.
    @Test fun strokeEditing() { runScript(StorageScripts.strokeEditing, reproduces = emptySet()) }
    @Test fun pageStructure() { runScript(StorageScripts.pageStructure, reproduces = emptySet()) }
    @Test fun duplicateThenDelete() { runScript(StorageScripts.duplicateThenDelete, reproduces = emptySet()) }
    @Test fun compaction() { runScript(StorageScripts.compaction, reproduces = emptySet()) }
    @Test fun content() { runScript(StorageScripts.content, reproduces = emptySet()) }
    @Test fun globalStrokes() { runScript(StorageScripts.globalStrokes, reproduces = emptySet()) }
    @Test fun pageLists() { runScript(StorageScripts.pageLists, reproduces = emptySet()) }
}
