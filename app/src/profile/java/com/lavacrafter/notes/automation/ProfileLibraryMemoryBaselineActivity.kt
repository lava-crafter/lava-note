package com.lavacrafter.notes.automation

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.app.KeyguardManager
import android.content.res.Configuration
import android.os.PowerManager
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.pdf.PdfSharedDocuments
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.RenderAllocationProbe
import com.lavacrafter.notes.performance.StartupStateObservation
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** Real MainActivity/HOME startup, not the canvas workload's already-prepared process. */
open class ProfileLibraryMemoryBaselineActivity : MainActivity() {
    protected open val preparationOnly: Boolean = false
    private val startup get() = ProfileBaselineBootstrap.state
    private lateinit var container: AppContainer
    private var activityStartedAtNanos = 0L
    private var runId = ""
    private var fixtureSha = ""
    private var fixtureInputName = ""
    private val libraryFrame = CompletableDeferred<Map<String, Long>>()
    private val currentDisplay get() = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
    private var collectionReady = false
    @Volatile private var disposed = false

    override fun onAppContainerCreated(appContainer: AppContainer) { container = appContainer }

    override fun onCreate(savedInstanceState: Bundle?) {
        activityStartedAtNanos = SystemClock.elapsedRealtimeNanos()
        require(BuildConfig.APPLICATION_ID == "com.lavacrafter.notes.profile")
        require(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
        require(Build.VERSION.SDK_INT >= 29) { "B1 needs actual hardware frame commit evidence" }
        require(savedInstanceState == null && intent.action != Intent.ACTION_VIEW && intent.data == null)
        require(intent.categories.isNullOrEmpty()) { "Use the explicit baseline component, not a launcher/deep link" }
        val allowed = setOf("runId", "fixtureSha256") + if (preparationOnly) setOf("fixtureInputName") else emptySet()
        require(intent.extras?.keySet().orEmpty().all { it in allowed }) {
            "B1 does not accept workload, diagnostic or budget switches"
        }
        runId = intent.getStringExtra("runId").orEmpty()
        fixtureSha = intent.getStringExtra("fixtureSha256").orEmpty()
        fixtureInputName = intent.getStringExtra("fixtureInputName").orEmpty()
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,80}")))
        require(fixtureSha.matches(Regex("[0-9a-f]{64}")))
        require(!preparationOnly || (fixtureSha == ProfileFrozenMemoryFixture.SHA &&
            fixtureInputName.matches(Regex("b1-input-[A-Za-z0-9_-]{1,80}\\.pdf"))))
        val destination = evidenceFile()
        require(!destination.exists() && !File(destination.path + ".records").exists() &&
            !File(destination.path + ".tmp").exists()) { "B1 does not overwrite evidence" }
        require(StartupStateObservation.observer === startup && ProfileBaselineBootstrap.observationStartedAtNanos > 0L)
        startup.claim()
        startup.onLibraryDraw = {
            val drawnState = startup.snapshot()
            if (!libraryFrame.isCompleted && startup.pristine(drawnState) && window.decorView.isHardwareAccelerated) {
                val drawn = SystemClock.elapsedRealtimeNanos()
                window.decorView.viewTreeObserver.registerFrameCommitCallback {
                    val committedState = startup.snapshot()
                    if (!disposed && !libraryFrame.isCompleted && startup.pristine(committedState) && drawnState == committedState) {
                        libraryFrame.complete(mapOf("drawnAtNanos" to drawn,
                            "committedAtNanos" to SystemClock.elapsedRealtimeNanos(),
                            "generation" to (committedState.getValue("generation") as Long)))
                    }
                }
            }
        }
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val mode = currentDisplay?.supportedModes?.filter { kotlin.math.abs(it.refreshRate - 120f) < .1f }
            ?.firstOrNull { it.physicalWidth == currentDisplay?.mode?.physicalWidth && it.physicalHeight == currentDisplay?.mode?.physicalHeight }
        if (mode != null) window.attributes = window.attributes.apply { preferredDisplayModeId = mode.modeId }
        lifecycleScope.launch { collectBaseline() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        startup.event("input")
        return true // Do not let a contaminated run mutate notes; it remains invalid.
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean { startup.event("input"); return true }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean { startup.event("input"); return true }
    override fun onNewIntent(intent: Intent) { startup.event("new-intent") }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (collectionReady && !hasFocus) startup.event("interruption")
    }
    override fun onDestroy() {
        disposed = true
        startup.event("interruption")
        startup.onLibraryDraw = null
        super.onDestroy()
    }

    private fun stateSnapshot(): Map<String, Any?> {
        check(StartupStateObservation.observer === startup)
        val before = startup.snapshot()
        val accounting = captureProfileAccounting(
            { RenderMemoryCoordinator.allocatorSnapshot(applicationContext) }, { RenderAllocationProbe.snapshot() }, { it.generation })
        check(accounting.coherent) { "Incoherent startup resource snapshot" }
        check(CanvasPerformanceMetrics.measurement != null) { "Physical output observation unavailable" }
        val allocator = accounting.allocator
        val resources = mapOf(
            "controlledBytes" to allocator.grantedBytes, "controlledRetiredBytes" to allocator.retiredBytes,
            "controlledLeaseCount" to allocator.leaseCount,
            "physicalAllocatedBytes" to accounting.lifetime["actualAllocatedBytes"],
            "pendingPersistenceJobs" to ProfileCanvasAutomationBridge.pendingPersistenceJobs(),
            "activeCanvasCount" to ProfileCanvasAutomationBridge.activeSessionCount(),
            "openPdfDocumentCount" to PdfSharedDocuments.registry.openDocumentCount(),
            "pdfLeaseCount" to PdfSharedDocuments.registry.totalLeaseCount(),
        )
        check(before == startup.snapshot()) { "Startup changed during resource observation" }
        return before + resources
    }

    private fun requirePristine(state: Map<String, Any?>) {
        check(startup.pristine(state)) { "Startup was not a never-opened HOME state" }
        check(listOf("controlledBytes", "controlledRetiredBytes", "controlledLeaseCount", "physicalAllocatedBytes",
            "pendingPersistenceJobs", "activeCanvasCount", "openPdfDocumentCount", "pdfLeaseCount").all {
                (state[it] as? Number)?.toLong() == 0L
            }) { "Startup contains active resources/jobs" }
    }

    private suspend fun collectBaseline() {
        val file = evidenceFile()
        val header = linkedMapOf<String, Any?>(
            "schemaVersion" to 1,
            "contract" to if (preparationOnly) "phase6-library-preparation-v1" else "phase6-library-baseline-v1",
            "purpose" to if (preparationOnly) "b1-library-preparation" else "b1-method-readiness",
            "preparationOnly" to preparationOnly,
            "acceptanceEligible" to false, "budgetContractApproved" to false,
            "applicationId" to BuildConfig.APPLICATION_ID, "profileAppDebuggable" to false,
            "methodVersion" to ProfileLibraryBaselineState.METHOD, "runId" to runId,
            "fixtureSha256" to fixtureSha, "fixtureIdentityScope" to if (preparationOnly)
                "independent-setup-verified-frozen-bytes" else "host-prepared;not-opened-by-baseline",
            "clockScope" to "android-elapsed-realtime-nanos",
            "observationStartedAtNanos" to ProfileBaselineBootstrap.observationStartedAtNanos,
            "activityStartedAtNanos" to activityStartedAtNanos,
            "resourceObservationScope" to "startup-open/acquire/output/job-events;controlled-bitmap-lifetime;not-all-native/GPU",
            "nativePollDelayMs" to 50, "pssPollTargetMs" to 500,
        )
        var store: ProfileMemoryEvidenceStore? = null
        var failure: String? = null
        try {
            // Catalog reads precede readiness/settling; no PDF, note content or fixture builder is invoked.
            withTimeout(10_000L) {
                if (preparationOnly) header.putAll(withContext(Dispatchers.IO) { prepareFrozenInput() })
                while (!libraryFrame.isCompleted) {
                    check(SystemClock.elapsedRealtimeNanos() - activityStartedAtNanos <= ProfileLibraryBaselineState.READINESS_TIMEOUT)
                    window.decorView.postInvalidateOnAnimation()
                    delay(16)
                }
                header["libraryFrame"] = libraryFrame.await()
                val catalog = withContext(Dispatchers.IO) { libraryCatalog() }
                header["libraryCatalog"] = catalog
                header["libraryContentSha256"] = MessageDigest.getInstance("SHA-256").digest(catalog.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
            }
            startup.onLibraryDraw = null
            header["readyAtNanos"] = SystemClock.elapsedRealtimeNanos()
            check((header.getValue("readyAtNanos") as Long) - activityStartedAtNanos <= ProfileLibraryBaselineState.READINESS_TIMEOUT)
            val ready = withContext(Dispatchers.IO) { stateSnapshot() }
            requirePristine(ready)
            check(ready["generation"] == libraryFrame.await().getValue("generation")) { "Library changed after committed frame" }
            header["stateAtReady"] = ready
            header["productionCapBytes"] = RenderMemoryCoordinator.allocatorSnapshot(applicationContext).capBytes
            header["refreshRateHz"] = currentDisplay?.refreshRate
            check(kotlin.math.abs((currentDisplay?.refreshRate ?: 0f) - 120f) < .1f) { "Actual 120Hz required" }
            header["environment"] = environment()
            header["foregroundAtReady"] = foreground().also { check(it.values.all { value -> value }) }
            collectionReady = true
            withContext(Dispatchers.IO) { store = ProfileMemoryEvidenceStore(file) }
            val target = (header.getValue("readyAtNanos") as Long) + ProfileLibraryBaselineState.SETTLE
            delayUntil(target)
            if (preparationOnly) withContext(Dispatchers.IO) {
                header["stateAtEnd"] = stateSnapshot().also { requirePristine(it); check(it == ready) }
                header["finishedAtNanos"] = SystemClock.elapsedRealtimeNanos()
            } else withContext(Dispatchers.IO) {
                val begin = SystemClock.elapsedRealtimeNanos()
                val timing = ProfileLibraryBaselineWindow(header.getValue("readyAtNanos") as Long, begin)
                val end = timing.endedAtNanos
                header["windowStartedAtNanos"] = begin
                header["windowEndedAtNanos"] = end
                var seq = 0
                // Leave one nominal poll interval at the end; boundary coverage is checked offline.
                while (timing.shouldSample(SystemClock.elapsedRealtimeNanos())) {
                    val started = SystemClock.elapsedRealtimeNanos()
                    val before = stateSnapshot()
                    requirePristine(before)
                    check(before == ready) { "Startup changed after readiness" }
                    val status = File("/proc/self/status").readLines().associate {
                        it.substringBefore(':') to it.substringAfter(':').trim().substringBefore(' ')
                    }
                    val at = SystemClock.elapsedRealtimeNanos()
                    val native = Debug.getNativeHeapAllocatedSize()
                    val pss = if (timing.pssDue(at)) Debug.getPss().also { timing.pssCollected(at) } else null
                    val ended = SystemClock.elapsedRealtimeNanos()
                    val after = stateSnapshot()
                    store!!.append(JSONObject(mapOf(
                        "kind" to "baseline-sample", "seq" to seq++, "atNanos" to at,
                        "collectionStartedAtNanos" to started, "collectionEndedAtNanos" to ended,
                        "nativeHeapAllocatedBytes" to native, "pssKb" to pss,
                        "rssKb" to status.getValue("VmRSS").toLong(), "rssHighWaterKb" to status.getValue("VmHWM").toLong(),
                        "stateBefore" to before, "stateAfter" to after,
                        "refreshRateHz" to currentDisplay?.refreshRate,
                    )).toString())
                    requirePristine(after)
                    check(after == ready && timing.validInterval(started, at, ended)) { "Startup changed or collection crossed window" }
                    delay(50)
                }
                delayUntil(end)
                header["stateAtEnd"] = stateSnapshot().also { requirePristine(it); check(it == ready) }
                header["finishedAtNanos"] = SystemClock.elapsedRealtimeNanos()
                check(timing.validFinish(header.getValue("finishedAtNanos") as Long)) { "Baseline finish missed fixed window" }
            }
            check(kotlin.math.abs((currentDisplay?.refreshRate ?: 0f) - 120f) < .1f) { "Actual refresh rate changed" }
            header["refreshRateHzAfter"] = currentDisplay?.refreshRate
            header["environmentAfter"] = environment().also { check(it == header["environment"]) { "Display/settings changed" } }
            header["foregroundAtEnd"] = foreground().also { check(it.values.all { value -> value }) }
            check(withContext(Dispatchers.IO) { stateSnapshot() } == ready) { "Startup changed before final publication" }
            check(withContext(Dispatchers.IO) { libraryCatalog() } == header["libraryCatalog"]) { "Library catalog changed" }
        } catch (error: Throwable) {
            failure = "${error.javaClass.simpleName}: ${error.message}"
        } finally {
            startup.onLibraryDraw = null
            collectionReady = false
            withContext(NonCancellable + Dispatchers.IO) {
                if (disposed && failure == null) failure = "Activity destroyed before publication"
                header.putAll(ProfileMemoryAcceptanceProbe.processIdentity())
                header["failure"] = failure
                header["publicationScope"] = "raw-preservation-even-on-cancellation;not-a-success-event"
                if (store == null) store = ProfileMemoryEvidenceStore(file)
                store!!.close()
                store!!.publish(JSONObject(header).toString())
            }
            Log.i("LavaProfileBaseline", JSONObject(mapOf("event" to if (preparationOnly) "library-preparation-complete" else "library-baseline-complete", "runId" to runId,
                "file" to file.name, "failure" to failure, "acceptanceEligible" to false)).toString())
        }
    }

    private fun evidenceFile(): File = File(requireNotNull(getExternalFilesDir(null)),
        "library-memory-${if (preparationOnly) "setup" else "baseline"}-$runId.json")

    /** Verify host-frozen bytes in a separate PID. Never author/import PDF or open a note. */
    private fun prepareFrozenInput(): Map<String, Any?> {
        val input = File(requireNotNull(getExternalFilesDir(null)), fixtureInputName)
        check(input.isFile && input.length() == ProfileFrozenMemoryFixture.SIZE) { "Frozen input missing or partial" }
        fun sha(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val count = stream.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val before = sha(input)
        check(before == ProfileFrozenMemoryFixture.SHA)
        val cached = File(cacheDir, "phase41c-memory-v2.pdf")
        check(!cached.exists() && !File(cacheDir, "phase41c-memory-v2-metadata.json").exists() &&
            !File(cacheDir, "phase41c-memory-v2-metadata.json.tmp").exists()) { "Preparation cannot overwrite an existing fixture" }
        input.copyTo(cached, overwrite = false)
        val fixture = ProfileFrozenMemoryFixture.prepare(cacheDir, ProfileMemoryAcceptanceProbe.processIdentity())
        val after = sha(input)
        check(after == before) { "Frozen input changed during preparation" }
        return mapOf("fixture" to fixture, "fixtureInputSha256Before" to before,
            "fixtureInputSha256After" to after,
            "preparationScope" to "metadata-and-frozen-pdf-verification-only;no-note-open")
    }

    private suspend fun libraryCatalog(): String {
        val notes = container.noteDao.getAllNotesSnapshot().sortedBy { it.id }.map {
            listOf(it.id, it.title, it.folderId, it.createdAt, it.deletedAt, it.previewPath,
                it.previewRevision, it.canvasWidth, it.canvasHeight, it.canvasPageHeight)
        }
        val folders = container.noteDao.getAllFoldersSnapshot().sortedBy { it.id }.map {
            listOf(it.id, it.name, it.parentId, it.iconName, it.iconColor)
        }
        return JSONArray(listOf(notes, folders)).toString()
    }

    private fun foreground(): Map<String, Boolean> = mapOf(
        "interactive" to getSystemService(PowerManager::class.java).isInteractive,
        "unlocked" to !getSystemService(KeyguardManager::class.java).isKeyguardLocked,
        "focused" to window.decorView.hasWindowFocus(),
    )

    private fun environment(): Map<String, Any> {
        check(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) { "Landscape required" }
        return mapOf("orientation" to "landscape", "widthPixels" to window.decorView.width,
            "heightPixels" to window.decorView.height, "densityDpi" to resources.displayMetrics.densityDpi,
            "brightness" to Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS),
            "brightnessMode" to Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE))
    }

    private suspend fun delayUntil(target: Long) {
        while (true) {
            val remaining = target - SystemClock.elapsedRealtimeNanos()
            if (remaining <= 0) return
            delay((remaining + 999_999L) / 1_000_000L)
        }
    }
}
