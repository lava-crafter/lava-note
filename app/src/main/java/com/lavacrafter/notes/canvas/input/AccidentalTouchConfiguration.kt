// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.os.Build

internal enum class AccidentalTouchDeviceProfile {
    SamsungSmX730Android16,
    Conservative,
}

internal data class AccidentalTouchConfiguration(
    val deviceProfile: AccidentalTouchDeviceProfile,
    val palmInputConfiguration: PalmInputConfiguration?,
    val admissionConfirmationTimeMs: Long,
) {
    val shapeHeuristicsEnabled: Boolean
        get() = palmInputConfiguration != null

    companion object {
        fun forCurrentDevice(): AccidentalTouchConfiguration = forDevice(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            sdkInt = Build.VERSION.SDK_INT,
        )

        fun forDevice(manufacturer: String, model: String, sdkInt: Int): AccidentalTouchConfiguration {
            val calibrated = manufacturer.equals("samsung", ignoreCase = true) &&
                model.equals("SM-X730", ignoreCase = true) && sdkInt == 36
            return if (calibrated) {
                AccidentalTouchConfiguration(
                    deviceProfile = AccidentalTouchDeviceProfile.SamsungSmX730Android16,
                    palmInputConfiguration = PalmInputConfiguration(),
                    admissionConfirmationTimeMs = 48L,
                )
            } else {
                // Unknown devices retain authoritative Android cancellation and stylus identity,
                // but do not inherit absolute contact-pixel thresholds calibrated on SM-X730.
                AccidentalTouchConfiguration(
                    deviceProfile = AccidentalTouchDeviceProfile.Conservative,
                    palmInputConfiguration = null,
                    admissionConfirmationTimeMs = 32L,
                )
            }
        }
    }
}
