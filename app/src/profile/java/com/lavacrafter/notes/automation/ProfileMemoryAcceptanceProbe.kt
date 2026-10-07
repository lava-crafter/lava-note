package com.lavacrafter.notes.automation

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.performance.RenderAllocationProbe
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Off-UI observations, never advertised as exact continuous native/PSS peaks. */
internal class ProfileMemoryAcceptanceProbe(
    private val context: Context,
    private val file: File,
    private val header: Map<String, Any?>,
) : AutoCloseable {
    private val lock = Any()
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val records = ArrayList<Map<String, Any?>>()
    @Volatile private var window = -2 to "open"
    private var failure: String? = null
    private var lastPssAt = 0L

    init {
        executor.scheduleWithFixedDelay({
            try {
                synchronized(lock) {
                    val now = SystemClock.elapsedRealtimeNanos()
                    val includePss = now - lastPssAt >= 500_000_000L
                    append("sample", includePss)
                    if (includePss) lastPssAt = now
                }
            } catch (error: Throwable) {
                synchronized(lock) { failure = "memory-sampler: ${error.message}" }
            }
        }, 0, 50, TimeUnit.MILLISECONDS)
    }

    fun enter(cycle: Int, stage: String) {
        window = cycle to stage // No UI-thread wait for native/PSS or file I/O.
    }

    suspend fun checkpoint(valid: Boolean, identities: List<Map<String, Any?>>, extra: Map<String, Any?> = emptyMap()) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                append("checkpoint", true, mapOf("valid" to valid, "identity" to identities) + extra)
            }
        }
    }

    suspend fun publish(completedCycles: Int, error: String? = null) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (error != null) failure = error
            val value = header + mapOf(
                "records" to records.toList(), "completedCycles" to completedCycles, "failure" to failure,
                "peakScope" to "controlled-lifetime;native-pss-sampled;rss-kernel-high-water",
                "nativePollDelayMs" to 50, "pssPollTargetMs" to 500,
            )
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeText(JSONObject(value).toString())
            check(temporary.renameTo(file)) { "Cannot publish memory evidence" }
        }
    }

    private fun append(kind: String, pss: Boolean, extra: Map<String, Any?> = emptyMap()) {
        check(records.size < 150_000) { "memory evidence overflow" }
        val (cycle, stage) = window
        val collectionStartedAtNanos = SystemClock.elapsedRealtimeNanos()
        val status = File("/proc/self/status").readLines().associate { line ->
            line.substringBefore(':') to line.substringAfter(':').trim().substringBefore(' ')
        }
        val allocator = RenderMemoryCoordinator.allocatorSnapshot(context)
        val lifetime = RenderAllocationProbe.snapshot()
        val after = RenderMemoryCoordinator.allocatorSnapshot(context)
        val at = SystemClock.elapsedRealtimeNanos()
        val native = Debug.getNativeHeapAllocatedSize()
        val totalPss = if (pss) Debug.getPss() else null
        val ended = SystemClock.elapsedRealtimeNanos()
        records += mapOf(
            "kind" to kind, "atNanos" to at, "cycle" to cycle, "stage" to stage,
            "collectionStartedAtNanos" to collectionStartedAtNanos,
            "collectionEndedAtNanos" to ended, "collectionWindowStable" to (window == (cycle to stage)),
            "nativeHeapAllocatedBytes" to native,
            "pssKb" to totalPss,
            "rssKb" to status.getValue("VmRSS").toLong(),
            "rssHighWaterKb" to status.getValue("VmHWM").toLong(),
            "allocator" to mapOf("capBytes" to allocator.capBytes, "grantedBytes" to allocator.grantedBytes,
                "peakGrantedBytes" to allocator.peakGrantedBytes, "retiredBytes" to allocator.retiredBytes,
                "leaseCount" to allocator.leaseCount, "generation" to allocator.generation),
            "allocationLifetime" to lifetime,
            "accountingCoherent" to (allocator.generation == after.generation),
            "measurementOverflowCount" to CanvasPerformanceMetrics.measurement?.evidenceOverflowCount(),
        ) + extra
    }

    override fun close() {
        executor.shutdown()
        check(executor.awaitTermination(10, TimeUnit.SECONDS)) { "memory sampler failed to terminate" }
    }

    companion object {
        fun processIdentity(): Map<String, Any> {
            val stat = File("/proc/self/stat").readText().substringAfterLast(") ").trim().split(Regex("\\s+"))
            return mapOf("processId" to Process.myPid(), "processStartTicks" to stat[19])
        }
    }
}
