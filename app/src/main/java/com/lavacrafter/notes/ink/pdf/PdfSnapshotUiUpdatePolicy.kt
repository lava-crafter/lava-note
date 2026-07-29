package com.lavacrafter.notes.ink.pdf
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

internal data class PdfSnapshotUiUpdate(
    val scheduleViewportPlan: Boolean,
    val invalidateCanvas: Boolean,
) {
    val hasWork: Boolean
        get() = scheduleViewportPlan || invalidateCanvas
}

internal object PdfSnapshotUiUpdatePolicy {
    val NONE = PdfSnapshotUiUpdate(
        scheduleViewportPlan = false,
        invalidateCanvas = false,
    )

    fun resolve(
        event: PdfSnapshotCachedEvent,
        identityIsCurrentlyRelevant: Boolean,
    ): PdfSnapshotUiUpdate {
        if (!identityIsCurrentlyRelevant || event.requestClass.isSpeculative) {
            return NONE
        }
        return when (event.requestClass) {
            PdfRenderRequestClass.VISIBLE_FOREGROUND,
            PdfRenderRequestClass.VISIBLE_FALLBACK,
            PdfRenderRequestClass.MOTION_REFINEMENT,
            -> PdfSnapshotUiUpdate(
                scheduleViewportPlan = true,
                invalidateCanvas = true,
            )

            PdfRenderRequestClass.IDLE_GUARD_BAND,
            PdfRenderRequestClass.NEARBY_PREFETCH,
            -> NONE
        }
    }
}
