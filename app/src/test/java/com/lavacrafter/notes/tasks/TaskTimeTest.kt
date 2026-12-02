// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import com.lavacrafter.notes.tasks.domain.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class TaskTimeTest {
    @Test fun dateOnlyInputIsLocal235900StoredAsUtc() {
        val time = TaskTime(zone = { ZoneId.of("Asia/Shanghai") })
        assertEquals(Instant.parse("2026-10-07T15:59:00Z").toEpochMilli(), time.input(LocalDate.parse("2026-10-07")))
    }
    @Test fun todayFollowsMidnightAndTimezoneButSelectedDateStaysFixed() {
        var instant = Instant.parse("2026-10-07T23:59:59Z")
        var zone = ZoneId.of("UTC")
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant() = instant
        }
        val time = TaskTime(clock) { zone }
        val selected = DateHighlight.Selected(time.today())
        assertEquals(LocalDate.parse("2026-10-07"), time.today())
        instant = instant.plusSeconds(1)
        assertEquals(LocalDate.parse("2026-10-08"), time.today())
        zone = ZoneId.of("America/Los_Angeles")
        assertEquals(LocalDate.parse("2026-10-07"), time.today())
        assertEquals(LocalDate.parse("2026-10-07"), selected.date)
    }
    @Test fun dstGapAndOverlapResolveDeterministicallyWithoutChangingStoredInstant() {
        var zone = ZoneId.of("America/New_York")
        val time = TaskTime(zone = { zone })
        // java.time: gaps shift forward, overlaps choose the earlier offset.
        val gap = time.input(LocalDate.parse("2026-03-08"), LocalTime.of(2, 30))
        val overlap = time.input(LocalDate.parse("2026-11-01"), LocalTime.of(1, 30))
        assertEquals(Instant.parse("2026-03-08T07:30:00Z").toEpochMilli(), gap)
        assertEquals(Instant.parse("2026-11-01T05:30:00Z").toEpochMilli(), overlap)
        zone = ZoneId.of("Pacific/Honolulu")
        assertEquals(LocalDate.parse("2026-03-07"), time.dateOf(gap))
        assertEquals(Instant.parse("2026-03-08T07:30:00Z").toEpochMilli(), gap)
    }
}
