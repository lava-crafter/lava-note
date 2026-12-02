// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files

/** Scalar-only handoff. Measurement must never author/import the PDF or rebuild note storage. */
internal data class ProfilePreparedNativeModelInput(
    val id: String,
    val noteId: Long,
    val pageId: Long,
    val revision: Long,
    val generation: Long,
    val idsSha256: String,
    val dataSha256: String,
    val preparedPid: Int,
    val preparedStartTicks: String,
    val pdfPreparedPid: Int,
    val pdfPreparedStartTicks: String,
    val bootId: String,
    val fingerprint: String,
    val noteFiles: Map<String, String>,
) {
    init {
        require(id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")))
        require(noteId > 0 && pageId > 0 && revision > 0 && generation > 0)
        require(listOf(idsSha256, dataSha256).all { it.matches(Regex("[0-9a-f]{64}")) })
        require(preparedPid > 0 && pdfPreparedPid > 0)
        require(listOf(preparedStartTicks, pdfPreparedStartTicks).all {
            it.matches(Regex("[0-9]+")) && (it.toLongOrNull() ?: 0) > 0 })
        require(if (pdfPreparedPid == preparedPid) pdfPreparedStartTicks == preparedStartTicks
            else pdfPreparedStartTicks.toLong() < preparedStartTicks.toLong())
        require(bootId.isNotBlank() && fingerprint.isNotBlank())
        ProfileNativeModelFileSnapshot.digest(noteFiles)
        require(noteFiles.filterKeys { it.startsWith("pdf/") }.values.singleOrNull() == "38640614:$FIXTURE_SHA") {
            "Prepared note must contain exactly the original PDF bytes"
        }
    }

    val filesSha256: String get() = ProfileNativeModelFileSnapshot.digest(noteFiles)

    fun inputFacts(): Map<String, Any> = mapOf(
        "noteId" to noteId, "branchId" to "main", "pageId" to pageId, "pageIndex" to 0,
        "manifestRevision" to revision, "storageGeneration" to generation,
        "strokeRows" to 5000, "pointCount" to 10000, "strokeIdsSha256" to idsSha256,
        "strokeDataSha256" to dataSha256, "fixtureSha256" to FIXTURE_SHA,
        "fixturePreparedByPid" to pdfPreparedPid, "fixturePreparedStartTicks" to pdfPreparedStartTicks,
        "dataOnlyPrimingReads" to 0, "preparedInputId" to id,
        "notePreparedByPid" to preparedPid, "notePreparedStartTicks" to preparedStartTicks,
        "preparedBootId" to bootId, "noteFilesSha256" to filesSha256, "noteFileCount" to noteFiles.size,
    )

    fun publish(cache: File) {
        requireNewArtifact(cache, id)
        val target = target(cache, id)
        val temporary = File(cache, target.name + ".tmp")
        val json = JSONObject(inputFacts() + mapOf(
            "contract" to CONTRACT, "diagnosticOnly" to true, "acceptanceEligible" to false,
            "fingerprint" to fingerprint, "noteFiles" to noteFiles))
        try {
            temporary.writeText(json.toString())
            check(temporary.length() <= MAX_METADATA_BYTES)
            check(temporary.renameTo(target)) { "Cannot publish prepared input" }
        } finally { temporary.delete() }
    }

    companion object {
        const val CONTRACT = "phase6-native-model-input-v2"
        const val FIXTURE_SHA = "2099276802a49982c7a7d050111020c0a278acb1def264046187a65aa84b05bc"
        private const val MAX_METADATA_BYTES = 1024L * 1024

        fun requireNewArtifact(cache: File, id: String) {
            val target = target(cache, id)
            val temporary = File(target.parentFile, target.name + ".tmp")
            check(!target.exists() && !Files.isSymbolicLink(target.toPath())) { "Refusing to overwrite prepared input" }
            check(!temporary.exists() && !Files.isSymbolicLink(temporary.toPath())) { "Partial prepared input exists" }
        }

        private fun target(cache: File, id: String): File {
            val parent = requireNotNull(cache.parentFile)
            require(cache.isDirectory && !Files.isSymbolicLink(cache.toPath()) &&
                !Files.isSymbolicLink(parent.toPath()) && cache.name == "cache" &&
                parent.name == "com.lavacrafter.notes.profile")
            require(id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")))
            return File(cache.canonicalFile, "phase6-native-model-input-v2-$id.json")
        }

        fun artifactSha256(cache: File, id: String): String {
            val file = target(cache, id)
            require(file.isFile && file.length() in 1..MAX_METADATA_BYTES && file.canonicalFile == file.absoluteFile)
            return MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
        }

        fun load(cache: File, id: String, measuredPid: Int, bootId: String, fingerprint: String): ProfilePreparedNativeModelInput {
            val file = target(cache, id)
            require(file.isFile && file.length() in 1..MAX_METADATA_BYTES && file.canonicalFile == file.absoluteFile)
            val value = JSONObject(file.readText())
            require(value.get("contract") == CONTRACT && value.get("diagnosticOnly") == true &&
                value.get("acceptanceEligible") == false && value.get("preparedInputId") == id)
            fun number(key: String): Long {
                val n = value.get(key)
                require(n is Int || n is Long) { "Expected integer: $key" }
                return (n as Number).toLong()
            }
            fun pid(key: String): Int = number(key).also { require(it in 1..Int.MAX_VALUE.toLong()) }.toInt()
            fun string(key: String): String = value.get(key).also { require(it is String) { "Expected string: $key" } } as String
            val files = value.getJSONObject("noteFiles")
            val snapshot = files.keys().asSequence().associateWith { key -> files.get(key).also { require(it is String) } as String }
            val result = ProfilePreparedNativeModelInput(id, number("noteId"), number("pageId"),
                number("manifestRevision"), number("storageGeneration"), string("strokeIdsSha256"),
                string("strokeDataSha256"), pid("notePreparedByPid"), string("notePreparedStartTicks"),
                pid("fixturePreparedByPid"), string("fixturePreparedStartTicks"),
                string("preparedBootId"), string("fingerprint"), snapshot)
            require(measuredPid > 0 && result.preparedPid != measuredPid && result.pdfPreparedPid != measuredPid)
            require(result.bootId == bootId && result.fingerprint == fingerprint)
            for ((key, expected) in result.inputFacts()) {
                val actual = value.get(key)
                require(if (expected is Number) actual is Number && (actual is Int || actual is Long) &&
                    actual.toLong() == expected.toLong() else actual == expected) { "Prepared input differs: $key" }
            }
            return result
        }
    }
}
