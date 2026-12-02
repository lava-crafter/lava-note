// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.*
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import android.util.Size
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.canvas.scene.*
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.math.compute.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MathLiveFunctionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var overlay: MathOverlayView? = null
    private var content: CanvasDocumentContentView? = null
    private var completed: MathLiveFunctions? = null
    private var widgets by mutableStateOf(listOf(widget()))
    private var viewport by mutableStateOf(RectF(0f, 0f, 600f, 600f))
    private var zoom by mutableStateOf(1f)

    private fun widget(raw: String = "y=\\sqrt[3]{x}", expression: String = "x^(1/3)") = MathWidget(
        id = 781, bounds = RectF(100f, 100f, 400f, 400f), contentViewport = RectF(-4f, -4f, 4f, 4f),
        geoObjects = listOf(GeoObject.FunctionGraph(expression, rawInput = raw, color = Color.RED,
            metadata = MathObjectMetadata("r1-object", sourceId = "r1-source"))),
        backgroundColor = Color.TRANSPARENT, gridVisible = false, axisVisible = false, showMeasurements = false,
        interactionMode = MathWidgetInteractionMode.FUNCTION)

    private fun install() {
        compose.setContent {
            val live = rememberMathPreparedFunctions(widgets, viewport, zoom)
            val message = live.message(context)
            SideEffect { completed = live }
            Box {
                AndroidView(modifier = Modifier.fillMaxSize(), factory = { MathOverlayView(it).also { view -> overlay = view } }, update = { view ->
                    view.mathWidgets = widgets; view.viewportRect = viewport
                    view.viewportTransform = CanvasViewportTransform(zoom, 0f, 0f)
                    view.preparedFunctions = live.functions; view.functionsStale = live.pending || live.failed
                    view.functionStatusText = message; view.showWidgetChrome = false
                })
                AndroidView(modifier = Modifier.fillMaxSize(), factory = { CanvasDocumentContentView(it).also { view -> content = view } }, update = { view ->
                    val scene = CanvasSceneCoordinator().snapshot(CanvasSceneInput(1, "r1", DrawingData(), 1, 1,
                        CanvasConfig(), Size(600, 600), null, 0f, emptyList(), emptyList(), widgets, null,
                        CanvasViewportTransform(zoom, 0f, 0f), viewport, false))
                    view.applyScene(scene); view.setVisibleDocumentRect(viewport)
                    view.setPreparedFunctions(live.functions, live.pending || live.failed, message)
                })
            }
        }
        ready()
    }
    private fun ready() {
        compose.waitForIdle()
        compose.waitUntil(25_000) { completed?.let { state -> !state.pending && !state.failed &&
            widgets.all { w -> w.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().all { state.functions.geometryFor(w, it) != null } } } == true }
    }
    private fun graph(widget: MathWidget = widgets.single()) = widget.geoObjects.single() as GeoObject.FunctionGraph
    private fun picker() = MathTouchRouter({ widgets }, { _, _ -> }, { x, y -> Offset(x/zoom, y/zoom) },
        hitRadiusPx = .05f, displayScaleProvider = { zoom }, functionGeometryProvider = { overlay?.preparedFunctions })

    private fun redAt(point: Offset, name: String) {
        compose.runOnIdle {
            for ((label, view) in listOf("workspace" to overlay!!, "embed" to content!!)) {
                val bitmap = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.WHITE); view.layout(0, 0, 600, 600); view.draw(Canvas(bitmap))
                    val x = (point.x * zoom).toInt(); val y = (point.y * zoom).toInt()
                    assertTrue("$name $label must draw the Core reference", (y-3..y+3).any { py -> (x-3..x+3).any { px ->
                        bitmap.getPixel(px, py).let { Color.red(it) > 180 && Color.green(it) < 100 && Color.blue(it) < 100 }
                    } })
                    val directory = File(context.getExternalFilesDir(null), "math-r1-live").apply { mkdirs() }
                    File(directory, "$name-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { bitmap.recycle() }
            }
        }
    }
    @Test fun liveWorkspaceAndCanvasShareCoreGeometryAndPickNegativeRealRoots() {
        install()
        val point = widgets.single().contentToDocument(Offset(-3.375f, -1.5f))
        compose.waitForIdle()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).waitForIdle(2_000)
        val location = IntArray(2)
        compose.runOnIdle { content!!.getLocationOnScreen(location) }
        val screen = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            val x = (location[0] + point.x).toInt(); val y = (location[1] + point.y).toInt()
            val directory = File(context.getExternalFilesDir(null), "math-r1-live").apply { mkdirs() }
            File(directory, "real-root-screen.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("The API24 screen must show the Core curve", (y-3..y+3).any { py -> (x-3..x+3).any { px ->
                screen.getPixel(px, py).let { Color.red(it) > 180 && Color.green(it) < 100 && Color.blue(it) < 100 }
            } })
        } finally { screen.recycle() }
        redAt(point, "real-root")
        compose.runOnIdle {
            assertSame(overlay!!.preparedFunctions, content!!.preparedFunctions)
            assertNotNull(picker().pickTargetAt(point))
            assertNotNull(completed!!.functions.labelPoint(widgets.single(), graph(), RectF(-4f, -4f, 4f, 4f)))
            assertTrue(File(context.cacheDir, "math-compute").listFiles().orEmpty().none { it.name.endsWith(".pending") })
        }
    }
    @Test fun functionGeometryOutsideTheStoredFrameRemainsDrawableAndPickable() {
        widgets = listOf(widget("y=x", "x"))
        install()
        val point = widgets.single().contentToDocument(Offset(6f, 6f))
        redAt(point, "outside-frame")
        compose.runOnIdle { assertNotNull(picker().pickTargetAt(point)) }
    }
    @Test fun repeatedEmbedsKeepTheirOwnPlacementWhenOneMoves() {
        val first = widget().copy(storageRole = MathWidgetStorageRole.EMBED,
            interactionMode = MathWidgetInteractionMode.EMBED)
        val second = first.copy(id = 782, bounds = RectF(280f, 100f, 580f, 400f))
        widgets = listOf(first, second)
        install()
        redAt(first.contentToDocument(Offset(-3.375f, -1.5f)), "repeated-first")
        redAt(second.contentToDocument(Offset(-3.375f, -1.5f)), "repeated-second")
        compose.runOnIdle {
            assertEquals(2, completed!!.functions.functionCount)
            widgets = listOf(first.copy(bounds = RectF(100f, 180f, 400f, 480f)), second)
        }
        ready()
        redAt(widgets.first().contentToDocument(Offset(-3.375f, -1.5f)), "moved-first")
        redAt(second.contentToDocument(Offset(-3.375f, -1.5f)), "stationary-second")
    }
    @Test fun failuresAndRapidEditsCannotReplaceTheLastRequestedCurve() {
        install()
        compose.runOnIdle { widgets = listOf(widget("y=unknown(x)", "unknown(x)")) }
        compose.waitUntil(20_000) { completed?.failed == true }
        compose.runOnIdle {
            assertNull(completed!!.functions.geometryFor(widgets.single(), graph()))
            widgets = listOf(widget("y=x*x", "x*x"))
        }
        compose.runOnIdle { widgets = listOf(widget("y=2*x", "2*x")); zoom = 1.4f; viewport = RectF(5f, 5f, 595f, 595f) }
        ready()
        val point = widgets.single().contentToDocument(Offset(-1f, -2f))
        redAt(point, "latest-input")
        compose.runOnIdle {
            assertEquals("y=2*x", graph().rawInput)
            assertNotNull(picker().pickTargetAt(point))
        }
    }
    @Test fun unsampledHolesDoNotHitAndRotatedVerticalEmbedsRenderCurrentGeometry() {
        widgets = listOf(widget("y=(9*x^2-1)/(3*x-1)", "(9*x^2-1)/(3*x-1)"))
        install()
        compose.runOnIdle {
            val hole = widgets.single().contentToDocument(Offset(1f/3, 2f))
            assertNull(picker().pickTargetAt(hole))
            val source = widget("x=\\sqrt[3]{y}", "y^(1/3)")
            widgets = listOf(source.copy(rotationDegrees = 37f, storageRole = MathWidgetStorageRole.EMBED,
                interactionMode = MathWidgetInteractionMode.EMBED,
                geoObjects = listOf(graph(source).copy(variableName = "y", orientation = GraphOrientation.X_OF_Y))))
        }
        ready()
        redAt(widgets.single().contentToDocument(Offset(-1.5f, -3.375f)), "rotated-x-of-y")
    }
}
