package com.lavacrafter.notes.math

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.workspace.WorkspaceRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * R2-3: the six exact examples from the real creation form, through the real math page (which
 * computes exact values in the plugin and saves them), a fresh reopen, and an embed exported as
 * cold preview PNG and PDF with always-on labels. Approximate and rejected inputs are checked too.
 */
@RunWith(AndroidJUnit4::class)
class MathExactSixExamplesDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val out by lazy { File(context.getExternalFilesDir(null), "math-exact-six").apply { mkdirs() } }
    private fun label(id: Int) = context.getString(id)

    @Before fun keepTestWindowVisible() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                compose.activity.setShowWhenLocked(true); compose.activity.setTurnScreenOn(true)
            }
            compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun labels(widget: MathWidget) = widget.measurements().associate { it.label.substringAfter('.') to it.formattedValue(4) }
    private fun screenshot(name: String) {
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        try { File(out, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
    }

    @Test fun sixExamplesFromTheCreationFormStayExactThroughPageReopenAndExport() {
        // 1. Real creation form: raw text typed into the fields, computed by Core before Add is enabled.
        var request by mutableStateOf(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0)))
        var draft by mutableStateOf<MathEditorDraft?>(null)
        var round by mutableIntStateOf(0)
        var created: List<MathWidget> = emptyList()
        val repository = NoteContentRepository(context, StrokeManager())
        val store = MathPageStateStore(repository, WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao()))
        var shownPage by mutableStateOf<Pair<Long, MathWorkspacePageData>?>(null)
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            val target = shownPage
            if (target != null) {
                MathPageScreen(target.first, target.second.workspaceId, target.second.workspacePageId, repository, store, AppPreferences(context),
                    null, {}, {}, {}, manageWindowExperience = false)
            } else key(round) {
                MathEditorDialog(true, request, emptyList(), onDismiss = {}, onRequestChange = { request = it },
                    onCreateWidgets = { created = it }, retainedDraft = draft, onDraftChange = { draft = it })
            }
        } }
        fun start(next: MathEditorRequest) { created = emptyList(); draft = null; request = next; round++; compose.waitForIdle() }
        fun waitAddEnabled() = compose.waitUntil(20_000) {
            runCatching { compose.onNodeWithText(label(R.string.math_add_to_page)).assertIsEnabled(); true }.getOrDefault(false)
        }
        fun create(next: MathEditorRequest, vararg fields: Pair<Int, String>): MathWidget {
            start(next)
            fields.forEach { (field, text) -> compose.onNodeWithText(label(field)).performTextReplacement(text) }
            try { waitAddEnabled() } catch (e: Throwable) {
                screenshot("form-stuck-${next.label}.png")
                throw AssertionError("Add not enabled for ${next.label}: ready=${request.numericInputsReady} point=${request.point} inputs=${request.scalarInputs.mapValues { it.value.raw }}", e)
            }
            compose.onNodeWithText(label(R.string.math_add_to_page)).performScrollTo().performClick()
            compose.waitUntil(5_000) { created.isNotEmpty() }
            return created.single()
        }
        fun point(name: String, x: String, y: String) = create(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(0.0, 0.0), label = name, measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON),
            R.string.math_x to x, R.string.math_y to y)

        // Rejected input: undefined result, nothing can be added.
        start(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(0.0, 0.0)))
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("1/0")
        compose.waitUntil(20_000) { runCatching { compose.onNodeWithText(label(R.string.math_result_undefined)).assertExists(); true }.getOrDefault(false) }
        compose.onNodeWithText(label(R.string.math_add_to_page)).assertIsNotEnabled()
        screenshot("form-undefined.png")
        // Beyond the document coordinate range (±1e8): rejected, never silently rounded.
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("9007199254740993+1")
        compose.waitForIdle(); Thread.sleep(1_000)
        compose.onNodeWithText(label(R.string.math_add_to_page)).assertIsNotEnabled()

        // Beyond Double integer precision: both terms are 9007199254740992 as Doubles, so only exact arithmetic gives 1.
        val a = point("A", "1/3+1/6", "9007199254740993-9007199254740992")
        val b = point("B", "sin(pi/6)", "pi")
        val c = point("C", "sqrt(2)", "0")
        val d = point("D", "0.1", "0")
        val circle = create(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0), circleCenter = MathPoint(0.0, 0.0),
            circleRadius = 1.0, label = "K", measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON),
            R.string.math_radius_value to "sqrt(8)")
        screenshot("form-circle.png")
        compose.runOnIdle {
            val raw = b.dependency!!.scalarInputs
            assertEquals("sin(pi/6)", raw.getValue("pointX").raw)
            assertEquals(MathCalculationStatus.EXACT, raw.getValue("pointX").calculation()!!.status)
            assertEquals(MathCalculationStatus.APPROXIMATE, d.dependency!!.scalarInputs.getValue("pointX").calculation()!!.status)
            assertEquals(1.0, (a.geoObjects.single() as GeoObject.Point).y, 0.0)
            assertEquals("1", a.dependency!!.scalarInputs.getValue("pointY").calculation()!!.value!!.plainText())
        }

        // 2. On a real workspace page, with a midpoint constructed from B and C.
        val noteId = System.currentTimeMillis()
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        fun onPage(widget: MathWidget, id: Long) = normalizeMathWorkspaceWidget(widget).copy(id = id, workspaceId = page.workspaceId,
            workspacePageId = page.workspacePageId)
        val typed = listOf(a, b, c, d, circle).mapIndexed { index, widget -> onPage(widget, index + 1L) }
        val midpoint = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0),
            guess = MathPoint(1.0, 1.5), selectedWidgetIds = listOf(2L, 3L), label = "M",
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON), typed, solver = PureGeometryOnly).single(), 6)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, typed + midpoint) }
        // The form is replaced by the real math page, which computes and saves the exact values itself.
        compose.runOnIdle { shownPage = noteId to page }
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }.associateBy { it.id }
        compose.waitUntil(30_000) {
            val now = saved()
            now[6]?.geoObjects?.single()?.exactValue("y")?.exactDisplayText() == "π/2" &&
                now[5]?.geoObjects?.single()?.exactValue("area")?.exactDisplayText() == "8π" &&
                now[4]?.geoObjects?.single()?.exactValue("x")?.status == MathCalculationStatus.APPROXIMATE
        }
        compose.waitForIdle(); Thread.sleep(500)
        screenshot("page.png")

        // 3. Reopen from storage with a fresh repository: every value is still exact or marked approximate.
        val reopened = runBlocking { NoteContentRepository(context, StrokeManager()).loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
            .sortedBy { it.id }
        val byId = reopened.associateBy { it.id }
        assertEquals("1/2", labels(byId.getValue(1))["A.x"])
        assertEquals("1", labels(byId.getValue(1))["A.y"])
        assertEquals("1/2", labels(byId.getValue(2))["B.x"])
        assertEquals("π", labels(byId.getValue(2))["B.y"])
        assertEquals("√2", labels(byId.getValue(3))["C.x"])
        assertEquals("0", labels(byId.getValue(3))["C.y"])
        assertEquals("≈0.1", labels(byId.getValue(4))["D.x"])
        val circleLabels = labels(byId.getValue(5))
        assertEquals("2√2", circleLabels["K.radius"])
        assertEquals("4√2", circleLabels["K.diameter"])
        assertEquals("8π", circleLabels["K.area"])
        val mid = labels(byId.getValue(6))
        assertEquals("π/2", mid["M.y"])
        assertTrue(mid["M.x"]!!, mid["M.x"]!!.contains("√2") && !mid["M.x"]!!.startsWith("≈"))

        // 4. Embedded on a note page and exported: cold preview PNG and PDF draw the always-on labels.
        val notePage = PageContentData(pageId = 1, pageIndex = 0, pageSize = PageSizeData(600f, 600f))
        val embed = buildMathEmbedWidget(reopened, RectF(-3.5f, -3.5f, 3.5f, 3.5f), notePageIndex = 0,
            boundsInDocument = RectF(20f, 20f, 580f, 580f), notePageId = 1, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId)
        val unlabeled = embed.copy(embedDisplaySources = embed.embedDisplaySources.map { it.copy(measurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY) })
        val tempRoot = File(context.cacheDir, "exact-six-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val fileStore = NoteContentFileStore(context, tempRoot)
            fun preview(widgets: List<MathWidget>, name: String): Bitmap {
                val result = runBlocking { NotePreviewGenerator(context, fileStore).generate(noteId, NotePreviewContent(emptyList(), listOf(notePage), widgets)) }
                assertTrue(result.toString(), result is NotePreviewGenerationResult.Generated)
                val file = File((result as NotePreviewGenerationResult.Generated).path)
                file.copyTo(File(out, name), overwrite = true)
                return android.graphics.BitmapFactory.decodeFile(file.path)
            }
            fun pdf(widgets: List<MathWidget>, name: String): Bitmap {
                val file = File(tempRoot, "$name.pdf")
                runBlocking { NotePdfExporter(context).exportToUri(Uri.fromFile(file), noteId, DrawingData(), widgets,
                    PageLayout.build(listOf(notePage), 600f, 600f, 0f), CanvasConfig(), listOf(notePage), emptyList(), fileStore,
                    NotePdfExportOptions(listOf(0), dpi = 144),
                    pageSnapshotLoader = { spec -> DocumentPageSnapshot(spec.index, spec.pageId, notePage, mathWidgets = widgets) }) }
                file.copyTo(File(out, "$name.pdf"), overwrite = true)
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { renderer -> renderer.openPage(0).use { pdfPage ->
                        val bitmap = Bitmap.createBitmap(pdfPage.width, pdfPage.height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        return bitmap
                    } }
                }
            }
            fun differing(first: Bitmap, second: Bitmap): Int {
                assertEquals(first.width, second.width); assertEquals(first.height, second.height)
                var count = 0
                for (y in 0 until first.height step 2) for (x in 0 until first.width step 2) if (first.getPixel(x, y) != second.getPixel(x, y)) count++
                return count
            }
            // Labels are the only difference between always-on and hover-only output.
            val previewDiff = differing(preview(listOf(embed), "preview-labels.png"), preview(listOf(unlabeled), "preview-plain.png"))
            val pdfDiff = differing(pdf(listOf(embed), "pdf-labels"), pdf(listOf(unlabeled), "pdf-plain"))
            assertTrue("preview label pixels: $previewDiff", previewDiff > 200)
            assertTrue("pdf label pixels: $pdfDiff", pdfDiff > 200)
        } finally { tempRoot.deleteRecursively() }
    }
}
