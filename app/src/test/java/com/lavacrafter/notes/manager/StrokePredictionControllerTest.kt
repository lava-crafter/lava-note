package com.lavacrafter.notes.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokePredictionControllerTest {
    @Test
    fun samsungSpenLike120HzUsesShortPredictionHorizon() {
        val profile = resolveStrokePredictionProfile(
            refreshRateHz = 120f,
            isStylusInput = true,
            isSamsungSpenLike = true,
        )

        assertTrue(profile.enabled)
        assertEquals(8, profile.reportIntervalMs)
        assertEquals(4, profile.predictionHorizonMs)
    }

    @Test
    fun nonSamsungStylus120HzKeepsDefaultPredictionHorizon() {
        val profile = resolveStrokePredictionProfile(
            refreshRateHz = 120f,
            isStylusInput = true,
            isSamsungSpenLike = false,
        )

        assertTrue(profile.enabled)
        assertEquals(8, profile.reportIntervalMs)
        assertEquals(9, profile.predictionHorizonMs)
    }

    @Test
    fun samsungSpenDetectionRequiresAPenSpecificDeviceName() {
        assertTrue(isSamsungSpenDeviceName("Samsung S Pen"))
        assertTrue(isSamsungSpenDeviceName("sec_e-pen"))
        assertTrue(isSamsungSpenDeviceName("SPen Air"))
    }

    @Test
    fun genericSamsungAndNonSamsungStylusNamesAreNotSpenLike() {
        assertEquals(false, isSamsungSpenDeviceName("Samsung USB Stylus"))
        assertEquals(false, isSamsungSpenDeviceName("Wacom Pen"))
        assertEquals(false, isSamsungSpenDeviceName(null))
    }
}
