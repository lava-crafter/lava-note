// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log

/** Keeps the process running for a session this device opened. */
internal interface SyncKeepAlive {
    /** False when the system does not allow it now; the session must not be opened then. */
    fun start(): Boolean

    fun stop()
}

/**
 * A started service without work of its own. Android stops it about a minute after the app leaves the
 * screen, which is long enough for a short session; a longer one is cut off and continues next time.
 * For a session the other device opened, Lava Connect keeps [SyncReceiverService] bound instead.
 */
class SyncKeepAliveService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
}

internal class ServiceSyncKeepAlive(private val context: Context) : SyncKeepAlive {
    private val intent = Intent(context, SyncKeepAliveService::class.java)

    override fun start(): Boolean = try {
        context.startService(intent) != null
    } catch (e: IllegalStateException) {
        // The app has just left the screen.
        Log.i(TAG, "no session now: $e")
        false
    }

    override fun stop() {
        context.stopService(intent)
    }
}
