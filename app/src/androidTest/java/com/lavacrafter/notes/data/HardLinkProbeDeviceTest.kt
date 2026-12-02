// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test

/**
 * #141 PR4 diagnostic: which hard links an app may create on this device. Logs only (tag
 * HARD_LINK_PROBE), never fails, so it can run on a locked-down device without side effects
 * beyond a few bytes in the app's own directories, removed at the end.
 */
class HardLinkProbeDeviceTest {
    @Test
    fun probe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.filesDir, "hard-link-probe/source.bin").apply {
            parentFile!!.mkdirs()
            writeText("probe")
        }
        val targets = mapOf(
            "same-dir" to File(context.filesDir, "hard-link-probe/same-dir.bin"),
            "files-subdir" to File(context.filesDir, "hard-link-probe/sub/files-subdir.bin"),
            "no_backup" to File(context.noBackupFilesDir, "hard-link-probe/no-backup.bin"),
            "cache" to File(context.cacheDir, "hard-link-probe/cache.bin"),
        )
        Log.i(TAG, "sdk=${android.os.Build.VERSION.SDK_INT} files=${context.filesDir} noBackup=${context.noBackupFilesDir}")
        try {
            targets.forEach { (name, target) ->
                target.parentFile!!.mkdirs()
                target.delete()
                val result = try {
                    Os.link(source.absolutePath, target.absolutePath)
                    "ok exists=${target.isFile} sameInode=${Os.stat(target.path).st_ino == Os.stat(source.path).st_ino}"
                } catch (error: ErrnoException) {
                    "errno=${error.errno} (${OsConstants.errnoName(error.errno)}) ${error.message}"
                }
                Log.i(TAG, "$name: $result")
            }
        } finally {
            File(context.filesDir, "hard-link-probe").deleteRecursively()
            File(context.noBackupFilesDir, "hard-link-probe").deleteRecursively()
            File(context.cacheDir, "hard-link-probe").deleteRecursively()
        }
    }

    private companion object {
        const val TAG = "HARD_LINK_PROBE"
    }
}
