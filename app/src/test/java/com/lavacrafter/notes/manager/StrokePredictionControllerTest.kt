package com.lavacrafter.notes.manager

import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StrokePredictionControllerTest {
    @Test
    fun stylusInputEnablesPrediction() {
        val profile = resolveStrokePredictionProfile(
            isStylusInput = true,
        )

        assertTrue(profile.enabled)
    }

    @Test
    fun nonStylusInputDisablesPrediction() {
        val profile = resolveStrokePredictionProfile(
            isStylusInput = false,
        )

        assertFalse(profile.enabled)
    }

    @Test
    fun publicPredictorSessionAcceptsAnInputStream() {
        val session = StrokePredictionSession(
            inputView = View(RuntimeEnvironment.getApplication()),
            enabled = true,
        )
        val events = listOf(
            motionEvent(MotionEvent.ACTION_DOWN, 0L),
            motionEvent(MotionEvent.ACTION_MOVE, 10L),
            motionEvent(MotionEvent.ACTION_UP, 20L),
        )

        try {
            events.forEach { event ->
                session.record(event)
                if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                    session.predict()?.recycle()
                }
            }
        } finally {
            events.forEach { it.recycle() }
        }
    }

    @Test
    fun disabledPublicPredictorSessionDoesNotPredict() {
        var factoryCalls = 0
        val session = StrokePredictionSession(
            inputView = View(RuntimeEnvironment.getApplication()),
            enabled = false,
            predictorFactory = MotionEventPredictorFactory {
                factoryCalls += 1
                null
            },
        )
        val event = motionEvent(MotionEvent.ACTION_DOWN, 0L)

        try {
            session.record(event)
            assertNull(session.predict())
        } finally {
            event.recycle()
        }

        assertEquals(0, factoryCalls)
    }

    @Test
    fun creationFailureLeavesTheSessionPermanentlyDisabled() {
        var factoryCalls = 0
        val session = StrokePredictionSession(
            inputView = View(RuntimeEnvironment.getApplication()),
            enabled = true,
            predictorFactory = MotionEventPredictorFactory {
                factoryCalls += 1
                error("creation failed")
            },
        )
        val event = motionEvent(MotionEvent.ACTION_MOVE, 10L)

        try {
            session.record(event)
            session.record(event)
            assertNull(session.predict())
            assertNull(session.predict())
        } finally {
            event.recycle()
        }

        assertEquals(1, factoryCalls)
    }

    @Test
    fun recordFailureDisablesThePredictorForTheRestOfTheStroke() {
        val predictor = RecordingPredictor(recordFailure = IllegalStateException("record failed"))
        val session = sessionFor(predictor)
        val event = motionEvent(MotionEvent.ACTION_MOVE, 10L)

        try {
            session.record(event)
            session.record(event)
            assertNull(session.predict())
        } finally {
            event.recycle()
        }

        assertEquals(1, predictor.recordCalls)
        assertEquals(0, predictor.predictCalls)
    }

    @Test
    fun predictFailureDisablesThePredictorForTheRestOfTheStroke() {
        val predictor = RecordingPredictor(predictFailure = IllegalStateException("predict failed"))
        val session = sessionFor(predictor)
        val event = motionEvent(MotionEvent.ACTION_MOVE, 10L)

        try {
            session.record(event)
            assertNull(session.predict())
            session.record(event)
            assertNull(session.predict())
        } finally {
            event.recycle()
        }

        assertEquals(1, predictor.recordCalls)
        assertEquals(1, predictor.predictCalls)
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

    private fun motionEvent(action: Int, eventTimeMs: Long): MotionEvent {
        return MotionEvent.obtain(
            0L,
            eventTimeMs,
            action,
            10f,
            20f,
            0,
        )
    }

    private fun sessionFor(predictor: MotionEventPredictor): StrokePredictionSession {
        return StrokePredictionSession(
            inputView = View(RuntimeEnvironment.getApplication()),
            enabled = true,
            predictorFactory = MotionEventPredictorFactory { predictor },
        )
    }

    private class RecordingPredictor(
        private val recordFailure: Throwable? = null,
        private val predictFailure: Throwable? = null,
    ) : MotionEventPredictor {
        var recordCalls = 0
        var predictCalls = 0

        override fun record(event: MotionEvent) {
            recordCalls += 1
            recordFailure?.let { throw it }
        }

        override fun predict(): MotionEvent? {
            predictCalls += 1
            predictFailure?.let { throw it }
            return null
        }
    }
}
