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

package com.lavacrafter.notes.ink.pdf

/** Pure decision used to keep speculative work behind current visible HIGH demand. */
internal object PdfVisibleHighDemandPolicy {
    fun hasOutstandingDemand(
        requestKeys: Collection<PdfBitmapCacheKey>,
        resolveCoverage: (PdfBitmapCacheKey) -> PdfResolvedHighQualityCoverage,
    ): Boolean {
        return requestKeys.asSequence()
            .filter { it.quality == PdfRenderQuality.HIGH && !it.isWholePage }
            .any { requestKey -> !resolveCoverage(requestKey).isComplete }
    }
}

/** Speculative work is allowed only after the current settled HIGH pass made no pending work. */
internal object PdfVisibleHighQualityBarrierPolicy {
    fun allowsSpeculativeWork(
        scheduleStats: PdfTileScheduleStats,
        hasOutstandingDemand: Boolean,
    ): Boolean = !hasOutstandingDemand &&
        scheduleStats.enqueued == 0 &&
        scheduleStats.inFlight == 0 &&
        scheduleStats.cooldown == 0 &&
        scheduleStats.rejected == 0
}
