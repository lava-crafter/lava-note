// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Verifies and publishes the immutable, host-frozen phase 4.1C PDF. Never authors PDF bytes. */
internal object ProfileFrozenMemoryFixture {
    private const val FILE_NAME = "phase41c-memory-v2.pdf"
    const val SIZE = 38_640_614L
    const val SHA = "2099276802a49982c7a7d050111020c0a278acb1def264046187a65aa84b05bc"

    fun prepare(cacheDir: File, processIdentity: Map<String, Any>): Map<String, Any> {
        val cache = cacheDir.canonicalFile
        require(cache.isDirectory && cache.name == "cache" &&
            cache.parentFile?.name == "com.lavacrafter.notes.profile") {
            "Expected the com.lavacrafter.notes.profile cache directory"
        }
        val pid = processIdentity["processId"]
        require(pid is Int && pid > 0) { "processId must be a positive Int" }
        val start = processIdentity["processStartTicks"]
        require(start is String && start.isNotEmpty() && start.all { it in '0'..'9' } && start.any { it != '0' }) {
            "processStartTicks must be a nonempty positive numeric string"
        }
        val source = File(cache, FILE_NAME)
        require(source.isFile && source.length() == SIZE) { "Frozen v2 fixture missing or partial" }
        val digest = MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        require(sha == SHA) { "Frozen v2 fixture SHA differs; refusing regeneration/substitution" }
        val metadata = mapOf<String, Any>(
            "version" to "joint-v1", "kind" to "mixed", "sha256" to sha, "bytes" to SIZE,
            "pageCount" to 100, "pageWidth" to 1190, "pageHeight" to 1684, "tileFactor" to 2,
            "complexity" to "text-vector-raster", "expectedMarksPerPage" to 40000,
            "complexityCounts" to mapOf("textLinesPerPage" to 4, "fineGridLinesPerPage" to 43200,
                "vectorPathsPerPage" to 2400, "rasterImagesPerPage" to 4),
            "artifactOrigin" to "host-frozen-original-sha;independent-process-verification-not-pdf-authoring",
            "preparedByPid" to pid, "preparedProcessStartTicks" to start)
        val target = File(cache, "phase41c-memory-v2-metadata.json")
        val temporary = File(cache, target.name + ".tmp")
        try {
            temporary.writeText(JSONObject(metadata).toString())
            check(temporary.renameTo(target)) { "Cannot publish verified frozen fixture identity" }
        } catch (failure: Throwable) {
            temporary.delete()
            throw failure
        }
        return metadata
    }
}
