// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.geometry.Offset

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.ink.strokes.StrokeInput
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.BranchMathEmbedStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.ImageBranchStore
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.CanvasPerformanceSnapshot
import com.lavacrafter.notes.performance.RenderAllocationProbe
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ui.adaptive.calculateLavaWindowClass
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel
import com.lavacrafter.notes.workspace.ui.WorkspaceRoute
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phase 5.0 profile driver. Unlike the retained Phase 4 micro workload, every scenario below is
 * hosted by WorkspaceRoute -> CanvasScreen -> CanvasPersistentLayerHost and uses production data,
 * document sessions, input routing, render coordinators, and lifecycle callbacks.
 */
@OptIn(ExperimentalSerializationApi::class)
class ProfileCanvasPerformanceActivity : AppCompatActivity() {
    private lateinit var appContainer: AppContainer
    private lateinit var workspaceViewModel: WorkspaceViewModel
    private lateinit var libraryViewModel: WorkspaceLibraryViewModel
    private lateinit var settingsViewModel: SettingsViewModel
    private lateinit var runId: String
    private var iteration: Int = 1
    private val workloadStarted = AtomicBoolean(false)
    private var backgroundExpected = false
    private var backgroundStopped = CompletableDeferred<Unit>()
    private var backgroundResumed = CompletableDeferred<Unit>()
    private var returnObservedAtNanos = 0L
    private val fixtureCatalog = linkedMapOf<Long, Map<String, Any?>>()
    private val pdfFixtureMetadata = linkedMapOf<String, Map<String, Any>>()
    private val openedNotes = linkedSetOf<Long>()
    private val fixtureBoundsByNote = linkedMapOf<Long, Map<Long, List<RectF>>>()
    private val inputDriver = ProfileJointInputDriver(::dispatchHarnessTouchEvent)
    private var harnessDispatchDepth = 0
    private var foreignInput: ProfileForeignInputLog? = null
    private var measurementFileAnnounced = false
    private var measurementSegmentCount = 0
    private var memoryProbe: ProfileMemoryAcceptanceProbe? = null
    private var memoryCompletedCycles = 0
    private var nativeAllocationHealth: ProfileNativeAllocationHealth? = null
    private var nativeModelIsolationSpec: ProfileNativeModelIsolationSpec? = null
    private var nativeModelPreparationRequested = false
    private var meshFormatCopyProbeRequested = false
    private var sdkFormatVariant: String? = null
    private var nativeConstructionCounter: ProfileNativeConstructionCounter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        iteration = intent.getIntExtra(EXTRA_ITERATION, 1)
        val isolationKind = intent.getStringExtra("focusedKind")
        // Reject incompatible policies before fixture/database preparation, not after a canvas opens.
        ProfileClosedStability.resolve(intent.getStringExtra("closedMeasurementPolicy"),
            allowed = isolationKind == "memory" && intent.getStringExtra("memoryAcceptance") == "phase41c-lifecycle" &&
                intent.getStringExtra("lifecycleDiagnosticMode") in listOf(null, "none") &&
                intent.getStringExtra("memoryCalibrationMode") in listOf(null, "none") &&
                intent.getStringExtra("memoryDiagnosticWindow") in listOf(null, "none") &&
                !intent.hasExtra("screenVectorForcePath") &&
                (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0 &&
                !listOf("lifecycleReferenceDiagnostics", "closedSettleDiagnostics", "nativeConstructionDiagnostics",
                    "sdkNativePointerObserverDiagnostics", "inkGraphicsRetirementDiagnostics", "pssComponentDiagnostics",
                    "measurementOverheadProbe", "phase6NativeAllocationHealth", "phase6RenderNodeHealth").any {
                    intent.getBooleanExtra(it, false)
                } && !intent.hasExtra("sdkFormatVariantExpected"))
        if (intent.hasExtra("screenVectorForcePath")) {
            // Explicit A/B arm only; set before any canvas creates its screen vector renderer.
            val forcePath = intent.getBooleanExtra("screenVectorForcePath", false)
            require(isolationKind in setOf("memory", "edit-cost", "motion")) {
                "Screen vector Path A/B is limited to focused memory, edit-cost and motion workloads"
            }
            com.lavacrafter.notes.performance.ScreenVectorRenderingDiagnostics.forcePathRendering = forcePath
            event("screen-vector-policy", mapOf("forcePathRendering" to forcePath, "focusedKind" to isolationKind))
        }
        val installedFormatVariant = try {
            Class.forName("androidx.ink.rendering.android.canvas.internal.Phase6MeshFormatAccess")
                .getField("VARIANT_ID").get(null) as String
        } catch (_: ClassNotFoundException) { null }
        sdkFormatVariant = ProfileSdkFormatDiagnostic.resolve(
            actual = installedFormatVariant, requested = intent.getStringExtra("sdkFormatVariantExpected"),
            applicationId = BuildConfig.APPLICATION_ID,
            debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            kind = isolationKind, referencesRequested = intent.getBooleanExtra("lifecycleReferenceDiagnostics", false),
            mode = intent.getStringExtra("lifecycleDiagnosticMode"), panes = intent.getIntExtra("memoryPanes", 1),
            density = intent.getIntExtra("memoryDensity", 1000), acceptance = intent.getStringExtra("memoryAcceptance"),
            calibration = intent.getStringExtra("memoryCalibrationMode"), window = intent.getStringExtra("memoryDiagnosticWindow"),
            interfering = listOf("sdkNativePointerObserverDiagnostics", "inkGraphicsRetirementDiagnostics",
                "measurementOverheadProbe", "phase6NativeAllocationHealth", "phase6RenderNodeHealth",
                "closedSettleDiagnostics", "pssComponentDiagnostics").any {
                intent.getBooleanExtra(it, false)
            })
        val constructionCandidate = packageManager.getApplicationInfo(packageName,
            android.content.pm.PackageManager.GET_META_DATA).metaData?.getString("phase6NativeConstructionCandidate")
        val constructionEnabled = ProfileNativeConstructionDiagnostic.resolve(
            installed = constructionCandidate, requested = intent.getBooleanExtra("nativeConstructionDiagnostics", false),
            applicationId = BuildConfig.APPLICATION_ID,
            debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            kind = isolationKind, panes = intent.getIntExtra("memoryPanes", 1),
            density = intent.getIntExtra("memoryDensity", 1000), acceptance = intent.getStringExtra("memoryAcceptance"),
            references = intent.getBooleanExtra("lifecycleReferenceDiagnostics", false),
            mode = intent.getStringExtra("lifecycleDiagnosticMode"), calibration = intent.getStringExtra("memoryCalibrationMode"),
            window = intent.getStringExtra("memoryDiagnosticWindow"), interfering = sdkFormatVariant != null ||
                listOf("sdkNativePointerObserverDiagnostics", "inkGraphicsRetirementDiagnostics", "measurementOverheadProbe",
                    "phase6NativeAllocationHealth", "phase6RenderNodeHealth", "closedSettleDiagnostics",
                    "pssComponentDiagnostics").any {
                    intent.getBooleanExtra(it, false)
                })
        if (constructionEnabled) {
            check(com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer == null)
            nativeConstructionCounter = ProfileNativeConstructionCounter(clockNanos = SystemClock::elapsedRealtimeNanos, readMemory = {
                ProfileNativeConstructionMemory(android.os.Debug.getNativeHeapAllocatedSize(),
                    requireNotNull(android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()),
                    SystemClock.elapsedRealtimeNanos())
            }).also {
                it.enter(-3, "fixture-preparation")
                com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer = it
            }
        }
        meshFormatCopyProbeRequested = isolationKind == "native-mesh-format-copy-probe"
        require(isolationKind?.startsWith("native-mesh-") != true || meshFormatCopyProbeRequested) {
            "Unknown format-copy diagnostic; refusing workload fallback"
        }
        if (isolationKind?.startsWith("native-model-") == true) {
            require(isolationKind in setOf("native-model-isolation", "native-model-isolation-v2", "native-model-prepare-v2")) {
                "Unknown native model entry; refusing fallback to a workload"
            }
        }
        if (isolationKind in setOf("native-model-isolation", "native-model-isolation-v2", "native-model-prepare-v2") || meshFormatCopyProbeRequested) {
            check(BuildConfig.APPLICATION_ID.endsWith(".profile"))
            require(isolationKind != "native-model-isolation" || !intent.hasExtra("nativeModelPreparedInputId")) {
                "Independent preparation cannot fall back to the v1 in-process builder"
            }
            require(!intent.getBooleanExtra("sdkNativePointerObserverDiagnostics", false) &&
                !intent.getBooleanExtra("inkGraphicsRetirementDiagnostics", false) &&
                !intent.getBooleanExtra("measurementOverheadProbe", false)) {
                "Model isolation cannot be combined with another diagnostic intervention"
            }
            nativeModelIsolationSpec = ProfileNativeModelIsolationSpec.resolve(
                arm = intent.getStringExtra("nativeModelIsolationArm"), runId = runId,
                mode = ProfileMemoryDiagnosticMode.resolve(
                    intent.getBooleanExtra("lifecycleReferenceDiagnostics", false),
                    intent.getStringExtra("lifecycleDiagnosticMode")),
                debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                density = intent.getIntExtra("memoryDensity", 1_000),
                calibration = intent.getStringExtra("memoryCalibrationMode"),
                window = intent.getStringExtra("memoryDiagnosticWindow"),
                healthRequested = intent.getBooleanExtra("phase6NativeAllocationHealth", false) ||
                    intent.getBooleanExtra("phase6RenderNodeHealth", false))
            if (isolationKind != "native-model-isolation") {
                nativeModelIsolationSpec = nativeModelIsolationSpec!!.withPreparedInput(
                    intent.getStringExtra("nativeModelPreparedInputId"))
                nativeModelPreparationRequested = isolationKind == "native-model-prepare-v2"
                require(nativeModelIsolationSpec!!.arm == if (nativeModelPreparationRequested)
                    ProfileNativeModelIsolationArm.DECODED_DATA else ProfileNativeModelIsolationArm.MATERIALIZED_MODEL) {
                    "v2 permits only one setup then one production-model observation; no extra A arm"
                }
            }
        }
        if (intent.getBooleanExtra("phase6NativeAllocationHealth", false)) {
            check(BuildConfig.APPLICATION_ID.endsWith(".profile"))
            check((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            setContent { androidx.compose.material3.Text("Native allocation health control; diagnostic only") }
            lifecycleScope.launch {
                val started = SystemClock.elapsedRealtimeNanos()
                val result = runCatching {
                    withContext(Dispatchers.Default) { ProfileNativeAllocationHealth.allocate() }
                }
                nativeAllocationHealth = result.getOrNull()
                val metadata = (nativeAllocationHealth?.metadata() ?: mapOf(
                    "diagnosticOnly" to true, "acceptanceEligible" to false,
                    "error" to (result.exceptionOrNull()?.javaClass?.name ?: "unknown"))) +
                    ProfileMemoryAcceptanceProbe.processIdentity() + mapOf(
                        "runId" to runId, "startedAtNanos" to started,
                        "endedAtNanos" to SystemClock.elapsedRealtimeNanos())
                File(cacheDir, "phase6-native-allocation-health.json").writeText(JSONObject(metadata).toString())
                event("native-allocation-health-control", metadata)
            }
            return
        }
        // Explicit health-only entry: no database, fixture preparation, or workload.
        // The helper is never invoked during measured lifecycle stages.
        if (intent.getBooleanExtra("phase6RenderNodeHealth", false)) {
            check((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            check(android.os.Build.VERSION.SDK_INT >= 29)
            ProfileRenderNodeUsageSnapshot.initialize(cacheDir)
            File(cacheDir, "phase6-rendernode-health.json").writeText(JSONObject(
                ProfileMemoryAcceptanceProbe.processIdentity() + mapOf(
                    "healthOnly" to true, "acceptanceEligible" to false,
                )).toString())
            setContent { androidx.compose.material3.Text("Phase 6 RenderNode method health; diagnostic only") }
            return
        }
        if (intent.getBooleanExtra(EXTRA_RESUME_EXISTING, false)) {
            event(
                "profile-canvas-performance-failed",
                mapOf("error" to "Activity process was recreated during background resume"),
            )
            finish()
            return
        }
        requestRefreshRate(intent.getStringExtra(EXTRA_TARGET_REFRESH_HZ)?.toFloatOrNull())
        if (workloadStarted.compareAndSet(false, true)) {
            lifecycleScope.launch {
                try { runWorkload() } catch (error: Throwable) {
                    withContext(NonCancellable) {
                        memoryProbe?.let { probe ->
                            withContext(Dispatchers.IO) { probe.close() }
                            probe.publish(memoryCompletedCycles, error.message ?: error::class.java.simpleName,
                                extraHeader = nativeConstructionCounter?.let {
                                    mapOf("nativeConstructionDiagnosticFinal" to it.snapshot(includeEvents = true))
                                }.orEmpty())
                        }
                        runCatching { writeMeasurementCheckpoint(error.message ?: error::class.java.simpleName) }
                        event(
                            "profile-canvas-performance-failed",
                            profileFailureEventValues(error.message ?: error::class.java.simpleName),
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RESUME_EXISTING, false)) {
            if (backgroundExpected && returnObservedAtNanos == 0L) returnObservedAtNanos = SystemClock.elapsedRealtimeNanos()
            backgroundResumed.complete(Unit)
        }
    }

    override fun onRestart() {
        super.onRestart()
        // The first app-side sign of a return from HOME; the system's dispatch before it is not observable here.
        if (backgroundExpected && returnObservedAtNanos == 0L) returnObservedAtNanos = SystemClock.elapsedRealtimeNanos()
    }

    override fun onStop() {
        super.onStop()
        if (backgroundExpected) backgroundStopped.complete(Unit)
    }

    override fun onDestroy() {
        com.lavacrafter.notes.performance.TrimMemoryObservation.observer = null
        if (com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer === nativeConstructionCounter) {
            com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer = null
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (backgroundExpected && backgroundStopped.isCompleted) backgroundResumed.complete(Unit)
    }

    private suspend fun runWorkload() {
        check(BuildConfig.APPLICATION_ID.endsWith(".profile")) { "Fixtures require an isolated profile package" }
        nativeModelIsolationSpec?.let {
            if (nativeModelPreparationRequested) prepareNativeModelInput(it) else runNativeModelIsolation(it)
            return
        }
        if (intent.getStringExtra("focusedKind") == "memory-fixture-prep") {
            val metadata = withContext(Dispatchers.IO) { prepareMemoryPdfFixture() }
            event("memory-fixture-prepared", mapOf("fixture" to metadata, "measurementProcess" to false))
            return
        }
        if (intent.getStringExtra("focusedKind") == "memory-fixture-import") {
            val metadata = withContext(Dispatchers.IO) { prepareFrozenMemoryPdfFixture() }
            event("memory-fixture-prepared", mapOf("fixture" to metadata, "measurementProcess" to false))
            return
        }
        val overheadProbe = intent.getBooleanExtra("measurementOverheadProbe", false)
        CanvasPerformanceMetrics.reset(measurementDetails = !overheadProbe || !intent.getBooleanExtra("measurementDisabled", false))
        ProfileCanvasAutomationBridge.clear()
        File(requireNotNull(getExternalFilesDir(null)), "joint-measurement-$runId-$iteration.json").delete()
        writeMeasurementCheckpoint()
        val targetRefresh = intent.getStringExtra(EXTRA_TARGET_REFRESH_HZ)?.toFloatOrNull()
        val initialRuntime = runtimeSample()
        val battery = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val batteryLevel = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val batteryScale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        event(
            "profile-canvas-performance-start",
            mapOf(
                "buildType" to BuildConfig.BUILD_TYPE,
                "profileable" to true,
                "iteration" to iteration,
                "refreshRateHz" to (display?.refreshRate ?: 60f),
                "targetRefreshHz" to (targetRefresh ?: 0f),
                "thermalStatus" to initialRuntime.thermalStatus,
                "batteryPercent" to if (batteryLevel >= 0 && batteryScale > 0) batteryLevel * 100.0 / batteryScale else null,
                "energyCounterAvailable" to (initialRuntime.energyNwh != null),
                "chargeCounterAvailable" to (initialRuntime.chargeCounterUah != null),
                "wakeupsAvailable" to (initialRuntime.wakeups != null),
            ),
        )

        appContainer = AppContainer(applicationContext)
        val memoryMode = intent.getStringExtra("focusedKind") == "memory"
        val memoryDiagnostics = ProfileMemoryDiagnosticMode.resolve(
            intent.getBooleanExtra("lifecycleReferenceDiagnostics", false), intent.getStringExtra("lifecycleDiagnosticMode"))
        // Reject a malformed diagnostic request before fixture/database preparation.
        val diagnosticWindow = ProfileMemoryDiagnosticWindow.resolve(
            intent.getStringExtra("memoryDiagnosticWindow"), memoryDiagnostics,
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        require(diagnosticWindow.wireName == "none" || memoryMode) {
            "A shortened diagnostic window requires the memory workload"
        }
        require(diagnosticWindow.wireName == "none" ||
            !ProfileMemoryCalibrationMode.resolve(intent.getStringExtra("memoryCalibrationMode"), memoryDiagnostics).enabled) {
            "A native-owner window cannot be combined with memory calibration"
        }
        val graphicsRetirementRequested = intent.getBooleanExtra("inkGraphicsRetirementDiagnostics", false)
        require(!graphicsRetirementRequested || memoryMode) { "Graphics retirement diagnostics require memory workload" }
        require(!intent.getBooleanExtra("closedSettleDiagnostics", false) || memoryMode) {
            "Closed settle diagnostics require memory workload"
        }
        require(!intent.getBooleanExtra("pssComponentDiagnostics", false) || memoryMode) {
            "PSS component diagnostics require memory workload"
        }
        require(diagnosticWindow.wireName != ProfileMemoryDiagnosticWindow.EXTENDED_60 ||
            intent.getBooleanExtra("closedSettleDiagnostics", false)) {
            "The extended window exists only for the closed settle trend"
        }
        if (diagnosticWindow.keepsScreenOn) withContext(Dispatchers.Main) {
            // Injected stylus input is not user activity, so the screen timeout would end the run.
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        memoryDiagnostics.graphicsRetirementEnabled(graphicsRetirementRequested)
        val sdkNativePointerObserverDiagnostics = intent.getBooleanExtra("sdkNativePointerObserverDiagnostics", false)
        require(!sdkNativePointerObserverDiagnostics || memoryMode) {
            "Native pointer observer diagnostics require memory workload"
        }
        val nativePointerObserverDiagnostics = memoryDiagnostics.nativePointerObserverEnabled(sdkNativePointerObserverDiagnostics)
        if (memoryMode && memoryDiagnostics.referencesEnabled) {
            ProfileCanvasAutomationBridge.enableLifecycleReferenceDiagnostics(
                includeSdkNativePointerCallbacks = nativePointerObserverDiagnostics)
        }
        val fixtures = withContext(Dispatchers.IO) { if (memoryMode) prepareMemoryFixtures() else prepareFixtures() }
        withContext(Dispatchers.Main) {
            workspaceViewModel = ViewModelProvider(this@ProfileCanvasPerformanceActivity, appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
            libraryViewModel = ViewModelProvider(this@ProfileCanvasPerformanceActivity, appContainer.viewModelFactory)[WorkspaceLibraryViewModel::class.java]
            settingsViewModel = ViewModelProvider(this@ProfileCanvasPerformanceActivity, appContainer.viewModelFactory)[SettingsViewModel::class.java]
            check(workspaceViewModel.openStandaloneNote(fixtures.strokeNotes.getValue(1_000)) != OpenNoteResult.MaxDocuments)
            setContent {
                val settings by settingsViewModel.uiState.collectAsState()
                LavaNoteTheme(settings) {
                    WorkspaceRoute(
                        workspaceViewModel = workspaceViewModel,
                        strokeManager = appContainer.strokeManager,
                        contentRepository = appContainer.noteContentRepository,
                        appPreferences = appContainer.appPreferences,
                        brushController = appContainer.canvasBrushController,
                        noteDao = appContainer.noteDao,
                        onPreviewPathUpdated = { id, result ->
                            // Only this scenario needs the thumbnail published, as the app does.
                            if (intent.getStringExtra("focusedKind") == "preview-regen-close") {
                                lifecycleScope.launch { appContainer.publishPreview(id, result) }
                            }
                        },
                        onWorkspaceEmpty = {},
                        libraryViewModel = libraryViewModel,
                        pendingPlacementNoteIds = emptySet(),
                        onPlaceExternalNote = { _, _ -> },
                        onDismissExternalNote = {},
                        windowClass = calculateLavaWindowClass(this@ProfileCanvasPerformanceActivity),
                    )
                }
            }
        }

        // Phase 9 isolated tiles-only arm (record §7 stage A): set once, before any note opens.
        // Phase 9 deleted the canvas PDF BASE; the old measurement switch has nothing left to turn off.
        require(!intent.hasExtra("pdfBaseDisabled")) { "pdfBaseDisabled: the canvas PDF BASE no longer exists" }
        event("pdf-base-mode", mapOf("pdfBaseMode" to PDF_BASE_MODE))

        if (memoryMode) {
            runMemoryAcceptance(fixtures)
            return
        }

        if (intent.getStringExtra("focusedKind") == "preview-regen-close") {
            runPreviewRegenClose(fixtures.jointNotes.first())
            return
        }
        if (overheadProbe) {
            val fixture = fixtures.jointNotes.last()
            val session = switchToSingleNote(fixture.noteId, requireLoadedStrokes = true)
            delay(1_000L) // Identical fixed preparation in both A/B branches; not a convergence claim.
            val runtime = runtimeSample()
            var editIndex = 0
            val result = ProfileMeasurementOverheadProbe.run(session, inputDriver) {
                // Identical preparation in both branches; included in the probe's cost window.
                withContext(Dispatchers.Main) {
                    session.beginViewportInteraction()
                    session.zoomBy(1f / (session.inputSnapshot()["scale"] as Number).toFloat())
                    session.jumpToPage(0)
                    session.endViewportInteraction()
                }
                delay(300L)
                eraseThenMove(session, 4000 + editIndex++)
            }
            val evidence = result + mapOf(
                "baselineEligible" to false, "measurementEnabled" to (CanvasPerformanceMetrics.measurement != null),
                "fixture" to fixtureCatalog[fixture.noteId], "refreshRateHz" to display?.refreshRate,
                "thermalStatus" to runtime.thermalStatus,
                "thermalStatusAfter" to runtimeSample().thermalStatus, "refreshRateHzAfter" to display?.refreshRate,
                "measurementCost" to CanvasPerformanceMetrics.measurement?.snapshot()?.get("measurementCost"))
            // Input maps and raw intervals exceed logcat's per-entry payload limit. Publish
            // the complete evidence before emitting the small completion announcement.
            val file = File(requireNotNull(getExternalFilesDir(null)), "instrumentation-overhead-$runId-$iteration.json")
            withContext(Dispatchers.IO) {
                val payload = JSONObject(evidence).put("runId", runId).put("iteration", iteration)
                    .put("step", "profile-canvas-performance").put("event", "measurement-overhead-complete")
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(payload.toString())
                check(temporary.renameTo(file)) { "Cannot publish measurement overhead evidence" }
            }
            event("measurement-overhead-complete", mapOf(
                "measurementPath" to file.absolutePath,
                "measurementEnabled" to (CanvasPerformanceMetrics.measurement != null),
                "inputResultCount" to evidence["inputResultCount"], "frameSampleCount" to evidence["frameSampleCount"]))
            return
        }
        if (intent.getBooleanExtra("measurementSmoke", false)) {
            runJointScenario(fixtures.jointNotes.first(), samples = 2)
            awaitTerminalMeasurements()
            writeMeasurementCheckpoint()
            event("measurement-smoke-complete", mapOf("baselineEligible" to false))
            return
        }
        if (intent.getBooleanExtra("measurementFocused", false)) {
            if (intent.getStringExtra("focusedKind") == "edit-cost") {
                check(android.os.Build.VERSION.SDK_INT >= 36) { "Edit frame identity requires API 36" }
                val fixture = fixtures.jointNotes.first() // fine PDF + 10k dense current-page ink
                val frameProbe = ProfileEditFrameMetrics(window)
                val before = runtimeSample()
                var failure: String? = null
                try {
                    runJointScenario(fixture, samples = 2, trajectories = listOf("erase-neighbours"))
                    awaitTerminalMeasurements()
                    delay(100L) // listener delivery only; never an edit completion timestamp
                } catch (error: Throwable) {
                    failure = error.message ?: error::class.java.simpleName
                    throw error
                } finally {
                    frameProbe.close()
                    val refresh = display?.refreshRate
                    val afterThermal = runtimeSample().thermalStatus
                    withContext(NonCancellable + Dispatchers.IO) {
                        frameProbe.awaitClosed()
                        val evidence = frameProbe.export().put("fixture", JSONObject(fixtureCatalog[fixture.noteId].orEmpty()))
                            .put("runId", runId).put("iteration", iteration)
                            .put("refreshRateHz", refresh).put("thermalStatusBefore", before.thermalStatus)
                            .put("thermalStatusAfter", afterThermal).put("failure", failure ?: JSONObject.NULL)
                            .put("screenVectorForcePathRendering",
                                com.lavacrafter.notes.performance.ScreenVectorRenderingDiagnostics.forcePathRendering)
                        File(requireNotNull(getExternalFilesDir(null)), "edit-frame-calibration-$runId-$iteration.json")
                            .writeText(evidence.toString())
                    }
                }
                writeMeasurementCheckpoint()
                event("measurement-focused-complete", mapOf("baselineEligible" to false, "focusedKind" to "edit-cost"))
                return
            }
            if (intent.getStringExtra("focusedKind") == "first-edit") {
                // Phase 8B first-edit response (Phase 8 record §5.1): every session is a fresh open.
                val requested = intent.getStringExtra("jointFixture") ?: "fine:dense"
                val fixture = when (requested) {
                    "fine:dense" -> fixtures.jointNotes.first()
                    "fine:dense-pages" -> requireNotNull(fixtures.densePagesNote) { "dense-pages fixture was not prepared" }
                    else -> error("Unknown jointFixture $requested")
                }
                val sessions = intent.getIntExtra("firstEditSessions", 15)
                val warmEdits = intent.getIntExtra("warmEditsPerSession", 1)
                check(sessions in 1..40) { "firstEditSessions must be 1..40" }
                check(warmEdits in 0..4) { "warmEditsPerSession must be 0..4" }
                runFirstEditScenario(fixture, sessions, warmEdits)
                awaitTerminalMeasurements()
                writeMeasurementCheckpoint()
                event("measurement-focused-complete", mapOf("baselineEligible" to false, "focusedKind" to "first-edit",
                    "jointFixture" to requested, "firstEditSessions" to sessions, "warmEditsPerSession" to warmEdits))
                return
            }
            if (intent.getStringExtra("focusedKind") == "continuous-erase") {
                // Phase 8C continuous-erase-v1 (8C record §3.3): one open, then repeated eraser gestures.
                val requested = intent.getStringExtra("jointFixture") ?: "fine:dense"
                val fixture = when (requested) {
                    "fine:dense" -> fixtures.jointNotes.first()
                    "fine:dense-pages" -> requireNotNull(fixtures.densePagesNote) { "dense-pages fixture was not prepared" }
                    else -> error("Unknown jointFixture $requested")
                }
                val gestures = intent.getIntExtra("continuousEraseGestures", 10)
                check(gestures in 1..20) { "continuousEraseGestures must be 1..20" }
                runContinuousEraseScenario(fixture, gestures)
                awaitTerminalMeasurements()
                writeMeasurementCheckpoint()
                event("measurement-focused-complete", mapOf("baselineEligible" to false, "focusedKind" to "continuous-erase",
                    "jointFixture" to requested, "continuousEraseGestures" to gestures))
                return
            }
            if (intent.getStringExtra("focusedKind") == "cold-view") {
                // Phase 9 record §5–§6: first-open-v2 and cold-jump-v1 cold views.
                val requested = intent.getStringExtra("jointFixture") ?: "fine:dense-pages"
                val fixture = when (requested) {
                    "fine:dense-pages" -> requireNotNull(fixtures.densePagesNote) { "dense-pages fixture was not prepared" }
                    else -> fixtures.jointNotes.firstOrNull { "${it.pdfKind}:${it.inkKind}" == requested }
                        ?: error("Unknown jointFixture $requested")
                }
                val opens = intent.getIntExtra("coldOpens", 20)
                val jumps = intent.getIntExtra("coldJumps", 20)
                check(opens in 1..40) { "coldOpens must be 1..40" }
                check(jumps in 0..60) { "coldJumps must be 0..60" }
                runColdViewScenario(fixture, opens, jumps)
                awaitTerminalMeasurements()
                writeMeasurementCheckpoint()
                event("measurement-focused-complete", mapOf("baselineEligible" to false, "focusedKind" to "cold-view",
                    "jointFixture" to requested, "coldOpens" to opens, "coldJumps" to jumps,
                    "pdfBaseMode" to PDF_BASE_MODE, "refreshRateHz" to display?.refreshRate))
                return
            }
            if (intent.getStringExtra("focusedKind") == "motion-v2") {
                // Phase 7 §17.3 A4: every registered trajectory, motionSamples / 2 cold and as many warm.
                val requested = intent.getStringExtra("jointFixture") ?: "fine:dense"
                val fixture = when (requested) {
                    "fine:dense" -> fixtures.jointNotes.first()
                    "fine:dense-pages" -> requireNotNull(fixtures.densePagesNote) { "dense-pages fixture was not prepared" }
                    else -> error("Unknown jointFixture $requested")
                }
                val samples = intent.getIntExtra("motionSamples", 10)
                check(samples in 2..20 && samples % 2 == 0) { "motionSamples must be even, 2..20" }
                runJointScenario(fixture, samples, MOTION_V2_TRAJECTORIES)
                awaitTerminalMeasurements()
                writeMeasurementCheckpoint()
                event("measurement-focused-complete", mapOf("baselineEligible" to false, "focusedKind" to "motion-v2",
                    "jointFixture" to requested, "motionSamples" to samples, "refreshRateHz" to display?.refreshRate))
                return
            }
            if (intent.getStringExtra("focusedKind") == "motion") {
                runJointScenario(fixtures.jointNotes.first(), samples = 2, trajectories = listOf(
                    "ordinary-pan", "fling-natural", "fling-brake", "scrollbar-medium", "scrollbar-cancel", "pinch-6.75-to10", "rebound-top"))
                awaitTerminalMeasurements()
                writeMeasurementCheckpoint()
                event("measurement-focused-complete", mapOf("baselineEligible" to false, "focusedKind" to "motion",
                    "refreshRateHz" to display?.refreshRate))
                return
            }
            // Explicit diagnostic subset, never a substitute for the full baseline matrix.
            val fling = intent.getStringExtra("focusedKind") == "fling"
            runJointScenario(if (fling) fixtures.jointNotes.first() else fixtures.jointNotes.last(), samples = 2,
                trajectories = if (fling) listOf("fling-natural", "fling-brake") else listOf("pinch-6.75-to10", "erase-neighbours"))
            awaitTerminalMeasurements()
            writeMeasurementCheckpoint()
            event("measurement-focused-complete", mapOf("baselineEligible" to false))
            return
        }
        if (intent.getBooleanExtra("phase1Evidence", false)) {
            // Descriptive baseline, not the five-round final performance gate.
            fixtures.jointNotes.forEachIndexed { index, fixture ->
                if (index == 0) runJointScenario(fixture, samples = 2)
                else runJointScenario(fixture, samples = 2, trajectories = listOf(
                    "ordinary-pan", "manual-fast-pan", "pinch-6.75-to10", "write-then-move", "erase-neighbours"))
            }
            runPhase1Navigation(fixtures.strokeNotes.getValue(50_000), "long-document", 50)
            for (pageCount in PDF_PAGE_COUNTS) runPhase1Navigation(fixtures.pdfNotes.getValue(pageCount), "pdf-pages-$pageCount", pageCount / 2)
            runPaneScenarios(fixtures.mixedNoteId, samples = 2)
            awaitTerminalMeasurements()
            writeMeasurementCheckpoint()
            event("phase1-evidence-complete", mapOf("baselineEligible" to false, "performanceGateEligible" to false,
                "samplingPolicy" to "phase1-descriptive-v1"))
            return
        }
        for (strokeCount in STROKE_COUNTS) {
            runStrokeScenario(fixtures.strokeNotes.getValue(strokeCount), strokeCount)
            writeMeasurementCheckpoint()
        }
        runHistoryHandoffScenario(fixtures.strokeNotes.getValue(50_000))
        for (pageCount in PDF_PAGE_COUNTS) {
            runPdfScenario(fixtures.pdfNotes.getValue(pageCount), pageCount)
            writeMeasurementCheckpoint()
        }
        runMixedScenario(fixtures.mixedNoteId)
        fixtures.jointNotes.forEach { fixture -> runJointScenario(fixture) }
        runReadingIdleScenario(fixtures.mixedNoteId)
        runHiddenIdleScenario(fixtures)
        runBackgroundIdleScenario(fixtures.mixedNoteId)
        runPaneScenarios(fixtures.mixedNoteId)

        val counters = CanvasPerformanceMetrics.snapshot()
        val finalRuntime = runtimeSample()
        // All raw details are written once off the render path. A logcat line is too small for
        // multi-pane clips and long task timelines; the host retrieves this isolated-package file.
        awaitTerminalMeasurements()
        writeMeasurementCheckpoint()
        event(
            "profile-canvas-performance-complete",
            mapOf(
                "buildType" to BuildConfig.BUILD_TYPE,
                "profileable" to true,
                "iteration" to iteration,
                "scenarioCount" to REQUIRED_SCENARIO_COUNT,
                "productionPathHit" to (
                    counters.workspaceRouteEntries > 0 && counters.canvasScreenEntries > 0 &&
                        counters.persistentLayerHostCreations > 0
                    ),
                "thermalStatus" to finalRuntime.thermalStatus,
                "counters" to counters.asMap(),
            ),
        )
    }

    /** Atomic checkpoints preserve progress even if the workload crashes or the host times out. */
    private suspend fun writeMeasurementCheckpoint(failure: String? = null) {
        val recorder = CanvasPerformanceMetrics.measurement ?: return
        val segment = recorder.exportSegment() + mapOf(
            "allocationLifetime" to RenderAllocationProbe.snapshot(),
            "fixtureCatalog" to fixtureCatalog.values.toList(),
            "nativeHeapAllocatedBytes" to android.os.Debug.getNativeHeapAllocatedSize(),
            "pssKb" to android.os.Debug.getPss(),
            "workloadFailure" to failure,
        )
        val file = File(requireNotNull(getExternalFilesDir(null)), "joint-measurement-$runId-$iteration.json")
        val partNumber = measurementSegmentCount + 1
        withContext(Dispatchers.IO) {
            // Immutable bounded segments avoid re-parsing the entire multi-fixture baseline in
            // the app heap. The host joins updates by typed IDs, and costs remain cumulative.
            val part = File(file.parentFile, file.nameWithoutExtension + "-part-%05d.json".format(partNumber))
            val temporaryPart = File(part.parentFile, part.name + ".tmp")
            temporaryPart.writeText(JSONObject(segment).toString())
            check(temporaryPart.renameTo(part)) { "Cannot publish measurement segment" }
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeText(JSONObject(mapOf("checkpointVersion" to 1, "segmentCount" to partNumber)).toString())
            check(temporary.renameTo(file)) { "Cannot publish measurement checkpoint" }
        }
        measurementSegmentCount = partNumber
        if (!measurementFileAnnounced) {
            event("measurement-file", mapOf("measurementPath" to file.absolutePath))
            measurementFileAnnounced = true
        }
    }

    private suspend fun runStrokeScenario(noteId: Long, seededStrokeCount: Int) {
        val workload = beginMeasurementWorkload(noteId, "programmatic-pan-zoom-and-stylus-v1", "first-open")
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        val openProbe = FrameProbe()
        withContext(Dispatchers.Main) { openProbe.start() }
        val openAt = SystemClock.elapsedRealtimeNanos()
        val session = switchToSingleNote(noteId, requireLoadedStrokes = true)
        val openMs = elapsedMs(openAt)
        delay(SETTLE_MS)
        val openFrames = withContext(Dispatchers.Main) { openProbe.stop() }

        val beforeAppend = session.strokeCountOnMain()
        val operationProbe = FrameProbe()
        withContext(Dispatchers.Main) { operationProbe.start() }
        val appendAt = SystemClock.elapsedRealtimeNanos()
        repeat(APPEND_STROKE_COUNT) { index -> dispatchStylusStroke(session, index, erase = false) }
        awaitStrokeCount(session, beforeAppend + APPEND_STROKE_COUNT, STROKE_COMMIT_TIMEOUT_MS)
        val appendMs = elapsedMs(appendAt)
        val afterAppend = session.strokeCountOnMain()

        val beforeUndoMetrics = CanvasPerformanceMetrics.snapshot()
        val undoAt = SystemClock.elapsedRealtimeNanos()
        var undoOnMainMs = 0.0
        withContext(Dispatchers.Main) {
            val mainAt = SystemClock.elapsedRealtimeNanos()
            session.undo()
            undoOnMainMs = elapsedMs(mainAt)
        }
        val undoDispatchMs = elapsedMs(undoAt)
        awaitCondition(STROKE_COMMIT_TIMEOUT_MS) { session.strokeCountOnMain() < afterAppend }
        val undoMs = elapsedMs(undoAt)
        val undoHistoryCounters = metricsDelta(beforeUndoMetrics, CanvasPerformanceMetrics.snapshot())
        val afterUndo = session.strokeCountOnMain()

        val eraseAt = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) { session.selectTool(ToolType.ERASER) }
        repeat(3) { index -> dispatchStylusStroke(session, 100 + index, erase = true) }
        delay(SETTLE_MS)
        val eraseMs = elapsedMs(eraseAt)
        val afterErase = session.strokeCountOnMain()
        withContext(Dispatchers.Main) { session.selectTool(ToolType.PEN) }

        val panAt = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) { session.beginViewportInteraction() }
        repeat(8) {
            withContext(Dispatchers.Main) { session.panBy(0.0, 24.0) }
            delay(16L)
        }
        withContext(Dispatchers.Main) { session.endViewportInteraction() }
        val panMs = elapsedMs(panAt)

        val zoomAt = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) { session.beginViewportInteraction() }
        listOf(1.08f, 1.08f, 0.94f).forEach { factor ->
            withContext(Dispatchers.Main) { session.zoomBy(factor) }
            delay(32L)
        }
        withContext(Dispatchers.Main) { session.endViewportInteraction() }
        delay(SETTLE_MS)
        val zoomMs = elapsedMs(zoomAt)
        val operationFrames = withContext(Dispatchers.Main) { operationProbe.stop() }
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        finishMeasurementWorkload(workload, session)
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-strokes",
                "navigationSource" to "programmatic-navigation",
                "strokeCount" to seededStrokeCount,
                "persistedStrokeCount" to seededStrokeCount,
                "documentPageCount" to ((seededStrokeCount + STROKES_PER_PAGE - 1) / STROKES_PER_PAGE),
                "openMs" to openMs,
                "appendMs" to appendMs,
                "undoMs" to undoMs,
                "undoDispatchMs" to undoDispatchMs,
                "undoOnMainMs" to undoOnMainMs,
                "undoWaitMs" to (undoMs - undoDispatchMs),
                "undoHistoryCounters" to undoHistoryCounters,
                "eraseMs" to eraseMs,
                "panMs" to panMs,
                "zoomMs" to zoomMs,
                "strokeCountBeforeAppend" to beforeAppend,
                "strokeCountAfterAppend" to afterAppend,
                "strokeCountAfterUndo" to afterUndo,
                "strokeCountAfterErase" to afterErase,
                "handoffMissingStrokeCount" to (beforeAppend + APPEND_STROKE_COUNT - afterAppend).coerceAtLeast(0),
                "openFrameP95Ms" to percentile(openFrames, 0.95),
                "operationFrameP95Ms" to percentile(operationFrames, 0.95),
                "mainThreadStallMaxMs" to operationFrames.maxOrNull(),
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runHistoryHandoffScenario(noteId: Long) {
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        // This immediately follows the 50k scenario. Reuse its live session rather than closing
        // and reopening the same note, which could briefly expose the disposing bridge entry.
        val session = awaitReadySessions(noteId, 1).first()
        val beforeCount = session.strokeCountOnMain()
        val bounds = withContext(Dispatchers.Main) { session.surfaceBoundsInWindow() }
        val sourceRect = bounds?.centerCrop(360)
        val baselineDarkPixels = sourceRect?.let { captureDarkPixels(it) }
        // The preceding 50k scenario pans and zooms. The surface may now include paper margins
        // and page gaps, so synthetic pen strokes must be placed on the actual visible page.
        val writablePage = requireNotNull(withContext(Dispatchers.Main) { session.writablePageBoundsInWindow() }) {
            "No writable page visible for history handoff"
        }
        val outsidePageAttempts = (300..305).count { index ->
            val (start, end) = strokeEndpoints(writablePage, index, erase = false)
            !writablePage.contains(start.first, start.second) ||
                !writablePage.contains(end.first, end.second)
        }
        check(outsidePageAttempts == 0) { "History handoff input leaves the visible page" }
        val probe = FrameProbe()
        withContext(Dispatchers.Main) { probe.start() }
        repeat(6) { dispatchStylusStroke(session, 300 + it, erase = false, boundsOverride = writablePage) }
        val sampledDarkPixels = mutableListOf<Int>()
        repeat(10) {
            sourceRect?.let { rect -> captureDarkPixels(rect)?.let(sampledDarkPixels::add) }
            delay(20L)
        }
        awaitStrokeCount(session, beforeCount + 6, STROKE_COMMIT_TIMEOUT_MS)
        val frames = withContext(Dispatchers.Main) { probe.stop() }
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        val afterCount = session.strokeCountOnMain()
        val reference = baselineDarkPixels?.coerceAtLeast(1)
        val blankFrames = if (reference == null) null else sampledDarkPixels.count { it < reference * 0.6 }
        event(
            "scenario-result",
            mapOf(
                "scenario" to "history-handoff",
                "appendedStrokeCount" to 6,
                "handoffMissingStrokeCount" to (beforeCount + 6 - afterCount).coerceAtLeast(0),
                "outsideWritablePageAttempts" to outsidePageAttempts,
                "baselineDarkPixelCount" to baselineDarkPixels,
                "minimumDarkPixelCount" to sampledDarkPixels.minOrNull(),
                "blankFrameCount" to blankFrames,
                "flashDetected" to blankFrames?.let { it > 0 },
                "frameP95Ms" to percentile(frames, 0.95),
                "mainThreadStallMaxMs" to frames.maxOrNull(),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runPdfScenario(noteId: Long, pageCount: Int) {
        val workload = beginMeasurementWorkload(noteId, "programmatic-page-jumps-v1", "cold-raster")
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        val openAt = SystemClock.elapsedRealtimeNanos()
        val session = switchToSingleNote(noteId)
        val openMs = elapsedMs(openAt)
        val probe = FrameProbe()
        withContext(Dispatchers.Main) {
            probe.start()
            session.beginViewportInteraction()
        }
        val scrollAt = SystemClock.elapsedRealtimeNanos()
        listOf(0, pageCount / 5, pageCount / 2, pageCount * 4 / 5, pageCount - 1).forEach { page ->
            withContext(Dispatchers.Main) { session.jumpToPage(page) }
            delay(48L)
        }
        val stopId = withContext(Dispatchers.Main) {
            session.endViewportInteraction()
            CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId
        }
        val fastScrollMs = elapsedMs(scrollAt)
        val stop = awaitMeasuredStop(stopId)
        val exact = stop?.status == "completed"
        val settleMs = stop?.frameCommittedAtNanos?.let { (it - stop.stoppedAtNanos) / 1_000_000.0 }
        val frames = withContext(Dispatchers.Main) { probe.stop() }
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        finishMeasurementWorkload(workload, session)
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-pdf",
                "pageCount" to pageCount,
                "openMs" to openMs,
                "fastScrollMs" to fastScrollMs,
                "exactHighSettleMs" to settleMs,
                "exactHighConverged" to exact,
                "stopId" to stopId,
                "stopStatus" to stop?.status,
                "observedLatencyLowerBoundMs" to stop?.terminalAtNanos?.let { (it - stop.stoppedAtNanos) / 1_000_000.0 },
                "navigationSource" to "programmatic-navigation",
                "frameP95Ms" to percentile(frames, 0.95),
                "mainThreadStallMaxMs" to frames.maxOrNull(),
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runMixedScenario(noteId: Long) {
        val workload = beginMeasurementWorkload(noteId, "mixed-first-open-v1", "first-open")
        val before = CanvasPerformanceMetrics.snapshot()
        val openAt = SystemClock.elapsedRealtimeNanos()
        val session = switchToSingleNote(noteId)
        withContext(Dispatchers.Main) { session.requestDraw() }
        val productionRenderersHit = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
            val delta = metricsDelta(before, CanvasPerformanceMetrics.snapshot())
            (delta["pdfDraws"] as Long) > 0L &&
                (delta["imageRendererEntries"] as Long) > 0L &&
                (delta["mathRendererEntries"] as Long) > 0L &&
                (delta["historyFullCaptures"] as Long) > 0L
        }
        val after = CanvasPerformanceMetrics.snapshot()
        finishMeasurementWorkload(workload, session)
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-mixed",
                "openMs" to elapsedMs(openAt),
                "pdfImageMathHistoryPathHit" to productionRenderersHit,
                "pdfPageCount" to 3,
                "imageObjectCount" to 1,
                "mathWidgetCount" to 2,
                "strokeCount" to session.strokeCountOnMain(),
                "counters" to metricsDelta(before, after),
            ),
        )
    }

    private fun beginMeasurementWorkload(
        noteId: Long,
        trajectory: String,
        cacheState: String,
        requestedScale: Double = 1.0,
        paneCount: Int = 1,
    ): MutableMap<String, Any?> {
        val fixture = fixtureCatalog[noteId].orEmpty()
        val value = linkedMapOf<String, Any?>(
            "fixtureId" to (fixture["fixtureId"] ?: "legacy-$noteId"),
            "noteId" to noteId,
            "pdfKind" to (fixture["pdfKind"] ?: "none"), "inkKind" to (fixture["inkKind"] ?: "none"),
            "fixture" to fixture, "paneCount" to paneCount, "requestedScale" to requestedScale,
            "actualScale" to requestedScale, "cacheState" to cacheState,
            "processState" to "running-after-isolated-fixture-preparation",
            "documentState" to if (noteId in openedNotes) "previously-opened-in-process" else "first-canvas-open-in-process",
            "nativeHandleState" to "per-new-canvas-coordinator;import-handles-not-system-cold",
            "expectedVisibleContent" to mapOf("policy" to "fixture-page-count;viewport-count-recorded-after-input",
                "persistedStrokes" to fixture["strokeCount"], "pdfPages" to fixture["pageCount"]),
            "observedVisibleContent" to mapOf("state" to "not-yet-sampled"),
            "trajectoryId" to trajectory, "startedAtNanos" to SystemClock.elapsedRealtimeNanos(),
            "pdfBaseMode" to PDF_BASE_MODE,
        )
        CanvasPerformanceMetrics.measurement?.workload(value)
        return value
    }

    private suspend fun finishMeasurementWorkload(value: MutableMap<String, Any?>, session: ProfileCanvasAutomationSession) {
        val input = value["input"] as? Map<*, *>
        if (value["failureReason"] == null && input?.get("inputAccepted") == false) {
            value["failureReason"] = input["failureReason"] ?: "input-not-accepted-without-driver-reason"
        }
        if (value["failureReason"] == null && value["trajectoryId"] == "input-v1:erase-neighbours" &&
            (input?.get("erasedStrokeCount") as? Number)?.toInt() == 0) value["failureReason"] = "erase-did-not-remove-content"
        val sample = withContext(Dispatchers.Main) { session.inputSnapshot() }
        value["ownerId"] = session.sessionId
        value["layerMeasurementState"] = sample["layerMeasurementState"]
        value["actualScale"] = (sample["scale"] as? Number)?.toDouble() ?: error("Missing production viewport scale")
        value["observedVisibleContent"] = mapOf("strokeCount" to sample["visibleStrokeCount"],
            "pageCount" to sample["visiblePageCount"], "pageIds" to sample["visiblePageIds"],
            "materializedPageIds" to sample["materializedPageIds"])
        val viewportValues = sample["documentViewport"] as? List<*>
        val viewport = viewportValues?.takeIf { it.size == 4 }?.let { RectF((it[0] as Number).toFloat(), (it[1] as Number).toFloat(),
            (it[2] as Number).toFloat(), (it[3] as Number).toFloat()) }
        val visiblePages = sample["visiblePages"] as? List<*> ?: emptyList<Any?>()
        var expectedStrokes = 0
        visiblePages.forEach { raw ->
            val page = raw as? Map<*, *> ?: return@forEach
            val pageId = (page["pageId"] as Number).toLong()
            val coordinates = page["rect"] as List<*>
            val left = (coordinates[0] as Number).toFloat()
            val top = (coordinates[1] as Number).toFloat()
            expectedStrokes += fixtureBoundsByNote[session.noteId]?.get(pageId).orEmpty().count { bounds ->
                val document = RectF(bounds).apply { offset(left, top) }
                viewport != null && RectF.intersects(document, viewport)
            }
        }
        value["expectedVisibleContent"] = mapOf("strokeCount" to expectedStrokes, "pageCount" to visiblePages.size,
            "policy" to "persisted-point-bounds-expanded-by-brush-width;not-native-alpha-pixel-count")
        value["finishedAtNanos"] = SystemClock.elapsedRealtimeNanos()
        value["nativeHeapAllocatedBytes"] = android.os.Debug.getNativeHeapAllocatedSize()
        value["pssKb"] = android.os.Debug.getPss()
        CanvasPerformanceMetrics.measurement?.workloadCompleted(value)
        openedNotes += session.noteId
    }

    private fun registerFixtureBounds(noteId: Long, strokes: List<StrokeData>) {
        fixtureBoundsByNote[noteId] = strokes.groupBy { it.pageId }.mapValues { (_, pageStrokes) ->
            pageStrokes.map { stroke ->
                val radius = stroke.width
                RectF(stroke.points.minOf { it.x } - radius, stroke.points.minOf { it.y } - radius,
                    stroke.points.maxOf { it.x } + radius, stroke.points.maxOf { it.y } + radius)
            }
        }
    }

    private suspend fun awaitMeasuredStop(id: Long?): com.lavacrafter.notes.performance.CanvasStopMeasurement? {
        if (id == null) return null
        awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS + 250L) {
            CanvasPerformanceMetrics.measurement?.expire()
            CanvasPerformanceMetrics.measurement?.stop(id)?.status != "pending"
        }
        return CanvasPerformanceMetrics.measurement?.stop(id)
    }

    private suspend fun observeStoppedMotion(session: ProfileCanvasAutomationSession): List<Map<String, Any?>> {
        val observations = mutableListOf<Map<String, Any?>>()
        repeat(2) { index ->
            // Span the existing 120 ms quiet and 160 ms scale timers without changing any
            // viewport, demand, timer or cache. Joint HIGH completion is a separate supply result.
            if (index > 0) delay(250L)
            observations += withContext(Dispatchers.Main) {
                val state = session.inputStateSnapshot()
                mapOf("observedAtNanos" to SystemClock.elapsedRealtimeNanos(),
                    "stopId" to CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId,
                    "navigationActive" to state["navigationActive"],
                    "touchNavigationAccepted" to state["touchNavigationAccepted"],
                    "scrollbarAccepted" to state["scrollbarAccepted"],
                    "motion" to state["documentMotion"])
            }
        }
        return observations
    }

    private suspend fun awaitTerminalMeasurements() {
        val recorder = CanvasPerformanceMetrics.measurement ?: return
        // Observes the real tail stop through completion or its existing timeout. Never turn a
        // pending sample into a fake success, nor omit it just because the driver finished.
        check(awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS + 250L) {
            recorder.expire()
            !recorder.hasPendingMeasurements()
        }) { "Measurement tail still pending" }
    }

    private suspend fun runJointScenario(fixture: JointFixture, samples: Int = 8,
        trajectories: List<String> = listOf("ordinary-pan", "manual-fast-pan", "fling-natural", "fling-brake",
            "scrollbar-medium", "scrollbar-extreme", "pinch-6.75-to10", "write-then-move", "erase-neighbours")) {
        val cold = beginMeasurementWorkload(fixture.noteId, "first-open-v1", "first-open")
        val session = switchToSingleNote(fixture.noteId, requireLoadedStrokes = true)
        // Waiting only observes events; it never forces a scale, quiet timer, cache, or coordinator.
        awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) { CanvasPerformanceMetrics.measurement?.jointHighComplete() == true }
        finishMeasurementWorkload(cold, session)

        for (trajectory in trajectories) {
          repeat(samples) { sampleIndex ->
            // This reset is explicitly programmatic navigation, not a synthetic finger gesture.
            val preparedScale = if (trajectory == "pinch-6.75-to10") 6.75f else 1f
            val reset = beginMeasurementWorkload(fixture.noteId, "programmatic-reset-v1", "warm-raster",
                requestedScale = preparedScale.toDouble())
            withContext(Dispatchers.Main) {
                val scale = (session.inputSnapshot()["scale"] as Number).toFloat()
                session.beginViewportInteraction()
                session.zoomBy(preparedScale / scale)
                // Page-zero's thumb is physically underneath the More button. Prepare a real,
                // observable thumb below that chrome; this reset remains programmatic navigation.
                // Reversing trajectories start below the top so they never meet its edge.
                session.jumpToPage(when {
                    trajectory.startsWith("scrollbar-") || trajectory == "fling-reverse" -> 2
                    trajectory == "near-back-forth" -> 1
                    else -> 0
                })
                session.endViewportInteraction()
            }
            delay(200L)
            val editCostCalibration = intent.getBooleanExtra("measurementFocused", false) &&
                intent.getStringExtra("focusedKind") == "edit-cost"
            if (editCostCalibration) {
                // Preparation BEFORE an edit: never hide a real edit behind HIGH readiness.
                // A deliberate cache flush cannot test preservation of already-clear ink.
                check(awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
                    CanvasPerformanceMetrics.measurement?.jointHighComplete() == true
                }) { "Initial current PDF+ink HIGH did not settle for edit calibration" }
            }
            finishMeasurementWorkload(reset, session)
            val beforeStop = CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId
            val coldRaster = sampleIndex < samples / 2 && !editCostCalibration
            val workload = beginMeasurementWorkload(fixture.noteId, "input-v1:$trajectory", if (coldRaster) "cold-raster" else "warm-raster",
                requestedScale = if (trajectory == "pinch-6.75-to10") 10.0 else 1.0)
            workload["sampleIndex"] = sampleIndex
            if (coldRaster) {
                // Phase 9 record §10.5 option A (user decision 2026-11-09): press only after the cleared current
                // view has been redrawn complete, as a touch after returning to the foreground does. The refill
                // itself is not navigation; what stays cold is everything outside the current view.
                val (cleared, clearedAt) = withContext(Dispatchers.Main) {
                    session.clearRasterCaches() to SystemClock.elapsedRealtimeNanos()
                }
                workload["initialRasterCache"] = cleared
                val refillStarted = SystemClock.elapsedRealtimeNanos()
                val refilled = awaitCondition(COLD_INPUT_REFILL_TIMEOUT_MS) {
                    CanvasPerformanceMetrics.measurement?.jointHighSettled(clearedAt) == true
                }
                workload["coldInputStart"] = "after-current-view-refill-v1"
                workload["currentViewRefilledBeforeInput"] = refilled
                workload["currentViewRefillWaitMs"] = (SystemClock.elapsedRealtimeNanos() - refillStarted) / 1_000_000.0
                workload["currentViewRefillBasis"] = CanvasPerformanceMetrics.measurement?.jointHighSettleBasis(clearedAt)
                workload["nativeHandleState"] = "retained-canvas-native-handles;only-raster-caches-cleared"
                workload["documentState"] = "materialized-current-pages-retained"
            } else workload["initialRasterCache"] = mapOf("state" to if (editCostCalibration)
                "retained;current-joint-high-observed-before-input" else "retained;warm-is-not-guaranteed-missing-zero")
            val result = when (trajectory) {
                "ordinary-pan" -> inputDriver.pan(session, .5f, 480L)
                "manual-fast-pan" -> inputDriver.pan(session, 1f, 96L)
                "fling-natural" -> inputDriver.pan(session, 1f, 96L, fling = true)
                "fling-brake" -> inputDriver.pan(session, 1f, 96L, fling = true, brake = true)
                "scrollbar-medium" -> inputDriver.scrollbar(session, .08f, 600L)
                "scrollbar-cancel" -> inputDriver.scrollbar(session, .08f, 600L, cancel = true)
                "rebound-top" -> inputDriver.rebound(session)
                "scrollbar-extreme" -> inputDriver.scrollbar(session, .9f, 48L)
                // About 1.5 screens/s per regrab, about 6.4 screens in all (Phase 7 §4 item 1).
                "slow-long-pan" -> inputDriver.pans(session, List(14) { .46f to 300L }, "input-v1:slow-long-pan")
                // 0.2 screen each way, three reversals (§4 item 2).
                "near-back-forth" -> inputDriver.pans(session, listOf(.2f to 200L, -.2f to 200L, .2f to 200L, -.2f to 200L),
                    "input-v1:near-back-forth")
                "fling-reverse" -> inputDriver.flingReverse(session)
                "idle-after-pan" -> inputDriver.pan(session, .5f, 480L)
                // §4 item 7: an erase, then trajectory 1 or 3 right away.
                "erase-then-long-pan" -> eraseThenMove(session, 300 + sampleIndex, trajectoryId = "input-v1:$trajectory",
                    navigation = { inputDriver.pans(session, List(14) { .46f to 300L }, "input-v1:slow-long-pan") })
                "erase-then-fast-pan" -> eraseThenMove(session, 400 + sampleIndex, trajectoryId = "input-v1:$trajectory",
                    navigation = { inputDriver.pan(session, 1f, 96L) })
                "pinch-6.75-to10" -> {
                    val input = inputDriver.pinch(session, 10f)
                    val startMatches = profileScaleMatches(input["beforeScale"], 6.75)
                    input + mapOf("requestedStartScale" to 6.75, "inputAccepted" to (startMatches && input["inputAccepted"] == true),
                        "failureReason" to if (!startMatches) "pinch-start-scale-mismatch" else input["failureReason"])
                }
                "write-then-move" -> {
                    val beforeCount = session.strokeCountOnMain()
                    withContext(Dispatchers.Main) { session.selectTool(ToolType.PEN) }
                    val bounds = requireNotNull(withContext(Dispatchers.Main) { session.writablePageBoundsInWindow() })
                    val edit = dispatchStylusStroke(session, 900 + sampleIndex, false, bounds)
                    // Move immediately; observe the edit afterward, never pause navigation for it.
                    val navigation = inputDriver.pan(session, .5f, 200L)
                    val afterCount = session.strokeCountOnMain()
                    profileEditThenNavigation(edit, navigation, "input-v1:$trajectory",
                        if (afterCount > beforeCount) null else "write-did-not-commit-content") +
                        mapOf("writtenStrokeCount" to afterCount - beforeCount)
                }
                "erase-neighbours" -> eraseThenMove(session, 100 + sampleIndex)
                else -> error("Unknown joint trajectory $trajectory")
            }
            workload["input"] = result.filterValues { it !is RectF }
            val afterStop = CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId
            workload["observedStopId"] = afterStop?.takeUnless { it == beforeStop }
            // Keep failed admission/missing production stops as evidence, never fabricate a stop.
            if (afterStop == beforeStop || afterStop == null) workload["failureReason"] = "no-production-stop-observed"
            if (intent.getBooleanExtra("measurementFocused", false) && intent.getStringExtra("focusedKind") in MOTION_KINDS &&
                afterStop != null && afterStop != beforeStop) {
                workload["motionStopObservations"] = observeStoppedMotion(session)
            }
            // Representative stable waits have the full production timeout, including slow samples.
            if ((sampleIndex == 0 || intent.getBooleanExtra("measurementFocused", false) || intent.getBooleanExtra("phase1Evidence", false)) && afterStop != beforeStop) awaitMeasuredStop(afterStop)
            else delay(300L)
            // Idle is judged from 1s to 11s after the stop's terminal frame (Phase 7 §5).
            if (trajectory == "idle-after-pan") delay(IDLE_HOLD_MS)
            finishMeasurementWorkload(workload, session)
            event("joint-workload-result", mapOf("fixtureId" to workload["fixtureId"], "trajectoryId" to workload["trajectoryId"],
                "sampleIndex" to sampleIndex, "inputAccepted" to result["inputAccepted"], "stopId" to workload["observedStopId"],
                  "actualScale" to workload["actualScale"], "failureReason" to (workload["failureReason"] ?: result["failureReason"])))
            if ((sampleIndex + 1) % 2 == 0) writeMeasurementCheckpoint()
          }
          writeMeasurementCheckpoint()
        }
    }

    private suspend fun eraseThenMove(session: ProfileCanvasAutomationSession, index: Int,
        trajectoryId: String = "input-v1:erase-neighbours",
        navigation: suspend () -> Map<String, Any?> = { inputDriver.pan(session, .25f, 200L) },
        beforeEdit: suspend (ProfileEditTarget) -> Unit = {}): Map<String, Any?> {
        val beforeCount = session.strokeCountOnMain()
        withContext(Dispatchers.Main) { session.selectTool(ToolType.ERASER) }
        val toolReady = awaitCondition(1_000L) {
            withContext(Dispatchers.Main) { session.inputStateSnapshot()["selectedToolType"] == ToolType.ERASER.name }
        }
        val target = withContext(Dispatchers.Main) { session.eraseTargetInWindow() }
        if (target != null) beforeEdit(target)
        val beforeRevision = withContext(Dispatchers.Main) { session.contentRevision() }
        val editStarted = System.nanoTime()
        withContext(Dispatchers.Main) { CanvasPerformanceMetrics.editFrames?.let {
            it.targetNoteId = session.noteId; it.targetStrokeId = target?.strokeId
        } }
        val edit = when {
            !toolReady -> mapOf("inputAccepted" to false, "failureReason" to "eraser-tool-not-ready")
            target == null -> mapOf("inputAccepted" to false, "failureReason" to "no-visible-erase-target")
            else -> dispatchStylusStroke(session, index, true, pointOverride = target.pointInWindow)
        }
        val afterCount = session.strokeCountOnMain()
        val removed = target != null && withContext(Dispatchers.Main) { !session.hasStroke(target.strokeId) }
        withContext(Dispatchers.Main) { CanvasPerformanceMetrics.editFrames?.edit(
            com.lavacrafter.notes.performance.HistoryEditFrameRecorder.Edit(session.noteId, session.branchId(),
                beforeRevision, session.contentRevision(), editStarted, System.nanoTime(), removed, target?.strokeId)) }
        withContext(Dispatchers.Main) { session.selectTool(ToolType.PEN) }
        return profileEditThenNavigation(edit + mapOf("targetStrokeId" to target?.strokeId,
            "targetPageId" to target?.pageId, "targetRemoved" to removed),
            navigation(), trajectoryId,
            if (removed) null else "erase-target-not-removed") + mapOf("erasedStrokeCount" to beforeCount - afterCount)
    }

    /**
     * Phase 8B (Phase 8 record §5.1): each session reopens the note, waits for current PDF+ink HIGH,
     * then erases once ("first-edit") and, after the repair settles, [warmEdits] more times
     * ("warm-edit"). No navigation: the response is the eraser event's dispatch -> the first frame
     * drawing the new content, judged on the host from the measurement frames.
     */
    private suspend fun runFirstEditScenario(fixture: JointFixture, sessions: Int, warmEdits: Int) {
        withContext(Dispatchers.Main) { CanvasPerformanceMetrics.enableEditFrames(true) }
        try {
            runFirstEditSessions(fixture, sessions, warmEdits)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                val recorder = CanvasPerformanceMetrics.editFrames
                CanvasPerformanceMetrics.enableEditFrames(false)
                val (draws, edits) = recorder?.snapshot() ?: (emptyList<
                    com.lavacrafter.notes.performance.HistoryEditFrameRecorder.Draw>() to emptyList())
                val evidence = JSONObject().put("schemaVersion", 1).put("measurementVersion", "profile-first-edit-draws-v1")
                    .put("runId", runId).put("iteration", iteration)
                    .put("historyDrawOverflowCount", recorder?.overflowCount ?: -1)
                    .put("historyDraws", JSONArray(draws.map { d -> JSONObject().apply {
                        put("noteId", d.noteId); put("revision", d.revision)
                        put("frameToken", d.frameToken ?: JSONObject.NULL)
                        put("startedNanos", d.startedNanos); put("endedNanos", d.endedNanos)
                        put("prepareNanos", d.prepareNanos); put("renderNanos", d.renderNanos); put("hardware", d.hardware)
                        put("targetStrokeId", d.targetStrokeId ?: JSONObject.NULL)
                        put("targetPresent", d.targetPresent ?: JSONObject.NULL)
                        put("fullCaptureCount", d.fullCaptureCount); put("deltaCaptureCount", d.deltaCaptureCount)
                    } }))
                    .put("edits", JSONArray(edits.map { e -> JSONObject().apply {
                        put("noteId", e.noteId); put("beforeRevision", e.beforeRevision); put("afterRevision", e.afterRevision)
                        put("startedNanos", e.startedNanos); put("endedNanos", e.endedNanos)
                        put("targetRemoved", e.targetRemoved); put("targetStrokeId", e.targetStrokeId ?: JSONObject.NULL)
                    } }))
                withContext(Dispatchers.IO) {
                    File(requireNotNull(getExternalFilesDir(null)), "first-edit-draws-$runId-$iteration.json")
                        .writeText(evidence.toString())
                }
            }
        }
    }

    private suspend fun runFirstEditSessions(fixture: JointFixture, sessions: Int, warmEdits: Int) {
        repeat(sessions) { sessionIndex ->
            val open = beginMeasurementWorkload(fixture.noteId, "first-open-v1", "first-open")
            val session = switchToSingleNote(fixture.noteId, requireLoadedStrokes = true)
            // Visual settle: the last frame shows the registered view and content, all HIGH. A demand revision
            // that moved on after that frame draws nothing, so exact identity equality never comes (Phase 8B §8.3);
            // the basis is recorded so the data says how often that happened.
            val openWaitStarted = SystemClock.elapsedRealtime()
            val opened = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
                CanvasPerformanceMetrics.measurement?.jointHighSettled() == true
            }
            open["openSettleBasis"] = CanvasPerformanceMetrics.measurement?.jointHighSettleBasis()
            open["openSettleWaitMs"] = SystemClock.elapsedRealtime() - openWaitStarted
            if (!opened) open["failureReason"] = "open-high-not-settled"
            finishMeasurementWorkload(open, session)
            // Fixed, recorded gap: open-time background work (preview backfill, guards) is part of the
            // real first-edit condition, identical in every arm; never wait for it to finish.
            delay(FIRST_EDIT_DELAY_AFTER_OPEN_MS)
            for (editIndex in 0..warmEdits) {
                val first = editIndex == 0
                val workload = beginMeasurementWorkload(fixture.noteId, "input-v1:first-edit-erase",
                    if (first) "first-edit" else "warm-edit")
                workload["sessionIndex"] = sessionIndex
                workload["editIndex"] = editIndex
                workload["delayAfterOpenMs"] = FIRST_EDIT_DELAY_AFTER_OPEN_MS
                val editBeganAt = SystemClock.elapsedRealtimeNanos()
                workload["input"] = eraseOnce(session, 500 + sessionIndex * 8 + editIndex)
                // A warm edit starts from a completed repair: wait for the coordinator's transition-finished event
                // (fallbacks retired, every visible HIGH tile displayed), then for the visual settle. The event is
                // bounded so a mutation that never reports it cannot stall the session; that is recorded.
                val measurement = CanvasPerformanceMetrics.measurement
                val transitionSeen = (workload["input"] as Map<*, *>)["targetRemoved"] != true || awaitCondition(REPAIR_TRANSITION_TIMEOUT_MS) {
                    measurement?.transitionFinishedSince(session.sessionId, editBeganAt) != null
                }
                workload["repairTransitionObserved"] = transitionSeen
                val settled = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) { measurement?.jointHighSettled() == true }
                workload["repairSettledBeforeNext"] = settled
                workload["repairSettledObservedAtNanos"] = if (settled) SystemClock.elapsedRealtimeNanos() else null
                withContext(Dispatchers.Main) { CanvasPerformanceMetrics.editFrames?.targetStrokeId = null }
                finishMeasurementWorkload(workload, session)
                event("first-edit-result", mapOf("sessionIndex" to sessionIndex, "editIndex" to editIndex,
                    "inputAccepted" to (workload["input"] as Map<*, *>)["inputAccepted"],
                    "failureReason" to (workload["failureReason"] ?: (workload["input"] as Map<*, *>)["failureReason"])))
            }
            writeMeasurementCheckpoint()
        }
    }

    /**
     * Phase 8C continuous-erase-v1 (8C record §3.3): one open settled to HIGH, then [gestures] eraser gestures.
     * After each gesture every erased stroke is restored with undo, so later gestures see the same stroke count,
     * and the repair settles before the next one. Only the gestures' slices are judged (perfetto, on the host).
     */
    private suspend fun runContinuousEraseScenario(fixture: JointFixture, gestures: Int) {
        val open = beginMeasurementWorkload(fixture.noteId, "first-open-v1", "first-open")
        val session = switchToSingleNote(fixture.noteId, requireLoadedStrokes = true)
        val opened = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
            CanvasPerformanceMetrics.measurement?.jointHighSettled() == true
        }
        if (!opened) open["failureReason"] = "open-high-not-settled"
        finishMeasurementWorkload(open, session)
        delay(FIRST_EDIT_DELAY_AFTER_OPEN_MS)
        repeat(gestures) { gestureIndex ->
            val workload = beginMeasurementWorkload(fixture.noteId, CONTINUOUS_ERASE_TRAJECTORY, "continuous-erase")
            workload["gestureIndex"] = gestureIndex
            val beforeCount = session.strokeCountOnMain()
            val input = eraseContinuously(session, gestureIndex)
            val afterGestureCount = session.strokeCountOnMain()
            // Restore: one undo step per gesture once gestures group their erasures (8C §3.6), one per hit MOVE before.
            var undoSteps = 0
            while (session.strokeCountOnMain() < beforeCount && undoSteps < CONTINUOUS_ERASE_MAX_UNDO_STEPS) {
                withContext(Dispatchers.Main) { session.undo() }
                undoSteps += 1
            }
            val restoredCount = session.strokeCountOnMain()
            withContext(Dispatchers.Main) { session.selectTool(ToolType.PEN) }
            val settled = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
                CanvasPerformanceMetrics.measurement?.jointHighSettled() == true
            }
            workload["input"] = input + mapOf("erasedStrokeCount" to beforeCount - afterGestureCount,
                "undoSteps" to undoSteps, "strokeCountBefore" to beforeCount, "strokeCountRestored" to restoredCount)
            workload["repairSettledBeforeNext"] = settled
            if (workload["failureReason"] == null && input["failureReason"] == null) {
                workload["failureReason"] = when {
                    beforeCount == afterGestureCount -> "erase-did-not-remove-content"
                    restoredCount != beforeCount -> "undo-did-not-restore-erased-strokes"
                    else -> null
                }
            }
            finishMeasurementWorkload(workload, session)
            event("continuous-erase-result", mapOf("gestureIndex" to gestureIndex,
                "inputAccepted" to input["inputAccepted"], "erasedStrokeCount" to beforeCount - afterGestureCount,
                "undoSteps" to undoSteps, "failureReason" to (workload["failureReason"] ?: input["failureReason"])))
        }
        writeMeasurementCheckpoint()
    }

    /**
     * Phase 9 cold views (record §5): [opens] `first-open-v2` opens, then [jumps] `cold-jump-v1` jumps in the last session.
     *
     * Each open starts with every tab closed, the old session gone, and the process told UI_HIDDEN through the same
     * three receivers the Application's onTrimMemory calls, so retained page models and Idle documents are released
     * as when a user leaves the app and comes back. OS file caches stay warm (not controllable without root).
     *
     * Each jump starts settled on page [COLD_JUMP_PAGES].first or .second with raster caches cleared and the current
     * view re-rendered (route A, Phase 7 §17.57.1), then jumps to the other page, 19 pages away and cold. The jump is
     * production programmatic navigation: begin interaction, move, settled publication.
     */
    private suspend fun runColdViewScenario(fixture: JointFixture, opens: Int, jumps: Int) {
        var session: ProfileCanvasAutomationSession? = null
        repeat(opens) { openIndex ->
            val previous = withContext(Dispatchers.Main) {
                val state = workspaceViewModel.state.value
                state.tabs.values.mapNotNull { tab ->
                    val pane = state.panes.values.firstOrNull { tab.tabId in it.tabIds } ?: return@mapNotNull null
                    WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId)
                }.forEach(workspaceViewModel::close)
                ProfileCanvasAutomationBridge.sessionsForNote(fixture.noteId).mapTo(hashSetOf(), ProfileCanvasAutomationSession::sessionId)
            }
            val detached = awaitCondition(CANVAS_READY_TIMEOUT_MS) {
                withContext(Dispatchers.Main) { ProfileCanvasAutomationBridge.sessionsForNote(fixture.noteId).isEmpty() }
            }
            val released = withContext(Dispatchers.Main) {
                val level = android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                RenderMemoryCoordinator.trimMemory(level)
                com.lavacrafter.notes.data.RetainedPageModelPool.dispatchTrimMemory(level)
                com.lavacrafter.notes.workspace.WorkspaceSessionMemoryPressure.dispatch(level)
                level
            }
            delay(COLD_OPEN_QUIET_MS) // the dispatched evictions run on their own scope; fixed, identical in every arm
            val processFirst = fixture.noteId !in openedNotes
            val open = beginMeasurementWorkload(fixture.noteId, "first-open-v2", "first-open")
            open["openIndex"] = openIndex
            open["processFirstOpen"] = processFirst
            open["previousSessionDetached"] = detached
            open["previousSessionCount"] = previous.size
            open["trimLevelBeforeOpen"] = released
            val opened = switchToSingleNote(fixture.noteId, requireLoadedStrokes = true)
            open["coldViewTerminal"] = awaitColdViewTerminal(open, opened)
            open["openSettleBasis"] = CanvasPerformanceMetrics.measurement?.jointHighSettleBasis()
            finishMeasurementWorkload(open, opened)
            session = opened
            event("cold-view-result", mapOf("kind" to "first-open-v2", "index" to openIndex,
                "coldViewStatus" to open["coldViewTerminal"]))
            writeMeasurementCheckpoint()
        }
        val current = requireNotNull(session) { "cold-view needs at least one open" }
        val (low, high) = COLD_JUMP_PAGES
        // The last open stays the current workload after it finishes; without its own warm-raster workload this
        // adjustment would extend that open's cold-view chain and become its sample (Phase 9 record §12.41).
        val adjust = beginMeasurementWorkload(fixture.noteId, "programmatic-reset-v1", "warm-raster")
        withContext(Dispatchers.Main) {
            current.beginViewportInteraction(); current.jumpToPage(low); current.endViewportInteraction()
        }
        awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) { CanvasPerformanceMetrics.measurement?.jointHighSettled() == true }
        finishMeasurementWorkload(adjust, current)
        var at = low
        repeat(jumps) { jumpIndex ->
            val target = if (at == low) high else low
            val (cleared, clearedAt) = withContext(Dispatchers.Main) {
                current.clearRasterCaches() to SystemClock.elapsedRealtimeNanos()
            }
            val prepared = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) {
                CanvasPerformanceMetrics.measurement?.jointHighSettled(clearedAt) == true
            }
            val jump = beginMeasurementWorkload(fixture.noteId, "cold-jump-v1", "cold-raster")
            jump["jumpIndex"] = jumpIndex
            jump["fromPage"] = at
            jump["toPage"] = target
            jump["initialRasterCache"] = cleared
            jump["currentViewSettledBeforeJump"] = prepared
            jump["documentState"] = "loaded;target-page-raster-cold"
            withContext(Dispatchers.Main) {
                current.beginViewportInteraction(); current.jumpToPage(target); current.endViewportInteraction()
            }
            jump["coldViewTerminal"] = awaitColdViewTerminal(jump, current)
            finishMeasurementWorkload(jump, current)
            event("cold-view-result", mapOf("kind" to "cold-jump-v1", "index" to jumpIndex,
                "coldViewStatus" to jump["coldViewTerminal"]))
            at = target
            if (jumpIndex % 5 == 4) writeMeasurementCheckpoint()
        }
    }

    /**
     * Waits until the newest cold view (link) this workload requested for [session] is terminal and no newer link
     * has appeared for [COLD_VIEW_QUIET_MS]: content that keeps loading after a first completion retargets the
     * view, and the sample is the view the user ends on (Phase 9 record §12). Returns its status, or the last seen.
     */
    private suspend fun awaitColdViewTerminal(workload: MutableMap<String, Any?>, session: ProfileCanvasAutomationSession): String {
        val requested = workload["startedAtNanos"] as Long
        var latest: Pair<Long, String>? = null
        var terminalSince = 0L
        val settled = awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS + 250L + COLD_VIEW_QUIET_MS) {
            val measurement = CanvasPerformanceMetrics.measurement
            measurement?.expire()
            val now = SystemClock.elapsedRealtime()
            val seen = measurement?.latestColdView(requested, session.sessionId)
            if (seen != latest) { latest = seen; terminalSince = now }
            seen != null && seen.second != "pending" && now - terminalSince >= COLD_VIEW_QUIET_MS
        }
        workload["coldViewQuiet"] = settled
        workload["coldViewQuietMs"] = COLD_VIEW_QUIET_MS
        return latest?.second ?: "missing"
    }

    /**
     * One continuous-erase-v1 gesture: DOWN on a visible stroke (moved down by [gestureIndex] rows of the writable
     * page), [CONTINUOUS_ERASE_HALF_MOVES] MOVEs to the right, as many back along the same line (mostly no hit: the
     * strokes are gone, the candidates are not), then UP. Real eraser input arrives batched, at most one MOVE per
     * frame (the eraser never requests unbuffered dispatch, 8C record §3.1), but harness events skip that batching,
     * so the MOVEs are paced at the display's refresh period instead.
     */
    private suspend fun eraseContinuously(session: ProfileCanvasAutomationSession, gestureIndex: Int): Map<String, Any?> {
        withContext(Dispatchers.Main) { session.selectTool(ToolType.ERASER) }
        val toolReady = awaitCondition(1_000L) {
            withContext(Dispatchers.Main) { session.inputStateSnapshot()["selectedToolType"] == ToolType.ERASER.name }
        }
        if (!toolReady) return mapOf("inputAccepted" to false, "failureReason" to "eraser-tool-not-ready")
        val noTarget = mapOf("inputAccepted" to false, "failureReason" to "no-visible-erase-target")
        val target = withContext(Dispatchers.Main) { session.eraseTargetInWindow() } ?: return noTarget
        val bounds = withContext(Dispatchers.Main) { session.writablePageBoundsInWindow() } ?: return noTarget
        val margin = PROFILE_CHROME_MARGIN_PX * 2f
        val startX = target.pointInWindow.x
        val y = (target.pointInWindow.y + gestureIndex * bounds.height() * CONTINUOUS_ERASE_ROW_STEP)
            .coerceIn(bounds.top + margin, bounds.bottom - margin)
        val farX = (startX + bounds.width() * CONTINUOUS_ERASE_SPAN).coerceAtMost(bounds.right - margin)
        val refreshHz = display?.refreshRate?.takeIf { it > 0f } ?: 120f
        val periodNanos = (1_000_000_000.0 / refreshHz).toLong()
        val lastStep = CONTINUOUS_ERASE_HALF_MOVES * 2 + 1
        val events = ArrayList<Map<String, Any?>>(lastStep + 1)
        var accepted = true
        var admissionObserved = false
        val started = SystemClock.elapsedRealtimeNanos()
        withContext(Dispatchers.Main) {
            val downTime = SystemClock.uptimeMillis()
            val origin = System.nanoTime()
            var revision = session.contentRevision()
            for (step in 0..lastStep) {
                val waitNanos = origin + step * periodNanos - System.nanoTime()
                if (step > 0 && waitNanos > 0) delay(waitNanos / 1_000_000L)
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    lastStep -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val out = step.coerceAtMost(CONTINUOUS_ERASE_HALF_MOVES)
                val back = (step - CONTINUOUS_ERASE_HALF_MOVES).coerceIn(0, CONTINUOUS_ERASE_HALF_MOVES)
                val x = startX + (farX - startX) * (out - back) / CONTINUOUS_ERASE_HALF_MOVES.toFloat()
                val event = stylusEvent(downTime, SystemClock.uptimeMillis(), action, x, y, eraser = true)
                try {
                    val dispatchedAt = SystemClock.elapsedRealtimeNanos()
                    val handled = dispatchHarnessTouchEvent(event)
                    val returnedAt = SystemClock.elapsedRealtimeNanos()
                    accepted = accepted && handled
                    if (action == MotionEvent.ACTION_DOWN) {
                        admissionObserved = profileStylusAdmissionObserved(true, event.getPointerId(0), session.inputStateSnapshot())
                    }
                    val after = session.contentRevision()
                    events += mapOf("step" to step, "action" to action, "x" to x, "y" to y,
                        "dispatchedAtElapsedNanos" to dispatchedAt, "returnedAtElapsedNanos" to returnedAt,
                        "handled" to handled, "removedContent" to (after != revision))
                    revision = after
                } finally {
                    event.recycle()
                }
            }
        }
        delay(18L)
        return mapOf("inputAccepted" to (accepted && admissionObserved), "admissionObserved" to admissionObserved,
            "admissionSource" to "production-eraser-state", "inputDispatchCount" to events.size,
            "startedAtNanos" to started, "finishedAtNanos" to SystemClock.elapsedRealtimeNanos(),
            "refreshRateHz" to refreshHz, "movePeriodNanos" to periodNanos, "coordinateSpace" to "window",
            "start" to listOf(startX, y), "far" to listOf(farX, y), "targetStrokeId" to target.strokeId,
            "hitMoveCount" to events.count { it["action"] == MotionEvent.ACTION_MOVE && it["removedContent"] == true },
            "events" to events,
            "failureReason" to when {
                !accepted -> "stylus-event-not-handled"
                !admissionObserved -> "eraser-admission-not-observed"
                else -> null
            })
    }

    private suspend fun eraseOnce(session: ProfileCanvasAutomationSession, index: Int): Map<String, Any?> {
        val beforeCount = session.strokeCountOnMain()
        withContext(Dispatchers.Main) { session.selectTool(ToolType.ERASER) }
        val toolReady = awaitCondition(1_000L) {
            withContext(Dispatchers.Main) { session.inputStateSnapshot()["selectedToolType"] == ToolType.ERASER.name }
        }
        val target = withContext(Dispatchers.Main) { session.eraseTargetInWindow() }
        val beforeRevision = withContext(Dispatchers.Main) { session.contentRevision() }
        // History draws are recorded (prepare/render split, traversal token) only while a target is set.
        withContext(Dispatchers.Main) { CanvasPerformanceMetrics.editFrames?.let {
            it.targetNoteId = session.noteId; it.targetStrokeId = target?.strokeId
        } }
        val editStarted = System.nanoTime()
        val edit = when {
            !toolReady -> mapOf("inputAccepted" to false, "failureReason" to "eraser-tool-not-ready")
            target == null -> mapOf("inputAccepted" to false, "failureReason" to "no-visible-erase-target")
            else -> dispatchStylusStroke(session, index, true, pointOverride = target.pointInWindow)
        }
        val removed = target != null && withContext(Dispatchers.Main) { !session.hasStroke(target.strokeId) }
        val afterRevision = withContext(Dispatchers.Main) { session.contentRevision() }
        withContext(Dispatchers.Main) { CanvasPerformanceMetrics.editFrames?.edit(
            com.lavacrafter.notes.performance.HistoryEditFrameRecorder.Edit(session.noteId, session.branchId(),
                beforeRevision, afterRevision, editStarted, System.nanoTime(), removed, target?.strokeId)) }
        withContext(Dispatchers.Main) { session.selectTool(ToolType.PEN) }
        val afterCount = session.strokeCountOnMain()
        return edit + mapOf("targetStrokeId" to target?.strokeId, "targetPageId" to target?.pageId,
            "targetRemoved" to removed, "beforeRevision" to beforeRevision, "afterRevision" to afterRevision,
            "erasedStrokeCount" to beforeCount - afterCount,
            "failureReason" to (edit["failureReason"] ?: if (removed) null else "erase-target-not-removed"))
    }

    private suspend fun runPhase1Navigation(noteId: Long, label: String, page: Int) {
        val opening = beginMeasurementWorkload(noteId, "first-open-v1", "first-open")
        val session = switchToSingleNote(noteId, requireLoadedStrokes = label == "long-document")
        awaitCondition(PDF_CONVERGENCE_TIMEOUT_MS) { CanvasPerformanceMetrics.measurement?.jointHighComplete() == true }
        finishMeasurementWorkload(opening, session)
        for (cold in listOf(true, false)) {
            val workload = beginMeasurementWorkload(noteId, "programmatic-evidence-v1:$label",
                if (cold) "cold-raster" else "warm-raster")
            val beforeStop = CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId
            withContext(Dispatchers.Main) {
                if (cold) workload["initialRasterCache"] = session.clearRasterCaches()
                else workload["initialRasterCache"] = mapOf("state" to "retained")
                session.beginViewportInteraction()
                session.jumpToPage(if (cold) page else page + 1)
                session.endViewportInteraction()
            }
            val id = CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId
            workload["observedStopId"] = id?.takeUnless { it == beforeStop }
            if (id == null || id == beforeStop) workload["failureReason"] = "no-production-stop-observed"
            awaitMeasuredStop(id)
            finishMeasurementWorkload(workload, session)
            writeMeasurementCheckpoint()
        }
    }

    private suspend fun runReadingIdleScenario(noteId: Long) {
        val session = switchToSingleNote(noteId)
        withContext(Dispatchers.Main) { session.setReadingMode(true) }
        delay(500L)
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        delay(IDLE_OBSERVATION_MS)
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        withContext(Dispatchers.Main) { session.setReadingMode(false) }
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-reading-idle",
                "idleDurationMs" to IDLE_OBSERVATION_MS,
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runHiddenIdleScenario(fixtures: Fixtures) {
        val noteId = fixtures.mixedNoteId
        val session = switchToSingleNote(noteId)
        val paneId = workspaceViewModel.state.value.focusedPaneId
        withContext(Dispatchers.Main) {
            workspaceViewModel.openMath(
                paneId,
                noteId,
                MathEmbedReturnTarget(
                    noteId = noteId,
                    workspaceId = fixtures.mathWorkspaceId,
                    workspacePageId = fixtures.mathWorkspacePageId,
                    viewportCenterDocumentX = 500f,
                    viewportCenterDocumentY = 700f,
                ),
            )
        }
        val suspended = awaitCondition(10_000L) {
            ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
                ?.let { !it.isRuntimeActiveOnMain() } == true
        }
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        delay(IDLE_OBSERVATION_MS)
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        withContext(Dispatchers.Main) { workspaceViewModel.showCanvas(paneId, noteId) }
        val resumed = awaitCondition(CANVAS_READY_TIMEOUT_MS) {
            ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
                ?.let { it.isReadyOnMain() && it.isRuntimeActiveOnMain() } == true
        }
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-hidden-idle",
                "idleDurationMs" to IDLE_OBSERVATION_MS,
                "suspended" to suspended,
                "resumed" to resumed,
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runBackgroundIdleScenario(noteId: Long) {
        val session = switchToSingleNote(noteId)
        backgroundStopped = CompletableDeferred()
        backgroundResumed = CompletableDeferred()
        backgroundExpected = true
        event("background-idle-ready", mapOf("scenario" to "canvas-background-idle"))
        val activityStopped = withTimeoutResult(BACKGROUND_TRANSITION_TIMEOUT_MS) { backgroundStopped.await() }
        val canvasRuntimeActiveWhileStopped = if (activityStopped) {
            ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
                ?.isRuntimeActiveOnMain()
        } else {
            null
        }
        val beforeMetrics = CanvasPerformanceMetrics.snapshot()
        val beforeRuntime = runtimeSample()
        delay(IDLE_OBSERVATION_MS)
        val afterRuntime = runtimeSample()
        val afterMetrics = CanvasPerformanceMetrics.snapshot()
        event("background-idle-observed", mapOf("scenario" to "canvas-background-idle"))
        val resumeRequested = withTimeoutResult(BACKGROUND_TRANSITION_TIMEOUT_MS) { backgroundResumed.await() }
        val activityResumed = resumeRequested && awaitCondition(BACKGROUND_TRANSITION_TIMEOUT_MS) {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        val canvasRuntimeResumed = activityResumed && awaitCondition(BACKGROUND_TRANSITION_TIMEOUT_MS) {
            val currentSession = ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .firstOrNull { it.sessionId == session.sessionId }
            currentSession != null && currentSession.isReadyOnMain() && currentSession.isRuntimeActiveOnMain()
        }
        backgroundExpected = false
        event(
            "scenario-result",
            mapOf(
                "scenario" to "canvas-background-idle",
                "idleDurationMs" to IDLE_OBSERVATION_MS,
                "suspended" to activityStopped,
                "resumed" to (activityResumed && canvasRuntimeResumed),
                "activityStopped" to activityStopped,
                "activityResumed" to activityResumed,
                "canvasRuntimeActiveWhileStopped" to canvasRuntimeActiveWhileStopped,
                "canvasRuntimeResumed" to canvasRuntimeResumed,
                "process" to processDelta(beforeRuntime, afterRuntime),
                "counters" to metricsDelta(beforeMetrics, afterMetrics),
            ),
        )
    }

    private suspend fun runPaneScenarios(noteId: Long, samples: Int = 8) {
        switchToSingleNote(noteId)
        for (paneCount in 1..3) {
            val workload = beginMeasurementWorkload(noteId, "multi-pane-v1:$paneCount", "warm-raster", paneCount = paneCount)
            if (paneCount > 1) {
                withContext(Dispatchers.Main) {
                    val state = workspaceViewModel.state.value
                    val target = state.focusedPaneId
                    val newPane = SplitDirection.entries.firstNotNullOfOrNull { direction ->
                        workspaceViewModel.splitPaneWithNote(target, direction, noteId)
                    }
                    check(newPane != null) { "Unable to create pane $paneCount" }
                }
            }
            val sessions = awaitReadySessions(noteId, paneCount)
            sessions.forEach { session -> withContext(Dispatchers.Main) { session.requestDraw() } }
            delay(SETTLE_MS)
            val state = workspaceViewModel.state.value
            val focusedPane = state.focusedPaneId
            val focusedSessionId = state.panes[focusedPane]?.activeTabId?.value
            for (sampleIndex in 0 until samples) {
                val selected = sessions[sampleIndex % sessions.size]
                val measured = beginMeasurementWorkload(noteId, "input-v1:multi-pane-pan", if (sampleIndex < samples / 2) "cold-raster" else "warm-raster", paneCount = paneCount)
                measured["ownerIds"] = sessions.map { it.sessionId }
                if (sampleIndex < samples / 2) withContext(Dispatchers.Main) { sessions.forEach { it.clearRasterCaches() } }
                val beforeStop = CanvasPerformanceMetrics.measurement?.latestStop(selected.sessionId)?.stopId
                measured["input"] = inputDriver.pan(selected, .25f, 240L)
                val id = CanvasPerformanceMetrics.measurement?.latestStop(selected.sessionId)?.stopId
                measured["observedStopId"] = id?.takeUnless { it == beforeStop }
                if (id == beforeStop || id == null) measured["failureReason"] = "no-production-stop-observed"
                if (sampleIndex == 0 || intent.getBooleanExtra("phase1Evidence", false)) awaitMeasuredStop(id) else delay(300L)
                finishMeasurementWorkload(measured, selected)
                if ((sampleIndex + 1) % 2 == 0) writeMeasurementCheckpoint()
            }
            finishMeasurementWorkload(workload, sessions.first())
            writeMeasurementCheckpoint()
            event(
                "scenario-result",
                mapOf(
                    "scenario" to "canvas-panes",
                    "paneCount" to paneCount,
                    "visibleFocusedCount" to 1,
                    "visibleUnfocusedCount" to (paneCount - 1),
                    "runtimeActiveSessionCount" to sessions.count { it.isRuntimeActiveOnMain() },
                    "focusedPaneId" to focusedPane.value,
                    "focusedTabId" to focusedSessionId,
                    "exactHighConverged" to (CanvasPerformanceMetrics.measurement?.jointHighComplete() == true),
                ),
            )
        }
    }

    private suspend fun switchToSingleNote(
        noteId: Long,
        requireLoadedStrokes: Boolean = false,
    ): ProfileCanvasAutomationSession {
        val previousSessionIds = ProfileCanvasAutomationBridge.sessionsForNote(noteId)
            .mapTo(hashSetOf(), ProfileCanvasAutomationSession::sessionId)
        withContext(Dispatchers.Main) {
            val state = workspaceViewModel.state.value
            val refs = state.tabs.values.mapNotNull { tab ->
                val pane = state.panes.values.firstOrNull { tab.tabId in it.tabIds } ?: return@mapNotNull null
                WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId)
            }
            refs.forEach(workspaceViewModel::close)
            check(workspaceViewModel.openStandaloneNote(noteId) != OpenNoteResult.MaxDocuments)
        }
        return awaitReadySessions(
            noteId = noteId,
            count = 1,
            excludedSessionIds = previousSessionIds,
            minimumStrokeCount = if (requireLoadedStrokes) 1 else null,
        ).first()
    }

    private suspend fun awaitReadySessions(
        noteId: Long,
        count: Int,
        excludedSessionIds: Set<String> = emptySet(),
        minimumStrokeCount: Int? = null,
    ): List<ProfileCanvasAutomationSession> {
        var result = emptyList<ProfileCanvasAutomationSession>()
        val ready = awaitCondition(CANVAS_READY_TIMEOUT_MS) {
            result = buildList {
                ProfileCanvasAutomationBridge.sessionsForNote(noteId).forEach { session ->
                    if (session.sessionId !in excludedSessionIds &&
                        session.isReadyOnMain() &&
                        (minimumStrokeCount == null || session.strokeCountOnMain() >= minimumStrokeCount)
                    ) {
                        add(session)
                    }
                }
            }
            result.size >= count
        }
        if (!ready) {
            val diagnostic = withContext(Dispatchers.Main) {
                val state = workspaceViewModel.state.value
                mapOf("noteId" to noteId, "expected" to count, "qualifiedCount" to result.size,
                    "workspaceId" to state.workspaceId.value, "focusedPaneId" to state.focusedPaneId.value,
                    "tabs" to state.tabs.values.map { mapOf("tabId" to it.tabId.value, "noteId" to it.noteId,
                        "branchInitialized" to it.persistedViewState.branchInitialized,
                        "activeBranchId" to it.persistedViewState.activeBranchId,
                        "destination" to it.persistedViewState.destination.toString(),
                        "availability" to it.availability.name) },
                    "panes" to state.panes.values.map { mapOf("paneId" to it.paneId.value,
                        "activeTabId" to it.activeTabId?.value, "tabIds" to it.tabIds.map { id -> id.value }) },
                    "branchLoads" to ProfileCanvasAutomationBridge.branchLoadSnapshot(noteId),
                    "registeredSessions" to ProfileCanvasAutomationBridge.sessionsForNote(noteId).map { session ->
                        session.readinessSnapshot() + mapOf("ownerId" to session.sessionId,
                            "excluded" to (session.sessionId in excludedSessionIds), "ready" to session.isReady(),
                            "strokeCount" to session.strokeCount(), "minimumStrokeCount" to minimumStrokeCount)
                    })
            }
            event("canvas-readiness-timeout", diagnostic)
            error("Canvas sessions not ready: ${JSONObject(diagnostic)}")
        }
        return result.take(count)
    }

    private suspend fun awaitStrokeCount(
        session: ProfileCanvasAutomationSession,
        expected: Int,
        timeoutMs: Long,
    ): Boolean = awaitCondition(timeoutMs) { session.strokeCountOnMain() >= expected }

    /**
     * Phase 8 record section 6.2: closes a note while its stale preview regenerates and reads the closed gate.
     * Close timing: as generation starts, 20 ms later, or as soon as a session registers (usually while the note
     * is still loading), the last also without a stale marker as a control. Then the reopen checks. Evidence only.
     */
    private suspend fun runPreviewRegenClose(fixture: JointFixture) {
        val noteId = fixture.noteId
        val marker = NoteContentFileStore(applicationContext).previewStaleMarkerFile(noteId)
        val previewFile = NoteContentFileStore(applicationContext).previewFile(noteId)
        val lock = Any()
        var started: CompletableDeferred<Long> = CompletableDeferred()
        var ended: CompletableDeferred<Pair<Long, String>> = CompletableDeferred()
        var generationsStarted = 0
        val pageStarts = ArrayList<Long>()
        val pageStartedAt = HashMap<Long, Pair<Long, Long>>()
        val pageBuilds = ArrayList<Map<String, Long?>>()
        var lastPageFinished = 0L
        val activePages = HashSet<Long>()
        val activeRenderers = HashSet<Long>()
        var nextTicket = 1L
        com.lavacrafter.notes.performance.PreviewGenerationDiagnostics.observer = { id, stage ->
            if (id == noteId) synchronized(lock) {
                val now = SystemClock.elapsedRealtimeNanos()
                if (stage == "started") { generationsStarted++; started.complete(now) } else ended.complete(now to stage)
            }
        }
        com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer =
            object : com.lavacrafter.notes.performance.NativeConstructionDiagnosticSink {
                override fun pageStarted(noteId: Long, branchId: String, pageId: Long): Long = synchronized(lock) {
                    pageStarts += SystemClock.elapsedRealtimeNanos()
                    nextTicket++.also { ticket ->
                        activePages += ticket
                        pageStartedAt[ticket] = pageId to SystemClock.elapsedRealtimeNanos()
                    }
                }
                override fun pageFinished(ticket: Long, rebuiltStrokes: Int, failed: Boolean, cancelled: Boolean) {
                    synchronized(lock) {
                        activePages -= ticket
                        lastPageFinished = SystemClock.elapsedRealtimeNanos()
                        val (pageId, startedAt) = pageStartedAt.remove(ticket) ?: (null to null)
                        pageBuilds += mapOf("pageId" to pageId, "startedAt" to startedAt, "finishedAt" to lastPageFinished,
                            "strokes" to rebuiltStrokes.toLong(), "failed" to (if (failed) 1L else 0L),
                            "cancelled" to (if (cancelled) 1L else 0L))
                    }
                }
                override fun rendererCreated(kind: String): Long = synchronized(lock) { nextTicket++.also { activeRenderers += it } }
                override fun rendererClosed(ticket: Long) { synchronized(lock) { activeRenderers -= ticket } }
            }
        fun armGeneration() = synchronized(lock) {
            started = CompletableDeferred()
            ended = CompletableDeferred()
            generationsStarted = 0
        }
        var inFlightAtClose = false
        /** Returns when the close actually ran on the main thread, which may be long after it was asked for. */
        suspend fun close(): Long {
            val invokedAt = withContext(Dispatchers.Main) {
                val at = SystemClock.elapsedRealtimeNanos()
                inFlightAtClose = synchronized(lock) { started.isCompleted && !ended.isCompleted }
                val state = workspaceViewModel.state.value
                state.tabs.values.mapNotNull { tab ->
                    state.panes.values.firstOrNull { tab.tabId in it.tabIds }?.let { pane ->
                        WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId)
                    }
                }.forEach(workspaceViewModel::close)
                at
            }
            check(awaitCondition(15_000) {
                ProfileCanvasAutomationBridge.sessionsForNote(noteId).isEmpty() &&
                    RenderMemoryCoordinator.allocatorSnapshot(this).grantedBytes == 0L &&
                    ProfileCanvasAutomationBridge.pendingPersistenceJobs() == 0 &&
                    RenderAllocationProbe.snapshot()["actualAllocatedBytes"] == 0L
            }) { "close did not physically release controlled resources" }
            check(ProfileCanvasAutomationBridge.persistenceOutcomeSnapshot().values.all { it == 0L }) {
                "observed production persistence failure/cancellation"
            }
            return invokedAt
        }
        suspend fun open(panes: Int) {
            withContext(Dispatchers.Main) {
                check(workspaceViewModel.openStandaloneNote(noteId) != OpenNoteResult.MaxDocuments)
                for (pane in 2..panes) {
                    val target = workspaceViewModel.state.value.focusedPaneId
                    check(SplitDirection.entries.firstNotNullOfOrNull { direction ->
                        workspaceViewModel.splitPaneWithNote(target, direction, noteId)
                    } != null) { "could not create pane $pane" }
                }
            }
        }
        suspend fun previewState() = withContext(Dispatchers.IO) {
            val note = requireNotNull(AppDatabase.getDatabase(applicationContext).noteDao().getNoteById(noteId))
            mapOf("previewPath" to note.previewPath, "previewRevision" to note.previewRevision,
                "markerExists" to marker.exists(), "previewBytes" to previewFile.length(),
                "previewModifiedMs" to previewFile.lastModified())
        }
        suspend fun awaitPublished(afterRevision: Long): Boolean = awaitCondition(10_000) {
            (previewState()["previewRevision"] as Long) > afterRevision
        }
        suspend fun awaitLoadedStrokes(): Int {
            val sessions = awaitReadySessions(noteId, 1, minimumStrokeCount = 1)
            return sessions.first().strokeCountOnMain()
        }
        val evidence = linkedMapOf<String, Any?>("contract" to "preview-regen-close-v2", "noteId" to noteId,
            "fixture" to fixtureCatalog[noteId])
        try {
            withContext(Dispatchers.Main) {
                val state = workspaceViewModel.state.value
                state.tabs.values.mapNotNull { tab ->
                    state.panes.values.firstOrNull { tab.tabId in it.tabIds }?.let { pane ->
                        WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId)
                    }
                }.forEach(workspaceViewModel::close)
            }
            check(awaitCondition(30_000) { RenderMemoryCoordinator.allocatorSnapshot(this).grantedBytes == 0L }) {
                "initial note did not close"
            }

            // A missing preview goes through the same backfill path.
            armGeneration()
            val beforeMissing = previewState()
            open(1)
            val missingStarted = withTimeoutOrNull(60_000L) { started.await() } != null
            val missingEnded = withTimeoutOrNull(60_000L) { ended.await() }
            val missingDurationNanos = if (missingStarted && missingEnded != null) missingEnded.first - started.await() else null
            val missingPublished = awaitPublished(beforeMissing["previewRevision"] as Long)
            close()
            evidence["missingPreview"] = mapOf("before" to beforeMissing, "started" to missingStarted,
                "outcome" to missingEnded?.second, "durationNanos" to missingDurationNanos,
                "published" to missingPublished, "after" to previewState())

            val plan = if (intent.getBooleanExtra("previewRegenDiagnostic", false)) buildList {
                repeat(60) { add("at-start" to 3) }
                listOf(500, 1000, 1500, 2000).forEach { delayMs -> repeat(10) { add("timed-no-marker-$delayMs" to 3) } }
            }.shuffled(java.util.Random(9)) else buildList {
                repeat(70) { add("at-start" to 1) }
                repeat(20) { add("at-start" to 3) }
                repeat(10) { add("start-plus-20ms" to 1) }
                repeat(10) { add("at-session" to 1) }
                repeat(10) { add("at-session" to 3) }
                repeat(5) { add("at-session-no-marker" to 1) }
                repeat(5) { add("at-session-no-marker" to 3) }
            }.shuffled(java.util.Random(8))
            val cycles = ArrayList<Map<String, Any?>>()
            for ((cycle, step) in plan.withIndex()) {
                val (mode, panes) = step
                armGeneration()
                val pagesBefore = synchronized(lock) { pageBuilds.clear(); pageStarts.size }
                val stale = !mode.contains("no-marker")
                withContext(Dispatchers.IO) { if (stale) { marker.parentFile?.mkdirs(); marker.createNewFile() } else marker.delete() }
                open(panes)
                when (mode) {
                    "at-start", "start-plus-20ms" -> {
                        check(withTimeoutOrNull(60_000L) { started.await() } != null) { "generation did not start, cycle $cycle" }
                        if (mode == "start-plus-20ms") delay(20L)
                    }
                    else -> {
                        check(awaitCondition(30_000) {
                            ProfileCanvasAutomationBridge.sessionsForNote(noteId).isNotEmpty()
                        }) { "no session registered" }
                        if (mode.startsWith("timed-")) delay(mode.substringAfterLast('-').toLong())
                    }
                }
                val invokedAt = close()
                val closedAt = SystemClock.elapsedRealtimeNanos()
                val resourcesReleased = awaitCondition(5_000) {
                    synchronized(lock) { activePages.isEmpty() && activeRenderers.isEmpty() }
                }
                val generationEnd = if (synchronized(lock) { started.isCompleted }) withTimeoutOrNull(15_000L) { ended.await() } else null
                delay(300L)
                val snapshot = synchronized(lock) {
                    mapOf("pageBuildsStartedAfterClose" to pageStarts.drop(pagesBefore).count { it > invokedAt },
                        "activePages" to activePages.size, "activeRenderers" to activeRenderers.size,
                        "generationsStarted" to generationsStarted,
                        "lastPageFinishedAfterCloseNanos" to (lastPageFinished - invokedAt).coerceAtLeast(0L),
                        "pageBuildsAfterClose" to pageBuilds.filter { (it["startedAt"] ?: 0L) > invokedAt }.map { build ->
                            build + mapOf("startedAfterCloseNanos" to (build["startedAt"] ?: 0L) - invokedAt)
                        })
                }
                cycles += snapshot + mapOf("cycle" to cycle, "panes" to panes, "mode" to mode,
                    "inFlightAtClose" to inFlightAtClose, "outcome" to generationEnd?.second,
                    "closeWaitNanos" to closedAt - invokedAt,
                    "generationEndAfterCloseNanos" to generationEnd?.let { it.first - invokedAt },
                    "resourcesReleased" to resourcesReleased,
                    "markerAfter" to withContext(Dispatchers.IO) { marker.exists() })
            }
            evidence["cycles"] = cycles

            // Reopen and let it finish: the marker clears, the preview is republished, the content is whole.
            withContext(Dispatchers.IO) { marker.parentFile?.mkdirs(); marker.createNewFile() }
            armGeneration()
            val beforeRepair = previewState()
            open(1)
            val repairEnded = withTimeoutOrNull(60_000L) { started.await(); ended.await() }
            val repairPublished = awaitPublished(beforeRepair["previewRevision"] as Long)
            val strokes = awaitLoadedStrokes()
            close()
            evidence["repair"] = mapOf("before" to beforeRepair, "outcome" to repairEnded?.second,
                "published" to repairPublished, "loadedStrokes" to strokes, "after" to previewState())

            // A current preview: nothing more to generate.
            armGeneration()
            open(1)
            awaitLoadedStrokes()
            delay(3_000L)
            val extra = synchronized(lock) { generationsStarted }
            close()
            evidence["currentPreview"] = mapOf("generationsStarted" to extra, "after" to previewState())
            evidence["persistenceOutcomes"] = ProfileCanvasAutomationBridge.persistenceOutcomeSnapshot()
        } finally {
            com.lavacrafter.notes.performance.PreviewGenerationDiagnostics.observer = null
            com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer = null
        }
        val file = File(requireNotNull(getExternalFilesDir(null)), "preview-regen-close-$runId.json")
        withContext(Dispatchers.IO) {
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeText(JSONObject(evidence.toMap()).toString())
            check(temporary.renameTo(file)) { "Cannot publish preview regeneration evidence" }
        }
        event("measurement-focused-complete", mapOf("measurementPath" to file.absolutePath, "kind" to "preview-regen-close"))
    }

    private suspend fun awaitCondition(timeoutMs: Long, condition: suspend () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            delay(25L)
        }
        return condition()
    }

    private suspend fun ProfileCanvasAutomationSession.isReadyOnMain(): Boolean =
        withContext(Dispatchers.Main) { isReady() }

    private suspend fun ProfileCanvasAutomationSession.isRuntimeActiveOnMain(): Boolean =
        withContext(Dispatchers.Main) { isRuntimeActive() }

    private suspend fun ProfileCanvasAutomationSession.strokeCountOnMain(): Int =
        withContext(Dispatchers.Main) { strokeCount() }

    private suspend fun dispatchStylusStroke(
        session: ProfileCanvasAutomationSession,
        index: Int,
        erase: Boolean,
        boundsOverride: RectF? = null,
        pointOverride: Offset? = null,
    ): Map<String, Any?> {
        val bounds = boundsOverride ?: withContext(Dispatchers.Main) { session.writablePageBoundsInWindow() }
            ?: error("Canvas surface bounds unavailable")
        val (start, end) = pointOverride?.let {
            val sweepEnd = profileEraseSweepEnd(it, bounds.left, bounds.right)
            (it.x to it.y) to (sweepEnd.x to sweepEnd.y)
        }
            ?: strokeEndpoints(bounds, index, erase)
        val (startX, startY) = start
        val (endX, endY) = end
        val started = SystemClock.elapsedRealtimeNanos()
        var accepted = true
        var inkOwned = false
        var admissionObserved = false
        val observations = arrayListOf<Map<String, Any?>>()
        withContext(Dispatchers.Main) {
            val downTime = SystemClock.uptimeMillis()
            for (step in 0..5) {
                if (step > 0) delay(8L)
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    5 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val fraction = step / 5f
                val event = stylusEvent(
                    downTime = downTime,
                    eventTime = SystemClock.uptimeMillis(),
                    action = action,
                    x = startX + (endX - startX) * fraction,
                    y = startY + (endY - startY) * fraction,
                    eraser = erase,
                )
                try {
                    // Phase 8B first-edit response starts at the dispatch of the event that removed ink
                    // (recorder clock, like first input's deliveredAtElapsedNanos).
                    val dispatchedAt = SystemClock.elapsedRealtimeNanos()
                    val handled = dispatchHarnessTouchEvent(event)
                    val revisionAfter = if (erase) session.contentRevision() else null
                    accepted = handled && accepted
                    val state = session.inputStateSnapshot()
                    inkOwned = inkOwned || state["inputOwner"] == "Ink"
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                        admissionObserved = admissionObserved || profileStylusAdmissionObserved(erase, event.getPointerId(0), state)
                    }
                    observations += mapOf("action" to action, "eventTimeUptimeMs" to event.eventTime,
                        "dispatchedAtElapsedNanos" to dispatchedAt, "contentRevisionAfter" to revisionAfter,
                        "observedAtNanos" to SystemClock.elapsedRealtimeNanos(), "handled" to handled,
                        "inputOwner" to state["inputOwner"], "selectedToolType" to state["selectedToolType"],
                        "eraserActive" to state["eraserActive"], "activeInputPointerId" to state["activeInputPointerId"],
                        "activeInputPageIndex" to state["activeInputPageIndex"], "routeObservation" to state["lastInputObservation"])
                } finally {
                    event.recycle()
                }
            }
        }
        delay(18L)
        return mapOf("inputAccepted" to (accepted && admissionObserved), "inkOwnerObserved" to inkOwned,
            "admissionObserved" to admissionObserved, "admissionSource" to if (erase) "production-eraser-state" else "production-ink-owner",
            "eventObservations" to observations,
            "inputDispatchCount" to 6, "startedAtNanos" to started, "finishedAtNanos" to SystemClock.elapsedRealtimeNanos(),
            "coordinateSpace" to "window", "start" to listOf(startX, startY), "end" to listOf(endX, endY),
            "failureReason" to when {
                !accepted -> "stylus-event-not-handled"
                !admissionObserved -> if (erase) "eraser-admission-not-observed" else "stylus-input-not-owned-by-ink"
                else -> null
            })
    }

    private fun strokeEndpoints(bounds: RectF, index: Int, erase: Boolean): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        val startX = if (erase) bounds.left + bounds.width() * 0.25f else bounds.left + bounds.width() * (0.30f + (index % 5) * 0.06f)
        val startY = bounds.top + bounds.height() * (0.36f + (index % 7) * 0.035f)
        val endX = if (erase) bounds.right - bounds.width() * 0.25f else startX + bounds.width() * 0.12f
        val endY = if (erase) startY else startY + bounds.height() * 0.025f
        return (startX to startY) to (endX to endY)
    }

    /** Harness input; anything else reaching [dispatchTouchEvent] is foreign (real touch or system CANCEL). */
    private fun dispatchHarnessTouchEvent(event: MotionEvent): Boolean {
        harnessDispatchDepth++
        try {
            return dispatchTouchEvent(event)
        } finally {
            harnessDispatchDepth--
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (harnessDispatchDepth == 0) foreignInput?.record(SystemClock.elapsedRealtimeNanos(), ev.eventTime,
            ev.actionMasked, ev.getToolType(0), ev.source, ev.deviceId, ev.pointerCount, ev.x, ev.y)
        return super.dispatchTouchEvent(ev)
    }

    private fun stylusEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        eraser: Boolean,
    ): MotionEvent {
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = if (eraser) MotionEvent.TOOL_TYPE_ERASER else MotionEvent.TOOL_TYPE_STYLUS
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 0.72f
            size = 0.02f
        }
        return MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            if (eraser) MotionEvent.BUTTON_STYLUS_PRIMARY else 0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_STYLUS,
            0,
        )
    }

    private suspend fun captureDarkPixels(source: Rect): Int? {
        if (source.width() <= 0 || source.height() <= 0) return null
        val bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
        val result = suspendCancellableCoroutine<Int> { continuation ->
            PixelCopy.request(window, source, bitmap, { copyResult ->
                if (continuation.isActive) continuation.resume(copyResult)
            }, Handler(Looper.getMainLooper()))
        }
        if (result != PixelCopy.SUCCESS) {
            bitmap.recycle()
            return null
        }
        var dark = 0
        val step = 4
        for (y in 0 until bitmap.height step step) {
            for (x in 0 until bitmap.width step step) {
                val color = bitmap.getPixel(x, y)
                val luminance = (Color.red(color) * 3 + Color.green(color) * 6 + Color.blue(color)) / 10
                if (luminance < 96) dark += 1
            }
        }
        bitmap.recycle()
        return dark
    }

    private fun RectF.centerCrop(edge: Int): Rect {
        val resolvedEdge = minOf(edge.toFloat(), width(), height()).roundToInt().coerceAtLeast(1)
        val left = (centerX() - resolvedEdge / 2f).roundToInt().coerceAtLeast(0)
        val top = (centerY() - resolvedEdge / 2f).roundToInt().coerceAtLeast(0)
        return Rect(left, top, left + resolvedEdge, top + resolvedEdge)
    }

    private data class Fixtures(
        val strokeNotes: Map<Int, Long>,
        val pdfNotes: Map<Int, Long>,
        val mixedNoteId: Long,
        val mathWorkspaceId: Long,
        val mathWorkspacePageId: Long,
        val jointNotes: List<JointFixture>,
        val densePagesNote: JointFixture? = null,
    )

    private data class JointFixture(val noteId: Long, val pdfKind: String, val inkKind: String)

    /** PDF authoring is a different workload from opening a note; never run it in a measured batch. */
    private fun prepareMemoryPdfFixture(): Map<String, Any> {
        val source = File(cacheDir, "phase41c-memory-v2.pdf")
        val metadataFile = File(cacheDir, "phase41c-memory-v2-metadata.json")
        val identity = ProfileMemoryAcceptanceProbe.processIdentity()
        val metadata = ProfileJointFixtureContent.createPdf(source, 100, "mixed", tileFactor = 2)
            .filterKeys { it != "file" } + mapOf(
                "preparedByPid" to identity.getValue("processId"),
                "preparedProcessStartTicks" to identity.getValue("processStartTicks"))
        val temporary = File(cacheDir, metadataFile.name + ".tmp")
        temporary.writeText(JSONObject(metadata).toString())
        check(temporary.renameTo(metadataFile)) { "Cannot publish prepared memory fixture identity" }
        return metadata
    }

    /** Verify existing frozen bytes in a separate process, without authoring a replacement PDF. */
    private fun prepareFrozenMemoryPdfFixture(): Map<String, Any> {
        check(BuildConfig.APPLICATION_ID.endsWith(".profile"))
        return ProfileFrozenMemoryFixture.prepare(cacheDir, ProfileMemoryAcceptanceProbe.processIdentity())
    }

    private suspend fun prepareMemoryFixtures(pdfVerifiedBySetupProcess: Boolean = false): Fixtures {
        require(!pdfVerifiedBySetupProcess || (nativeModelPreparationRequested &&
            nativeModelIsolationSpec?.preparedInputId != null &&
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)) {
            "Same-process PDF verification is restricted to the independent v2 setup process"
        }
        check(applicationContext.packageName == "${BuildConfig.APPLICATION_ID}" &&
            applicationContext.packageName.endsWith(".profile")) { "Memory fixtures require isolated profile storage" }
        val density = intent.getIntExtra("memoryDensity", 1_000)
        require(density == 1_000 || density == 5_000)
        val database = AppDatabase.getDatabase(applicationContext)
        val fileStore = NoteContentFileStore(applicationContext)
        database.noteDao().getAllNotesSnapshot().forEach { fileStore.deleteNoteFiles(it.id) }
        database.clearAllTables()
        val repository = appContainer.noteContentRepository
        val noteId = database.noteDao().insertNote(NoteEntity(title = "4.1C memory v1 / $density", folderId = null))
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val source = File(cacheDir, "phase41c-memory-v2.pdf")
        val metadataFile = File(cacheDir, "phase41c-memory-v2-metadata.json")
        check(source.isFile && metadataFile.isFile) { "Memory PDF must be prepared in an independent process" }
        val saved = JSONObject(metadataFile.readText())
        val metadata = saved.keys().asSequence().associateWith { saved.get(it) }
        val preparedByPid = (metadata["preparedByPid"] as? Number)?.toInt()
        val preparedStart = metadata["preparedProcessStartTicks"] as? String
        check(preparedByPid != null && preparedByPid > 0 &&
            (preparedByPid != android.os.Process.myPid() || pdfVerifiedBySetupProcess) &&
            !preparedStart.isNullOrBlank()) { "PDF creator cannot be the measured process" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == metadata["sha256"]) {
            "Cached memory fixture does not match its frozen PDF identity"
        }
        // Reuse identical PDF bytes across the three independent process batches. PdfDocument
        // metadata can include a creation timestamp; re-generating would change fixture identity.
        check(repository.importPdf(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), 0) != null)
        val pages = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
            .filter { it.pageKind == NotePageKind.PDF }.mapIndexed { i, p -> p.copy(pageIndex = i) }
        check(pages.size == 100)
        repository.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, pages)
        // Keep the dense near-origin cluster visible even at 10x in a narrow pane; the other
        // strokes are on distant pages. No content is removed to make a high-scale group pass.
        val dense = ProfileJointFixtureContent.strokes(density, listOf(pages.first()), "dense").mapIndexed { i, s ->
            s.copy(points = listOf(PointData(40f + (i % 20) * .25f, 64f + (i / 20 % 20) * .25f, .65f, 0),
                PointData(42f + (i % 20) * .25f, 65f + (i / 20 % 20) * .25f, .65f, 8)),
                color = if (i % 4 == 0) Color.argb(128, 20, 60, 170) else Color.BLACK, width = .6f)
        }
        val rest = ProfileJointFixtureContent.strokes(10_000 - density, pages.drop(10), "distributed")
            .mapIndexed { i, s -> s.copy(id = density + i + 1) }
        val strokes = dense + rest
        registerFixtureBounds(noteId, strokes)
        StrokeBranchStore(fileStore, appContainer.strokeManager, ProtoBuf).writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
        BranchPageStore(fileStore, appContainer.strokeManager, ProtoBuf).replaceFromLegacy(
            noteId, DEFAULT_NOTE_BRANCH_ID, pages, strokes, emptyList(), emptyList(), 0)
        fixtureCatalog[noteId] = metadata.filterKeys { it != "file" } + mapOf(
            "version" to "phase41c-memory-v2", "fixtureId" to "phase41c-memory-v2:$density",
            "pdfKind" to "mixed", "pdfPageCount" to 100, "strokeCount" to 10_000, "visiblePageStrokeCount" to density)
        val math = repository.ensureDefaultMathWorkspacePage(noteId)
        return Fixtures(mapOf(1_000 to noteId), emptyMap(), noteId, math.workspaceId, math.workspacePageId,
            listOf(JointFixture(noteId, "mixed", "dense")))
    }

    /** Standalone preparation process. Its native/Java lifetimes never enter a v2 measurement PID. */
    private suspend fun prepareNativeModelInput(spec: ProfileNativeModelIsolationSpec) = withContext(Dispatchers.IO) {
        val id = requireNotNull(spec.preparedInputId)
        ProfilePreparedNativeModelInput.requireNewArtifact(cacheDir, id)
        appContainer = AppContainer(applicationContext)
        // This process does ONLY setup, so its PDF verification and note authoring share one
        // truthful PID. It must terminate before measurement; no extra "free" setup epoch.
        prepareFrozenMemoryPdfFixture()
        val fixtures = prepareMemoryFixtures(pdfVerifiedBySetupProcess = true)
        val store = BranchPageStore(NoteContentFileStore(applicationContext), appContainer.strokeManager, ProtoBuf)
        // Exercise only L0 in preparation, settling branch registry/readiness before freezing.
        val session = appContainer.noteContentRepository.openDocumentSession(fixtures.mixedNoteId, DEFAULT_NOTE_BRANCH_ID)
        try { session.manifest() } finally { session.close() }
        val manifest = store.readManifest(fixtures.mixedNoteId, DEFAULT_NOTE_BRANCH_ID)
        val page = manifest.pages.minBy { it.pageIndex }
        check(manifest.pages.size == 100 && page.pageKind == NotePageKind.PDF && page.pageIndex == 0)
        val data = store.readPageStrokeData(fixtures.mixedNoteId, DEFAULT_NOTE_BRANCH_ID, page.pageId)
        check(data.size == 5000 && data.all { it.pageId == page.pageId && it.points.size == 2 })
        check(data.map { it.id }.sorted() == (1..5000).toList())
        val encoded = ProtoBuf.encodeToByteArray(
            kotlinx.serialization.builtins.ListSerializer(StrokeData.serializer()), data.sortedBy { it.id })
        val dataSha = java.security.MessageDigest.getInstance("SHA-256").digest(encoded)
            .joinToString("") { "%02x".format(it) }
        val pdf = fixtureCatalog.getValue(fixtures.mixedNoteId)
        check(pdf["sha256"] == ProfilePreparedNativeModelInput.FIXTURE_SHA)
        val identity = ProfileMemoryAcceptanceProbe.processIdentity()
        val frozen = ProfilePreparedNativeModelInput(
            id, fixtures.mixedNoteId, page.pageId, manifest.revision, manifest.storageGeneration,
            ProfileNativeModelIsolationOwner.idsSha256(data.map { it.id }), dataSha,
            identity.getValue("processId") as Int, identity.getValue("processStartTicks") as String,
            (pdf.getValue("preparedByPid") as Number).toInt(), pdf.getValue("preparedProcessStartTicks") as String,
            File("/proc/sys/kernel/random/boot_id").readText().trim(), android.os.Build.FINGERPRINT,
            ProfileNativeModelFileSnapshot.capture(NoteContentFileStore(applicationContext).noteDir(fixtures.mixedNoteId)))
        frozen.publish(cacheDir)
        event("native-model-input-prepared", mapOf("preparedInputId" to id,
            "inputArtifactSha256" to ProfilePreparedNativeModelInput.artifactSha256(cacheDir, id),
            "noteFilesSha256" to frozen.filesSha256, "measurementProcess" to false,
            "acceptanceEligible" to false) + identity)
    }

    @OptIn(androidx.ink.nativeloader.InkInternalOnlyApi::class)
    private fun captureMeshFormatCopies(owner: ProfileNativeModelIsolationOwner): Map<String, Any?> {
        val strokes = owner.modelStrokesForDiagnostic()
        check(strokes.size == 5000 && strokes.all { it.inkStroke.shape.getRenderGroupCount() == 1 })
        // Mesh.format is constructed once with the immutable mesh; unlike renderGroupFormat(),
        // this read does not allocate a new native format. Do not cache/fork production SDK code.
        val existing = strokes.map { stroke -> stroke.inkStroke.shape.renderGroupMeshes(0).first().format }
        val probe = ProfileMeshFormatCopyProbe.capture(existingFormats = existing,
            freshCopy = { index -> strokes[index % strokes.size].inkStroke.shape.renderGroupFormat(0) },
            equivalent = { cached, copied -> cached.isPackedEquivalent(copied) && cached.isUnpackedEquivalent(copied) },
            read = {
                val allocated = android.os.Debug.getNativeHeapAllocatedSize()
                val gc = runCatching { android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() }.getOrNull()
                ProfileMeshFormatCopyProbe.Point(SystemClock.elapsedRealtimeNanos(), allocated, gc)
            })
        try { return probe.describe() } finally { probe.close(); check(!probe.retainsPayload()) }
    }

    /** No Workspace, Canvas host, renderer, periodic sampler, or allocation profiler is started. */
    private suspend fun runNativeModelIsolation(spec: ProfileNativeModelIsolationSpec) {
        check(BuildConfig.ENABLE_CANVAS_PERFORMANCE_METRICS)
        // The output lifetime probe is recorder-gated: keep its real observer enabled rather
        // than treating a disabled observer's zero counters as evidence of no raster output.
        CanvasPerformanceMetrics.reset(measurementDetails = true)
        check(CanvasPerformanceMetrics.measurement != null)
        ProfileCanvasAutomationBridge.clear()
        withContext(Dispatchers.IO) {
            val evidenceName = if (meshFormatCopyProbeRequested) "phase6-mesh-format-copy-${spec.runId}.json" else spec.fileName
            val file = File(requireNotNull(getExternalFilesDir(null)), evidenceName)
            check(!file.exists()) { "Refusing to overwrite model isolation evidence" }
            val records = mutableListOf<Map<String, Any?>>()
            var input: Map<String, Any?>? = null
            var failure: String? = null
            var completed = false
            var owner: ProfileNativeModelIsolationOwner? = null
            var preparedInput: ProfilePreparedNativeModelInput? = null
            var inputArtifactSha256: String? = null
            var noteFilesUnchanged = false
            var meshFormatCopyEvidence: Map<String, Any?>? = null
            val process = ProfileMemoryAcceptanceProbe.processIdentity()

            fun publish() {
                val value = mapOf(
                    "schemaVersion" to 1, "contract" to if (meshFormatCopyProbeRequested) "phase6-mesh-format-copy-v1" else spec.contract,
                    "diagnosticOnly" to true, "nativeModelIsolationDiagnostics" to true,
                    "acceptanceEligible" to false, "passed" to false,
                    "meshFormatCopyDiagnostics" to meshFormatCopyProbeRequested,
                    "meshFormatCopyEvidence" to meshFormatCopyEvidence,
                    "meshFormatProbeReferencesCleared" to (meshFormatCopyEvidence != null),
                    "sdkVersion" to "1.1.0-alpha10",
                    "meshFormatProbeFactory" to "PartitionedMesh.renderGroupFormat(0);reuse=Mesh.format",
                    "runId" to spec.runId, "arm" to spec.arm.wireName, "density" to spec.density,
                    "clockScope" to "android-elapsed-realtime-nanos",
                    "profileAppDebuggable" to ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0),
                    "canvasCountersEnabled" to BuildConfig.ENABLE_CANVAS_PERFORMANCE_METRICS,
                    "outputObserverEnabled" to (CanvasPerformanceMetrics.measurement != null),
                    "packageName" to packageName, "fingerprint" to android.os.Build.FINGERPRINT,
                    "bootId" to File("/proc/sys/kernel/random/boot_id").readText().trim(),
                    "preparationScope" to if (spec.preparedInputId == null)
                        "same-process-raw-fixture-plus-Pdfium-metadata;not-cold;no-raster" else
                        "independent-process-frozen-note;no-import-no-data-prime;no-raster",
                    "inputArtifactSha256" to inputArtifactSha256,
                    "noteFilesUnchanged" to noteFilesUnchanged,
                    "measurementPreparedNote" to (spec.preparedInputId == null),
                    "input" to input, "records" to records, "completed" to completed, "failure" to failure,
                    "scope" to if (meshFormatCopyProbeRequested)
                        "retained-format-copy-cohort;no-render;not-exact-owner-or-acceptance" else
                        "one-page decode-vs-production-model;no-canvas;not-native-byte-owner-or-acceptance",
                ) + process
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(JSONObject(value).toString())
                check(temporary.renameTo(file)) { "Cannot publish model isolation evidence" }
            }
            fun gcCount(): Long? = runCatching {
                android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()
            }.getOrNull()
            fun nativePoint(): Map<String, Any> {
                val started = SystemClock.elapsedRealtimeNanos()
                val bytes = android.os.Debug.getNativeHeapAllocatedSize()
                return mapOf("startedAtNanos" to started, "endedAtNanos" to SystemClock.elapsedRealtimeNanos(),
                    "nativeAllocatedBytes" to bytes)
            }
            fun snapshot(stage: String): Map<String, Any?> {
                val started = SystemClock.elapsedRealtimeNanos()
                val gcBefore = gcCount()
                val allocated = android.os.Debug.getNativeHeapAllocatedSize()
                val free = android.os.Debug.getNativeHeapFreeSize()
                val size = android.os.Debug.getNativeHeapSize()
                val nativeEnded = SystemClock.elapsedRealtimeNanos()
                val info = android.os.Debug.MemoryInfo()
                android.os.Debug.getMemoryInfo(info)
                val counters = CanvasPerformanceMetrics.snapshot()
                val allocator = RenderMemoryCoordinator.allocatorSnapshot(this@ProfileCanvasPerformanceActivity)
                val lifetime = RenderAllocationProbe.snapshot()
                return mapOf(
                    "stage" to stage, "startedAtNanos" to started, "nativeReadEndedAtNanos" to nativeEnded,
                    "nativeAllocatedBytes" to allocated, "nativeFreeBytes" to free, "nativeSizeBytes" to size,
                    "pssKiB" to info.totalPss, "memoryCategories" to info.memoryStats.toMap(),
                    "javaUsedBytes" to (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()),
                    "gcBefore" to gcBefore, "gcAfter" to gcCount(),
                    "canvasCounters" to mapOf("workspaceRouteEntries" to counters.workspaceRouteEntries,
                        "canvasScreenEntries" to counters.canvasScreenEntries,
                        "persistentLayerHostCreations" to counters.persistentLayerHostCreations,
                        "pdfDraws" to counters.pdfDraws, "pdfRasterCompletions" to counters.pdfRasterCompletions,
                        "historyHighRasterStarts" to counters.historyHighRasterStarts),
                    "controlledGrantedBytes" to allocator.grantedBytes,
                    "controlledLeaseCount" to allocator.leaseCount,
                    "observedOutputAllocationCount" to lifetime["allocationCount"],
                    "observedOutputBytes" to lifetime["actualAllocatedBytes"],
                    "observedPendingPersistenceJobs" to ProfileCanvasAutomationBridge.pendingPersistenceJobs(),
                    "endedAtNanos" to SystemClock.elapsedRealtimeNanos(),
                )
            }
            try {
                appContainer = AppContainer(applicationContext)
                records += snapshot("bootstrap")
                publish()
                val store = BranchPageStore(NoteContentFileStore(applicationContext), appContainer.strokeManager, ProtoBuf)
                val noteId = if (spec.preparedInputId == null) prepareMemoryFixtures().mixedNoteId else {
                    val frozen = ProfilePreparedNativeModelInput.load(cacheDir, spec.preparedInputId,
                        process.getValue("processId") as Int,
                        File("/proc/sys/kernel/random/boot_id").readText().trim(), android.os.Build.FINGERPRINT)
                    check(frozen.preparedStartTicks.toLong() < (process.getValue("processStartTicks") as String).toLong()) {
                        "Prepared input must precede the fresh measurement process"
                    }
                    preparedInput = frozen
                    inputArtifactSha256 = ProfilePreparedNativeModelInput.artifactSha256(cacheDir, frozen.id)
                    check(ProfileNativeModelFileSnapshot.verify(NoteContentFileStore(applicationContext).noteDir(frozen.noteId), frozen.noteFiles)) {
                        "Prepared note file identity changed"
                    }
                    check(appContainer.noteDao.getNoteById(frozen.noteId) != null &&
                        store.isActive(frozen.noteId, DEFAULT_NOTE_BRANCH_ID)) { "Prepared note is not active" }
                    frozen.noteId
                }
                val manifest = store.readManifest(noteId, DEFAULT_NOTE_BRANCH_ID)
                val page = manifest.pages.minBy { it.pageIndex }
                check(manifest.pages.size == 100 && page.pageKind == NotePageKind.PDF)
                preparedInput?.let {
                    check(it.pageId == page.pageId && it.revision == manifest.revision && it.generation == manifest.storageGeneration)
                }
                // Fixed in BOTH arms: one data-only read validates input and primes disk/decode,
                // not the SDK model. Do not call this a cold-open or rendering performance test.
                fun inputFacts(): Map<String, Any?> {
                    val data = store.readPageStrokeData(noteId, DEFAULT_NOTE_BRANCH_ID, page.pageId)
                    check(data.size == spec.density && data.all { it.pageId == page.pageId && it.points.size == 2 })
                    check(data.map { it.id }.sorted() == (1..spec.density).toList())
                    val encoded = ProtoBuf.encodeToByteArray(
                        kotlinx.serialization.builtins.ListSerializer(StrokeData.serializer()), data.sortedBy { it.id })
                    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(encoded)
                        .joinToString("") { "%02x".format(it) }
                    return mapOf("noteId" to noteId, "branchId" to DEFAULT_NOTE_BRANCH_ID,
                        "pageId" to page.pageId, "pageIndex" to page.pageIndex,
                        "manifestRevision" to manifest.revision, "storageGeneration" to manifest.storageGeneration,
                        "strokeRows" to data.size, "pointCount" to data.sumOf { it.points.size },
                        "strokeIdsSha256" to ProfileNativeModelIsolationOwner.idsSha256(data.map { it.id }),
                        "strokeDataSha256" to digest,
                        "fixtureSha256" to fixtureCatalog.getValue(noteId)["sha256"],
                        "fixturePreparedByPid" to fixtureCatalog.getValue(noteId)["preparedByPid"],
                        "fixturePreparedStartTicks" to fixtureCatalog.getValue(noteId)["preparedProcessStartTicks"],
                        "dataOnlyPrimingReads" to 1)
                }
                input = preparedInput?.inputFacts() ?: inputFacts() // v2 never decodes/primes the target here.
                records += snapshot("prepared")
                publish()
                val gcBefore = gcCount()
                val before = nativePoint()
                owner = ProfileNativeModelIsolationOwner.acquire(
                    arm = spec.arm, noteId = noteId, branchId = DEFAULT_NOTE_BRANCH_ID,
                    pageId = page.pageId, expectedCount = spec.density,
                    expectedIdsSha256 = input.getValue("strokeIdsSha256") as String,
                    ownerId = "model-isolation-${spec.runId}",
                    decode = { store.readPageStrokeData(noteId, DEFAULT_NOTE_BRANCH_ID, page.pageId) },
                    openSession = { appContainer.noteContentRepository.openDocumentSession(
                        noteId, DEFAULT_NOTE_BRANCH_ID) })
                val after = nativePoint() // Before JSON, ID inspection, PSS, or journal publication.
                val gcAfter = gcCount()
                records += snapshot("held") + mapOf("operation" to mapOf(
                    "before" to before, "after" to after, "gcBefore" to gcBefore, "gcAfter" to gcAfter),
                    "owner" to owner.describe())
                publish()
                if (meshFormatCopyProbeRequested) {
                    meshFormatCopyEvidence = captureMeshFormatCopies(owner)
                    publish()
                }
                owner.close()
                val readyAfterClose = owner.sessionReadyPagesAfterClose
                check(!owner.retainsPayload())
                owner = null
                records += snapshot("released") + mapOf("driverPayloadRetained" to false,
                    "sessionReadyPagesAfterClose" to readyAfterClose,
                    "nativePhysicalReleaseKnown" to false)
                val now = store.readManifest(noteId, DEFAULT_NOTE_BRANCH_ID)
                check(now.revision == manifest.revision && now.storageGeneration == manifest.storageGeneration)
                preparedInput?.let {
                    check(inputArtifactSha256 == ProfilePreparedNativeModelInput.artifactSha256(cacheDir, it.id))
                    check(ProfileNativeModelFileSnapshot.verify(NoteContentFileStore(applicationContext).noteDir(noteId), it.noteFiles)) {
                        "Readiness recovery, migration, or content write changed prepared note"
                    }
                    noteFilesUnchanged = true
                }
                val preparedCounters = records[1].getValue("canvasCounters")
                check(records.drop(2).all { it["canvasCounters"] == preparedCounters }) {
                    "Rendering counters changed during isolated model operation"
                }
                check(records.all { (it.getValue("canvasCounters") as Map<*, *>).values.all { value -> value == 0L } })
                check(records.all { it["controlledGrantedBytes"] == 0L && it["controlledLeaseCount"] == 0 &&
                    it["observedOutputAllocationCount"] == 0L && it["observedOutputBytes"] == 0L &&
                    it["observedPendingPersistenceJobs"] == 0 })
                completed = true
            } catch (error: Throwable) {
                failure = error.message ?: error.javaClass.name
            } finally {
                runCatching { owner?.close() }.exceptionOrNull()?.let {
                    failure = (failure?.plus("; ") ?: "") + "owner-close: ${it.javaClass.name}"
                    completed = false
                }
                owner = null
                publish()
            }
            event(if (meshFormatCopyProbeRequested) "mesh-format-copy-probe-complete" else "native-model-isolation-complete",
                mapOf("arm" to spec.arm.wireName,
                "observationCompleted" to completed, "failure" to failure,
                "probeCohortCompleted" to meshFormatCopyEvidence?.get("observationCompleted"),
                "evidencePath" to file.absolutePath, "acceptanceEligible" to false))
        }
    }

    private suspend fun runMemoryAcceptance(fixtures: Fixtures) {
        val noteId = fixtures.mixedNoteId
        val panes = intent.getIntExtra("memoryPanes", 1)
        val density = intent.getIntExtra("memoryDensity", 1_000)
        val acceptance = intent.getStringExtra("memoryAcceptance") ?: "joint"
        val memoryDiagnostics = ProfileMemoryDiagnosticMode.resolve(
            intent.getBooleanExtra("lifecycleReferenceDiagnostics", false), intent.getStringExtra("lifecycleDiagnosticMode"))
        val memoryCalibration = ProfileMemoryCalibrationMode.resolve(
            intent.getStringExtra("memoryCalibrationMode"), memoryDiagnostics)
        val diagnosticWindow = ProfileMemoryDiagnosticWindow.resolve(
            intent.getStringExtra("memoryDiagnosticWindow"), memoryDiagnostics,
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        require(diagnosticWindow.wireName == "none" || !memoryCalibration.enabled) {
            "A native-owner window cannot be combined with memory calibration"
        }
        val renderNodeHelperInitialized = memoryDiagnostics.wireName == "memory-only" &&
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            android.os.Build.VERSION.SDK_INT >= 29
        if (renderNodeHelperInitialized) ProfileRenderNodeUsageSnapshot.initialize(cacheDir)
        val nativePointerObserverDiagnostics = memoryDiagnostics.nativePointerObserverEnabled(
            intent.getBooleanExtra("sdkNativePointerObserverDiagnostics", false))
        val graphicsRetirementEnabled = memoryDiagnostics.graphicsRetirementEnabled(
            intent.getBooleanExtra("inkGraphicsRetirementDiagnostics", false))
        val graphicsRetirementProbe = if (graphicsRetirementEnabled) ProfileInkGraphicsRetirementProbe() else null
        val closeFrameProbe = if (memoryDiagnostics.closeFrameEnabled &&
            android.os.Build.VERSION.SDK_INT >= 29) {
            ProfileClosedFrameProbe()
        } else null
        val closedSettle = ProfileClosedSettleDiagnostic.resolve(
            requested = intent.getBooleanExtra("closedSettleDiagnostics", false), mode = memoryDiagnostics,
            calibrationEnabled = memoryCalibration.enabled, window = diagnosticWindow.wireName,
            dense = intent.getBooleanExtra("closedSettleDense", false),
            interfering = nativePointerObserverDiagnostics || graphicsRetirementEnabled || closeFrameProbe != null ||
                nativeConstructionCounter != null || sdkFormatVariant != null ||
                listOf("measurementOverheadProbe", "phase6NativeAllocationHealth", "phase6RenderNodeHealth",
                    "pssComponentDiagnostics").any {
                    intent.getBooleanExtra(it, false)
                })
        val pssComponents = ProfilePssComponentDiagnostic.resolve(
            requested = intent.getBooleanExtra("pssComponentDiagnostics", false), mode = memoryDiagnostics,
            calibrationEnabled = memoryCalibration.enabled, window = diagnosticWindow.wireName,
            interfering = nativePointerObserverDiagnostics || graphicsRetirementEnabled || closeFrameProbe != null ||
                nativeConstructionCounter != null || sdkFormatVariant != null || closedSettle != null ||
                listOf("measurementOverheadProbe", "phase6NativeAllocationHealth", "phase6RenderNodeHealth").any {
                    intent.getBooleanExtra(it, false)
                })
        require(acceptance in setOf("joint", "phase41c-lifecycle"))
        val revisedLifecycle = acceptance == "phase41c-lifecycle"
        // After the original 2+30 only; it never changes the cycles, the raw or its analysis.
        val capacityBackground = if (intent.getBooleanExtra("capacityBackgroundPhase", false)) {
            require(revisedLifecycle && diagnosticWindow.wireName == "none") {
                "capacity background phase follows the original phase41c 2+30 trajectory only"
            }
            ProfileCapacityBackgroundPhase().also { phase ->
                com.lavacrafter.notes.performance.TrimMemoryObservation.observer = { level ->
                    phase.onTrimMemory(level, SystemClock.elapsedRealtimeNanos())
                }
            }
        } else null
        // Phase 6 §109: the RUNNING_* ladder needs its own process; never together with the background phase.
        val realPressure = intent.getBooleanExtra("capacityRealPressurePhase", false)
        require(!realPressure || (!intent.getBooleanExtra("capacityPressurePhase", false) && panes in 2..3)) {
            "real pressure is a separate 2/3-pane experiment, not a ladder"
        }
        val capacityPressure = if (intent.getBooleanExtra("capacityPressurePhase", false) || realPressure) {
            require(revisedLifecycle && diagnosticWindow.wireName == "none" && capacityBackground == null) {
                "capacity pressure phase follows the original phase41c 2+30 trajectory in its own process only"
            }
            ProfileCapacityPressurePhase().also { phase ->
                com.lavacrafter.notes.performance.TrimMemoryObservation.observer = { level ->
                    phase.onTrimMemory(level, SystemClock.elapsedRealtimeNanos())
                }
            }
        } else null
        val closedStability = ProfileClosedStability.resolve(intent.getStringExtra("closedMeasurementPolicy"),
            allowed = revisedLifecycle && memoryDiagnostics == ProfileMemoryDiagnosticMode.NONE &&
                !memoryCalibration.enabled && diagnosticWindow.wireName == "none" &&
                closedSettle == null && nativeConstructionCounter == null && sdkFormatVariant == null &&
                pssComponents == null)
        require(panes in 1..3)
        val file = File(requireNotNull(getExternalFilesDir(null)), "phase41c-memory-$runId-$iteration.json")
        val measuredProcessIdentity = ProfileMemoryAcceptanceProbe.processIdentity()
        val probe = ProfileMemoryAcceptanceProbe(applicationContext, file, mapOf(
            "schemaVersion" to 1, "contract" to "phase41c-memory-v2", "runId" to runId,
            "profileAppDebuggable" to ((applicationInfo.flags and
                android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0),
            "iteration" to iteration, "paneCount" to panes, "density" to density,
            "productionCapBytes" to RenderMemoryCoordinator.allocatorSnapshot(this).capBytes,
            "fixturePreparationScope" to "isolated-before-measured-process;pdf-creator-not-workload",
            "fixture" to fixtureCatalog.getValue(noteId), "refreshRateHz" to display?.refreshRate,
            "trajectoryVersion" to "phase41c-memory-programmatic-v2", "warmupCycles" to diagnosticWindow.warmupCycles,
            "memoryDiagnosticWindow" to diagnosticWindow.wireName,
            "keepScreenOnFlag" to diagnosticWindow.keepsScreenOn,
            "memoryCalibrationMode" to memoryCalibration.wireName,
            "renderNodeTerminalHelperInitialized" to renderNodeHelperInitialized,
            "acceptanceRevision" to if (closedStability != null) ProfileClosedStability.REVISION
                else if (revisedLifecycle) "phase41c-lifecycle-v3" else "legacy-joint",
            "closedMeasurementPolicy" to if (closedStability != null) ProfileClosedStability.POLICY else "immediate",
            "closedStabilityContract" to closedStability?.let { ProfileClosedStability.CONTRACT },
            "hwuiPurgeableAccounting" to ProfileClosedStability.PURGEABLE_ACCOUNTING,
            "purgeableDeductedBytes" to 0L,
            "lifecycleReferenceDiagnostics" to intent.getBooleanExtra("lifecycleReferenceDiagnostics", false),
            "lifecycleDiagnosticMode" to memoryDiagnostics.wireName,
            "lifecycleWeakReferenceDiagnostics" to memoryDiagnostics.referencesEnabled,
            "sdkBufferReferenceDiagnostics" to false,
            "sdkNativePointerObserverDiagnostics" to nativePointerObserverDiagnostics,
            "sdkFormatVariantDiagnostics" to (sdkFormatVariant != null),
            "sdkFormatVariant" to sdkFormatVariant,
            "nativeConstructionDiagnostics" to (nativeConstructionCounter != null),
            "nativeConstructionDiagnosticContract" to nativeConstructionCounter?.let { ProfileNativeConstructionDiagnostic.CONTRACT },
            "inkGraphicsRetirementDiagnostics" to graphicsRetirementEnabled,
            "closedSettleDiagnostics" to (closedSettle != null),
            "pssComponentDiagnostics" to (pssComponents != null),
            "pssComponentDiagnosticContract" to pssComponents?.let { ProfilePssComponentDiagnostic.CONTRACT },
            "screenVectorForcePathRendering" to
                com.lavacrafter.notes.performance.ScreenVectorRenderingDiagnostics.forcePathRendering,
            "closedSettleDiagnosticContract" to closedSettle?.contract,
            "artGcProgressDiagnostics" to (memoryDiagnostics.gcProgressEnabled || memoryCalibration.enabled),
            "naturalClosedFrameDiagnostics" to (closeFrameProbe != null),
            "naturalClosedFrameDiagnosticsSupported" to (android.os.Build.VERSION.SDK_INT >= 29),
            "persistenceCompletionScope" to "production-jobs-within-original-close-window-v1",
            "persistenceOutcomeScope" to "process-cumulative-observed-failure-events-v1",
        ) + measuredProcessIdentity)
        memoryProbe = probe
        // Only the PSS-components diagnostic records foreign input; formal raws keep their schema.
        if (pssComponents != null) ProfileForeignInputLog().also {
            foreignInput = it
            probe.foreignInput = it
        }
        probe.publish(0)
        event("memory-file", mapOf("measurementPath" to file.absolutePath))
        suspend fun closeTabs() {
            withContext(Dispatchers.Main) {
                val state = workspaceViewModel.state.value
                val refs = state.tabs.values.mapNotNull { tab ->
                    state.panes.values.firstOrNull { tab.tabId in it.tabIds }?.let { pane ->
                        WorkspaceTabRef(state.workspaceId, pane.paneId, tab.tabId, tab.noteId)
                    }
                }
                refs.forEach(workspaceViewModel::close)
            }
            check(awaitCondition(15_000) {
                ProfileCanvasAutomationBridge.sessionsForNote(noteId).isEmpty() &&
                    RenderMemoryCoordinator.allocatorSnapshot(this).grantedBytes == 0L &&
                    ProfileCanvasAutomationBridge.pendingPersistenceJobs() == 0 &&
                    RenderAllocationProbe.snapshot()["actualAllocatedBytes"] == 0L
            }) { "close did not physically release controlled resources" }
            check(ProfileCanvasAutomationBridge.persistenceOutcomeSnapshot().values.all { it == 0L }) {
                "observed production persistence failure/cancellation; Job completion is not success"
            }
        }
        suspend fun identity(sessions: List<ProfileCanvasAutomationSession>) = withContext(Dispatchers.Main) {
            sessions.map { session -> mapOf("ownerId" to session.sessionId, "noteId" to noteId,
                "branchId" to session.branchId(), "contentRevision" to session.contentRevision(),
                "inputState" to session.inputSnapshot()) }
        }
        var frameEvidence: Map<String, Any?>? = null
        var requestedAtNanos = 0L
        var traversalRequests = 0
        var frameIdentities = emptyList<Map<String, Any?>>()
        suspend fun awaitCurrentFrame(sessions: List<ProfileCanvasAutomationSession>): Boolean {
            var lastRequestedAt = requestedAtNanos
            while (SystemClock.elapsedRealtimeNanos() - requestedAtNanos < PDF_CONVERGENCE_TIMEOUT_MS * 1_000_000L) {
                val found = withContext(Dispatchers.Main) {
                    val current = identity(sessions)
                    val measurement = CanvasPerformanceMetrics.measurement
                    // The session revision and committed frame must agree in the same Main turn.
                    // A freshly drawn frame can still carry a revision older than the session.
                    val content = measurement?.jointContentFrameAfter(requestedAtNanos, current)
                    frameEvidence = if (revisedLifecycle) content else content?.let {
                        measurement?.jointHighFrameAfter(requestedAtNanos, sessions.mapTo(linkedSetOf()) { it.sessionId })
                    }
                    if (frameEvidence != null) frameIdentities = current
                    frameEvidence != null
                }
                if (found) return true
                val now = SystemClock.elapsedRealtimeNanos()
                if (now - lastRequestedAt >= 100_000_000L) {
                    sessions.forEach { it.requestDraw() }
                    traversalRequests++
                    lastRequestedAt = now
                }
                delay(25L)
            }
            return false
        }
        suspend fun checkpoint(sessions: List<ProfileCanvasAutomationSession>, valid: Boolean = true,
            extra: Map<String, Any?> = emptyMap()) {
            val frameValid = sessions.isEmpty() || awaitCurrentFrame(sessions)
            val identities = if (sessions.isEmpty()) emptyList() else frameIdentities
            // Record-only (Phase 7 §17.62): a timed-out wait otherwise leaves no trace of why the latest
            // committed frame was rejected or what each pane's coordinators were doing at that moment.
            val timeoutEvidence = if (frameValid) emptyMap() else runCatching {
                val current = identity(sessions)
                withContext(Dispatchers.Main) {
                    val measurement = CanvasPerformanceMetrics.measurement
                    mapOf("frameTimeoutEvidence" to mapOf(
                        "latestFrame" to measurement?.latestContentFrameRejections(requestedAtNanos, current),
                        "committedFramesTail" to measurement?.committedFramesSince(requestedAtNanos, current)?.takeLast(2),
                        "allocatorStall" to RenderMemoryCoordinator.allocatorStallDiagnostic(this@ProfileCanvasPerformanceActivity),
                        "workspaceState" to workspaceViewModel.state.value.toString().take(8_000),
                        "registeredSessions" to ProfileCanvasAutomationBridge.sessionsForNote(noteId).map { session ->
                            mapOf("sessionId" to session.sessionId, "runtimeActive" to session.isRuntimeActiveOnMain(),
                                "contentRevision" to session.contentRevision(), "readiness" to session.readinessSnapshot())
                        },
                    ))
                }
            }.getOrElse { mapOf("frameTimeoutEvidence" to mapOf("captureFailed" to it.javaClass.name)) }
            probe.checkpoint(valid && frameValid, identities, mapOf("inputState" to identities.map { it["inputState"] },
                "requestedAtNanos" to requestedAtNanos, "commonFrame" to frameEvidence,
                "measurementTraversalRequests" to traversalRequests) + timeoutEvidence + extra)
            check(valid && frameValid) { "memory stage did not complete its real production action/current frame" }
        }
        suspend fun settle(sessions: List<ProfileCanvasAutomationSession>): Boolean {
            requestedAtNanos = SystemClock.elapsedRealtimeNanos()
            frameEvidence = null
            frameIdentities = emptyList()
            traversalRequests = 1
            sessions.forEach { it.requestDraw() }
            return awaitCurrentFrame(sessions)
        }
        closeTabs() // Discard the setup canvas before the two fixed warmup cycles.
        // Keep owner/session lambdas out of the suspended closed checkpoint and JSON
        // publication. They capture the real document and Views; the driver must not
        // extend a disposed pane's native lifetime while measuring its release.
        suspend fun exerciseVisibleCycle(cycle: Int) {
            probe.enter(cycle, "open")
            nativeConstructionCounter?.enter(cycle, "open")
            val first = switchToSingleNote(noteId, requireLoadedStrokes = true)
            for (p in 2..panes) {
                val target = workspaceViewModel.state.value.focusedPaneId
                check(SplitDirection.entries.firstNotNullOfOrNull { direction ->
                    workspaceViewModel.splitPaneWithNote(target, direction, noteId)
                } != null) { "could not create memory pane $p" }
            }
            var sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
            suspend fun resetScale(scale: Float) {
                // A ready, current registration must have completed production initial fit.
                // Reacquire after split/restore rather than driving detached old sessions.
                sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                sessions.forEach { s ->
                    s.beginViewportInteraction()
                    s.zoomBy(scale / (s.inputSnapshot()["scale"] as Number).toFloat())
                    s.jumpToPage(0)
                    s.endViewportInteraction()
                }
            }
            resetScale(1f)
            checkpoint(sessions, settle(sessions) && sessions.all { profileScaleMatches(it.inputSnapshot()["scale"], 1.0) })
            for (stage in listOf("cold", "warm", "scale675", "scale10")) {
                probe.enter(cycle, stage)
                nativeConstructionCounter?.enter(cycle, stage)
                if (stage == "cold") sessions.forEach { it.clearRasterCaches() }
                val scale = when (stage) { "scale675" -> 6.75f; "scale10" -> 10f; else -> 1f }
                resetScale(scale)
                val ready = settle(sessions)
                val states = sessions.map { it.inputSnapshot() }
                val valid = ready && states.all { profileScaleMatches(it["scale"], scale.toDouble()) &&
                    (it["visibleStrokeCount"] as? Number)?.toInt() == density }
                checkpoint(sessions, valid, mapOf("requestedScale" to scale, "actualVisibleDensity" to states.map { it["visibleStrokeCount"] }))
                // A full visible cycle can exceed the recorder's bounded task queue, and the
                // four stages together reached it at 3pane x 5000 (Phase 7 §17.32). Spool after
                // every stage, so the last spool still precedes the real edit burst; the
                // segment exporter retains pending targets and the current committed frame.
                writeMeasurementCheckpoint()
            }
            probe.enter(cycle, "edit")
            nativeConstructionCounter?.enter(cycle, "edit")
            // Edit the displayed high-scale content before returning to the 1x lifecycle.
            // This is a real stylus edit, not a synthetic repository mutation.
            check(sessions.all { profileScaleMatches(it.inputSnapshot()["scale"], 10.0) }) {
                "edit must start on the actual 10x presentation"
            }
            check(settle(sessions)) { "edit precondition did not settle" }
            // Splitting panes or toggling runtime can replace the bridge registration.
            // Never send tool/edit/undo actions through the pre-split captured session.
            val editSession = ProfileCanvasAutomationBridge.sessionsForNote(noteId)
                .singleOrNull { it.sessionId == first.sessionId }
                ?: error("Edit owner is no longer registered")
            val beforeRevision = editSession.contentRevision()
            var editedPageId: Long? = null
            var beforeEditIds: Set<Int> = emptySet()
            val editResult = eraseThenMove(editSession, cycle + 2) { target ->
                withContext(Dispatchers.Main) {
                    beforeEditIds = requireNotNull(editSession.strokeIdsForPage(target.pageId)) {
                        "Cannot observe the real edited page's stroke IDs"
                    }
                    check(target.strokeId in beforeEditIds) { "Edit target is not on the observed page" }
                    editedPageId = target.pageId
                }
            }
            val pageId = requireNotNull(editedPageId) { "No observed edit page" }
            suspend fun currentEditedPageIds(): Set<Int> = withContext(Dispatchers.Main) {
                requireNotNull(editSession.strokeIdsForPage(pageId)) { "Edited page is no longer observable" }
            }
            val beforeStrokeCount = beforeEditIds.size
            val edit = editResult + mapOf("erasedStrokeCount" to (beforeStrokeCount - currentEditedPageIds().size),
                "strokeCountScope" to "edited-page-stroke-ids-v1")
            val removed = profileAcceptedEraseDeletion(edit, beforeRevision, editSession.contentRevision())
            val maxUndoSteps = ((edit["editInput"] as? Map<*, *>)?.get("inputDispatchCount") as? Number)?.toInt() ?: 0
            // A drag can publish several real erase transactions. Undo only those new
            // deletions, stopping at the exact pre-edit count; never undo old fixture history.
            val restoration = restoreProfileErasedStrokeIds(removed, beforeEditIds, maxUndoSteps,
                currentStrokeIds = { currentEditedPageIds() }, undo = { editSession.undo() },
                awaitProgress = { beforeUndo -> awaitCondition(STROKE_COMMIT_TIMEOUT_MS) {
                    currentEditedPageIds().intersect(beforeEditIds).size > beforeUndo.size
                 } })
            val restorationEvidence = mapOf("edit" to edit, "beforeContentRevision" to beforeRevision,
                "beforeStrokeCount" to beforeStrokeCount, "restoredStrokeCount" to restoration.strokeCount,
                "undoSteps" to restoration.undoSteps, "maxUndoSteps" to maxUndoSteps,
                "restorationScope" to "edited-page-stroke-ids-v1", "restoredExactStrokeIds" to restoration.complete,
                "restoredPageId" to pageId,
                "editSessionRebound" to (editSession !== first), "editOwnerId" to editSession.sessionId)
            // Preserve the actual edit/restoration failure before the density readiness
            // gate in resetScale can replace it with a generic session timeout.
            if (!restoration.complete) checkpoint(sessions, false, restorationEvidence)
            resetScale(1f)
            val restored = restoration.complete
            val complete = edit["inputAccepted"] == true && removed && restored && settle(sessions) && sessions.all {
                (it.inputSnapshot()["visibleStrokeCount"] as? Number)?.toInt() == density
            }
            checkpoint(sessions, complete, restorationEvidence)
            probe.enter(cycle, "hidden")
            nativeConstructionCounter?.enter(cycle, "hidden")
            val paneIds = workspaceViewModel.state.value.panes.keys.toList()
            paneIds.forEach { pane -> workspaceViewModel.openMath(pane, noteId,
                MathEmbedReturnTarget(noteId = noteId, workspaceId = fixtures.mathWorkspaceId,
                    workspacePageId = fixtures.mathWorkspacePageId,
                    viewportCenterDocumentX = 500f, viewportCenterDocumentY = 700f)) }
            checkpoint(emptyList(), awaitCondition(10_000) {
                ProfileCanvasAutomationBridge.sessionsForNote(noteId).all { !it.isRuntimeActiveOnMain() }
            })
            probe.enter(cycle, "restored")
            nativeConstructionCounter?.enter(cycle, "restored")
            paneIds.forEach { workspaceViewModel.showCanvas(it, noteId) }
            sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
            checkpoint(sessions, settle(sessions))
            probe.enter(cycle, "trim")
            nativeConstructionCounter?.enter(cycle, "trim")
            RenderMemoryCoordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            checkpoint(sessions, settle(sessions))
        }
        val decor = window.decorView
        suspend fun observeGraphicsBeforeClose(cycle: Int) {
            val observer = graphicsRetirementProbe ?: return
            withContext(Dispatchers.Main) {
                // One bounded, read-only traversal of our existing View tree. Never
                // invoke SDK cleanup, create a renderer, request frames, or retain Views.
                val stack = java.util.ArrayDeque<android.view.View>()
                val targets = mutableListOf<Any>()
                stack.add(decor)
                var visited = 0
                var complete = true
                while (stack.isNotEmpty()) {
                    if (++visited > 512) { complete = false; break }
                    val view = stack.removeLast()
                    if (view.javaClass.name == "androidx.ink.authoring.InProgressStrokesView") targets.add(view)
                    if (view is android.view.ViewGroup) {
                        if (stack.size + view.childCount > 512) { complete = false; break }
                        for (index in 0 until view.childCount) stack.add(view.getChildAt(index))
                    }
                }
                observer.capture(cycle, targets, panes, complete)
            }
        }
        val closeFrameListener = closeFrameProbe?.let { frames ->
            android.view.ViewTreeObserver.OnDrawListener {
                val ticket = frames.onRootDraw(SystemClock.elapsedRealtimeNanos(),
                    workspaceViewModel.state.value.tabs.size,
                    ProfileCanvasAutomationBridge.sessionsForNote(noteId).size,
                    decor.isHardwareAccelerated)
                if (ticket != null) {
                    // A commit is not a GPU fence. Observe only a natural traversal:
                    // no invalidate, sleep, wait, cache purge, or native free.
                    decor.viewTreeObserver.registerFrameCommitCallback {
                        frames.onCommit(ticket, SystemClock.elapsedRealtimeNanos())
                    }
                }
            }
        }
        if (closeFrameListener != null) withContext(Dispatchers.Main) {
            decor.viewTreeObserver.addOnDrawListener(closeFrameListener)
        }
        try {
            for (cycle in diagnosticWindow.firstCycle until diagnosticWindow.endExclusive) {
                exerciseVisibleCycle(cycle)
                observeGraphicsBeforeClose(cycle)
                probe.enter(cycle, "closed")
                nativeConstructionCounter?.enter(cycle, "closed")
                val closeRequestedAtNanos = SystemClock.elapsedRealtimeNanos()
                val gcCountAtCloseRequest = ProfileMemoryAcceptanceProbe.artGcCount()
                closeFrameProbe?.beginClose(cycle, closeRequestedAtNanos)
                closeTabs()
                checkpoint(emptyList(), extra = mapOf("closeRequestedAtNanos" to closeRequestedAtNanos,
                    "gcCountAtCloseRequest" to gcCountAtCloseRequest) + (closeFrameProbe?.let { frames -> mapOf(
                    "naturalClosedFrameDiagnostic" to (frames.snapshot() + mapOf(
                         "snapshotAtNanos" to SystemClock.elapsedRealtimeNanos()))) }.orEmpty()))
                closeFrameProbe?.endClose(cycle)
                closedStability?.let { stable ->
                    val capture = stable.capture(cycle, closeRequestedAtNanos,
                        clock = SystemClock::elapsedRealtimeNanos,
                        delayUntil = { target ->
                            ProfileClosedStability.waitUntil(target, SystemClock::elapsedRealtimeNanos) {
                                kotlinx.coroutines.delay(it)
                            }
                        }, read = { sequence -> probe.closedStabilitySample(sequence, closeRequestedAtNanos, gcCountAtCloseRequest) })
                    probe.preserveClosedStability(stable.snapshot())
                    probe.publish(memoryCompletedCycles)
                    check(capture["stable"] == true) { "Closed stability failed: ${capture["failureReason"]}" }
                }
                graphicsRetirementProbe?.let { observer ->
                    // Original closed checkpoint is already written. State access
                    // is on Main; no wait for a transaction/GC and no extra draw.
                    val snapshot = withContext(Dispatchers.Main) {
                        val started = SystemClock.elapsedRealtimeNanos()
                        observer.snapshot(cycle) + mapOf("collectionStartedAtNanos" to started,
                            "collectionEndedAtNanos" to SystemClock.elapsedRealtimeNanos())
                    }
                    event("memory-graphics-retirement-diagnostic", mapOf(
                        "cycle" to cycle, "stage" to "closed", "diagnosticMode" to memoryDiagnostics.wireName,
                        "scope" to "incremental-graphics-retirement-not-acceptance",
                        "retirement" to snapshot.filterKeys { it != "byCycle" && it != "captures" }) + measuredProcessIdentity)
                }
                if (closedSettle?.selected(cycle) == true) {
                    // Original closed checkpoint is already written. Hold the closed state and
                    // read categories only; the host may dump meminfo/gfxinfo after dumpReady.
                    val capture = closedSettle.hold(cycle, closeRequestedAtNanos,
                        clock = SystemClock::elapsedRealtimeNanos,
                        delayUntil = { target ->
                            val waitMs = (target - SystemClock.elapsedRealtimeNanos() + 999_999L) / 1_000_000L
                            if (waitMs > 0) kotlinx.coroutines.delay(waitMs)
                        },
                        read = {
                            val info = android.os.Debug.MemoryInfo()
                            android.os.Debug.getMemoryInfo(info)
                            info.memoryStats.mapValues { it.value.toLongOrNull() } + mapOf(
                                "nativeHeapAllocatedBytes" to android.os.Debug.getNativeHeapAllocatedSize(),
                                "gcCount" to android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull())
                        },
                        dumpReady = { readyAt ->
                            event("memory-closed-settle-dump-ready", mapOf("cycle" to cycle,
                                "closeRequestedAtNanos" to closeRequestedAtNanos, "readyAtNanos" to readyAt,
                                "holdEndsAtNanos" to closeRequestedAtNanos +
                                    ProfileClosedSettleDiagnostic.HOLD_END_MS * 1_000_000L,
                                "contract" to closedSettle.contract) + measuredProcessIdentity)
                        })
                    event("memory-closed-settle-diagnostic", mapOf("scope" to ProfileClosedSettleDiagnostic.SCOPE,
                        "contract" to closedSettle.contract) + capture + measuredProcessIdentity)
                }
                if (cycle >= 0) memoryCompletedCycles = cycle + 1
                probe.publish(memoryCompletedCycles)
                writeMeasurementCheckpoint()
                event("memory-cycle", mapOf("cycle" to cycle, "paneCount" to panes, "density" to density))
            }
            withContext(Dispatchers.IO) { probe.close() }
            // Preserve late commit times separately; never rewrite prior raw reads.
            probe.publish(memoryCompletedCycles, extraHeader = (nativeConstructionCounter?.let {
                mapOf("nativeConstructionDiagnosticFinal" to it.snapshot(includeEvents = true))
            }.orEmpty()) + (closeFrameProbe?.let {
                mapOf("naturalClosedFrameDiagnosticFinal" to (it.snapshot() + mapOf(
                    "snapshotAtNanos" to SystemClock.elapsedRealtimeNanos()))) }.orEmpty()) +
                (closedSettle?.let { mapOf("closedSettleDiagnosticFinal" to it.snapshot()) }.orEmpty()) +
                (graphicsRetirementProbe?.let { observer -> mapOf("inkGraphicsRetirementDiagnosticFinal" to
                    withContext(Dispatchers.Main) { observer.snapshot(29) }) }.orEmpty()))
            memoryProbe = null
            if (com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer === nativeConstructionCounter) {
                com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer = null
            }
            capacityBackground?.let { phase ->
                // The raw above is final. A failed phase leaves background-gate evidence insufficient,
                // never a changed or failed 2+30 raw; the phase file says what happened.
                val result = linkedMapOf<String, Any?>("contract" to ProfileCapacityBackgroundPhase.CONTRACT,
                    "scope" to ProfileCapacityBackgroundPhase.SCOPE, "runId" to runId, "iteration" to iteration,
                    "paneCount" to panes, "density" to density, "clockScope" to "android-elapsed-realtime-nanos",
                    "readOffsetsMs" to ProfileCapacityBackgroundPhase.READ_OFFSETS_MS).apply { putAll(measuredProcessIdentity) }
                val rounds = mutableListOf<Map<String, Any?>>()
                var phaseFailure: String? = null
                var stallSampler: ProfileMainThreadStallSampler? = null
                try {
                    val bounds = if (android.os.Build.VERSION.SDK_INT >= 30) windowManager.maximumWindowMetrics.bounds
                        else error("capacity phase needs window metrics (API 30)")
                    result["display"] = mapOf("widthPx" to bounds.width(), "heightPx" to bounds.height(),
                        "scope" to "maximum-window-metrics")
                    switchToSingleNote(noteId, requireLoadedStrokes = true)
                    for (p in 2..panes) {
                        val target = workspaceViewModel.state.value.focusedPaneId
                        check(SplitDirection.entries.firstNotNullOfOrNull { direction ->
                            workspaceViewModel.splitPaneWithNote(target, direction, noteId)
                        } != null) { "could not create capacity pane $p" }
                    }
                    var sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                    sessions.forEach { s ->
                        s.beginViewportInteraction()
                        s.zoomBy(1f / (s.inputSnapshot()["scale"] as Number).toFloat())
                        s.jumpToPage(0)
                        s.endViewportInteraction()
                    }
                    sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                    check(settle(sessions)) { "capacity phase 3-pane open did not reach a current frame" }
                    result["openFrame"] = frameEvidence
                    for ((round, level) in listOf(1 to "UI_HIDDEN", 2 to "BACKGROUND")) {
                        backgroundStopped = CompletableDeferred()
                        backgroundResumed = CompletableDeferred()
                        returnObservedAtNanos = 0L
                        backgroundExpected = true
                        // Record-only identity/layout trace from before HOME to the accepted frame (§90).
                        CanvasPerformanceMetrics.measurement?.armTrace(true)
                        // Record-only main-thread stall stacks over the same window (§92).
                        val roundStalls = ProfileMainThreadStallSampler().also { stallSampler = it; it.start() }
                        val homeRequestedAt = SystemClock.elapsedRealtimeNanos()
                        event("capacity-phase-step", mapOf("round" to round, "level" to level, "action" to "home"))
                        check(withTimeoutResult(ProfileCapacityBackgroundPhase.STEP_TIMEOUT_MS) { backgroundStopped.await() }) {
                            "capacity round $round: activity did not stop after HOME"
                        }
                        val stoppedAt = SystemClock.elapsedRealtimeNanos()
                        if (level == "BACKGROUND") {
                            event("capacity-phase-step", mapOf("round" to round, "level" to level, "action" to "send-trim-background"))
                        }
                        val since = if (level == "UI_HIDDEN") homeRequestedAt else stoppedAt
                        var callback: Pair<Int, Long>? = null
                        awaitCondition(ProfileCapacityBackgroundPhase.STEP_TIMEOUT_MS) {
                            callback = phase.firstCallbackAfter(since) { ProfileCapacityBackgroundPhase.accepts(level, it) }
                            callback != null
                        }
                        val readings = mutableListOf<Map<String, Any?>>()
                        // Diagnostic APK only (§95): also release every app tile at UI_HIDDEN, to see
                        // whether HWUI's retained graphics follow the app's bitmaps. Never in a gate APK.
                        val diagnosticRelease = if (level == "UI_HIDDEN" && callback != null &&
                            ProfileCapacityBackgroundPhase.UI_HIDDEN_RELEASE_ALL_DIAGNOSTIC) {
                            withContext(Dispatchers.Main) {
                                val started = SystemClock.elapsedRealtimeNanos()
                                com.lavacrafter.notes.ink.RenderMemoryCoordinator.trimMemory(
                                    android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE)
                                mapOf("level" to android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE,
                                    "scope" to "app-render-coordinators-only;not-hwui", "startedAtNanos" to started,
                                    "endedAtNanos" to SystemClock.elapsedRealtimeNanos())
                            }
                        } else null
                        callback?.let { (_, at) ->
                            for (offset in ProfileCapacityBackgroundPhase.READ_OFFSETS_MS) {
                                ProfileClosedStability.waitUntil(at + offset * 1_000_000L, SystemClock::elapsedRealtimeNanos) {
                                    kotlinx.coroutines.delay(it)
                                }
                                val started = SystemClock.elapsedRealtimeNanos()
                                val pssKb = withContext(Dispatchers.IO) { android.os.Debug.getPss() }
                                val ended = SystemClock.elapsedRealtimeNanos()
                                // Category split right after the gate's own read; not the gate value (§93).
                                val summary = withContext(Dispatchers.IO) {
                                    android.os.Debug.MemoryInfo().also(android.os.Debug::getMemoryInfo).memoryStats
                                        .filterKeys { it.startsWith("summary.") }
                                }
                                // App render caches at the same moment, to see whether they regrow after the trim (§92).
                                readings += mapOf("atNanos" to started, "endedAtNanos" to ended, "pssKb" to pssKb,
                                    "memorySummaryKb" to summary,
                                    "historyResidentBytes" to com.lavacrafter.notes.ink.RenderMemoryCoordinator.currentHistoryResidentBytes(),
                                    "allocatorGrantedBytes" to com.lavacrafter.notes.ink.RenderMemoryCoordinator
                                        .allocatorSnapshot(this@ProfileCanvasPerformanceActivity).grantedBytes)
                            }
                        }
                        event("capacity-phase-step", mapOf("round" to round, "level" to level, "action" to "resume"))
                        check(withTimeoutResult(ProfileCapacityBackgroundPhase.STEP_TIMEOUT_MS) { backgroundResumed.await() }) {
                            "capacity round $round: no return to the foreground"
                        }
                        val returnedAt = returnObservedAtNanos
                        sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                        val sessionsReadyAt = SystemClock.elapsedRealtimeNanos()
                        var highFrame: Map<String, Any?>? = null
                        var lastDrawRequest = 0L
                        val polls = mutableListOf<Map<String, Any?>>()
                        awaitCondition(ProfileCapacityBackgroundPhase.RESTORE_TIMEOUT_MS) {
                            val frame = withContext(Dispatchers.Main) {
                                val expected = identity(sessions)
                                CanvasPerformanceMetrics.measurement?.let { recorder ->
                                    // Why the latest frame is not accepted at this poll (record-only).
                                    if (polls.size < ProfileCapacityBackgroundPhase.MAX_TIMELINE_FRAMES) {
                                        polls += recorder.latestContentFrameRejections(returnedAt, expected) +
                                            ("expectedContentRevisions" to expected.associate { it["ownerId"] to it["contentRevision"] })
                                    }
                                    recorder.jointContentFrameAfter(returnedAt, expected)
                                }
                            }
                            if (ProfileCapacityBackgroundPhase.fullHigh(frame, panes)) highFrame = frame
                            val now = SystemClock.elapsedRealtimeNanos()
                            if (highFrame == null && now - lastDrawRequest >= 100_000_000L) {
                                withContext(Dispatchers.Main) { sessions.forEach { it.requestDraw() } }
                                lastDrawRequest = now
                            }
                            highFrame != null
                        }
                        // The poll above only waits; it sees the latest frame after the sessions are
                        // ready. The restore time is the first full-HIGH frame committed after return.
                        val (seen, committed) = withContext(Dispatchers.Main) {
                            val expected = identity(sessions)
                            CanvasPerformanceMetrics.measurement.let { recorder ->
                                recorder?.jointContentFramesSince(returnedAt, expected).orEmpty() to
                                    recorder?.committedFramesSince(returnedAt, expected).orEmpty()
                            }
                        }
                        val polledHighFrame = highFrame
                        highFrame = seen.firstOrNull { ProfileCapacityBackgroundPhase.fullHigh(it, panes) } ?: highFrame
                        // Accepted or not: what each pane showed before the accepted frames, and why not.
                        val timeline = committed.take(ProfileCapacityBackgroundPhase.MAX_TIMELINE_FRAMES)
                            .map(ProfileCapacityBackgroundPhase::frameSummary)
                        val trace = CanvasPerformanceMetrics.measurement?.let { recorder ->
                            recorder.traceSince(homeRequestedAt).also { recorder.armTrace(false) }
                        }
                        val stalls = roundStalls.stop().also { stallSampler = null }
                        backgroundExpected = false
                        rounds += mapOf("round" to round, "level" to level, "homeRequestedAtNanos" to homeRequestedAt,
                            "stoppedAtNanos" to stoppedAt, "callbackLevel" to callback?.first,
                            "callbackAtNanos" to callback?.second, "pssReadings" to readings,
                            "diagnosticRelease" to diagnosticRelease,
                            "restore" to mapOf("requestedAtNanos" to returnedAt,
                                "requestedAtScope" to "app-observed-first-return-callback",
                                "highAtNanos" to highFrame?.get("committedAtNanos"), "frame" to highFrame,
                                "appFullHighQuality" to (highFrame != null), "sessionsReadyAtNanos" to sessionsReadyAt,
                                "highSelection" to "first-full-high-committed-frame-since-return",
                                "polledHighAtNanos" to polledHighFrame?.get("committedAtNanos"),
                                "timelineScope" to "every-retained-committed-frame-since-return;accepted-marks-matching;record-only",
                                "acceptedFrameCount" to seen.size, "timelineFrameCount" to committed.size,
                                "timeline" to timeline, "polls" to polls,
                                "trace" to trace, "traceScope" to "since-home-request;identity-changes-and-layout-revisions;record-only"),
                            "mainThreadStalls" to stalls)
                    }
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    phaseFailure = error.message ?: error::class.java.simpleName
                } finally {
                    backgroundExpected = false
                    CanvasPerformanceMetrics.measurement?.armTrace(false)
                    stallSampler?.stop()
                    stallSampler = null
                    com.lavacrafter.notes.performance.TrimMemoryObservation.observer = null
                }
                result["rounds"] = rounds
                result["trimCallbacks"] = phase.callbackSnapshot()
                result["failure"] = phaseFailure
                withContext(Dispatchers.IO) {
                    val target = File(requireNotNull(getExternalFilesDir(null)), "capacity-phase-$runId-$iteration.json")
                    val temporary = File(target.path + ".tmp")
                    temporary.writeText(JSONObject(result as Map<*, *>).toString())
                    check(temporary.renameTo(target)) { "capacity phase file was not published" }
                }
                event("capacity-phase-complete", mapOf("failure" to phaseFailure, "rounds" to rounds.size))
            }
            capacityPressure?.let { phase ->
                // The raw above is final. A failed ladder leaves pressure-gate evidence insufficient,
                // never a changed or failed 2+30 raw; the phase file says what happened.
                val result = linkedMapOf<String, Any?>("contract" to if (realPressure) ProfileRealPressureProtocol.CONTRACT
                        else ProfileCapacityPressurePhase.CONTRACT,
                    "scope" to ProfileCapacityPressurePhase.SCOPE, "runId" to runId, "iteration" to iteration,
                    "paneCount" to panes, "density" to density, "clockScope" to "android-elapsed-realtime-nanos",
                    "readOffsetsMs" to ProfileCapacityPressurePhase.READ_OFFSETS_MS).apply { putAll(measuredProcessIdentity) }
                val steps = mutableListOf<Map<String, Any?>>()
                var phaseFailure: String? = null
                val context = this@ProfileCanvasPerformanceActivity
                suspend fun usage(): Map<String, Any?> {
                    val owners = com.lavacrafter.notes.ink.RenderMemoryCoordinator.allocatorOwnerUsage(context)
                    val allocator = com.lavacrafter.notes.ink.RenderMemoryCoordinator.allocatorSnapshot(context)
                    return mapOf("categories" to ProfileCapacityPressurePhase.categories(owners),
                        "owners" to ProfileCapacityPressurePhase.usageSummary(owners),
                        "allocatorGrantedBytes" to allocator.grantedBytes, "allocatorDeniedCount" to allocator.deniedCount,
                        "allocatorGeneration" to allocator.generation,
                        "renderAllocation" to RenderAllocationProbe.snapshot())
                }
                suspend fun reading(): Map<String, Any?> {
                    val started = SystemClock.elapsedRealtimeNanos()
                    val pssKb = withContext(Dispatchers.IO) { android.os.Debug.getPss() }
                    return mapOf("atNanos" to started, "endedAtNanos" to SystemClock.elapsedRealtimeNanos(), "pssKb" to pssKb) + usage()
                }
                suspend fun visibleSessions() = withContext(Dispatchers.Main) {
                    ProfileCanvasAutomationBridge.sessionsForNote(noteId).filter { it.isRuntimeActiveOnMain() }
                }
                /** The first current frame of every visible pane that is full HIGH, after [since]; null on timeout. */
                suspend fun awaitFullHigh(since: Long, sessions: List<ProfileCanvasAutomationSession>): Map<String, Any?>? {
                    var high: Map<String, Any?>? = null
                    var lastDrawRequest = 0L
                    awaitCondition(ProfileCapacityPressurePhase.RECOVERY_TIMEOUT_MS) {
                        val frame = withContext(Dispatchers.Main) {
                            CanvasPerformanceMetrics.measurement?.jointContentFrameAfter(since, identity(sessions))
                        }
                        if (ProfileCapacityBackgroundPhase.fullHigh(frame, sessions.size)) high = frame
                        val now = SystemClock.elapsedRealtimeNanos()
                        if (high == null && now - lastDrawRequest >= 100_000_000L) {
                            withContext(Dispatchers.Main) { sessions.forEach { it.requestDraw() } }
                            lastDrawRequest = now
                        }
                        high != null
                    }
                    return high
                }
                try {
                    switchToSingleNote(noteId, requireLoadedStrokes = true)
                    for (p in 2..panes) {
                        val target = workspaceViewModel.state.value.focusedPaneId
                        check(SplitDirection.entries.firstNotNullOfOrNull { direction ->
                            workspaceViewModel.splitPaneWithNote(target, direction, noteId)
                        } != null) { "could not create pressure pane $p" }
                    }
                    var sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                    // 1x, then 6.75x, then 10x: the earlier buckets stay behind as other-scale caches.
                    for (scale in listOf(1f, 6.75f, 10f)) {
                        sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                        sessions.forEach { s ->
                            s.beginViewportInteraction()
                            s.zoomBy(scale / (s.inputSnapshot()["scale"] as Number).toFloat())
                            s.jumpToPage(0)
                            s.endViewportInteraction()
                        }
                        check(settle(sessions)) { "pressure setup did not reach a current frame at ${scale}x" }
                    }
                    val paneIds = workspaceViewModel.state.value.panes.keys.toList()
                    val hiddenPane = if (panes >= 2) paneIds.last() else null
                    hiddenPane?.let { pane ->
                        workspaceViewModel.openMath(pane, noteId, MathEmbedReturnTarget(noteId = noteId,
                            workspaceId = fixtures.mathWorkspaceId, workspacePageId = fixtures.mathWorkspacePageId,
                            viewportCenterDocumentX = 500f, viewportCenterDocumentY = 700f))
                        check(awaitCondition(10_000) { visibleSessions().size == panes - 1 }) { "pressure pane was not hidden" }
                    }
                    val visible = visibleSessions()
                    val setupAt = SystemClock.elapsedRealtimeNanos()
                    val before = checkNotNull(awaitFullHigh(setupAt, visible)) { "visible panes never reached full HIGH before the ladder" }
                    // Fixed idle so guard/prefetch work after the visible tiles has landed before the "before" read.
                    kotlinx.coroutines.delay(3_000L)
                    result["setup"] = mapOf("visiblePaneCount" to visible.size, "hiddenPaneCount" to if (hiddenPane != null) 1 else 0,
                        "scale" to 10.0, "otherScaleBuckets" to listOf(1.0, 6.75), "fullHighFrame" to before,
                        "fullHighAtNanos" to before["committedAtNanos"], "before" to reading())
                    if (realPressure) {
                        val controlFile = File(requireNotNull(getExternalFilesDir(null)), "real-pressure-control-$runId-$iteration.json")
                        val startedAt = SystemClock.elapsedRealtimeNanos()
                        val readings = mutableListOf<Map<String, Any?>>()
                        val frames = linkedMapOf<Long, Map<String, Any?>>()
                        val measurement = checkNotNull(CanvasPerformanceMetrics.measurement)
                        val overflowBefore = measurement.evidenceOverflowCount()
                        var callbackCount = 0L
                        var lastReadAt = 0L
                        var stoppedAt: Long? = null
                        var aborted = false
                        suspend fun captureFrames() {
                            val current = withContext(Dispatchers.Main) {
                                measurement.committedFramesSince(startedAt, identity(visible))
                            }
                            check(frames.size + current.count { (it["frameToken"] as? Number)?.toLong() !in frames } <= 4096) {
                                "real pressure frame capture exceeded its bound"
                            }
                            current.forEach { frame -> (frame["frameToken"] as? Number)?.toLong()?.let { frames[it] = frame } }
                            if (!aborted && current.any { it["accepted"] != true || !ProfileCapacityBackgroundPhase.fullHigh(it, visible.size) }) {
                                event("capacity-real-pressure-abort", mapOf("reason" to "visible-coverage"))
                                aborted = true
                            }
                        }
                        readings += reading() // Counter baseline before the host can allocate even the first step.
                        event("capacity-real-pressure-ready", mapOf("action" to "start-real-pressure"))
                        while (SystemClock.elapsedRealtimeNanos() - startedAt < ProfileRealPressureProtocol.MAX_HOST_WAIT_MS * 1_000_000L) {
                            val now = SystemClock.elapsedRealtimeNanos()
                            captureFrames()
                            if (now - lastReadAt >= 1_000_000_000L) {
                                readings += reading()
                                withContext(Dispatchers.Main) { visible.forEach { it.requestDraw() } }
                                lastReadAt = now
                            }
                            val callbacks = phase.callbackSnapshot(startedAt)
                            val count = callbacks["count"] as Long
                            if (count > callbackCount) {
                                event("capacity-real-pressure-callback", mapOf("trimCallbacks" to callbacks))
                                callbackCount = count
                            }
                            val control = withContext(Dispatchers.IO) {
                                if (controlFile.isFile) JSONObject(controlFile.readText()).let { json ->
                                    json.keys().asSequence().associateWith { json.get(it) }
                                } else null
                            }
                            if (control != null && ProfileRealPressureProtocol.validateControl(control, runId, iteration,
                                    measuredProcessIdentity.getValue("processId") as Int,
                                    measuredProcessIdentity.getValue("processStartTicks") as String) == "stopped") {
                                stoppedAt = (control["stoppedAtNanos"] as? Number)?.toLong()
                                check(stoppedAt != null && stoppedAt!! in startedAt..SystemClock.elapsedRealtimeNanos()) {
                                    "missing or invalid host pressure stop time"
                                }
                                readings += reading() // Include work in the last polling interval before stop.
                                captureFrames()
                                break
                            }
                            kotlinx.coroutines.delay(100L)
                        }
                        result["experiment"] = mapOf("requestedAtNanos" to startedAt, "stoppedAtNanos" to stoppedAt,
                            "readings" to readings, "frames" to frames.values.toList(),
                            "overflowBefore" to overflowBefore, "overflowAfter" to measurement.evidenceOverflowCount())
                        check(stoppedAt != null) { "real pressure host did not stop within its bounded window" }
                    } else for ((step, entry) in ProfileCapacityPressurePhase.LEVELS.withIndex()) {
                        val (name, level) = entry
                        val requestedAt = SystemClock.elapsedRealtimeNanos()
                        // "step" is the reserved control-event scope field; the ladder position is "ladderStep" (Phase 6 §110).
                        event("capacity-pressure-step", mapOf("ladderStep" to step + 1, "level" to name, "action" to "send-trim-running"))
                        var callback: Pair<Int, Long>? = null
                        awaitCondition(ProfileCapacityPressurePhase.STEP_TIMEOUT_MS) {
                            callback = phase.firstCallbackAfter(requestedAt, level)
                            callback != null
                        }
                        val delivered = checkNotNull(callback) { "no $name callback" }
                        // The first current frame after the callback: the visible clear coverage must still be there.
                        check(settle(visible)) { "$name: no current frame after the callback" }
                        val after = frameEvidence
                        val readings = mutableListOf<Map<String, Any?>>()
                        for (offset in ProfileCapacityPressurePhase.READ_OFFSETS_MS) {
                            ProfileClosedStability.waitUntil(delivered.second + offset * 1_000_000L, SystemClock::elapsedRealtimeNanos) {
                                kotlinx.coroutines.delay(it)
                            }
                            readings += reading()
                        }
                        steps += mapOf("step" to step + 1, "level" to name, "requestedLevel" to level,
                            "requestedAtNanos" to requestedAt, "callbackLevel" to delivered.first,
                            "callbackAtNanos" to delivered.second, "firstFrameAfter" to after,
                            "firstFrameRequestedAtNanos" to requestedAtNanos,
                            "firstFrameFullHigh" to ProfileCapacityBackgroundPhase.fullHigh(after, visible.size),
                            "readings" to readings)
                    }
                    // Pressure over: show the hidden pane again and move every pane to 6.75x; supply must resume.
                    val recoveryAt = SystemClock.elapsedRealtimeNanos()
                    hiddenPane?.let { workspaceViewModel.showCanvas(it, noteId) }
                    sessions = awaitReadySessions(noteId, panes, minimumStrokeCount = density)
                    sessions.forEach { s ->
                        s.beginViewportInteraction()
                        s.zoomBy(6.75f / (s.inputSnapshot()["scale"] as Number).toFloat())
                        s.jumpToPage(0)
                        s.endViewportInteraction()
                    }
                    val recovered = awaitFullHigh(recoveryAt, sessions)
                    val recoveredReading = reading()
                    kotlinx.coroutines.delay(3_000L)
                    result["recovery"] = mapOf("requestedAtNanos" to recoveryAt, "paneCount" to sessions.size, "scale" to 6.75,
                        "highAtNanos" to recovered?.get("committedAtNanos"), "frame" to recovered,
                        "appFullHighQuality" to (recovered != null), "atHigh" to recoveredReading, "afterIdle" to reading())
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    phaseFailure = error.message ?: error::class.java.simpleName
                } finally {
                    com.lavacrafter.notes.performance.TrimMemoryObservation.observer = null
                }
                result["steps"] = steps
                result["trimCallbacks"] = phase.callbackSnapshot()
                result["failure"] = phaseFailure
                withContext(Dispatchers.IO) {
                    val target = File(requireNotNull(getExternalFilesDir(null)), "capacity-phase-$runId-$iteration.json")
                    val temporary = File(target.path + ".tmp")
                    temporary.writeText(JSONObject(result as Map<*, *>).toString())
                    check(temporary.renameTo(target)) { "capacity pressure file was not published" }
                }
                event("capacity-pressure-complete", mapOf("failure" to phaseFailure, "steps" to steps.size))
            }
            event("measurement-focused-complete", mapOf("focusedKind" to "memory", "completedCycles" to memoryCompletedCycles,
                "baselineEligible" to false, "paneCount" to panes, "density" to density))
        } finally {
            if (closeFrameListener != null) withContext(NonCancellable + Dispatchers.Main) {
                if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnDrawListener(closeFrameListener)
            }
        }
    }

    private suspend fun prepareFixtures(): Fixtures {
        check(applicationContext.packageName.endsWith(".profile")) { "Refusing to alter non-profile notes" }
        val database = AppDatabase.getDatabase(applicationContext)
        val fileStore = NoteContentFileStore(applicationContext)
        database.noteDao().getAllNotesSnapshot().forEach { fileStore.deleteNoteFiles(it.id) }
        database.clearAllTables()
        val repository = appContainer.noteContentRepository
        val strokeStore = StrokeBranchStore(fileStore, appContainer.strokeManager, ProtoBuf)
        val pageStore = BranchPageStore(fileStore, appContainer.strokeManager, ProtoBuf)
        val pageMetadataStore = PageMetadataStore(fileStore, ProtoBuf)

        suspend fun createNote(title: String): Long {
            val noteId = database.noteDao().insertNote(NoteEntity(title = title, folderId = null))
            repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
            return noteId
        }

        val strokeNotes = STROKE_COUNTS.associateWith { count ->
            val noteId = createNote("Profile Canvas $count strokes")
            val firstPage = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).first()
            val pageCount = (count + STROKES_PER_PAGE - 1) / STROKES_PER_PAGE
            val extraPageIds = pageMetadataStore.allocatePageIds(noteId, pageCount - 1)
            val now = System.currentTimeMillis()
            val pages = (listOf(firstPage.pageId) + extraPageIds).mapIndexed { pageIndex, pageId ->
                firstPage.copy(
                    pageId = pageId,
                    pageIndex = pageIndex,
                    createdAt = if (pageIndex == 0) firstPage.createdAt else now,
                    updatedAt = now,
                )
            }
            val strokes = strokeData(count, pages)
            registerFixtureBounds(noteId, strokes)
            fixtureCatalog[noteId] = mapOf("fixtureId" to "joint-v1:distributed:$count", "pdfKind" to "none",
                "inkKind" to "distributed", "strokeCount" to count, "pageCount" to pageCount,
                "strokesPerPage" to STROKES_PER_PAGE, "fixtureVersion" to "joint-v1")
            repository.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, pages)
            strokeStore.writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
            // Seed the production page-backed store directly so opening a 50k-stroke long note
            // materializes only visible/adjacent pages instead of rebuilding all native Ink meshes.
            pageStore.replaceFromLegacy(
                noteId = noteId,
                branchId = DEFAULT_NOTE_BRANCH_ID,
                pages = pages,
                strokes = strokes,
                images = emptyList(),
                mathWidgets = emptyList(),
                pendingOperationCount = 0,
            )
            noteId
        }
        val pdfNotes = PDF_PAGE_COUNTS.associateWith { pages ->
            val noteId = createNote("Profile Canvas PDF $pages")
            val source = createPdfFixture("canvas-$pages", pages)
            try {
                check(repository.importPdf(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), 0) != null)
                val imported = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
                    .filter { it.pageKind == NotePageKind.PDF }
                    .mapIndexed { index, page -> page.copy(pageIndex = index) }
                check(imported.size == pages)
                repository.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, imported)
                fixtureCatalog[noteId] = pdfFixtureMetadata.getValue("canvas-$pages").filterKeys { it != "file" } + mapOf(
                    "fixtureId" to "joint-v1:light:$pages", "pdfKind" to "light", "inkKind" to "none", "strokeCount" to 0)
            } finally {
                source.delete()
            }
            noteId
        }

        val mixedNoteId = createNote("Profile Canvas mixed")
        val mixedPdf = createPdfFixture("canvas-mixed", 3)
        try {
            check(repository.importPdf(mixedNoteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(mixedPdf), 0) != null)
        } finally {
            mixedPdf.delete()
        }
        val mixedPages = repository.loadPageContents(mixedNoteId, DEFAULT_NOTE_BRANCH_ID)
            .filter { it.pageKind == NotePageKind.PDF }
            .mapIndexed { index, page -> page.copy(pageIndex = index) }
        repository.savePageContents(mixedNoteId, DEFAULT_NOTE_BRANCH_ID, mixedPages)
        val mixedPage = mixedPages.first()
        val mixedStrokes = strokeData(1_000, listOf(mixedPage))
        registerFixtureBounds(mixedNoteId, mixedStrokes)
        strokeStore.writeSnapshot(
            mixedNoteId,
            DEFAULT_NOTE_BRANCH_ID,
            mixedStrokes,
        )
        fixtureCatalog[mixedNoteId] = pdfFixtureMetadata.getValue("canvas-mixed").filterKeys { it != "file" } + mapOf(
            "fixtureId" to "joint-v1:mixed:legacy", "pdfKind" to "light", "inkKind" to "distributed", "strokeCount" to 1_000)
        seedMixedImage(fileStore, mixedNoteId, mixedPage.pageId)
        BranchMathEmbedStore(fileStore, ProtoBuf).writeWidgets(
            mixedNoteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                MathWidget(
                    id = 7_001L,
                    geoObjects = listOf(
                        GeoObject.LineSegment(
                            startX = -80.0,
                            startY = -40.0,
                            endX = 100.0,
                            endY = 70.0,
                        ),
                    ),
                    bounds = RectF(420f, 280f, 900f, 680f),
                    pageIndex = 0,
                    notePageId = mixedPage.pageId,
                    storageRole = MathWidgetStorageRole.EMBED,
                    interactionMode = MathWidgetInteractionMode.EMBED,
                ),
                MathWidget(
                    id = 7_002L,
                    geoObjects = listOf(GeoObject.Point(x = 0.0, y = 0.0)),
                    bounds = RectF(20_000f, 20_000f, 20_480f, 20_400f),
                    pageIndex = 0,
                    notePageId = mixedPage.pageId,
                    storageRole = MathWidgetStorageRole.EMBED,
                    interactionMode = MathWidgetInteractionMode.EMBED,
                ),
            ),
        )
        val mathPage = repository.ensureDefaultMathWorkspacePage(mixedNoteId)
        suspend fun createJointNote(pdfKind: String, inkKind: String): JointFixture {
            val noteId = createNote("Joint $pdfKind + $inkKind")
            val file = File(cacheDir, "joint-$pdfKind-$inkKind.pdf")
            val metadata = ProfileJointFixtureContent.createPdf(file, 24, pdfKind)
            try {
                check(repository.importPdf(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(file), 0) != null)
                val pages = repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID).filter { it.pageKind == NotePageKind.PDF }
                    .mapIndexed { index, page -> page.copy(pageIndex = index) }
                repository.savePageContents(noteId, DEFAULT_NOTE_BRANCH_ID, pages)
                val count = when (inkKind) {
                    "dense" -> 10_000
                    "distributed" -> 12_000
                    "dense-pages" -> DENSE_PAGES_STROKES_PER_PAGE * pages.size
                    else -> 1_001
                }
                val strokes = ProfileJointFixtureContent.strokes(count, pages, inkKind)
                registerFixtureBounds(noteId, strokes)
                strokeStore.writeSnapshot(noteId, DEFAULT_NOTE_BRANCH_ID, strokes)
                pageStore.replaceFromLegacy(noteId, DEFAULT_NOTE_BRANCH_ID, pages, strokes, emptyList(), emptyList(), 0)
                fixtureCatalog[noteId] = metadata.filterKeys { it != "file" } + ProfileJointFixtureContent.strokeMetadata(count, pages, inkKind) + mapOf(
                    "fixtureId" to "joint-v1:$pdfKind:$inkKind", "pdfKind" to pdfKind, "inkKind" to inkKind,
                    "strokeCount" to count, "pdfPageCount" to pages.size)
                return JointFixture(noteId, pdfKind, inkKind)
            } finally { file.delete() }
        }
        val jointNotes = listOf("fine" to "dense", "vector" to "long", "scan" to "distributed", "mixed" to "overlap", "fine" to "large-delete")
            .map { (pdfKind, inkKind) -> createJointNote(pdfKind, inkKind) }
        // Created after the others and only when asked, so every other fixture keeps its note ID.
        val densePagesNote = if (intent.getStringExtra("jointFixture") == "fine:dense-pages") createJointNote("fine", "dense-pages") else null
        return Fixtures(
            strokeNotes = strokeNotes,
            pdfNotes = pdfNotes,
            mixedNoteId = mixedNoteId,
            mathWorkspaceId = mathPage.workspaceId,
            mathWorkspacePageId = mathPage.workspacePageId,
            jointNotes = jointNotes,
            densePagesNote = densePagesNote,
        )
    }

    private fun strokeData(count: Int, pages: List<PageContentData>): List<StrokeData> = List(count) { index ->
        val pageIndex = (index / STROKES_PER_PAGE).coerceAtMost(pages.lastIndex)
        val page = pages[pageIndex]
        val indexOnPage = index % STROKES_PER_PAGE
        val x = 24f + (indexOnPage % 50) * 12.0f
        val y = 24f + (indexOnPage / 50) * 24.0f
        StrokeData(
            id = index + 1,
            points = listOf(
                PointData(x, y, 0.65f, 0L),
                PointData(x + 4.5f, y + 3f, 0.72f, 8L),
            ),
            color = Color.BLACK,
            width = 2.2f,
            toolType = 0,
            penMode = PenMode.FIXED.storageValue,
            epsilon = 0.01f,
            strokeUnitLengthCm = StrokeInput.NO_STROKE_UNIT_LENGTH,
            pageIndex = pageIndex,
            pageId = page.pageId,
            coordinateSpace = StrokeCoordinateSpace.PageLocal,
        )
    }

    private fun seedMixedImage(fileStore: NoteContentFileStore, noteId: Long, pageId: Long) {
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val paint = Paint()
        android.graphics.Canvas(bitmap).run {
            drawColor(Color.WHITE)
            for (y in 0 until 512 step 32) {
                for (x in 0 until 512 step 32) {
                    paint.color = if (((x + y) / 32) % 2 == 0) Color.rgb(20, 70, 140) else Color.rgb(230, 170, 40)
                    drawRect(x.toFloat(), y.toFloat(), (x + 32).toFloat(), (y + 32).toFloat(), paint)
                }
            }
        }
        val file = File(fileStore.ensureImageAssetsDir(noteId), "profile-mixed.png")
        file.outputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
        bitmap.recycle()
        ImageBranchStore(fileStore, ProtoBuf).writeImageObjects(
            noteId,
            DEFAULT_NOTE_BRANCH_ID,
            listOf(
                ImageObjectData(
                    id = 8_001L,
                    pageIndex = 0,
                    pageId = pageId,
                    sourcePath = "images/${file.name}",
                    xOnPage = 80f,
                    yOnPage = 120f,
                    width = 300f,
                    height = 300f,
                    intrinsicWidth = 512,
                    intrinsicHeight = 512,
                )
            ),
        )
    }

    private fun createPdfFixture(name: String, pages: Int): File {
        val destination = File(cacheDir, "$name.pdf")
        pdfFixtureMetadata[name] = ProfileJointFixtureContent.createPdf(destination, pages, "light")
        return destination
    }

    private data class RuntimeSample(
        val elapsedMs: Long,
        val processCpuMs: Long,
        val wakeups: Long?,
        val energyNwh: Long?,
        val chargeCounterUah: Long?,
        val thermalStatus: Int,
    )

    private fun runtimeSample(): RuntimeSample {
        val battery = getSystemService(BATTERY_SERVICE) as BatteryManager
        val power = getSystemService(POWER_SERVICE) as PowerManager
        return RuntimeSample(
            elapsedMs = SystemClock.elapsedRealtime(),
            processCpuMs = android.os.Process.getElapsedCpuTime(),
            wakeups = readProcessWakeups(),
            energyNwh = battery.longPropertyOrNull(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER),
            chargeCounterUah = battery.longPropertyOrNull(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
            thermalStatus = power.currentThermalStatus,
        )
    }

    private fun processDelta(before: RuntimeSample, after: RuntimeSample): Map<String, Any?> {
        val elapsed = (after.elapsedMs - before.elapsedMs).coerceAtLeast(1L)
        val cpu = (after.processCpuMs - before.processCpuMs).coerceAtLeast(0L)
        return linkedMapOf(
            "elapsedMs" to elapsed,
            "processCpuTimeMs" to cpu,
            "processCpuPercent" to cpu * 100.0 / elapsed,
            "wakeups" to nullableDelta(before.wakeups, after.wakeups),
            "energyCounterNwh" to nullableDelta(before.energyNwh, after.energyNwh),
            "chargeCounterUah" to nullableDelta(before.chargeCounterUah, after.chargeCounterUah),
            "thermalStatusStart" to before.thermalStatus,
            "thermalStatusEnd" to after.thermalStatus,
        )
    }

    private fun nullableDelta(before: Long?, after: Long?): Long? =
        if (before == null || after == null) null else after - before

    private fun BatteryManager.longPropertyOrNull(id: Int): Long? =
        getLongProperty(id).takeUnless { it == Long.MIN_VALUE || it == Long.MAX_VALUE }

    private fun readProcessWakeups(): Long? = runCatching {
        val samples = File("/proc/self/task").listFiles().orEmpty().mapNotNull { task ->
            runCatching {
                File(task, "sched").useLines { lines ->
                    lines.firstOrNull { it.trimStart().startsWith("nr_wakeups") }
                        ?.substringAfter(':')?.trim()?.toLongOrNull()
                }
            }.getOrNull()
        }
        samples.takeIf { it.isNotEmpty() }?.sum()
    }.getOrNull()

    private fun metricsDelta(before: CanvasPerformanceSnapshot, after: CanvasPerformanceSnapshot): Map<String, Any> {
        val beforeMap = before.asMap()
        return after.asMap().mapValues { (key, value) ->
            val old = beforeMap[key]
            if (value is Long && old is Long && !key.startsWith("pdfQuality")) value - old else value
        }
    }

    private class FrameProbe {
        private val intervalsMs = mutableListOf<Double>()
        private var running = false
        private var previousNanos = 0L
        private val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                if (previousNanos != 0L) intervalsMs += (frameTimeNanos - previousNanos) / 1_000_000.0
                previousNanos = frameTimeNanos
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun start() {
            if (running) return
            running = true
            previousNanos = 0L
            Choreographer.getInstance().postFrameCallback(callback)
        }

        fun stop(): List<Double> {
            running = false
            Choreographer.getInstance().removeFrameCallback(callback)
            return intervalsMs.toList()
        }
    }

    private fun percentile(values: List<Double>, percentile: Double): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * percentile).roundToInt().coerceIn(0, sorted.lastIndex)]
    }

    private fun requestRefreshRate(targetRefreshHz: Float?) {
        if (targetRefreshHz == null) return
        val mode = display?.supportedModes?.minByOrNull { kotlin.math.abs(it.refreshRate - targetRefreshHz) } ?: return
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = mode.modeId
            preferredRefreshRate = mode.refreshRate
        }
    }

    private fun event(name: String, values: Map<String, Any?>) {
        val payload = JSONObject()
            .put("runId", runId)
            .put("step", "profile-canvas-performance")
            .put("event", name)
            .put("iteration", iteration)
            .put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
        values.forEach { (key, value) -> payload.put(key, JSONObject.wrap(value)) }
        Log.i(LOG_TAG, payload.toString())
    }

    private fun elapsedMs(startNanos: Long): Double =
        (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0

    private suspend fun withTimeoutResult(timeoutMs: Long, block: suspend () -> Unit): Boolean {
        return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { block(); true } ?: false
    }

    private companion object {
        /** Workload field kept so judges can tell builds apart; "enabled"/"disabled-for-measurement" were Phase 9 stage B. */
        const val PDF_BASE_MODE = "deleted"
        const val EXTRA_RUN_ID = "runId"
        const val EXTRA_ITERATION = "iteration"
        const val EXTRA_TARGET_REFRESH_HZ = "targetRefreshHz"
        const val EXTRA_RESUME_EXISTING = "resumeExisting"
        const val LOG_TAG = "LavaProfileCanvas"
        val STROKE_COUNTS = intArrayOf(1_000, 10_000, 50_000)
        val PDF_PAGE_COUNTS = intArrayOf(100, 300, 1_000)
        const val APPEND_STROKE_COUNT = 12
        const val STROKES_PER_PAGE = 500
        // Phase 7 §17.2 R2: dense ink on every page of the 24-page joint PDF.
        const val DENSE_PAGES_STROKES_PER_PAGE = 2_500
        const val IDLE_HOLD_MS = 11_500L
        // Phase 8B first-edit: fixed gap after the open's HIGH settles (registered in the 8B record).
        const val FIRST_EDIT_DELAY_AFTER_OPEN_MS = 500L
        // Phase 8C continuous-erase-v1 (8C record §3.3).
        const val CONTINUOUS_ERASE_TRAJECTORY = "input-v1:continuous-erase-v1"
        const val CONTINUOUS_ERASE_HALF_MOVES = 30
        /** Fraction of the writable page width the gesture travels before turning back. */
        const val CONTINUOUS_ERASE_SPAN = 0.5f
        /** Each gesture's line moves down by this fraction of the writable page height. */
        const val CONTINUOUS_ERASE_ROW_STEP = 0.05f
        /** Before 8C §3.6 one gesture is one undo step per hit event: DOWN plus every MOVE. */
        const val CONTINUOUS_ERASE_MAX_UNDO_STEPS = 2 * CONTINUOUS_ERASE_HALF_MOVES + 2
        /** Phase 9 cold-jump-v1: two pages 19 apart in the 24-page joint fixtures; each jump lands on a cold page. */
        val COLD_JUMP_PAGES = 2 to 21
        /** Fixed quiet time after the UI_HIDDEN dispatch so its launched evictions run before the next open. */
        const val COLD_OPEN_QUIET_MS = 300L
        const val COLD_VIEW_QUIET_MS = 500L
        /** Phase 9 §10.5 option A: bound on waiting for the cleared current view before a cold input; recorded, not forced. */
        const val COLD_INPUT_REFILL_TIMEOUT_MS = 5_000L
        const val REPAIR_TRANSITION_TIMEOUT_MS = 3_000L
        val MOTION_KINDS = setOf("motion", "motion-v2")
        // Phase 7 §17.3 A4: §4 registration. Edits run last; they change the content later samples see.
        val MOTION_V2_TRAJECTORIES = listOf("ordinary-pan", "slow-long-pan", "near-back-forth", "manual-fast-pan",
            "fling-natural", "fling-brake", "fling-reverse", "scrollbar-medium", "scrollbar-cancel", "scrollbar-extreme",
            "pinch-6.75-to10", "rebound-top", "idle-after-pan", "erase-then-long-pan", "erase-then-fast-pan")
        const val CANVAS_READY_TIMEOUT_MS = 45_000L
        const val STROKE_COMMIT_TIMEOUT_MS = 15_000L
        const val PDF_CONVERGENCE_TIMEOUT_MS = 20_000L
        const val BACKGROUND_TRANSITION_TIMEOUT_MS = 15_000L
        const val SETTLE_MS = 750L
        const val IDLE_OBSERVATION_MS = 3_000L
        const val PDF_WIDTH = 595
        const val PDF_HEIGHT = 842
        const val REQUIRED_SCENARIO_COUNT = 14
    }
}
