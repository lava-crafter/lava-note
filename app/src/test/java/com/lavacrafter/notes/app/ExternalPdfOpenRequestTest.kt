// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalPdfOpenRequestTest {
    @Test
    fun viewIntentWithUriCreatesRequest() {
        val uri = Uri.parse("content://documents/opened.pdf")

        val request = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/pdf")
            .externalPdfOpenRequestOrNull()

        assertEquals(ExternalPdfOpenRequest(uri), request)
    }

    @Test
    fun viewIntentWithNonPdfMimeTypeIsIgnored() {
        val uri = Uri.parse("content://documents/opened.pdf")

        assertNull(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "text/plain")
                .externalPdfOpenRequestOrNull(),
        )
    }

    @Test
    fun viewIntentWithoutMimeTypeIsIgnored() {
        val uri = Uri.parse("content://documents/opened.pdf")

        assertNull(
            Intent(Intent.ACTION_VIEW, uri).externalPdfOpenRequestOrNull(),
        )
    }

    @Test
    fun launcherIntentIsIgnored() {
        assertNull(Intent(Intent.ACTION_MAIN).externalPdfOpenRequestOrNull())
    }

    @Test
    fun viewIntentWithoutUriIsIgnored() {
        assertNull(Intent(Intent.ACTION_VIEW).externalPdfOpenRequestOrNull())
    }

    @Test
    fun unrelatedActionIsIgnored() {
        assertNull(
            Intent(Intent.ACTION_SEND, Uri.parse("content://documents/opened.pdf"))
                .externalPdfOpenRequestOrNull(),
        )
    }
}
