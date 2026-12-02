// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.workspace.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real math page fills in exact values itself, saves them, and shows exact labels on screen. */
@RunWith(AndroidJUnit4::class)
class MathExactLabelsScreenDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun keepTestWindowVisible() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                compose.activity.setShowWhenLocked(true); compose.activity.setTurnScreenOn(true)
            }
            compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @Test fun mathPageComputesSavesAndShowsExactLabels() {
        val raws = listOf("1/3+1/6", "\\pi", "\\sqrt{8}", "0")
        val calculations = runBlocking { MathInputClient(context).evaluate(raws, 0) }
        val typed = raws.zip(calculations).associate { (raw, c) -> raw to MathScalarInput(raw, c.approximation!!.toDouble(), c.json().toString()) }
        val repository = NoteContentRepository(context, StrokeManager())
        val noteId = System.currentTimeMillis()
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }
        fun onPage(widget: MathWidget, id: Long) = normalizeMathWorkspaceWidget(widget).copy(id = id, workspaceId = page.workspaceId,
            workspacePageId = page.workspacePageId, measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
        val point = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(typed.getValue("1/3+1/6").projection, typed.getValue("\\pi").projection), label = "A",
            scalarInputs = mapOf("pointX" to typed.getValue("1/3+1/6"), "pointY" to typed.getValue("\\pi"))), emptyList(), solver = PureGeometryOnly).single(), 1)
        val circle = onPage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0),
            circleCenter = MathPoint(0.0, 0.0), circleRadius = typed.getValue("\\sqrt{8}").projection, label = "C",
            scalarInputs = mapOf("circleRadius" to typed.getValue("\\sqrt{8}"), "circleCenterX" to typed.getValue("0"),
                "circleCenterY" to typed.getValue("0"))), emptyList(), solver = PureGeometryOnly).single(), 2)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(point, circle)) }
        assertNull(runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
            .first { it.id == 2L }.geoObjects.single().exactValue("area"))

        val store = MathPageStateStore(repository, WorkspaceRepository(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().workspaceDao()))
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                MathPageScreen(noteId, page.workspaceId, page.workspacePageId, repository, store, AppPreferences(context),
                    null, {}, {}, {}, manageWindowExperience = false)
            }
        }
        // The page computes the circle's exact measurements in the plugin and saves them as caches.
        compose.waitUntil(30_000) {
            runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
                .firstOrNull { it.id == 2L }?.geoObjects?.single()?.exactValue("area")?.exactDisplayText() == "8π"
        }
        val saved = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }.associateBy { it.id }
        assertEquals("1/2", saved.getValue(1).geoObjects.single().exactValue("x")!!.exactDisplayText())
        assertEquals("π", saved.getValue(1).geoObjects.single().exactValue("y")!!.exactDisplayText())
        assertEquals("2√2", saved.getValue(2).geoObjects.single().exactValue("radius")!!.exactDisplayText())
        compose.waitForIdle()
        Thread.sleep(500)
        val out = File(context.getExternalFilesDir(null), "math-exact-labels").apply { mkdirs() }
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        try { File(out, "screen.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
    }
}
