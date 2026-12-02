// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

internal const val READING_LOW_BATTERY_PERCENT = 15

internal data class ReadingPowerEnvironment(
    val powerSaveMode: Boolean,
    val batteryPercent: Int?,
    val charging: Boolean,
) {
    val lowBattery: Boolean
        get() = !charging && batteryPercent != null && batteryPercent <= READING_LOW_BATTERY_PERCENT
}

internal enum class ReadingScreenOnStatus {
    Active,
    DisabledByUser,
    DisabledByPowerSaver,
    DisabledByLowBattery,
    InteractionTimedOut,
}

internal object ReadingScreenOnPolicy {
    fun resolve(
        enabledByUser: Boolean,
        environment: ReadingPowerEnvironment,
        interactionTimedOut: Boolean,
    ): ReadingScreenOnStatus = when {
        !enabledByUser -> ReadingScreenOnStatus.DisabledByUser
        environment.powerSaveMode -> ReadingScreenOnStatus.DisabledByPowerSaver
        environment.lowBattery -> ReadingScreenOnStatus.DisabledByLowBattery
        interactionTimedOut -> ReadingScreenOnStatus.InteractionTimedOut
        else -> ReadingScreenOnStatus.Active
    }
}

@Composable
internal fun rememberReadingPowerEnvironment(context: Context): ReadingPowerEnvironment {
    val applicationContext = context.applicationContext
    fun readEnvironment(batteryIntent: Intent? = null): ReadingPowerEnvironment {
        val stickyBattery = batteryIntent ?: applicationContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        )
        val level = stickyBattery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = stickyBattery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else null
        val status = stickyBattery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return ReadingPowerEnvironment(
            powerSaveMode = powerManager?.isPowerSaveMode == true,
            batteryPercent = percent,
            charging = charging,
        )
    }

    var environment by remember(applicationContext) { mutableStateOf(readEnvironment()) }
    DisposableEffect(applicationContext) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                environment = readEnvironment(intent?.takeIf { it.action == Intent.ACTION_BATTERY_CHANGED })
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(
            applicationContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { applicationContext.unregisterReceiver(receiver) } }
    }
    return environment
}
