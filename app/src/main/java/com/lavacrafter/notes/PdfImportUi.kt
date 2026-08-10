package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

enum class PdfImportInsertionPoint {
    BEFORE_CURRENT_PAGE,
    AFTER_CURRENT_PAGE,
    APPEND_TO_END,
}

fun resolvePdfImportInsertAtPageIndex(
    insertionPoint: PdfImportInsertionPoint,
    currentPageIndex: Int,
    pageCount: Int,
): Int {
    val safeCurrentPageIndex: Int = currentPageIndex.coerceAtLeast(0)
    val safePageCount: Int = pageCount.coerceAtLeast(0)

    return when (insertionPoint) {
        PdfImportInsertionPoint.BEFORE_CURRENT_PAGE -> safeCurrentPageIndex.coerceIn(0, safePageCount)
        PdfImportInsertionPoint.AFTER_CURRENT_PAGE -> (safeCurrentPageIndex + 1).coerceIn(0, safePageCount)
        PdfImportInsertionPoint.APPEND_TO_END -> safePageCount
    }
}

@Composable
fun PdfImportDialog(
    currentPageIndex: Int,
    pageCount: Int,
    selectedInsertionPoint: PdfImportInsertionPoint,
    onSelectedInsertionPointChange: (PdfImportInsertionPoint) -> Unit,
    onDismissRequest: () -> Unit,
    onChoosePdf: () -> Unit,
) {
    val safeCurrentPageNumber: Int = currentPageIndex.coerceAtLeast(0) + 1
    val safePageCount: Int = pageCount.coerceAtLeast(0)
    val beforeCurrentPageLabel: String = stringResource(
        R.string.canvas_pdf_import_before_page,
        safeCurrentPageNumber,
    )
    val afterCurrentPageLabel: String = stringResource(
        R.string.canvas_pdf_import_after_page,
        safeCurrentPageNumber,
    )
    val appendToEndLabel: String = if (safePageCount > 0) {
        stringResource(R.string.canvas_pdf_import_append_after_page, safePageCount)
    } else {
        stringResource(R.string.canvas_pdf_import_append_to_end)
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(text = stringResource(R.string.canvas_pdf_import_title))
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.canvas_pdf_import_location_description),
                )

                PdfImportInsertionPointOption(
                    label = beforeCurrentPageLabel,
                    selected = selectedInsertionPoint == PdfImportInsertionPoint.BEFORE_CURRENT_PAGE,
                    onClick = {
                        onSelectedInsertionPointChange(PdfImportInsertionPoint.BEFORE_CURRENT_PAGE)
                    },
                )

                PdfImportInsertionPointOption(
                    label = afterCurrentPageLabel,
                    selected = selectedInsertionPoint == PdfImportInsertionPoint.AFTER_CURRENT_PAGE,
                    onClick = {
                        onSelectedInsertionPointChange(PdfImportInsertionPoint.AFTER_CURRENT_PAGE)
                    },
                )

                PdfImportInsertionPointOption(
                    label = appendToEndLabel,
                    selected = selectedInsertionPoint == PdfImportInsertionPoint.APPEND_TO_END,
                    onClick = {
                        onSelectedInsertionPointChange(PdfImportInsertionPoint.APPEND_TO_END)
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onChoosePdf,
            ) {
                Text(text = stringResource(R.string.canvas_pdf_choose))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismissRequest,
            ) {
                Text(text = stringResource(R.string.canvas_cancel))
            }
        },
    )
}

@Composable
private fun PdfImportInsertionPointOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
        )
        Text(
            text = label,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
