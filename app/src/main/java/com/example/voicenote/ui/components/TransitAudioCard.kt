package com.example.voicenote.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.voicenote.R
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.sync.AudioTransferState
import java.util.Locale

/**
 * Компактная карточка управления транзитным аудио заметки:
 * - если идёт сжатие/отправка/скачивание — показывает прогресс и кнопку отмены;
 * - если локальное аудио есть — позволяет отправить его в TTL-буфер или удалить оттуда;
 * - если локального аудио нет, но есть активное в облаке — предлагает скачать или сразу скачать и расшифровать.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransitAudioCard(
    note: VoiceNote,
    hasLocalAudio: Boolean,
    isLoggedIn: Boolean,
    isBusyTranscribing: Boolean,
    transferState: AudioTransferState?,
    isCompact: Boolean = false,
    onUploadAudio: () -> Unit,
    onDownloadAudio: (andTranscribe: Boolean) -> Unit,
    onDeleteRemoteAudio: () -> Unit,
    onCancelTransfer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val now = System.currentTimeMillis()
    val hasActiveRemote = note.hasActiveRemoteAudio(now)

    // В офлайне без активных облачных данных ничего не показываем
    if (transferState == null && !hasActiveRemote && (!isLoggedIn || !hasLocalAudio)) {
        return
    }

    val remainingLabel = note.remoteAudioExpiresAt?.let { formatRemainingTtl(it - now) }
    val sizeLabel = note.remoteAudioSizeBytes?.takeIf { it > 0L }?.let { formatSizeMb(it) }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (!hasLocalAudio && hasActiveRemote) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = if (!hasLocalAudio && hasActiveRemote) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
        } else {
            null
        },
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (transferState != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = transferState.detail.ifBlank { "Передача аудио..." },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onCancelTransfer,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = "Отмена",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (transferState.progress != null) {
                    LinearProgressIndicator(
                        progress = { transferState.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            } else if (!hasLocalAudio && hasActiveRemote) {
                val metaParts = listOfNotNull(sizeLabel, remainingLabel?.let { "ещё $it" }).joinToString(" • ")
                Text(
                    text = if (metaParts.isNotEmpty()) {
                        "Аудио доступно в облачном буфере ($metaParts)"
                    } else {
                        "Аудио доступно в облачном буфере"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { onDownloadAudio(true) },
                        enabled = isLoggedIn && !isBusyTranscribing,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_download),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Скачать и расшифровать", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { onDownloadAudio(false) },
                        enabled = isLoggedIn,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text("Только скачать", style = MaterialTheme.typography.labelSmall)
                    }
                    if (isLoggedIn) {
                        OutlinedButton(
                            onClick = onDeleteRemoteAudio,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_trash),
                                contentDescription = "Удалить из облака",
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            } else if (hasLocalAudio && hasActiveRemote) {
                val metaParts = listOfNotNull(sizeLabel, remainingLabel?.let { "ещё $it" }).joinToString(" • ")
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_check),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (metaParts.isNotEmpty()) {
                                "Аудио в облаке ($metaParts)"
                            } else {
                                "Аудио в облачном буфере"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isLoggedIn) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = onUploadAudio,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("Продлить", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(
                                onClick = onDeleteRemoteAudio,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("Удалить из облака", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            } else if (hasLocalAudio && isLoggedIn) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Нужно обработать на другом устройстве?",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    OutlinedButton(
                        onClick = onUploadAudio,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_share),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Отправить аудио в буфер", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

private fun formatSizeMb(bytes: Long): String {
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb < 0.1) {
        "${(bytes / 1024L).coerceAtLeast(1L)} КБ"
    } else {
        String.format(Locale.US, "%.1f МБ", mb)
    }
}

private fun formatRemainingTtl(remainingMs: Long): String {
    if (remainingMs <= 0L) return "< 1 ч."
    val totalHours = remainingMs / (60L * 60L * 1000L)
    val days = totalHours / 24L
    return when {
        days >= 1L -> "$days дн."
        totalHours >= 1L -> "$totalHours ч."
        else -> "< 1 ч."
    }
}
