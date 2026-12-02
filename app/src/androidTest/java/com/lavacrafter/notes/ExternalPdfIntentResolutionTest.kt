// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalPdfIntentResolutionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun manifestResolvesPdfViewIntentButNotPlainText() {
        assertTrue(resolvesToMainActivity("application/pdf"))
        assertFalse(resolvesToMainActivity("text/plain"))
    }

    private fun resolvesToMainActivity(mimeType: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .addCategory(Intent.CATEGORY_DEFAULT)
            .setDataAndType(Uri.parse("content://documents/sample"), mimeType)
        return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .any { resolveInfo ->
                resolveInfo.activityInfo.packageName == context.packageName &&
                    resolveInfo.activityInfo.name == MainActivity::class.java.name
            }
    }
}
