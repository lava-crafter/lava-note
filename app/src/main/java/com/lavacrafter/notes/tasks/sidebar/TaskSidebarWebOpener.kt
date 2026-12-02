// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.lavacrafter.notes.markdown.WebLinks

/** Browser side effect stays outside task/query state and shares the renderer's protocol policy. */
@Composable
internal fun rememberSidebarWebOpener(): (String) -> Result<Unit> {
    val context = LocalContext.current
    return remember(context) { { url ->
        runCatching {
            require(WebLinks.allowed(url)) { "Unsafe web link" }
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    } }
}
