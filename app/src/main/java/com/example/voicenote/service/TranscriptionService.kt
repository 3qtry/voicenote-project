package com.example.voicenote.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.voicenote.MainActivity
import com.example.voicenote.R
import com.example.voicenote.VoiceNoteApp
import com.example.voicenote.asr.EngineState
import com.example.voicenote.audio.WavStreamReader
import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground-сервис фоновой расшифровки аудио.
 * Удерживает PARTIAL_WAKE_LOCK и Foreground-приоритет, поэтому расшифровка не останавливается
 * при сворачивании приложения в карусель HarmonyOS, закрытии экрана или блокировке планшета.
 */
class TranscriptionService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var workerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var lastNotificationEmitMs = 0L
    private var lastNotifiedPercent = -1

    private val app: VoiceNoteApp
        get() = application as VoiceNoteApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        app.transcriptionCoordinator.registerCancelHandler {
            cancelActiveWork()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                app.transcriptionCoordinator.requestCancelAll()
                return START_NOT_STICKY
            }
            ACTION_PROCESS_QUEUE, null -> {
                ensureForegroundStarted()
                ensureWorkerRunning()
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureForegroundStarted() {
        acquireWakeLock()
        val initialNotification = buildProgressNotification(
            title = "Подготовка расшифровки...",
            subtitle = "Фоновая обработка аудио",
            percent = null,
            noteId = null
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                PROGRESS_NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(PROGRESS_NOTIFICATION_ID, initialNotification)
        }
    }

    private fun ensureWorkerRunning() {
        if (workerJob?.isActive == true) return

        workerJob = serviceScope.launch {
            val coordinator = app.transcriptionCoordinator
            try {
                while (true) {
                    val nextItem = coordinator.pollNextWorkItem() ?: break
                    when (nextItem) {
                        is TranscriptionWorkItem.ImportUriItem -> {
                            ensureAsrModelLoaded()
                            processImportItem(nextItem)
                        }
                        is TranscriptionWorkItem.TranscribeWavItem -> {
                            ensureAsrModelLoaded()
                            processWavItem(nextItem)
                        }
                        is TranscriptionWorkItem.FinalizeRecordingItem -> {
                            ensureAsrModelLoaded()
                            processFinalizeRecording(nextItem)
                        }
                        is TranscriptionWorkItem.SummarizeNoteItem -> {
                            processSummarizeNote(nextItem)
                        }
                    }
                }
            } catch (_: CancellationException) {
                Log.i(TAG, "Background task cancelled by user")
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error in TranscriptionService worker", e)
            } finally {
                coordinator.setSummarizingNoteId(null)
                coordinator.updateProgressState(
                    transcribing = false,
                    status = null,
                    progressFraction = null
                )
                stopForegroundCompat()
                releaseWakeLock()
                stopSelf()
            }
        }
    }

    private suspend fun ensureAsrModelLoaded() {
        if (app.asrEngine.engineState.value !is EngineState.Ready) {
            val activeModel = app.modelManager.getActiveModel()
                ?: app.modelManager.refreshInstalledModels()
            if (activeModel != null) {
                app.asrEngine.loadModel(activeModel)
            }
        }
    }

    private suspend fun processSummarizeNote(item: TranscriptionWorkItem.SummarizeNoteItem) {
        val coordinator = app.transcriptionCoordinator
        val noteRepository = app.noteRepository
        val existing = noteRepository.getNoteById(item.noteId) ?: return
        val llmModel = app.llmModelManager.getActiveModel()
            ?: app.llmModelManager.refreshInstalledModels()

        if (llmModel == null) {
            coordinator.emitUiMessage("Сначала установите локальную модель для конспектов в менеджере моделей")
            return
        }

        val previousSummary = existing.summary
        val previousSummaryModel = existing.summaryModelUsed
        val labelName = existing.title.ifBlank { item.noteTitle.ifBlank { "Заметка" } }
        val summaryModelLabel = "${llmModel.displayName} • ${item.style.badgeLabel}"

        coordinator.setSummarizingNoteId(item.noteId)
        noteRepository.upsertNote(
            existing.copy(
                status = NoteStatus.SUMMARIZING.name,
                updatedAt = System.currentTimeMillis()
            )
        )

        var streamedAnyText = false

        try {
            lastNotifiedPercent = -1
            reportProgress(
                statusLine = "Конспект: подготовка модели ${llmModel.displayName}...",
                notifTitle = "Создание конспекта...",
                notifSubtitle = labelName,
                fraction = 0.02f,
                noteId = item.noteId,
                forceNotify = true
            )

            val imageFiles = item.photoPaths.map { File(it) }.filter { it.exists() && it.length() > 0L }
            val result = app.llamaSummaryEngine.summarize(
                model = llmModel,
                noteTitle = labelName,
                sourceTranscript = item.sourceText,
                imageFiles = imageFiles,
                style = item.style,
                onProgress = { progress, statusLabel, liveSummary ->
                    val pctSuffix = progress?.let { " ${(it * 100).toInt().coerceIn(0, 100)}%" }.orEmpty()
                    reportProgress(
                        statusLine = "Конспект ($statusLabel)",
                        notifTitle = "Создание конспекта$pctSuffix",
                        notifSubtitle = "$labelName • $statusLabel",
                        fraction = progress,
                        noteId = item.noteId,
                        forceNotify = progress != null && progress >= 0.99f
                    )
                    if (!liveSummary.isNullOrBlank()) {
                        streamedAnyText = true
                        noteRepository.updateSummary(
                            id = item.noteId,
                            summary = liveSummary,
                            summaryModelUsed = summaryModelLabel
                        )
                    }
                }
            )

            result.fold(
                onSuccess = { finalSummary ->
                    val latest = noteRepository.getNoteById(item.noteId) ?: existing
                    noteRepository.upsertNote(
                        latest.copy(
                            summary = finalSummary,
                            summaryModelUsed = summaryModelLabel,
                            status = NoteStatus.READY.name,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    postCompletionNotification(
                        noteId = item.noteId,
                        noteTitle = labelName,
                        previewText = "",
                        isError = false,
                        customTitle = "Конспект готов",
                        customBody = "Создан конспект (${item.style.badgeLabel.lowercase()}) «$labelName»"
                    )
                },
                onFailure = { err ->
                    val latest = noteRepository.getNoteById(item.noteId) ?: existing
                    noteRepository.upsertNote(
                        latest.copy(
                            summary = previousSummary,
                            summaryModelUsed = previousSummaryModel,
                            status = NoteStatus.READY.name,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    val errText = err.localizedMessage ?: "неизвестная ошибка модели"
                    coordinator.emitUiMessage("Не удалось создать конспект: $errText")
                    postCompletionNotification(
                        noteId = item.noteId,
                        noteTitle = labelName,
                        previewText = errText,
                        isError = true,
                        customTitle = "Ошибка создания конспекта"
                    )
                }
            )
        } catch (ce: CancellationException) {
            val latest = noteRepository.getNoteById(item.noteId) ?: existing
            noteRepository.upsertNote(
                latest.copy(
                    summary = if (streamedAnyText && previousSummary.isBlank()) {
                        "${latest.summary}\n\n[Создание конспекта остановлено]".trim()
                    } else {
                        previousSummary
                    },
                    summaryModelUsed = if (streamedAnyText && previousSummary.isBlank()) {
                        summaryModelLabel
                    } else {
                        previousSummaryModel
                    },
                    status = NoteStatus.READY.name,
                    updatedAt = System.currentTimeMillis()
                )
            )
            throw ce
        } finally {
            coordinator.setSummarizingNoteId(null)
        }
    }

    private suspend fun processImportItem(item: TranscriptionWorkItem.ImportUriItem) {
        val coordinator = app.transcriptionCoordinator
        val noteRepository = app.noteRepository
        val audioImporter = app.audioImporter

        val prefix = if (item.batchTotal > 1) "(${item.batchIndex}/${item.batchTotal}) " else ""
        val rawFileName = audioImporter.queryDisplayName(item.uri)
        val cleanTitle = rawFileName
            .substringBeforeLast('.')
            .takeIf { it.isNotBlank() }
            ?.take(100)
            ?: "Импортированная запись"

        val placeholder = VoiceNote(
            title = cleanTitle,
            text = "Конвертация аудиофайла «$rawFileName» в 16 kHz WAV...",
            status = NoteStatus.TRANSCRIBING.name
        )
        noteRepository.upsertNote(placeholder)
        if (item.batchIndex == 1) {
            coordinator.notifyNoteCreated(placeholder.id)
        }

        try {
            lastNotifiedPercent = -1
            reportProgress(
                statusLine = "${prefix}Декодирование 0%: $rawFileName",
                notifTitle = "${prefix}Декодирование аудио: 0%",
                notifSubtitle = cleanTitle,
                fraction = 0f,
                noteId = placeholder.id,
                forceNotify = true
            )

            val convertedResult = runCatching {
                audioImporter.convertUriToNormalizedWav(
                    uri = item.uri,
                    noteId = placeholder.id,
                    onDecodeProgress = { frac ->
                        val pct = (frac * 100).toInt().coerceIn(0, 100)
                        reportProgress(
                            statusLine = "${prefix}Декодирование $pct%: $rawFileName",
                            notifTitle = "${prefix}Декодирование аудио: $pct%",
                            notifSubtitle = cleanTitle,
                            fraction = frac,
                            noteId = placeholder.id
                        )
                    }
                )
            }

            if (convertedResult.isFailure) {
                val err = convertedResult.exceptionOrNull()
                if (err is CancellationException) throw err
                val errMsg = "Не удалось декодировать аудиофайл «$rawFileName»: ${err?.localizedMessage ?: "ошибка формата"}"
                noteRepository.upsertNote(
                    placeholder.copy(
                        text = errMsg,
                        status = NoteStatus.ERROR.name,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                postCompletionNotification(
                    noteId = placeholder.id,
                    noteTitle = cleanTitle,
                    previewText = errMsg,
                    isError = true
                )
                return
            }

            val converted = convertedResult.getOrThrow()
            val readyEngine = app.asrEngine.engineState.value as? EngineState.Ready

            if (readyEngine == null) {
                noteRepository.upsertNote(
                    placeholder.copy(
                        text = "Аудиофайл импортирован и сохранён. Установите модель в менеджере моделей и нажмите «Перерасшифровать».",
                        audioPath = converted.wavFile.absolutePath,
                        durationMs = converted.durationMs,
                        status = NoteStatus.READY.name,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return
            }

            val withAudioNote = placeholder.copy(
                text = "Расшифровка через ${readyEngine.model.displayName}...",
                audioPath = converted.wavFile.absolutePath,
                durationMs = converted.durationMs,
                modelUsed = readyEngine.model.displayName,
                status = NoteStatus.TRANSCRIBING.name,
                updatedAt = System.currentTimeMillis()
            )
            noteRepository.upsertNote(withAudioNote)

            runWavTranscriptionPipeline(
                noteId = withAudioNote.id,
                wavFile = converted.wavFile,
                durationMs = converted.durationMs,
                modelName = readyEngine.model.displayName,
                statusPrefix = prefix,
                labelName = cleanTitle
            )
        } catch (ce: CancellationException) {
            markNoteStoppedOnCancel(placeholder.id, fallbackOriginalText = null)
            throw ce
        }
    }

    private suspend fun processWavItem(item: TranscriptionWorkItem.TranscribeWavItem) {
        val noteRepository = app.noteRepository
        val existing = noteRepository.getNoteById(item.noteId) ?: return
        val originalText = existing.text

        if (!item.wavFile.exists()) {
            noteRepository.upsertNote(
                existing.copy(
                    text = "${existing.text}\n\n[Исходный аудиофайл не найден на диске]".trim(),
                    status = NoteStatus.READY.name,
                    updatedAt = System.currentTimeMillis()
                )
            )
            return
        }

        val readyEngine = app.asrEngine.engineState.value as? EngineState.Ready ?: return

        try {
            if (item.isRetranscribe) {
                noteRepository.upsertNote(
                    existing.copy(
                        text = "Повторная расшифровка через ${readyEngine.model.displayName}...",
                        modelUsed = readyEngine.model.displayName,
                        status = NoteStatus.TRANSCRIBING.name,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }

            val actualDuration = WavStreamReader.inspectWav(item.wavFile)?.durationMs ?: item.durationMs
            runWavTranscriptionPipeline(
                noteId = existing.id,
                wavFile = item.wavFile,
                durationMs = actualDuration,
                modelName = readyEngine.model.displayName,
                statusPrefix = "",
                labelName = item.labelName
            )
        } catch (ce: CancellationException) {
            markNoteStoppedOnCancel(
                noteId = existing.id,
                fallbackOriginalText = if (item.isRetranscribe) originalText else null
            )
            throw ce
        }
    }

    private suspend fun processFinalizeRecording(item: TranscriptionWorkItem.FinalizeRecordingItem) {
        val noteId = item.noteId
        try {
            reportProgress(
                statusLine = "Доработка финальной фразы...",
                notifTitle = "Завершение расшифровки записи...",
                notifSubtitle = "Обработка финального сегмента",
                fraction = null,
                noteId = noteId,
                forceNotify = true
            )

            item.streamingJob?.cancelAndJoin()

            val liveFinalText = runCatching {
                item.liveSession?.finishAndFlush().orEmpty()
            }.getOrDefault("")

            val modelName = (app.asrEngine.engineState.value as? EngineState.Ready)?.model?.displayName ?: "ASR"
            val wavFile = item.wavFile
            val wavDurationMs = item.wavDurationMs

            if (liveFinalText.isBlank() && wavFile != null && wavFile.exists() && wavDurationMs > 1500L && noteId != null) {
                val existing = app.noteRepository.getNoteById(noteId)
                if (existing != null) {
                    app.noteRepository.upsertNote(
                        existing.copy(
                            title = "Расшифровка...",
                            audioPath = wavFile.absolutePath,
                            durationMs = wavDurationMs,
                            status = NoteStatus.TRANSCRIBING.name,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
                runWavTranscriptionPipeline(
                    noteId = noteId,
                    wavFile = wavFile,
                    durationMs = wavDurationMs,
                    modelName = modelName,
                    statusPrefix = "",
                    labelName = "Запись с микрофона"
                )
            } else if (noteId != null) {
                val existing = app.noteRepository.getNoteById(noteId) ?: return
                val cleanText = liveFinalText.trim()
                val errorFallback = if (wavDurationMs < 500L) {
                    "Запись слишком короткая или звук с микрофона не поступил."
                } else {
                    "Речь на записи не обнаружена."
                }
                val resolvedText = cleanText.ifBlank { errorFallback }
                val autoTitle = if (cleanText.isBlank()) "Пустая запись" else buildTitleFromTranscript(cleanText)
                val keepUserTitle = existing.title.isNotBlank() &&
                    existing.title != "Запись идёт..." &&
                    existing.title != "Расшифровка..."
                val finalTitle = if (keepUserTitle) existing.title else autoTitle

                app.noteRepository.upsertNote(
                    existing.copy(
                        title = finalTitle,
                        text = resolvedText,
                        audioPath = wavFile?.takeIf { it.exists() }?.absolutePath ?: existing.audioPath,
                        durationMs = if (wavDurationMs > 0L) wavDurationMs else existing.durationMs,
                        status = NoteStatus.READY.name,
                        updatedAt = System.currentTimeMillis()
                    )
                )

                if (cleanText.isNotBlank()) {
                    postCompletionNotification(
                        noteId = noteId,
                        noteTitle = finalTitle,
                        previewText = cleanText,
                        isError = false
                    )
                }
            }
        } finally {
            runCatching { item.liveSession?.close() }
        }
    }

    private suspend fun runWavTranscriptionPipeline(
        noteId: String,
        wavFile: File,
        durationMs: Long,
        modelName: String,
        statusPrefix: String,
        labelName: String
    ) {
        val noteRepository = app.noteRepository
        lastNotifiedPercent = -1

        reportProgress(
            statusLine = "${statusPrefix}Расшифровка 0%: $labelName",
            notifTitle = "${statusPrefix}Расшифровка: 0%",
            notifSubtitle = labelName,
            fraction = 0f,
            noteId = noteId,
            forceNotify = true
        )

        val asrResult = app.asrEngine.transcribeWavFile(
            wavFile = wavFile,
            includeTimestamps = true,
            onProgress = { progress, newTextOrNull ->
                val pct = (progress * 100).toInt().coerceIn(0, 100)
                reportProgress(
                    statusLine = "${statusPrefix}Расшифровка $pct%: $labelName",
                    notifTitle = "${statusPrefix}Расшифровка: $pct%",
                    notifSubtitle = labelName,
                    fraction = progress,
                    noteId = noteId,
                    forceNotify = pct == 100
                )
                if (!newTextOrNull.isNullOrBlank()) {
                    noteRepository.updateText(noteId, newTextOrNull)
                }
            }
        )

        asrResult.fold(
            onSuccess = { text ->
                val current = noteRepository.getNoteById(noteId) ?: return
                val clean = text.trim()
                val finalTitle = if (current.title.isBlank() || current.title == "Расшифровка..." || current.title == "Запись идёт...") {
                    if (clean.isNotBlank()) buildTitleFromTranscript(clean) else labelName
                } else {
                    current.title
                }
                val finalBody = clean.ifBlank { "Речь в аудиофайле не обнаружена." }

                noteRepository.upsertNote(
                    current.copy(
                        title = finalTitle,
                        text = finalBody,
                        durationMs = if (durationMs > 0L) durationMs else current.durationMs,
                        modelUsed = modelName,
                        status = NoteStatus.READY.name,
                        updatedAt = System.currentTimeMillis()
                    )
                )

                postCompletionNotification(
                    noteId = noteId,
                    noteTitle = finalTitle,
                    previewText = finalBody,
                    isError = false
                )
            },
            onFailure = { err ->
                val current = noteRepository.getNoteById(noteId) ?: return
                val errBody = "Ошибка расшифровки: ${err.localizedMessage ?: "неизвестная ошибка"}"
                noteRepository.upsertNote(
                    current.copy(
                        text = errBody,
                        status = NoteStatus.ERROR.name,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                postCompletionNotification(
                    noteId = noteId,
                    noteTitle = current.title.ifBlank { labelName },
                    previewText = errBody,
                    isError = true
                )
            }
        )
    }

    private suspend fun markNoteStoppedOnCancel(noteId: String, fallbackOriginalText: String?) {
        val current = app.noteRepository.getNoteById(noteId) ?: return
        if (current.noteStatus() != NoteStatus.TRANSCRIBING) return
        val partial = current.text
        val finalBody = when {
            partial.startsWith("Повторная расшифровка") && !fallbackOriginalText.isNullOrBlank() -> fallbackOriginalText
            partial.startsWith("Конвертация аудиофайла") ||
                partial.startsWith("Расшифровка через") ||
                partial.startsWith("Повторная расшифровка") -> {
                "Расшифровка остановлена пользователем. Нажмите «Перерасшифровать», чтобы запустить снова."
            }
            else -> "$partial\n\n[Расшифровка остановлена]"
        }
        app.noteRepository.upsertNote(
            current.copy(
                title = if (current.title == "Расшифровка...") "Остановленная запись" else current.title,
                text = finalBody,
                status = NoteStatus.READY.name,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private fun reportProgress(
        statusLine: String,
        notifTitle: String,
        notifSubtitle: String,
        fraction: Float?,
        noteId: String?,
        forceNotify: Boolean = false
    ) {
        app.transcriptionCoordinator.updateProgressState(
            transcribing = true,
            status = statusLine,
            progressFraction = fraction
        )

        if (!canPostNotifications()) return

        val pct = fraction?.let { (it * 100).toInt().coerceIn(0, 100) }
        val now = System.currentTimeMillis()
        val shouldEmit = forceNotify ||
            pct == null ||
            (pct != lastNotifiedPercent && now - lastNotificationEmitMs >= 250L)

        if (shouldEmit) {
            lastNotificationEmitMs = now
            if (pct != null) lastNotifiedPercent = pct
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                PROGRESS_NOTIFICATION_ID,
                buildProgressNotification(
                    title = notifTitle,
                    subtitle = notifSubtitle,
                    percent = pct,
                    noteId = noteId
                )
            )
        }
    }

    private fun buildProgressNotification(
        title: String,
        subtitle: String,
        percent: Int?,
        noteId: String?
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (noteId != null) {
                putExtra(MainActivity.EXTRA_OPEN_NOTE_ID, noteId)
            }
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, TranscriptionService::class.java).apply {
            action = ACTION_CANCEL
        }
        val pendingCancel = PendingIntent.getService(
            this,
            101,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, PROGRESS_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSmallIcon(R.drawable.ic_ci_note)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(R.drawable.ic_ci_close, "Отмена", pendingCancel)

        if (percent != null) {
            builder.setProgress(100, percent.coerceIn(0, 100), false)
        } else {
            builder.setProgress(100, 0, true)
        }

        return builder.build()
    }

    private fun postCompletionNotification(
        noteId: String,
        noteTitle: String,
        previewText: String,
        isError: Boolean,
        customTitle: String? = null,
        customBody: String? = null
    ) {
        if (!canPostNotifications()) return

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_NOTE_ID, noteId)
        }
        val notifId = completionNotifCounter.incrementAndGet()
        val pendingOpen = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = customTitle ?: if (isError) {
            "Ошибка расшифровки"
        } else {
            "Расшифровка завершена"
        }
        val body = customBody ?: if (isError) {
            "«$noteTitle»: ${previewText.take(120)}"
        } else {
            "Готова расшифровка «$noteTitle»"
        }

        val notification = NotificationCompat.Builder(this, DONE_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(if (isError) R.drawable.ic_ci_warning else R.drawable.ic_ci_check)
            .setContentIntent(pendingOpen)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()

        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(notifId, notification)
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun cancelActiveWork() {
        app.transcriptionCoordinator.clearPendingQueue()
        workerJob?.cancel()
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "VoiceNote:TranscriptionWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1000L)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to acquire transcription WakeLock", err)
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

    private fun buildTitleFromTranscript(transcript: String): String {
        val withoutTimestamp = transcript
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.replace(Regex("^\\[\\d{1,2}:\\d{2}(:\\d{2})?]\\s*"), "")
            ?.trim()
            .orEmpty()
        if (withoutTimestamp.isBlank()) return "Новая заметка"
        return if (withoutTimestamp.length > 36) {
            withoutTimestamp.take(36).trimEnd() + "…"
        } else {
            withoutTimestamp
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

            val progressChannel = NotificationChannel(
                PROGRESS_CHANNEL_ID,
                "Прогресс расшифровки",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Показывает процент выполнения фоновой расшифровки аудио"
            }

            val doneChannel = NotificationChannel(
                DONE_CHANNEL_ID,
                "Завершение расшифровки",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Уведомления о готовности текстовых конспектов"
            }

            manager.createNotificationChannel(progressChannel)
            manager.createNotificationChannel(doneChannel)
        }
    }

    override fun onDestroy() {
        app.transcriptionCoordinator.registerCancelHandler(null)
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TranscriptionService"
        private const val PROGRESS_CHANNEL_ID = "TRANSCRIPTION_PROGRESS_CHANNEL"
        private const val DONE_CHANNEL_ID = "TRANSCRIPTION_DONE_CHANNEL"
        private const val PROGRESS_NOTIFICATION_ID = 2
        private val completionNotifCounter = AtomicInteger(1000)

        const val ACTION_PROCESS_QUEUE = "ACTION_PROCESS_TRANSCRIPTION_QUEUE"
        const val ACTION_CANCEL = "ACTION_CANCEL_TRANSCRIPTION"
    }
}
