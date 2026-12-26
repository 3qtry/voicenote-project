package com.example.voicenote.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Живой индикатор громкости микрофона на основе реальной RMS-амплитуды [audioLevel] (0f..1f).
 */
@Composable
fun AudioWaveform(
    isRecording: Boolean,
    isPaused: Boolean,
    audioLevel: Float,
    barCount: Int = 24,
    modifier: Modifier = Modifier
) {
    val history = remember(barCount) {
        mutableStateListOf<Float>().apply {
            repeat(barCount) { add(0.08f) }
        }
    }
    val latestLevel by rememberUpdatedState(audioLevel)
    val latestPaused by rememberUpdatedState(isPaused)

    LaunchedEffect(isRecording, barCount) {
        if (!isRecording) {
            for (i in history.indices) {
                history[i] = 0.08f
            }
            return@LaunchedEffect
        }

        while (isRecording) {
            val nextVal = if (latestPaused) {
                0.08f
            } else {
                latestLevel.coerceIn(0.08f, 1.0f)
            }
            if (history.isNotEmpty()) {
                history.removeAt(0)
                history.add(nextVal)
            }
            delay(75L)
        }
    }

    val activeColor = if (isPaused) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.primary
    }
    val idleColor = MaterialTheme.colorScheme.outline

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
    ) {
        val count = history.size.coerceAtLeast(1)
        val gapPx = 3.dp.toPx()
        val totalGaps = gapPx * (count - 1)
        val barWidth = ((size.width - totalGaps) / count.toFloat()).coerceAtLeast(2.dp.toPx())
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

        for (i in 0 until count) {
            val amp = history[i].coerceIn(0.08f, 1.0f)
            val barHeight = (size.height * amp).coerceAtLeast(4.dp.toPx())
            val x = i * (barWidth + gapPx)
            val y = (size.height - barHeight) / 2f

            drawRoundRect(
                color = if (isRecording) activeColor else idleColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = corner
            )
        }
    }
}
