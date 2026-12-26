package com.example.voicenote.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.voicenote.MainActivity
import com.example.voicenote.audio.WavFileWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.sqrt

data class CompletedRecording(
    val wavFile: File?,
    val durationMs: Long
)

class RecordingService : Service() {

    private val binder = RecordingBinder()
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var recordingJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var currentOutputFile: File? = null
    private var activeWriter: WavFileWriter? = null
    private val writerLock = Any()

    private val _durationSeconds = MutableStateFlow(0)
    val durationSeconds: StateFlow<Int> = _durationSeconds.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _pcmChunkFlow = MutableSharedFlow<FloatArray>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val pcmChunkFlow: SharedFlow<FloatArray> = _pcmChunkFlow.asSharedFlow()

    inner class RecordingBinder : Binder() {
        fun getService(): RecordingService = this@RecordingService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val outputPath = intent.getStringExtra(EXTRA_OUTPUT_PATH)
                if (!outputPath.isNullOrBlank()) {
                    startRecordingInForeground(File(outputPath))
                }
            }
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopAndFinalizeRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecordingInForeground(targetFile: File) {
        if (_isRecording.value) return

        currentOutputFile = targetFile
        _durationSeconds.value = 0
        _isPaused.value = false
        _audioLevel.value = 0f
        _isRecording.value = true

        acquireWakeLock()

        val notification = buildNotification(isPaused = false, seconds = 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        recordingJob = serviceScope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            // Читаем блоками по ~100 мс (1600 отсчётов = 3200 байт) для плавного RMS и живого VAD
            val readChunkShorts = 1600
            val recordBufferBytes = maxOf(minBuf, readChunkShorts * 4)

            var audioRecord: AudioRecord? = null
            var writer: WavFileWriter? = null

            try {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recordBufferBytes
                )

                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioRecord failed to initialize")
                    _isRecording.value = false
                    stopForegroundCompat()
                    releaseWakeLock()
                    stopSelf()
                    return@launch
                }

                writer = WavFileWriter(targetFile, SAMPLE_RATE)
                synchronized(writerLock) {
                    activeWriter = writer
                }

                audioRecord.startRecording()
                val shortBuf = ShortArray(readChunkShorts)

                val timerJob = launch {
                    var ticksSinceHeaderFlush = 0
                    while (isActive && _isRecording.value) {
                        delay(1000L)
                        if (!_isPaused.value && _isRecording.value) {
                            val updatedSec = _durationSeconds.value + 1
                            _durationSeconds.value = updatedSec
                            updateNotification(isPaused = false, seconds = updatedSec)
                            ticksSinceHeaderFlush++
                            if (ticksSinceHeaderFlush >= 5) {
                                ticksSinceHeaderFlush = 0
                                synchronized(writerLock) {
                                    runCatching { activeWriter?.flushHeader() }
                                }
                            }
                        }
                    }
                }

                try {
                    while (isActive && _isRecording.value) {
                        val readCount = audioRecord.read(shortBuf, 0, shortBuf.size)
                        if (readCount <= 0) {
                            delay(10L)
                            continue
                        }

                        if (_isPaused.value) {
                            _audioLevel.value = 0f
                            continue
                        }

                        // 1. Надёжно пишем PCM 16-bit сразу в WAV-файл на диске
                        synchronized(writerLock) {
                            activeWriter?.writeSamples(shortBuf, 0, readCount)
                        }

                        // 2. Считаем RMS-амплитуду для индикатора волны и отправляем чанк в живой VAD
                        val floatChunk = FloatArray(readCount)
                        var sumSquares = 0.0
                        for (i in 0 until readCount) {
                            val norm = shortBuf[i] / 32768.0f
                            floatChunk[i] = norm
                            sumSquares += (norm * norm).toDouble()
                        }

                        val rms = sqrt(sumSquares / readCount.toDouble()).toFloat()
                        // Масштабируем RMS для чувствительной визуализации речи
                        val displayLevel = sqrt((rms * 4.5f).coerceIn(0f, 1f))
                        _audioLevel.value = displayLevel

                        _pcmChunkFlow.tryEmit(floatChunk)
                    }
                } finally {
                    timerJob.cancel()
                }
            } catch (se: SecurityException) {
                Log.e(TAG, "Microphone permission denied in RecordingService", se)
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error in recording loop", e)
            } finally {
                _audioLevel.value = 0f
                runCatching { audioRecord?.stop() }
                runCatching { audioRecord?.release() }
                synchronized(writerLock) {
                    runCatching { activeWriter?.close() }
                    activeWriter = null
                }
                releaseWakeLock()
            }
        }
    }

    fun pauseRecording() {
        if (!_isRecording.value || _isPaused.value) return
        _isPaused.value = true
        _audioLevel.value = 0f
        synchronized(writerLock) {
            runCatching { activeWriter?.flushHeader() }
        }
        updateNotification(isPaused = true, seconds = _durationSeconds.value)
    }

    fun resumeRecording() {
        if (!_isRecording.value || !_isPaused.value) return
        _isPaused.value = false
        updateNotification(isPaused = false, seconds = _durationSeconds.value)
    }

    fun stopAndFinalizeRecording(): CompletedRecording {
        _isRecording.value = false
        _isPaused.value = false
        _audioLevel.value = 0f

        val job = recordingJob
        recordingJob = null
        job?.cancel()

        var finalDurationMs = _durationSeconds.value * 1000L
        synchronized(writerLock) {
            activeWriter?.let { w ->
                finalDurationMs = w.durationMs
                runCatching { w.close() }
            }
            activeWriter = null
        }

        val outFile = currentOutputFile
        if (outFile != null && outFile.exists() && finalDurationMs == 0L && outFile.length() > 44L) {
            finalDurationMs = ((outFile.length() - 44L) / 2L * 1000L) / SAMPLE_RATE.toLong()
        }

        stopForegroundCompat()
        releaseWakeLock()
        stopSelf()

        return CompletedRecording(
            wavFile = outFile,
            durationMs = finalDurationMs
        )
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "VoiceNote:RecordingWakeLock"
            ).apply {
                setReferenceCounted(false)
                // Таймаут до 6 часов непрерывной записи
                acquire(6L * 60L * 60L * 1000L)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to acquire PARTIAL_WAKE_LOCK", err)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            wakeLock = null
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun updateNotification(isPaused: Boolean, seconds: Int) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(isPaused, seconds))
    }

    private fun buildNotification(isPaused: Boolean, seconds: Int): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val mins = seconds / 60
        val secs = seconds % 60
        val formatted = String.format(Locale.US, "%02d:%02d", mins, secs)
        val statusText = if (isPaused) {
            "Запись на паузе • $formatted"
        } else {
            "Запись и расшифровка идут в фоне • $formatted"
        }

        val toggleIntent = Intent(this, RecordingService::class.java).apply {
            action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        }
        val pendingToggle = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VoiceNote Диктофон")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                0,
                if (isPaused) "Продолжить" else "Пауза",
                pendingToggle
            )
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Фоновая запись звука",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        synchronized(writerLock) {
            runCatching { activeWriter?.close() }
            activeWriter = null
        }
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val CHANNEL_ID = "RECORDING_CHANNEL"
        private const val NOTIFICATION_ID = 1
        const val SAMPLE_RATE = 16000

        const val ACTION_START = "ACTION_START"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_RESUME = "ACTION_RESUME"
        const val ACTION_STOP = "ACTION_STOP"
        const val EXTRA_OUTPUT_PATH = "EXTRA_OUTPUT_PATH"
    }
}
