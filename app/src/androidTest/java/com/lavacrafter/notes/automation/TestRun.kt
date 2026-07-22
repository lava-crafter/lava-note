package com.lavacrafter.notes.automation

import androidx.test.platform.app.InstrumentationRegistry

object TestRun {
    val runId: String by lazy {
        InstrumentationRegistry.getArguments().getString("runId")
            ?: "device-${System.currentTimeMillis()}"
    }
}
