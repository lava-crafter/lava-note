// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.automationTag

/** Stays until every stroke is on disk: closing the app before that loses them. */
@Composable
internal fun UnsavedStrokesNotice(onRetry: () -> Unit, modifier: Modifier = Modifier) = StorageNotice(
    text = stringResource(R.string.unsaved_strokes_notice),
    action = stringResource(R.string.unsaved_strokes_retry),
    onAction = onRetry,
    tag = "unsaved-strokes-notice",
    actionTag = "unsaved-strokes-action-retry",
    modifier = modifier,
)

/** A repair could not bring back everything in the notes called [titles]. Stays until it is dismissed: nothing says so again. */
@Composable
internal fun RepairLossesNotice(titles: List<String>, onDismiss: () -> Unit, modifier: Modifier = Modifier) = StorageNotice(
    text = stringResource(R.string.repair_losses_notice, titles.joinToString(", ")),
    action = stringResource(R.string.repair_losses_dismiss),
    onAction = onDismiss,
    tag = "repair-losses-notice",
    actionTag = "repair-losses-action-dismiss",
    modifier = modifier,
)

/** Some branches could not be brought to the final storage format ([com.lavacrafter.notes.data.NoteStorageUpgrade]); the next start tries again. */
@Composable
internal fun StorageUpgradeFailedNotice(branchCount: Int, titles: List<String>, onDismiss: () -> Unit, modifier: Modifier = Modifier) = StorageNotice(
    text = stringResource(R.string.storage_upgrade_failed_notice, branchCount, titles.joinToString(", ")),
    action = stringResource(R.string.repair_losses_dismiss),
    onAction = onDismiss,
    tag = "storage-upgrade-failed-notice",
    actionTag = "storage-upgrade-failed-action-dismiss",
    modifier = modifier,
)

@Composable
private fun StorageNotice(
    text: String,
    action: String,
    onAction: () -> Unit,
    tag: String,
    actionTag: String,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier
            .widthIn(max = 560.dp)
            .automationTag(tag)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
            )
            TextButton(onClick = onAction, modifier = Modifier.automationTag(actionTag)) {
                Text(action)
            }
        }
    }
}
