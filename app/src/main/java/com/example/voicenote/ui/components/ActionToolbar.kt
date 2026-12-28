package com.example.voicenote.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.voicenote.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionToolbar(
    hasAudioFile: Boolean,
    hasSummary: Boolean = false,
    isSavingPackage: Boolean = false,
    isCompact: Boolean = false,
    onShareSummaryMarkdown: () -> Unit,
    onShareSummaryTxt: () -> Unit,
    onShareTranscriptMarkdown: () -> Unit,
    onShareTranscriptTxt: () -> Unit,
    onShareAudio: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showExportMenu by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Удалить заметку?") },
            text = {
                Text(
                    if (hasAudioFile) {
                        "Конспект, расшифровка и прикреплённая аудиозапись будут удалены с планшета без возможности восстановления."
                    } else {
                        "Текст заметки будет удалён без возможности восстановления."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (isCompact) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { showExportMenu = true },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_share),
                        contentDescription = "Поделиться",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_chevron_down),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp)
                    )
                }

                ExportDropdownMenu(
                    expanded = showExportMenu,
                    hasSummary = hasSummary,
                    hasAudioFile = hasAudioFile,
                    onDismiss = { showExportMenu = false },
                    onShareSummaryMarkdown = onShareSummaryMarkdown,
                    onShareSummaryTxt = onShareSummaryTxt,
                    onShareTranscriptMarkdown = onShareTranscriptMarkdown,
                    onShareTranscriptTxt = onShareTranscriptTxt,
                    onShareAudio = onShareAudio
                )
            }

            OutlinedButton(
                onClick = onCopy,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.secondary
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_copy),
                    contentDescription = "Копировать",
                    modifier = Modifier.size(18.dp)
                )
            }

            OutlinedButton(
                onClick = { showDeleteConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_trash),
                    contentDescription = "Удалить",
                    modifier = Modifier.size(18.dp)
                )
            }

            Button(
                onClick = onSave,
                enabled = !isSavingPackage,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_save),
                    contentDescription = if (isSavingPackage) "Сохранение..." else "Сохранить",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    } else {
        FlowRow(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box {
                OutlinedButton(
                    onClick = { showExportMenu = true },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_share),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Поделиться")
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_chevron_down),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                }

                ExportDropdownMenu(
                    expanded = showExportMenu,
                    hasSummary = hasSummary,
                    hasAudioFile = hasAudioFile,
                    onDismiss = { showExportMenu = false },
                    onShareSummaryMarkdown = onShareSummaryMarkdown,
                    onShareSummaryTxt = onShareSummaryTxt,
                    onShareTranscriptMarkdown = onShareTranscriptMarkdown,
                    onShareTranscriptTxt = onShareTranscriptTxt,
                    onShareAudio = onShareAudio
                )
            }

            OutlinedButton(
                onClick = onCopy,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.secondary
                )
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_copy),
                    contentDescription = "Copy",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Копировать")
            }

            OutlinedButton(
                onClick = { showDeleteConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_trash),
                    contentDescription = "Delete",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Удалить")
            }

            Button(
                onClick = onSave,
                enabled = !isSavingPackage,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_save),
                    contentDescription = "Save",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isSavingPackage) "Сохранение..." else "Сохранить")
            }
        }
    }
}

@Composable
private fun ExportDropdownMenu(
    expanded: Boolean,
    hasSummary: Boolean,
    hasAudioFile: Boolean,
    onDismiss: () -> Unit,
    onShareSummaryMarkdown: () -> Unit,
    onShareSummaryTxt: () -> Unit,
    onShareTranscriptMarkdown: () -> Unit,
    onShareTranscriptTxt: () -> Unit,
    onShareAudio: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        if (hasSummary) {
            DropdownMenuItem(
                text = { Text("Отправить конспект в Markdown (.md)") },
                onClick = {
                    onDismiss()
                    onShareSummaryMarkdown()
                }
            )
            DropdownMenuItem(
                text = { Text("Отправить конспект в текстовом файле (.txt)") },
                onClick = {
                    onDismiss()
                    onShareSummaryTxt()
                }
            )
        }
        DropdownMenuItem(
            text = { Text("Отправить расшифровку в Markdown (.md)") },
            onClick = {
                onDismiss()
                onShareTranscriptMarkdown()
            }
        )
        DropdownMenuItem(
            text = { Text("Отправить расшифровку в текстовом файле (.txt)") },
            onClick = {
                onDismiss()
                onShareTranscriptTxt()
            }
        )
        if (hasAudioFile) {
            DropdownMenuItem(
                text = { Text("Отправить аудиозапись (.wav)") },
                onClick = {
                    onDismiss()
                    onShareAudio()
                }
            )
        }
    }
}
