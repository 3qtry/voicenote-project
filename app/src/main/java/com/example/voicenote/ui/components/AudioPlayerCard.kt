package com.example.voicenote.ui.components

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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.voicenote.R
import com.example.voicenote.audio.AudioPlaybackState
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioPlayerCard(
    audioPath: String,
    fallbackDurationMs: Long,
    playbackState: AudioPlaybackState,
    retranscribeEnabled: Boolean,
    onTogglePlay: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipRelative: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onRetranscribe: () -> Unit,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isThisNoteLoaded = playbackState.audioPath == audioPath
    val isPlaying = isThisNoteLoaded && playbackState.isPlaying
    val totalDurationMs = when {
        isThisNoteLoaded && playbackState.durationMs > 0L -> playbackState.durationMs
        else -> fallbackDurationMs.coerceAtLeast(0L)
    }
    val currentPosMs = if (isThisNoteLoaded) playbackState.positionMs.coerceIn(0L, totalDurationMs.coerceAtLeast(1L)) else 0L

    var isDragging by remember(audioPath) { mutableStateOf(false) }
    var dragFraction by remember(audioPath) { mutableFloatStateOf(0f) }

    val sliderValue = if (isDragging) {
        dragFraction
    } else if (totalDurationMs > 0L) {
        (currentPosMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val displayedPositionMs = if (isDragging && totalDurationMs > 0L) {
        (dragFraction * totalDurationMs.toFloat()).toLong()
    } else {
        currentPosMs
    }

    val speedText = if (playbackState.speed % 1.0f == 0f) {
        String.format(Locale.US, "%.0fx", playbackState.speed)
    } else {
        String.format(Locale.US, "%sx", playbackState.speed.toString().trimEnd('0').trimEnd('.'))
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (isCompact) 10.dp else 14.dp,
                    vertical = if (isCompact) 8.dp else 10.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 0.dp)
        ) {
            if (isCompact) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onTogglePlay,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (isPlaying) R.drawable.ic_ci_pause else R.drawable.ic_ci_play
                            ),
                            contentDescription = if (isPlaying) "Пауза" else "Слушать",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (isPlaying) "Пауза" else "Слушать",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = { onSkipRelative(-10_000L) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_rewind),
                            contentDescription = "Назад 10с",
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("10с", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = { onSkipRelative(10_000L) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("10с", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        Spacer(modifier = Modifier.width(3.dp))
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_forward),
                            contentDescription = "Вперёд 10с",
                            modifier = Modifier.size(13.dp)
                        )
                    }

                    OutlinedButton(
                        onClick = onCycleSpeed,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(speedText, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${formatTimeMs(displayedPositionMs)} / ${formatTimeMs(totalDurationMs)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onRetranscribe,
                        enabled = retranscribeEnabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_reload),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Перерасшифровать", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onTogglePlay,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                painter = painterResource(
                                    id = if (isPlaying) R.drawable.ic_ci_pause else R.drawable.ic_ci_play
                                ),
                                contentDescription = if (isPlaying) "Пауза" else "Слушать",
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isPlaying) "Пауза" else "Слушать",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        OutlinedButton(
                            onClick = { onSkipRelative(-10_000L) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_rewind),
                                contentDescription = "Назад 10с",
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("10с", style = MaterialTheme.typography.labelSmall)
                        }

                        OutlinedButton(
                            onClick = { onSkipRelative(10_000L) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text("10с", style = MaterialTheme.typography.labelSmall)
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_forward),
                                contentDescription = "Вперёд 10с",
                                modifier = Modifier.size(14.dp)
                            )
                        }

                        OutlinedButton(
                            onClick = onCycleSpeed,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(speedText, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "${formatTimeMs(displayedPositionMs)} / ${formatTimeMs(totalDurationMs)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onRetranscribe,
                            enabled = retranscribeEnabled,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_reload),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Перерасшифровать", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (totalDurationMs > 0L) {
                Spacer(modifier = Modifier.height(2.dp))
                Slider(
                    value = sliderValue,
                    onValueChange = { frac ->
                        isDragging = true
                        dragFraction = frac.coerceIn(0f, 1f)
                    },
                    onValueChangeFinished = {
                        val targetMs = (dragFraction * totalDurationMs.toFloat()).toLong()
                        isDragging = false
                        onSeekTo(targetMs)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                )
            }
        }
    }
}

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L)) / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
