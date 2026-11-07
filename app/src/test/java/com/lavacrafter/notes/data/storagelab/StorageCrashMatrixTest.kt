package com.lavacrafter.notes.data.storagelab

import android.content.Context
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

    private fun runScript(script: Script): MatrixResult {
        val result = CrashMatrix(lab).run(script)
        println("MATRIX ${script.name}: events=${result.eventCount} crashPoints=${result.crashPoints} " +
            "divergences=" + result.byIssue.mapValues { it.value.size })
        result.byIssue.forEach { (issue, list) -> list.take(2).forEach { println("   $issue $it") } }
        assertEquals("model disagrees with the code even without a crash", emptyList<String>(), result.baselineProblems)
        expectOnly(result.byIssue.mapValues { (_, list) -> list.map(Divergence::toString) }, script.name)
        return result
    }

    @Test fun strokeEditing() { runScript(StorageScripts.strokeEditing) }
    @Test fun pageStructure() { runScript(StorageScripts.pageStructure) }
    @Test fun duplicateThenDelete() { runScript(StorageScripts.duplicateThenDelete) }
    @Test fun compaction() { runScript(StorageScripts.compaction) }
}
