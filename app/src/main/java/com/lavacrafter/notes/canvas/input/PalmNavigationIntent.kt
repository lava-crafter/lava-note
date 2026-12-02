// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import kotlin.math.max

/**
 * Holds navigation while contacts settle, without delaying delivery of taps or long presses.
 * A knuckle can initially have ordinary finger metrics: its growth as the side of the hand
 * lands is more useful evidence than a lower, device-dependent absolute size threshold.
 * No MotionEvents are retained and the MOVE path does not allocate per-pointer objects.
 */
internal class PalmNavigationIntent(
    private val confirmationTimeMs: Long = 32L,
    private val suspiciousConfirmationTimeMs: Long = 120L,
    private val palmInputConfiguration: PalmInputConfiguration? = PalmInputConfiguration(),
) {
    private class Contact {
        var active = false
        var downTime = 0L
        var initialMajor = 0f
        var initialSize = 0f
        var previousMajor = 0f
        var previousSize = 0f
        var readyAt = 0L
        var collapsedMajor = 0f
        var collapsedSize = 0f
    }

    // Android pointer IDs are in [0, 31]; pointer indices can change on every event.
    private val contacts = Array(32) { Contact() }
    private var rejected = false
    private var readyAt = 0L
    var hadUnstableContact: Boolean = false
        private set

    fun reset() {
        for (contact in contacts) contact.active = false
        rejected = false
        readyAt = 0L
        hadUnstableContact = false
    }

    fun removePointer(pointerId: Int) {
        if (pointerId in contacts.indices) contacts[pointerId].active = false
        readyAt = 0L
        for (contact in contacts) if (contact.active) readyAt = max(readyAt, contact.readyAt)
    }

    fun observe(
        event: MotionEvent,
        shouldObservePointer: (Int) -> Boolean = { true },
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) reset()
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            reset()
            return false
        }
        if (rejected) return true
        // Veto the entire batch before navigation sees its final coordinates.
        if (palmInputConfiguration != null && (0 until event.pointerCount).any { index ->
                shouldObservePointer(index) &&
                    PalmInputPolicy.isPalmLike(event, index, isSamsungSpenLike, palmInputConfiguration)
            }
        ) {
            rejected = true
            return true
        }
        for (index in 0 until event.pointerCount) {
            if (!shouldObservePointer(index)) continue
            if (event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER ||
                StylusInputPolicy.isStylusLike(event, index, isSamsungSpenLike)
            ) continue
            val id = event.getPointerId(index)
            if (id !in contacts.indices) continue
            val contact = contacts[id]
            for (history in 0 until event.historySize) {
                sample(
                    contact,
                    event.getHistoricalEventTime(history),
                    max(event.getHistoricalTouchMajor(index, history), event.getHistoricalToolMajor(index, history)),
                    event.getHistoricalSize(index, history),
                    heuristicsEnabled = palmInputConfiguration != null,
                )
            }
            sample(
                contact,
                event.eventTime,
                max(event.getTouchMajor(index), event.getToolMajor(index)),
                event.getSize(index),
                heuristicsEnabled = palmInputConfiguration != null,
            )
        }
        readyAt = 0L
        for (contact in contacts) if (contact.active) readyAt = max(readyAt, contact.readyAt)
        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP || event.actionMasked == MotionEvent.ACTION_UP) {
            val id = event.getPointerId(event.actionIndex)
            if (id in contacts.indices) contacts[id].active = false
        }
        return rejected
    }

    fun canNavigate(eventTime: Long): Boolean = !rejected && eventTime >= readyAt

    private fun sample(contact: Contact, time: Long, major: Float, size: Float, heuristicsEnabled: Boolean) {
        if (!contact.active) {
            contact.active = true
            contact.downTime = time
            contact.initialMajor = major
            contact.initialSize = size
            contact.previousMajor = major
            contact.previousSize = size
            contact.collapsedMajor = 0f
            contact.collapsedSize = 0f
            contact.readyAt = time + confirmationTimeMs
            // Broad contacts are ambiguous, not automatically palms. A stable broad finger
            // may still navigate after a slightly longer settling interval.
            if (heuristicsEnabled && major >= 28f && size >= 0.09f) {
                hadUnstableContact = true
                contact.readyAt = time + max(confirmationTimeMs, suspiciousConfirmationTimeMs)
            }
            return
        }
        if (!heuristicsEnabled) return
        // Some devices (and older traces) provide only historical coordinates. Missing
        // contact axes must not erase the last real shape or fabricate a collapse.
        if (!major.isFinite() || !size.isFinite() || major <= 0f || size <= 0f) return
        if (contact.initialMajor <= 0f || contact.initialSize <= 0f) {
            contact.initialMajor = major
            contact.initialSize = size
            contact.previousMajor = major
            contact.previousSize = size
        }
        if (time - contact.downTime <= 180L) {
            // Rolling a hand edge can briefly replace a broad contact with a tiny one,
            // then expand again. Defer on collapse; reject only with the later expansion.
            if (major > 0f && major <= contact.previousMajor * 0.55f &&
                contact.previousSize - size >= 0.03f
            ) {
                hadUnstableContact = true
                contact.collapsedMajor = major
                contact.collapsedSize = size
                contact.readyAt = max(contact.readyAt, time + suspiciousConfirmationTimeMs)
            }
            val grewFromKnuckle = contact.initialMajor > 0f && contact.initialSize > 0f &&
                major >= contact.initialMajor * 1.8f && major - contact.initialMajor >= 8f &&
                size >= 0.085f && size - contact.initialSize >= 0.025f
            if (grewFromKnuckle) rejected = true
            if (contact.collapsedMajor > 0f && major >= contact.collapsedMajor * 2f &&
                major - contact.collapsedMajor >= 8f && size >= 0.07f &&
                size - contact.collapsedSize >= 0.03f
            ) rejected = true
            val stillSpreading = contact.previousMajor > 0f && contact.previousSize > 0f &&
                major >= contact.previousMajor * 1.35f && size - contact.previousSize >= 0.015f
            if (stillSpreading) {
                hadUnstableContact = true
                contact.readyAt = max(contact.readyAt, time + confirmationTimeMs)
            }
        }
        contact.previousMajor = major
        contact.previousSize = size
    }
}
