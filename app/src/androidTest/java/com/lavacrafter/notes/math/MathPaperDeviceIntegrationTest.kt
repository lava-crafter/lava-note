package com.lavacrafter.notes.math

import android.graphics.RectF
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.imageObjectFrameBounds
import com.lavacrafter.notes.transformImageObject
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@MediumTest
@RunWith(AndroidJUnit4::class)
class MathPaperDeviceIntegrationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun latexDoubleCalculationAndFormattingRunOnDevice() {
        assertEquals(1.0 / 3.0, evaluateMathConstant("\\frac{1}{3}")!!, 1e-14)
        assertEquals(kotlin.math.sqrt(2.0), evaluateMathConstant("\\sqrt{2}")!!, 1e-14)
        assertEquals(Math.PI, evaluateMathConstant("\\pi")!!, 1e-14)
        assertEquals(1e-7, evaluateMathConstant("1e-7")!!, 0.0)
        assertNull(evaluateMathConstant("1e9999999999"))
        assertNull(evaluateMathConstant("1e1000000"))
        assertEquals("16777217.125", editableMathDouble(16_777_217.125))
        assertEquals(16_777_217.125, parseMathCoordinate(editableMathDouble(16_777_217.125))!!.doubleValue, 0.0)
        assertNull(evaluateMathConstant("x = 1"))
        assertNull(evaluateMathInteger("2.5", minimum = 2))
        assertEquals("1.23", MathNumberFormatter.format(1.23001, 2))
        assertEquals("0", MathNumberFormatter.format(-0.00001, 2))

        val first = MathLine(
            start = MathPoint(0.0, 0.0),
            end = MathPoint(1.0, 1.0),
        )
        val second = MathLine(
            start = MathPoint(0.0, 1e-8),
            end = MathPoint(1.0, 1.0 + 2e-8),
        )
        val intersection = lineIntersection(first, second)
        assertNotNull(intersection)
        assertEquals(-1.0, intersection!!.x.toDouble(), 1e-5)

        val roots = rootPointsInRangeDouble(
            start = -2.0,
            end = 2.0,
            valueTolerance = 1e-12,
            rootTolerance = 1e-14,
            minSamples = 64,
            maxSamples = 256,
            residual = { x -> (x - 1.0 / 3.0) * (x - 1.0 / 3.0) },
            pointAt = { x -> MathPoint(x, 0.0) },
        )
        assertTrue(roots.any { kotlin.math.abs(it.x.toDouble() - 1.0 / 3.0) < 1e-6 })

        val graph = GeoObject.FunctionGraph("0", domainStart = 0.0, domainEnd = 1.0)
        val disjointGraph = GeoObject.FunctionGraph("x - 5", domainStart = 10.0, domainEnd = 11.0)
        assertNull(nearestIntersection(listOf(graph, disjointGraph), MathPoint(5.0, 0.0)))
        val disjointSegment = GeoObject.LineSegment(
            startX = 10.0,
            startY = -1.0,
            endX = 10.0,
            endY = 1.0,
        )
        assertNull(nearestIntersection(listOf(graph, disjointSegment), MathPoint(10.0, 0.0)))

        val endpointLine = disjointSegment.copy(startX = 1.0, endX = 1.0)
        assertNotNull(nearestIntersection(listOf(graph, endpointLine), MathPoint(1.0, 0.0)))
        val touchingGraph = GeoObject.FunctionGraph("0", domainStart = 1.0, domainEnd = 2.0)
        assertNotNull(nearestIntersection(listOf(graph, touchingGraph), MathPoint(1.0, 0.0)))
        val endpointCircle = GeoObject.Circle(centerX = 2.0, centerY = 0.0, radius = 1.0)
        assertNotNull(nearestIntersection(listOf(graph, endpointCircle), MathPoint(1.0, 0.0)))
        val outsideLine = endpointLine.copy(startX = 1.0001, endX = 1.0001)
        assertNull(nearestIntersection(listOf(graph, outsideLine), MathPoint(1.0001, 0.0)))
    }

    @Test
    fun preciseV7SnapshotDualWriteRoundTripsOnDevice() {
        val exactX = 16_777_217.125
        val exactY = -16_777_217.875
        val dependency = MathEditorRequest(
            operation = MathEditorOperation.POINT,
            center = MathPoint(0.0, 0.0),
            point = MathPoint(exactX, exactY),
            colorArgb = 0xFF7B1FA2.toInt(),
        ).toDependencySpec(77L, emptyList())
        val widget = MathWidget(
            id = 19L,
            bounds = RectF(0f, 0f, 100f, 100f),
            geoObjects = listOf(
                GeoObject.Point(
                    x = exactX,
                    y = exactY,
                    color = 0xFF7B1FA2.toInt(),
                ),
            ),
            dependency = dependency,
            rotationDegrees = 37.5f,
        )
        val snapshot = MathSnapshot(widgets = listOf(widget.toSnapshot()))
        assertEquals(7, snapshot.version)
        assertTrue(snapshot.widgets.single().geoObjects.isNotEmpty())
        assertTrue(snapshot.widgets.single().preciseGeoObjects.isNotEmpty())
        assertNotNull(snapshot.widgets.single().dependency)
        assertNotNull(snapshot.widgets.single().preciseDependency)

        val restored = snapshot.widgets.single().toMathWidget()
        val restoredPoint = restored.geoObjects.single() as GeoObject.Point
        assertEquals(exactX, restoredPoint.x, 0.0)
        assertEquals(exactY, restoredPoint.y, 0.0)
        assertEquals(exactX, restored.dependency!!.pointX!!, 0.0)
        assertEquals(0xFF7B1FA2.toInt(), restored.dependency!!.colorArgb)
        assertEquals(37.5f, restored.rotationDegrees, 0f)
    }

    @Test
    fun mathPreferencesClampAndPersistOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = AppPreferences(context)
        val originalDecimalPlaces = preferences.mathDecimalPlaces.first()
        val originalColor = preferences.lastMathElementColor.first()
        try {
            preferences.setMathDecimalPlaces(99)
            assertEquals(10, AppPreferences(context).mathDecimalPlaces.first())
            preferences.setMathDecimalPlaces(-3)
            assertEquals(0, AppPreferences(context).mathDecimalPlaces.first())

            preferences.setLastMathElementColor(0x00123456)
            assertEquals(0xFF123456.toInt(), AppPreferences(context).lastMathElementColor.first())
        } finally {
            preferences.setMathDecimalPlaces(originalDecimalPlaces)
            preferences.setLastMathElementColor(originalColor)
        }
    }

    @Test
    fun customMathColorPickerUpdatesOpaqueColorOnDevice() {
        var selectedColor by mutableStateOf(0xFF112233.toInt())
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                MathElementColorPicker(
                    colorArgb = selectedColor,
                    onColorChange = { selectedColor = it },
                    presets = listOf(0xFF112233.toInt(), 0xFF445566.toInt()),
                )
            }
        }

        composeRule.onNodeWithText("#112233").performTextReplacement("#3f7ad8")
        composeRule.runOnIdle {
            assertEquals(0xFF3F7AD8.toInt(), selectedColor)
        }
    }

    @Test
    fun pageReplacementCancelsOldGestureAndUsesStableWidgetIdOnDevice() {
        var widgets = listOf(
            MathWidget(
                id = 101L,
                bounds = RectF(0f, 0f, 100f, 80f),
                interactionMode = MathWidgetInteractionMode.EMBED,
                storageRole = MathWidgetStorageRole.EMBED,
            ),
        )
        var focusedWidgetId: Long? = null
        val router = MathTouchRouter(
            widgetsProvider = { widgets },
            updateWidget = { _, _ -> },
            screenToDocument = { x, y -> Offset(x, y) },
            frameHandleRadiusPx = 12f,
            onFocusedWidgetChanged = { focusedWidgetId = it },
        )

        fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f).let { event ->
            try {
            assertTrue(router.onTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        assertEquals(101L, focusedWidgetId)

        router.cancelInteraction()
        widgets = listOf(widgets.single().copy(id = 202L))
        assertNull(focusedWidgetId)

        fingerEvent(MotionEvent.ACTION_DOWN, 25f, 20f).let { event ->
            try {
                assertTrue(router.onTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        assertEquals(202L, focusedWidgetId)
    }

    @Test
    fun rotatedMathEmbedRendersItsExistingMathContentOnDevice() = kotlinx.coroutines.runBlocking {
        val bitmap = Bitmap.createBitmap(500, 500, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val widget = MathWidget(
            id = 301L,
            bounds = RectF(100f, 150f, 400f, 350f),
            contentViewport = RectF(-4f, -4f, 4f, 4f),
            geoObjects = listOf(
                GeoObject.FunctionGraph("x * x - 2", domainStart = -3.0, domainEnd = 3.0),
                GeoObject.LineSegment(-3.0, 0.0, 3.0, 0.0),
                GeoObject.Point(kotlin.math.sqrt(2.0), 0.0),
            ),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            rotationDegrees = 135f,
        )

        MathWidgetRenderer(preparedFunctions = com.lavacrafter.notes.math.compute.MathFunctionPreparer(InstrumentationRegistry.getInstrumentation().targetContext).prepare(listOf(widget))).draw(
            canvas = Canvas(bitmap),
            widget = widget,
            viewport = RectF(75f, 230f, 95f, 270f),
            zoom = 1f,
            showWidgetChrome = false,
        )

        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue(pixels.count { it != Color.WHITE } > 100)
        bitmap.recycle()
    }

    @Test
    fun embedMeasurementPanelUsesDocumentTransformAndPermanentOnlyPolicy() {
        val graph = GeoObject.FunctionGraph("x", domainStart = -1.0, domainEnd = 1.0)
        val source = MathEmbedDisplaySource(
            widgetId = 351L,
            geoObjects = listOf(graph),
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
            showMeasurements = true,
        )
        val embed = MathWidget(
            id = 352L,
            bounds = RectF(200f, 200f, 500f, 500f),
            contentViewport = RectF(-4f, -4f, 4f, 4f),
            geoObjects = listOf(graph),
            measurementDisplayMode = MathMeasurementDisplayMode.OFF,
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            embedDisplaySources = listOf(source),
        )

        fun renderedPixels(widget: MathWidget, selected: Boolean): Pair<Int, Int> {
            val bitmap = Bitmap.createBitmap(700, 700, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            MathWidgetRenderer().drawChrome(
                canvas = Canvas(bitmap),
                widget = widget,
                viewport = RectF(0f, 0f, 700f, 700f),
                zoom = 1f,
                selected = selected,
                showWidgetChrome = false,
            )
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val insideEmbed = pixels.indices.count { index ->
                val x = index % bitmap.width
                val y = index / bitmap.width
                x in 190..510 && y in 190..510 && pixels[index] != Color.WHITE
            }
            val nearDocumentOrigin = pixels.indices.count { index ->
                val x = index % bitmap.width
                val y = index / bitmap.width
                x < 150 && y < 150 && pixels[index] != Color.WHITE
            }
            bitmap.recycle()
            return insideEmbed to nearDocumentOrigin
        }

        val alwaysOnPixels = renderedPixels(embed, selected = false)
        assertTrue(alwaysOnPixels.first > 0)
        assertEquals(0, alwaysOnPixels.second)

        val hoverEmbed = embed.copy(
            embedDisplaySources = listOf(
                source.copy(measurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY),
            ),
        )
        assertEquals(0 to 0, renderedPixels(hoverEmbed, selected = true))

        val directHoverWidget = embed.copy(
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            interactionMode = MathWidgetInteractionMode.FUNCTION,
            measurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY,
            embedDisplaySources = emptyList(),
        )
        assertTrue(renderedPixels(directHoverWidget, selected = true).first > 0)
    }

    @Test
    fun embedUsesPerSourceAlwaysOnFunctionLabelsAndClipsThemOffscreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val function = GeoObject.FunctionGraph("x", "x")
        val embed = MathWidget(
            id = 401L,
            bounds = RectF(100f, 100f, 400f, 400f),
            contentViewport = RectF(-4f, -4f, 4f, 4f),
            geoObjects = listOf(function),
            measurementDisplayMode = MathMeasurementDisplayMode.OFF,
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            embedDisplaySources = listOf(
                MathEmbedDisplaySource(
                    widgetId = 402L,
                    geoObjects = listOf(function),
                    measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
                    showMeasurements = true,
                ),
            ),
        )

        fun renderedPixelCount(
            widget: MathWidget,
            selected: Boolean = false,
            includePixel: (Int, Int) -> Boolean = { _, _ -> true },
        ): Int {
            val bitmap = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            val functions = kotlinx.coroutines.runBlocking {
                com.lavacrafter.notes.math.compute.MathFunctionPreparer(context).prepareDemands(
                    com.lavacrafter.notes.math.compute.functionDemands(listOf(widget), RectF(0f, 0f, 800f, 800f), 1f))
            }
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                MathOverlayView(context).apply {
                    layout(0, 0, 800, 800)
                    viewportRect = RectF(0f, 0f, 800f, 800f)
                    renderWidgetBody = false
                    showWidgetChrome = false
                    mathWidgets = listOf(widget)
                    preparedFunctions = functions
                    selectedWidgetIndex = 0.takeIf { selected }
                    draw(Canvas(bitmap))
                }
            }
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val bitmapWidth = bitmap.width
            bitmap.recycle()
            return pixels.indices.count { index ->
                val x = index % bitmapWidth
                val y = index / bitmapWidth
                includePixel(x, y) && pixels[index] != Color.WHITE
            }
        }

        assertTrue(renderedPixelCount(embed) > 0)
        assertEquals(0, renderedPixelCount(embed.copy(bounds = RectF(900f, 900f, 1200f, 1200f))))
        assertEquals(
            0,
            renderedPixelCount(
                embed.copy(
                    embedDisplaySources = embed.embedDisplaySources.map {
                        it.copy(measurementDisplayMode = MathMeasurementDisplayMode.OFF)
                    },
                ),
            ),
        )
        val hoverOnlyEmbed = embed.copy(
            embedDisplaySources = embed.embedDisplaySources.map {
                it.copy(measurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY)
            },
        )
        assertEquals(0, renderedPixelCount(hoverOnlyEmbed, selected = true))

        val croppedObjects = listOf(
            GeoObject.Point(8.0, 0.0),
            GeoObject.LineSegment(7.0, -1.0, 9.0, 1.0),
            GeoObject.Circle(8.0, 0.0, 1.0),
            GeoObject.FunctionGraph("5", "x"),
        )
        val croppedSource = MathEmbedDisplaySource(
            widgetId = 403L,
            geoObjects = croppedObjects,
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
            showMeasurements = true,
        )
        val croppedEmbed = embed.copy(
            geoObjects = croppedObjects,
            embedDisplaySources = listOf(croppedSource),
        )
        assertEquals(0, renderedPixelCount(croppedEmbed))
        assertEquals(0, renderedPixelCount(croppedEmbed.copy(rotationDegrees = 37f)))

        val disjointDomainGraph = GeoObject.FunctionGraph(
            expression = "0",
            domainStart = 10.0,
            domainEnd = 20.0,
        )
        val disjointDomainSource = croppedSource.copy(geoObjects = listOf(disjointDomainGraph))
        val boundedDisjointDomainEmbed = embed.copy(
            geoObjects = listOf(disjointDomainGraph),
            embedDisplaySources = listOf(disjointDomainSource),
        )
        assertEquals(0, renderedPixelCount(boundedDisjointDomainEmbed))

        val outsideBoundsFunction = MathWidget(
            id = 404L,
            bounds = RectF(100f, 100f, 200f, 200f),
            contentViewport = RectF(-1f, -1f, 1f, 1f),
            geoObjects = listOf(disjointDomainGraph),
            backgroundColor = Color.TRANSPARENT,
            gridVisible = false,
            axisVisible = false,
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON,
            interactionMode = MathWidgetInteractionMode.FUNCTION,
        )
        assertTrue(renderedPixelCount(outsideBoundsFunction) { x, _ -> x > 250 } > 0)
        assertTrue(
            renderedPixelCount(
                outsideBoundsFunction.copy(measurementDisplayMode = MathMeasurementDisplayMode.HOVER_TAP_ONLY),
                selected = true,
            ) { x, _ -> x > 250 } > 0,
        )

        val unitLine = GeoObject.LineSegment(0.0, 0.0, 1.0, 0.0)
        val unitCircle = GeoObject.Circle(0.0, 0.0, 1.0)
        assertEquals(1.0, unitLine.labelLength(), 0.0)
        assertEquals(1.0, unitCircle.labelRadius(), 0.0)
    }

    @Test
    fun mixedSelectionImageCenterRotatesAroundGroupCenterOnDevice() {
        val image = ImageObjectData(
            id = 501L,
            pageIndex = 0,
            sourcePath = "images/device-test.webp",
            xOnPage = 240f,
            yOnPage = 180f,
            width = 40f,
            height = 20f,
        )

        val rotated = transformImageObject(
            imageObject = image,
            startBounds = SelectionBounds(100f, 100f, 300f, 300f),
            transform = SelectionTransform(rotationDegrees = 90f),
            pageLayout = null,
        )
        val rotatedBounds = requireNotNull(imageObjectFrameBounds(rotated, null))

        assertEquals(210f, rotatedBounds.centerX, 0.001f)
        assertEquals(260f, rotatedBounds.centerY, 0.001f)
        assertEquals(90f, rotated.rotationDegrees, 0.001f)
    }

    private fun fingerEvent(action: Int, x: Float, y: Float): MotionEvent {
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 0.1f
        }
        return MotionEvent.obtain(
            0L,
            16L,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
    }
}
