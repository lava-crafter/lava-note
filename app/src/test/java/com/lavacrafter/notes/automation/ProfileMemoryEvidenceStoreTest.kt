// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProfileMemoryEvidenceStoreTest {
    @Test fun failedPublicationCannotReplaceTheLastCompleteSnapshot() {
        val directory = Files.createTempDirectory("memory-evidence").toFile()
        try {
            val destination = directory.resolve("batch.json")
            ProfileMemoryEvidenceStore(destination).use { store ->
                store.append("{\"rawNativeBytes\":42}")
                store.publish("{\"completedCycles\":0}")
                val previous = destination.readText()
                store.append("{\"rawNativeBytes\":17}")
                directory.resolve("batch.json.tmp").mkdir()
                assertThrows(java.io.IOException::class.java) { store.publish("{\"completedCycles\":1}") }
                assertEquals(previous, destination.readText())
                directory.resolve("batch.json.tmp").delete()
                store.publish("{\"completedCycles\":1}")
                assertEquals(2, Json.parseToJsonElement(destination.readText()).jsonObject.getValue("records").jsonArray.size)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun incrementalPublicationsKeepEveryRawRecordAndAllowFinalPublishAfterClose() {
        val directory = Files.createTempDirectory("memory-evidence").toFile()
        try {
            val destination = directory.resolve("batch.json")
            val store = ProfileMemoryEvidenceStore(destination)
            store.publish("{\"completedCycles\":0,\"failure\":null}")
            assertEquals(0, Json.parseToJsonElement(destination.readText()).jsonObject.getValue("records").jsonArray.size)
            repeat(1000) { id ->
                store.append("{\"atNanos\":$id,\"rawNativeBytes\":${1000-id},\"kind\":\"sample\"}")
                if (id % 100 == 0) store.publish("{\"completedCycles\":$id,\"failure\":null}")
            }
            store.close()
            store.close()
            store.publish("{\"completedCycles\":30,\"failure\":null}")
            val result = Json.parseToJsonElement(destination.readText()).jsonObject
            assertEquals("30", result.getValue("completedCycles").jsonPrimitive.content)
            val records = result.getValue("records").jsonArray
            assertEquals(1000, records.size)
            records.forEachIndexed { id, record ->
                assertEquals(id.toString(), record.jsonObject.getValue("atNanos").jsonPrimitive.content)
                assertEquals((1000-id).toString(), record.jsonObject.getValue("rawNativeBytes").jsonPrimitive.content)
            }
            assertThrows(IllegalStateException::class.java) { store.append("{}") }
        } finally { directory.deleteRecursively() }
    }

    @Test fun recordBoundFailsClosedWithoutDroppingOrReplacingPreviousEvidence() {
        val directory = Files.createTempDirectory("memory-evidence").toFile()
        try {
            val destination = directory.resolve("batch.json")
            ProfileMemoryEvidenceStore(destination).use { store ->
                repeat(150_000) { store.append("{}") }
                assertThrows(IllegalStateException::class.java) { store.append("{}") }
                store.publish("{\"failure\":\"overflow\"}")
                val result = Json.parseToJsonElement(destination.readText()).jsonObject
                assertEquals(150_000, result.getValue("records").jsonArray.size)
                assertEquals("overflow", result.getValue("failure").jsonPrimitive.content)
            }
        } finally { directory.deleteRecursively() }
    }
}
