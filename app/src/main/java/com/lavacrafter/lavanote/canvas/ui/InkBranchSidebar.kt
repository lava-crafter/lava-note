package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.InkBranchMeta

@Composable
internal fun InkBranchSidebar(
    branches: List<InkBranchMeta>,
    activeBranchId: String,
    branchActionInFlight: Boolean,
    onSwitchBranch: (String) -> Unit,
    onCreateFromCurrent: (String) -> Unit,
    onCreateEmpty: (String) -> Unit,
) {
    var createMode by remember { mutableStateOf<InkBranchCreateMode?>(null) }
    var branchName by remember { mutableStateOf("") }

    if (createMode != null) {
        AlertDialog(
            onDismissRequest = {
                createMode = null
                branchName = ""
            },
            title = { Text("Create branch") },
            text = {
                OutlinedTextField(
                    value = branchName,
                    onValueChange = { branchName = it },
                    singleLine = true,
                    label = { Text("Branch name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmedName = branchName.trim()
                        when (createMode) {
                            InkBranchCreateMode.DuplicateCurrent -> onCreateFromCurrent(trimmedName)
                            InkBranchCreateMode.NewEmpty -> onCreateEmpty(trimmedName)
                            null -> Unit
                        }
                        createMode = null
                        branchName = ""
                    },
                    enabled = branchName.trim().isNotEmpty() && !branchActionInFlight,
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        createMode = null
                        branchName = ""
                    }
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(12.dp),
    ) {
        item {
            Text(
                text = "Branches",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }

        items(branches, key = { it.branchId }) { branch ->
            BranchRow(
                branch = branch,
                active = branch.branchId == activeBranchId,
                enabled = !branchActionInFlight,
                onClick = { onSwitchBranch(branch.branchId) },
            )
        }

        item {
            BranchActionRow(
                label = "Duplicate current",
                enabled = !branchActionInFlight,
                onClick = {
                    branchName = nextDefaultBranchName(branches)
                    createMode = InkBranchCreateMode.DuplicateCurrent
                },
            )
        }

        item {
            BranchActionRow(
                label = "New empty branch",
                enabled = !branchActionInFlight,
                onClick = {
                    branchName = nextDefaultBranchName(branches)
                    createMode = InkBranchCreateMode.NewEmpty
                },
            )
        }
    }
}

private enum class InkBranchCreateMode {
    DuplicateCurrent,
    NewEmpty,
}

@Composable
private fun BranchRow(
    branch: InkBranchMeta,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (active) Color(0xFF3D4C7A) else Color(0xFF383838),
                shape = MaterialTheme.shapes.medium,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (active) "\u2713" else "",
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(end = 10.dp),
        )
        Text(
            text = branch.name,
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun BranchActionRow(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = "+ $label",
        color = if (enabled) Color(0xFFD8E2FF) else Color(0xFF8E96A8),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF2F2F2F), shape = MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    )
}

private fun nextDefaultBranchName(branches: List<InkBranchMeta>): String {
    val existingNames = branches.map { it.name }.toSet()
    var index = branches.size + 1
    while (true) {
        val candidate = "Branch $index"
        if (candidate !in existingNames) {
            return candidate
        }
        index += 1
    }
}
