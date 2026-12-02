// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RenderNode
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Explicit profile-only terminal snapshot; never called automatically or exposed in UI. */
object ProfileRenderNodeUsageSnapshot {
    private const val MAX_NODES = 2048
    private const val MAX_OUTPUT_BYTES = 1024 * 1024
    private const val FILE_NAME = "phase6-rendernode-usage.json"
    private var initializedCachePath: String? = null

    @JvmStatic
    @Synchronized
    fun initialize(cacheDir: File) {
        val canonical = cacheDir.canonicalFile
        require(canonical.isDirectory && canonical.name == "cache" &&
            canonical.parentFile?.name == "com.lavacrafter.notes.profile") {
            "Expected the com.lavacrafter.notes.profile cache directory"
        }
        initializedCachePath = canonical.path
    }

    /** Driver must establish and pin a strong observer array before invoking, then unpin it. */
    @JvmStatic
    fun capturePrefix(nodes: Array<Any?>, count: Int): Long {
        require(nodes.size <= MAX_NODES && count in 0..nodes.size)
        return capture(nodes.copyOf(count))
    }

    @JvmStatic
    @Synchronized
    fun capture(nodes: Array<Any?>): Long {
        require(nodes.size <= MAX_NODES) { "At most $MAX_NODES RenderNodes may be captured" }
        val path = initializedCachePath ?: throw IllegalStateException("Not initialized")
        val start = SystemClock.elapsedRealtimeNanos()
        val entries = JSONArray()
        var sum = 0L
        var valid = true
        for (index in nodes.indices) {
            val entry = JSONObject().put("index", index)
            val node = nodes[index]
            if (node !is RenderNode) {
                valid = false
                entry.put("usageBytes", JSONObject.NULL).put("hasDisplayList", JSONObject.NULL)
                    .put("error", "not a RenderNode")
            } else {
                try {
                    val usage = node.computeApproximateMemoryUsage().toLong()
                    val displayList = node.hasDisplayList()
                    entry.put("usageBytes", usage).put("hasDisplayList", displayList)
                    if (usage < 0 || Long.MAX_VALUE - sum < usage) {
                        valid = false
                    } else sum += usage
                } catch (error: Exception) {
                    valid = false
                    entry.put("usageBytes", JSONObject.NULL).put("hasDisplayList", JSONObject.NULL)
                        .put("error", error.javaClass.name)
                }
            }
            entries.put(entry)
        }
        val end = SystemClock.elapsedRealtimeNanos()
        val snapshot = JSONObject()
            .put("nodeCount", nodes.size).put("sumUsageBytes", if (valid) sum else JSONObject.NULL).put("perNode", entries)
            .put("elapsedRealtimeNanosStart", start).put("elapsedRealtimeNanosEnd", end)
            .put("diagnosticOnly", true).put("acceptanceEligible", false)
            .put("valid", valid)
            .put("scope", "RenderNode approximate usage only; excludes children, bitmaps, and free allocated capacity")
        val bytes = snapshot.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_OUTPUT_BYTES) { "Snapshot exceeds 1 MiB" }
        val directory = File(path)
        require(directory.canonicalPath == path) { "Initialized cache path changed" }
        val target = File(directory, FILE_NAME)
        val temporary = File(directory, "$FILE_NAME.tmp")
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IllegalStateException("Unable to atomically rename snapshot")
        }
        return bytes.size.toLong()
    }
}
