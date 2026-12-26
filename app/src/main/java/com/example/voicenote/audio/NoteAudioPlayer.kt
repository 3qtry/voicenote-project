package com.example.voicenote.audio

import android.media.MediaPlayer
import android.media.PlaybackParams
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class AudioPlaybackState(
    val audioPath: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f
)

class NoteAudioPlayer(
    private val scope: CoroutineScope
) {

    private var mediaPlayer: MediaPlayer? = null
    private var loadedFilePath: String? = null
    private var progressTickerJob: Job? = null

    private val _state = MutableStateFlow(AudioPlaybackState())
    val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    fun togglePlayPause(audioPath: String) {
        val file = File(audioPath)
        if (!file.exists()) return

        val mp = ensureLoaded(audioPath) ?: return
        if (mp.isPlaying) {
            runCatching { mp.pause() }
            stopTicker()
            _state.value = _state.value.copy(
                isPlaying = false,
                positionMs = mp.currentPosition.toLong().coerceAtLeast(0L)
            )
        } else {
            val dur = mp.duration.toLong().coerceAtLeast(0L)
            if (dur > 0L && mp.currentPosition >= dur - 200L) {
                runCatching { mp.seekTo(0) }
            }
            startWithCurrentSpeed(mp)
        }
    }

    fun playFromTimestamp(audioPath: String, targetMs: Long) {
        val file = File(audioPath)
        if (!file.exists()) return

        val mp = ensureLoaded(audioPath) ?: return
        val dur = mp.duration.toLong().coerceAtLeast(0L)
        val clamped = if (dur > 0L) targetMs.coerceIn(0L, dur) else targetMs.coerceAtLeast(0L)
        runCatching { mp.seekTo(clamped.toInt()) }
        _state.value = _state.value.copy(positionMs = clamped)
        startWithCurrentSpeed(mp)
    }

    fun seekTo(audioPath: String, targetMs: Long) {
        val file = File(audioPath)
        if (!file.exists()) return

        val mp = ensureLoaded(audioPath) ?: return
        val dur = mp.duration.toLong().coerceAtLeast(0L)
        val clamped = if (dur > 0L) targetMs.coerceIn(0L, dur) else targetMs.coerceAtLeast(0L)
        runCatching { mp.seekTo(clamped.toInt()) }
        _state.value = _state.value.copy(positionMs = clamped)
    }

    fun skipRelative(audioPath: String, deltaMs: Long) {
        val mp = if (loadedFilePath == audioPath && mediaPlayer != null) {
            mediaPlayer!!
        } else {
            ensureLoaded(audioPath) ?: return
        }
        val dur = mp.duration.toLong().coerceAtLeast(0L)
        val nextPos = (mp.currentPosition.toLong() + deltaMs).let { raw ->
            if (dur > 0L) raw.coerceIn(0L, dur) else raw.coerceAtLeast(0L)
        }
        runCatching { mp.seekTo(nextPos.toInt()) }
        _state.value = _state.value.copy(positionMs = nextPos)
    }

    fun cycleSpeed() {
        val current = _state.value.speed
        val nextIndex = (SPEED_STEPS.indexOfFirst { it == current } + 1) % SPEED_STEPS.size
        val nextSpeed = SPEED_STEPS[nextIndex]
        _state.value = _state.value.copy(speed = nextSpeed)

        // Применяем PlaybackParams сразу только если идёт воспроизведение, чтобы не вызвать автозапуск на паузе
        val mp = mediaPlayer
        if (mp != null && mp.isPlaying) {
            runCatching {
                mp.playbackParams = PlaybackParams().setSpeed(nextSpeed)
            }.onFailure { err ->
                Log.w(TAG, "Failed to update playback speed to $nextSpeed", err)
            }
        }
    }

    fun stopIfMatching(audioPath: String?) {
        if (audioPath != null && loadedFilePath == audioPath) {
            stop()
        }
    }

    fun stop() {
        stopTicker()
        runCatching {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
        mediaPlayer = null
        loadedFilePath = null
        _state.value = AudioPlaybackState(speed = _state.value.speed)
    }

    fun release() {
        stop()
    }

    private fun ensureLoaded(audioPath: String): MediaPlayer? {
        val existing = mediaPlayer
        if (existing != null && loadedFilePath == audioPath) {
            return existing
        }

        stop()

        return runCatching {
            MediaPlayer().apply {
                setDataSource(audioPath)
                prepare()
                setOnCompletionListener { player ->
                    stopTicker()
                    val dur = runCatching { player.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        positionMs = dur
                    )
                }
            }.also { prepared ->
                mediaPlayer = prepared
                loadedFilePath = audioPath
                val dur = prepared.duration.toLong().coerceAtLeast(0L)
                _state.value = _state.value.copy(
                    audioPath = audioPath,
                    isPlaying = false,
                    positionMs = 0L,
                    durationMs = dur
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to prepare MediaPlayer for $audioPath", err)
        }.getOrNull()
    }

    private fun startWithCurrentSpeed(mp: MediaPlayer) {
        val targetSpeed = _state.value.speed
        runCatching {
            mp.playbackParams = PlaybackParams().setSpeed(targetSpeed)
        }.onFailure {
            runCatching { mp.start() }
        }
        if (!mp.isPlaying) {
            runCatching { mp.start() }
        }
        _state.value = _state.value.copy(
            isPlaying = mp.isPlaying,
            durationMs = mp.duration.toLong().coerceAtLeast(_state.value.durationMs)
        )
        startTicker()
    }

    private fun startTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null && mp.isPlaying) {
                    val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
                    val dur = runCatching { mp.duration.toLong() }.getOrDefault(_state.value.durationMs).coerceAtLeast(0L)
                    _state.value = _state.value.copy(
                        isPlaying = true,
                        positionMs = pos,
                        durationMs = dur
                    )
                }
                delay(200L)
            }
        }
    }

    private fun stopTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
    }

    companion object {
        private const val TAG = "NoteAudioPlayer"
        private val SPEED_STEPS = listOf(1.0f, 1.25f, 1.5f, 2.0f)
    }
}
