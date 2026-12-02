// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class TaskShortcutColdDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val container get() = (context.applicationContext as LavaNoteApplication).appContainer
    private val file get() = File(context.noBackupFilesDir, "ui-phase8-cold.json")
    @Serializable private data class Fixture(val previous: TaskViewPreferences, val id: String, val name: String, val pid: Int)
    private fun fixture() = Json.decodeFromString<Fixture>(file.readText())
    @Test fun prepare() = runBlocking {
        check(!file.exists()) { "Clean up previous cold-start fixture before preparing again" }
        val prefs = container.taskViewPreferences.values.first()
        val name = "Shortcut cold ${UUID.randomUUID().toString().take(8)}"
        val id = container.taskRepository.createBoard(name, TaskScopes.tags("status"))
        container.taskRepository.setSort(id, TaskSort.DUE)
        container.taskViewPreferences.selectBoard(id)
        file.writeText(Json.encodeToString(Fixture(prefs, id, name, android.os.Process.myPid())))
    }
    @Test fun assertColdEntry() {
        val fixture = fixture()
        assertNotEquals(fixture.pid, android.os.Process.myPid())
        context.startActivity(com.lavacrafter.notes.tasks.shortcuts.taskShortcutIntent(context))
        assertRendered(fixture)
    }
    private fun assertRendered(fixture: Fixture) {
        val device = UiDevice.getInstance(instrumentation)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        while (device.currentPackageName != context.packageName && android.os.SystemClock.elapsedRealtime() < deadline) android.os.SystemClock.sleep(100)
        assertEquals(context.packageName, device.currentPackageName)
        assertNotNull("Cold shortcut should show the latest board", device.wait(Until.findObject(By.text(fixture.name)), 15000))
        val dir = File(context.getExternalFilesDir(null), "ui-phase8").apply { mkdirs() }
        check(device.takeScreenshot(File(dir, "cold-start.png")))
        device.dumpWindowHierarchy(File(dir, "cold-hierarchy.xml"))
        val repoSort = kotlinx.coroutines.runBlocking { container.taskRepository.snapshot().boards.getValue(fixture.id).sort }
        assertEquals(TaskSort.DUE, repoSort)
        assertNotNull(device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?i).*(Due date|截止日期).*"))), 10000))
    }
    @Test fun deleteTarget() = runBlocking { container.taskRepository.deleteBoard(fixture().id) }
    @Test fun assertDeletedFallback() = runBlocking {
        context.startActivity(com.lavacrafter.notes.tasks.shortcuts.taskShortcutIntent(context))
        val snapshot = container.taskRepository.snapshot()
        val globalName = snapshot.boards.getValue(snapshot.roles.globalBoardId).name
        val device = UiDevice.getInstance(instrumentation)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        while (device.currentPackageName != context.packageName && android.os.SystemClock.elapsedRealtime() < deadline) kotlinx.coroutines.delay(100)
        assertEquals(context.packageName, device.currentPackageName)
        assertNotNull(device.wait(Until.findObject(By.text(globalName)), 15000))
        assertFalse(fixture().id in snapshot.boards)
    }
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }
    @Test fun lockedTileEntryWaitsForUnlock() = runBlocking {
        prepare()
        val component = "${context.packageName}/com.lavacrafter.notes.tasks.shortcuts.RecentTaskTileService"
        val existed = shell("settings get secure sysui_qs_tiles").contains("RecentTaskTileService")
        val device = UiDevice.getInstance(instrumentation)
        try {
            context.startActivity(android.content.Intent(context, com.lavacrafter.notes.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            shell("cmd statusbar add-tile $component")
            shell("cmd statusbar expand-settings"); device.waitForIdle()
            withTimeout(10000) { while (!shell("settings get secure sysui_qs_tiles").contains("RecentTaskTileService")) kotlinx.coroutines.delay(100) }
            android.os.SystemClock.sleep(1000)
            device.pressHome(); device.sleep(); device.wakeUp()
            val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
            withTimeout(10000) { while (!keyguard.isDeviceLocked) kotlinx.coroutines.delay(100) }
            shell("cmd statusbar click-tile $component")
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "UI_PHASE8_WAITING_FOR_UNLOCK\n") })
            withTimeout(180000) { while (keyguard.isDeviceLocked) kotlinx.coroutines.delay(250) }
            assertRendered(fixture())
        } finally {
            if (!existed) shell("cmd statusbar remove-tile $component")
            cleanup()
        }
    }
    @Test fun cleanup() = runBlocking {
        if (file.exists()) {
            val fixture = fixture()
            if (fixture.id in container.taskRepository.snapshot().boards) container.taskRepository.deleteBoard(fixture.id)
            fixture.previous.boards.forEach { (id, view) -> container.taskViewPreferences.setView(id, view) }
            container.taskViewPreferences.selectBoard(fixture.previous.selectedBoardId ?: "global")
            check(file.delete())
        }
    }
}
