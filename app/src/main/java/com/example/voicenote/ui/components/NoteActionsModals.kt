package com.example.voicenote.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.voicenote.R
import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import java.io.File

enum class NoteActionType {
    INFO,
    SAVE_AS,
    SHARE,
    DELETE
}

enum class NoteSingleFileExportKind(
    val title: String,
    val subtitle: String,
    val mimeType: String
) {
    SUMMARY_MD(
        title = "Конспект в Markdown (.md)",
        subtitle = "Структурированный конспект с разметкой и формулами",
        mimeType = "text/markdown"
    ),
    SUMMARY_TXT(
        title = "Конспект в тексте (.txt)",
        subtitle = "Текстовый файл конспекта",
        mimeType = "text/plain"
    ),
    TRANSCRIPT_MD(
        title = "Расшифровка в Markdown (.md)",
        subtitle = "Полный текст расшифровки с заголовком",
        mimeType = "text/markdown"
    ),
    TRANSCRIPT_TXT(
        title = "Расшифровка в тексте (.txt)",
        subtitle = "Обычный текстовый файл расшифровки",
        mimeType = "text/plain"
    ),
    AUDIO_WAV(
        title = "Аудиозапись (.wav)",
        subtitle = "Оригинальная запись в формате 16 kHz Mono WAV",
        mimeType = "audio/wav"
    )
}

/**
 * Единое выпадающее меню действий с заметкой — используется как по кнопке ⋮ в открытой заметке,
 * так и по долгому нажатию на карточку заметки в списке.
 */
@Composable
fun NoteActionsDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onSelectAction: (NoteActionType) -> Unit,
    offset: DpOffset = DpOffset.Zero,
    menuWidth: Dp? = null
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = offset,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = if (menuWidth != null) Modifier.width(menuWidth) else Modifier
    ) {
        DropdownMenuItem(
            text = { Text("Сведения") },
            leadingIcon = {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_info),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = {
                onDismiss()
                onSelectAction(NoteActionType.INFO)
            }
        )
        DropdownMenuItem(
            text = { Text("Сохранить как") },
            leadingIcon = {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_save),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = {
                onDismiss()
                onSelectAction(NoteActionType.SAVE_AS)
            }
        )
        DropdownMenuItem(
            text = { Text("Поделиться") },
            leadingIcon = {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_share),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = {
                onDismiss()
                onSelectAction(NoteActionType.SHARE)
            }
        )
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
            modifier = Modifier.padding(vertical = 4.dp)
        )
        DropdownMenuItem(
            text = {
                Text(
                    text = "Удалить",
                    color = MaterialTheme.colorScheme.error
                )
            },
            leadingIcon = {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_trash),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = {
                onDismiss()
                onSelectAction(NoteActionType.DELETE)
            }
        )
    }
}

@Composable
fun NoteInfoModalDialog(
    note: VoiceNote,
    isCompact: Boolean,
    onDismiss: () -> Unit
) {
    val existingPhotoCount = note.photoPathList().count { File(it).exists() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (isCompact) 0.92f else 0.85f)
                .widthIn(max = 440.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(if (isCompact) 18.dp else 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_info),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Сведения о заметке",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

                NoteDetailRow(
                    label = "Название",
                    value = note.title.ifBlank { "Без названия" }
                )

                NoteDetailRow(
                    label = "Дата и время создания",
                    value = note.formattedDate()
                )

                note.formattedDuration()?.let { duration ->
                    NoteDetailRow(
                        label = "Длительность записи",
                        value = duration
                    )
                }

                note.modelUsed?.takeIf { it.isNotBlank() }?.let { model ->
                    NoteDetailRow(
                        label = "Модель расшифровки",
                        value = model
                    )
                }

                val summaryValue = if (note.summary.isBlank()) {
                    "Конспект не создан"
                } else {
                    note.summaryModelUsed?.takeIf { it.isNotBlank() } ?: "Создан"
                }
                NoteDetailRow(
                    label = "Конспект",
                    value = summaryValue
                )

                if (existingPhotoCount > 0) {
                    NoteDetailRow(
                        label = "Прикреплённые фото",
                        value = existingPhotoCount.toString()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Закрыть")
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteDetailRow(
    label: String,
    value: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun SaveNoteAsDialog(
    note: VoiceNote,
    isCompact: Boolean,
    isSavingPackage: Boolean,
    onSavePackageToVoiceNote: () -> Unit,
    onSaveSingleFile: (NoteSingleFileExportKind) -> Unit,
    onDismiss: () -> Unit
) {
    val hasSummary = note.summary.isNotBlank()
    val hasText = note.text.isNotBlank()
    val hasAudio = !note.audioPath.isNullOrBlank() && File(note.audioPath).exists()
    val hasPhotos = note.photoPathList().any { File(it).exists() }
    val isBusyNote = note.noteStatus() in setOf(NoteStatus.RECORDING, NoteStatus.TRANSCRIBING, NoteStatus.SUMMARIZING)
    val hasAnything = hasSummary || hasText || hasAudio || hasPhotos

    val singleFileOptions = buildList {
        if (hasSummary) {
            add(NoteSingleFileExportKind.SUMMARY_MD)
            add(NoteSingleFileExportKind.SUMMARY_TXT)
        }
        if (hasText) {
            add(NoteSingleFileExportKind.TRANSCRIPT_MD)
            add(NoteSingleFileExportKind.TRANSCRIPT_TXT)
        }
        if (hasAudio) {
            add(NoteSingleFileExportKind.AUDIO_WAV)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (isCompact) 0.94f else 0.86f)
                .widthIn(max = 500.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(if (isCompact) 18.dp else 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_save),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Сохранить как",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (isBusyNote) {
                    Text(
                        text = "Дождитесь завершения записи, расшифровки или создания конспекта.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (!hasAnything) {
                    Text(
                        text = "В этой заметке пока нет данных для сохранения.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    // Вариант 1: полный пакет лекции в папку /VoiceNote/<Название>/
                    ActionOptionCard(
                        iconRes = R.drawable.ic_ci_folder,
                        iconTint = MaterialTheme.colorScheme.primary,
                        title = if (isSavingPackage) "Сохранение пакета..." else "Пакет лекции в папку VoiceNote",
                        subtitle = "Сохранит конспект, расшифровку, аудио и фото в /VoiceNote/${note.title.ifBlank { "Лекция" }}/",
                        highlighted = true,
                        enabled = !isSavingPackage,
                        onClick = onSavePackageToVoiceNote
                    )

                    if (singleFileOptions.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

                        Text(
                            text = "Или сохранить конкретный файл в выбранную папку:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        singleFileOptions.forEach { kind ->
                            val iconRes = when (kind) {
                                NoteSingleFileExportKind.SUMMARY_MD,
                                NoteSingleFileExportKind.SUMMARY_TXT -> R.drawable.ic_ci_summary
                                NoteSingleFileExportKind.TRANSCRIPT_MD,
                                NoteSingleFileExportKind.TRANSCRIPT_TXT -> R.drawable.ic_ci_note
                                NoteSingleFileExportKind.AUDIO_WAV -> R.drawable.ic_ci_headphones
                            }
                            ActionOptionCard(
                                iconRes = iconRes,
                                iconTint = MaterialTheme.colorScheme.secondary,
                                title = kind.title,
                                subtitle = kind.subtitle,
                                highlighted = false,
                                enabled = !isSavingPackage,
                                onClick = { onSaveSingleFile(kind) }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Отмена")
                    }
                }
            }
        }
    }
}

@Composable
fun ShareNoteModalDialog(
    note: VoiceNote,
    isCompact: Boolean,
    onShareOption: (NoteSingleFileExportKind) -> Unit,
    onDismiss: () -> Unit
) {
    val hasSummary = note.summary.isNotBlank()
    val hasText = note.text.isNotBlank()
    val hasAudio = !note.audioPath.isNullOrBlank() && File(note.audioPath).exists()

    val options = buildList {
        if (hasSummary) {
            add(NoteSingleFileExportKind.SUMMARY_MD)
            add(NoteSingleFileExportKind.SUMMARY_TXT)
        }
        if (hasText) {
            add(NoteSingleFileExportKind.TRANSCRIPT_MD)
            add(NoteSingleFileExportKind.TRANSCRIPT_TXT)
        }
        if (hasAudio) {
            add(NoteSingleFileExportKind.AUDIO_WAV)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (isCompact) 0.94f else 0.86f)
                .widthIn(max = 480.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(if (isCompact) 18.dp else 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_share),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Поделиться",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (options.isEmpty()) {
                    Text(
                        text = "В этой заметке пока нет текста, конспекта или аудио для отправки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    options.forEach { kind ->
                        val iconRes = when (kind) {
                            NoteSingleFileExportKind.SUMMARY_MD,
                            NoteSingleFileExportKind.SUMMARY_TXT -> R.drawable.ic_ci_summary
                            NoteSingleFileExportKind.TRANSCRIPT_MD,
                            NoteSingleFileExportKind.TRANSCRIPT_TXT -> R.drawable.ic_ci_note
                            NoteSingleFileExportKind.AUDIO_WAV -> R.drawable.ic_ci_headphones
                        }
                        ActionOptionCard(
                            iconRes = iconRes,
                            iconTint = MaterialTheme.colorScheme.primary,
                            title = kind.title,
                            subtitle = kind.subtitle,
                            highlighted = false,
                            enabled = true,
                            onClick = { onShareOption(kind) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Отмена")
                    }
                }
            }
        }
    }
}

@Composable
fun DeleteNoteConfirmDialog(
    note: VoiceNote,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val hasAudio = !note.audioPath.isNullOrBlank() && File(note.audioPath).exists()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Удалить заметку?") },
        text = {
            Text(
                if (hasAudio) {
                    "Конспект, расшифровка и прикреплённая аудиозапись будут удалены с устройства без возможности восстановления."
                } else {
                    "Заметка «${note.title.ifBlank { "Без названия" }}» будет удалена без возможности восстановления."
                }
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmDelete,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text("Удалить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
private fun ActionOptionCard(
    iconRes: Int,
    iconTint: Color,
    title: String,
    subtitle: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
