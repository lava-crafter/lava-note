// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.lavacrafter.notes.R
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.data.ThemeMode
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.shortcuts.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class TaskShortcutDeviceTest {
    @get:Rule val compose = run {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val rule = androidx.test.ext.junit.rules.ActivityScenarioRule<MainActivity>(taskShortcutIntent(context).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        androidx.compose.ui.test.junit4.v2.AndroidComposeTestRule(rule) { owner ->
            var activity: MainActivity? = null
            owner.scenario.onActivity { activity = it }
            requireNotNull(activity)
        }
    }
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val container get() = (context.applicationContext as LavaNoteApplication).appContainer
    private val repo get() = container.taskRepository
    private val device get() = UiDevice.getInstance(instrumentation)
    private val suffix = UUID.randomUUID().toString().take(8)
    private val created = mutableListOf<String>()
    private lateinit var previous: TaskViewPreferences
    private var themeMode = ThemeMode.SYSTEM
    @Before fun before() = runBlocking {
        previous = container.taskViewPreferences.values.first()
        themeMode = container.appPreferences.themeMode.first()
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    @After fun after() = runBlocking {
        container.appPreferences.setThemeMode(themeMode)
        val snapshot = repo.snapshot()
        snapshot.tasks.values.filter { it.title.contains(suffix) }.forEach { repo.delete(setOf(it.id)); repo.permanentlyDelete(setOf(it.id)) }
        created.forEach { board ->
            container.taskDraftStore.recover(null, board, null)?.let { container.taskDraftStore.clear(it.sessionId, Long.MAX_VALUE) }
            if (board in repo.snapshot().boards) repo.deleteBoard(board)
        }
        previous.boards.forEach { (id, view) -> container.taskViewPreferences.setView(id, view) }
        container.taskViewPreferences.selectBoard(previous.selectedBoardId ?: repo.snapshot().roles.globalBoardId)
    }
    private suspend fun board(name: String): String = repo.createBoard("$name $suffix", TaskScopes.tags("status")).also { created += it }
    private fun open() {
        compose.runOnUiThread { taskShortcutPendingIntent(context).send() }
    }
    private fun assertBoard(name: String) {
        compose.waitUntil(15000) { compose.onAllNodesWithTag("task-board-menu").fetchSemanticsNodes().any {
            it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.any { text -> text.text == name }
        } }
        compose.onNodeWithTag("task-board-menu").assertTextContains(name)
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val dir = File(context.getExternalFilesDir(null), "ui-phase8").apply { mkdirs() }
        check(device.takeScreenshot(File(dir, "$name.png")))
    }
    @Test fun immutablePendingIntentUsesLatestBoardSortAndDeletionFallbackOnWarmStart() = runBlocking {
        val first = board("First"); val latest = board("Latest")
        val pending = taskShortcutPendingIntent(context)
        container.taskViewPreferences.selectBoard(first)
        compose.runOnUiThread { pending.send() }
        assertBoard("First $suffix")
        repo.setSort(latest, TaskSort.DUE)
        container.taskViewPreferences.selectBoard(latest)
        compose.runOnUiThread { pending.send() }
        assertBoard("Latest $suffix")
        compose.onNodeWithTag("task-sort-menu").assertTextContains(compose.activity.getString(R.string.task_browser_sort_due), substring = true)
        repo.renameBoard(latest, "Renamed $suffix")
        assertBoard("Renamed $suffix")
        capture("recent-board")
        repo.deleteBoard(latest)
        open()
        assertBoard(repo.snapshot().boards.getValue("global").name)
        Unit
    }
    @Test fun shortcutFlushesInvalidEditorDraftAndRestoresItThroughNormalNewTaskEntry() = runBlocking {
        val original = board("Draft"); val other = board("Other")
        container.taskViewPreferences.selectBoard(original); open(); assertBoard("Draft $suffix")
        compose.onNodeWithTag("task-new").performClick()
        compose.onNodeWithTag("task-editor-date").performScrollTo().performTextInput("2026-")
        compose.onNodeWithTag("task-editor-title").performScrollTo().performTextInput("Draft $suffix")
        container.taskViewPreferences.selectBoard(other); open(); assertBoard("Other $suffix")
        val draft = container.taskDraftStore.recover(null, original, null)
        assertNotNull(draft); assertEquals("2026-", draft!!.value.dueDateInput)
        container.taskViewPreferences.selectBoard(original); open(); assertBoard("Draft $suffix")
        compose.onNodeWithTag("task-new").performClick()
        compose.waitUntil(15000) { compose.onAllNodes(hasTestTag("task-editor-title") and hasText("Draft $suffix")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("task-editor-title").assertTextContains("Draft $suffix")
        compose.onNodeWithTag("task-editor-date").performScrollTo().assertTextContains("2026-")
        capture("draft-restored")
        open(); assertBoard("Draft $suffix")
        Unit
    }
    @Test fun remoteViewsUseCurrentNameAndAppTheme() = runBlocking {
        val board = board("Widget")
        container.taskViewPreferences.selectBoard(board)
        repo.renameBoard(board, "Widget renamed $suffix")
        suspend fun rendered() = withContext(Dispatchers.Main) { RecentTaskWidget.views(context).apply(context, null) }
        container.appPreferences.setThemeMode(ThemeMode.LIGHT)
        val light = rendered()
        assertEquals("Widget renamed $suffix", light.findViewById<android.widget.TextView>(R.id.task_widget_board).text.toString())
        val lightColor = light.findViewById<android.widget.TextView>(R.id.task_widget_board).currentTextColor
        container.appPreferences.setThemeMode(ThemeMode.DARK)
        val darkView = rendered()
        assertNotEquals(lightColor, darkView.findViewById<android.widget.TextView>(R.id.task_widget_board).currentTextColor)
        Unit
    }
    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }
    @Test fun systemAdditionTileClickAndPinnedWidgetClickReachLatestBoard() = runBlocking {
        val id = board("System entry")
        container.taskViewPreferences.selectBoard(id)
        val component = "${context.packageName}/com.lavacrafter.notes.tasks.shortcuts.RecentTaskTileService"
        val originalTiles = shell("settings get secure sysui_qs_tiles").trim()
        val existingWidgets = android.appwidget.AppWidgetManager.getInstance(context).getAppWidgetIds(android.content.ComponentName(context, RecentTaskWidget::class.java)).toSet()
        var widgetAdded = false
        fun confirmSystemRequest() {
            val positive = device.wait(Until.findObject(By.res("android:id/button1")), 5000)
                ?: device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?i)Add|添加|添加到主屏幕"))), 5000)
            assertNotNull("System addition confirmation was not shown", positive)
            positive!!.click(); device.waitForIdle()
        }
        try {
            compose.runOnUiThread { requestTaskTile(compose.activity) }
            if (!originalTiles.contains("RecentTaskTileService")) confirmSystemRequest()
            shell("cmd statusbar expand-settings")
            device.waitForIdle()
            capture("quick-settings")
            shell("cmd statusbar click-tile $component")
            assertBoard("System entry $suffix")
            compose.waitUntil(10000) { device.currentPackageName == context.packageName }
            compose.runOnUiThread { requestTaskWidget(compose.activity) }
            confirmSystemRequest()
            val manager = android.appwidget.AppWidgetManager.getInstance(context)
            withTimeout(10000) {
                while ((manager.getAppWidgetIds(android.content.ComponentName(context, RecentTaskWidget::class.java)).toSet() - existingWidgets).isEmpty()) delay(100)
            }
            widgetAdded = true
            device.pressHome()
            device.pressBack()
            val widget = device.wait(Until.findObject(By.text("System entry $suffix")), 10000)
            assertNotNull("Pinned widget should display the latest board", widget)
            capture("home-widget")
            widget!!.click()
            compose.waitUntil(10000) { device.currentPackageName == context.packageName }
            assertBoard("System entry $suffix")
            repo.renameBoard(id, "Updated $suffix")
            container.appPreferences.setThemeMode(if (themeMode == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK)
            device.pressHome()
            assertNotNull(device.wait(Until.findObject(By.text("Updated $suffix")), 10000))
            capture("widget-updated")
            device.findObject(By.text("Updated $suffix")).click()
            compose.waitUntil(10000) { device.currentPackageName == context.packageName }
            assertBoard("Updated $suffix")
        } finally {
            if (!originalTiles.contains("RecentTaskTileService")) shell("cmd statusbar remove-tile $component")
            if (widgetAdded) {
                device.pressHome()
                device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?:System entry|Updated) $suffix"))), 5000)?.let { widget ->
                    widget.longClick()
                    val remove = device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?i)Remove|移除|删除"))), 5000)
                    assertNotNull("Remove test widget action should be available", remove)
                    remove!!.click(); device.waitForIdle()
                }
            }
            shell("cmd statusbar collapse")
        }
        Unit
    }
}
