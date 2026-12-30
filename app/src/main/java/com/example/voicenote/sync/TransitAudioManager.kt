package com.example.voicenote.sync

import com.example.voicenote.audio.AndroidAudioSyncEncoder
import com.example.voicenote.audio.AudioImportConverter
import com.example.voicenote.audio.ConvertedAudioResult
import com.example.voicenote.audio.SyncAudioEncoder
import com.example.voicenote.data.NoteRepository
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.AudioUploadResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale

enum class AudioTransferStage {
    COMPRESSING,
    UPLOADING,
    DOWNLOADING,
    DECODING,
    DELETING
}

data class AudioTransferState(
    val noteId: String,
    val stage: AudioTransferStage,
    val progress: Float? = null,
    val detail: String = ""
)

data class DownloadedAudioResult(
    val noteId: String,
    val wavFile: File,
    val durationMs: Long,
    val sha256: String
)

interface SyncAudioDecoder {
    suspend fun decodeToNormalizedWav(
        sourceFile: File,
        noteId: String,
        onProgress: (suspend (Float) -> Unit)? = null
    ): ConvertedAudioResult
}

class AndroidSyncAudioDecoder(
    private val audioImporter: AudioImportConverter
) : SyncAudioDecoder {
    override suspend fun decodeToNormalizedWav(
        sourceFile: File,
        noteId: String,
        onProgress: (suspend (Float) -> Unit)?
    ): ConvertedAudioResult {
        return audioImporter.convertLocalFileToNormalizedWav(
            sourceFile = sourceFile,
            noteId = noteId,
            onDecodeProgress = onProgress
        )
    }
}

interface TransitAudioNoteStore {
    suspend fun getNoteById(id: String): VoiceNote?
    suspend fun updateRemoteAudioMetadata(
        noteId: String,
        provider: String?,
        storageKey: String?,
        expiresAt: Long?,
        sizeBytes: Long?,
        sha256: String?,
        noteRevision: Long
    )
    suspend fun updateLocalAudioFile(
        noteId: String,
        audioPath: String,
        durationMs: Long,
        localSha256: String?
    )
}

class RoomTransitAudioNoteStore(
    private val noteRepository: NoteRepository
) : TransitAudioNoteStore {
    override suspend fun getNoteById(id: String): VoiceNote? = noteRepository.getNoteById(id)

    override suspend fun updateRemoteAudioMetadata(
        noteId: String,
        provider: String?,
        storageKey: String?,
        expiresAt: Long?,
        sizeBytes: Long?,
        sha256: String?,
        noteRevision: Long
    ) = noteRepository.updateRemoteAudioMetadata(
        noteId = noteId,
        provider = provider,
        storageKey = storageKey,
        expiresAt = expiresAt,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        noteRevision = noteRevision
    )

    override suspend fun updateLocalAudioFile(
        noteId: String,
        audioPath: String,
        durationMs: Long,
        localSha256: String?
    ) = noteRepository.updateLocalAudioFile(
        noteId = noteId,
        audioPath = audioPath,
        durationMs = durationMs,
        localSha256 = localSha256
    )
}

/**
 * Управляет сжатием, загрузкой, докачкой (HTTP Range), проверкой SHA-256,
 * декодированием и удалением аудио в транзитном буфере сервера.
 */
class TransitAudioManager(
    private val syncRepository: SyncRepository,
    private val apiClient: SyncApiClient,
    private val noteStore: TransitAudioNoteStore,
    private val audioEncoder: SyncAudioEncoder,
    private val audioDecoder: SyncAudioDecoder,
    private val cacheRootDir: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val syncAudioCacheDir = File(cacheRootDir, "sync_audio").apply { mkdirs() }
    private val activeOpsLock = Any()
    private val activeNoteOps = mutableSetOf<String>()

    private val _transferStates = MutableStateFlow<Map<String, AudioTransferState>>(emptyMap())
    val transferStates: StateFlow<Map<String, AudioTransferState>> = _transferStates.asStateFlow()

    suspend fun uploadNoteAudio(
        noteId: String,
        skipIfAlreadySyncedSameHash: Boolean = false
    ): Result<AudioUploadResponse?> {
        if (!syncRepository.sessionState.value.isLoggedIn) {
            return Result.failure(IllegalStateException("Войдите в аккаунт для отправки аудио"))
        }
        if (!tryAcquireNoteOp(noteId)) {
            return Result.failure(IllegalStateException("Передача аудио для этой заметки уже выполняется"))
        }

        val tempM4a = File(syncAudioCacheDir, "upload_$noteId.m4a")
        try {
            var note = noteStore.getNoteById(noteId)
                ?: return Result.failure(IllegalArgumentException("Заметка не найдена"))
            val audioPath = note.audioPath
                ?: return Result.failure(IllegalStateException("У заметки нет локальной аудиозаписи"))
            val wavFile = File(audioPath)
            if (!wavFile.exists() || wavFile.length() <= 44L) {
                return Result.failure(IllegalStateException("Локальный аудиофайл не найден на устройстве"))
            }

            // Сервер требует, чтобы метаданные заметки уже существовали до загрузки бинарника
            if (note.serverRevision <= 0L || note.isDirty) {
                updateState(noteId, AudioTransferStage.COMPRESSING, null, "Синхронизация заметки...")
                val syncResult = syncRepository.syncNow()
                if (syncResult.isFailure) {
                    return Result.failure(
                        syncResult.exceptionOrNull() ?: IllegalStateException("Не удалось синхронизировать заметку")
                    )
                }
                note = noteStore.getNoteById(noteId) ?: note
            }

            // 1. Потоковое сжатие WAV -> AAC-LC .m4a
            updateState(noteId, AudioTransferStage.COMPRESSING, 0f, "Сжатие аудио (AAC)...")
            val encoded = audioEncoder.encodeWavToM4a(
                sourceWav = wavFile,
                targetM4a = tempM4a,
                onProgress = { frac ->
                    val pct = (frac * 100f).toInt().coerceIn(0, 100)
                    updateState(noteId, AudioTransferStage.COMPRESSING, frac, "Сжатие аудио: $pct%")
                }
            )

            // Пропускаем повторную отправку в фоновом авто-режиме, если идентичный файл уже активен в облаке
            val now = nowMs()
            if (skipIfAlreadySyncedSameHash &&
                note.hasActiveRemoteAudio(now) &&
                note.remoteAudioSha256.equals(encoded.sha256, ignoreCase = true)
            ) {
                return Result.success(null)
            }

            // 2. Потоковая загрузка .m4a на сервер
            val totalMbText = formatMb(encoded.sizeBytes)
            updateState(noteId, AudioTransferStage.UPLOADING, 0f, "Отправка: 0 / $totalMbText")

            val response = syncRepository.executeAuthenticated { serverUrl, token ->
                apiClient.uploadAudioFile(
                    serverUrl = serverUrl,
                    accessToken = token,
                    noteId = noteId,
                    audioFile = encoded.outputFile,
                    sha256 = encoded.sha256,
                    durationMs = if (encoded.durationMs > 0L) encoded.durationMs else note.durationMs,
                    onProgress = { sent, total ->
                        val frac = if (total > 0L) (sent.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                        updateState(
                            noteId,
                            AudioTransferStage.UPLOADING,
                            frac,
                            "Отправка: ${formatMb(sent)} / $totalMbText"
                        )
                    }
                )
            }

            noteStore.updateRemoteAudioMetadata(
                noteId = noteId,
                provider = response.audio.provider,
                storageKey = response.audio.storageKey,
                expiresAt = response.audio.expiresAt,
                sizeBytes = response.audio.sizeBytes,
                sha256 = response.audio.sha256,
                noteRevision = response.noteRevision
            )
            noteStore.updateLocalAudioFile(
                noteId = noteId,
                audioPath = wavFile.absolutePath,
                durationMs = if (encoded.durationMs > 0L) encoded.durationMs else note.durationMs,
                localSha256 = encoded.sha256
            )
            syncRepository.updateStorageUsage(response.storage)
            return Result.success(response)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            runCatching { if (tempM4a.exists()) tempM4a.delete() }
            releaseNoteOp(noteId)
        }
    }

    suspend fun downloadNoteAudio(noteId: String): Result<DownloadedAudioResult> {
        if (!syncRepository.sessionState.value.isLoggedIn) {
            return Result.failure(IllegalStateException("Войдите в аккаунт для скачивания аудио"))
        }
        if (!tryAcquireNoteOp(noteId)) {
            return Result.failure(IllegalStateException("Передача аудио для этой заметки уже выполняется"))
        }

        val partFile = File(syncAudioCacheDir, "download_$noteId.m4a.part")
        var deletePartInFinally = false

        try {
            val note = noteStore.getNoteById(noteId)
                ?: return Result.failure(IllegalArgumentException("Заметка не найдена"))
            if (!note.hasActiveRemoteAudio(nowMs())) {
                return Result.failure(IllegalStateException("Аудио недоступно в облаке или срок его хранения истёк"))
            }

            val expectedSize = note.remoteAudioSizeBytes ?: -1L
            val knownSha = note.remoteAudioSha256?.lowercase(Locale.ROOT)

            // 1. Скачивание с поддержкой докачки (HTTP Range) и проверкой SHA-256
            val verifiedSha = downloadWithResumeAndVerify(
                noteId = noteId,
                partFile = partFile,
                expectedSize = expectedSize,
                knownSha = knownSha
            )

            // 2. Декодирование .m4a -> 16 kHz Mono PCM WAV
            updateState(noteId, AudioTransferStage.DECODING, 0f, "Подготовка аудио для плеера и ASR...")
            val decoded = audioDecoder.decodeToNormalizedWav(
                sourceFile = partFile,
                noteId = noteId,
                onProgress = { frac ->
                    val pct = (frac * 100f).toInt().coerceIn(0, 100)
                    updateState(noteId, AudioTransferStage.DECODING, frac, "Декодирование аудио: $pct%")
                }
            )

            noteStore.updateLocalAudioFile(
                noteId = noteId,
                audioPath = decoded.wavFile.absolutePath,
                durationMs = decoded.durationMs,
                localSha256 = verifiedSha
            )

            deletePartInFinally = true
            return Result.success(
                DownloadedAudioResult(
                    noteId = noteId,
                    wavFile = decoded.wavFile,
                    durationMs = decoded.durationMs,
                    sha256 = verifiedSha
                )
            )
        } catch (ce: CancellationException) {
            // При отмене оставляем .part на диске для последующей докачки
            throw ce
        } catch (e: SyncApiException) {
            if (e.errorCode == ApiErrorCodes.AUDIO_EXPIRED || e.httpCode == 410 || e.httpCode == 404) {
                // Очищаем устаревшие метаданные в локальной БД
                noteStore.updateRemoteAudioMetadata(
                    noteId = noteId,
                    provider = null,
                    storageKey = null,
                    expiresAt = null,
                    sizeBytes = null,
                    sha256 = null,
                    noteRevision = 0L
                )
                deletePartInFinally = true
            }
            return Result.failure(e)
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            if (deletePartInFinally) {
                runCatching { if (partFile.exists()) partFile.delete() }
            }
            releaseNoteOp(noteId)
        }
    }

    suspend fun deleteRemoteAudio(noteId: String): Result<Unit> {
        if (!syncRepository.sessionState.value.isLoggedIn) {
            return Result.failure(IllegalStateException("Войдите в аккаунт"))
        }
        if (!tryAcquireNoteOp(noteId)) {
            return Result.failure(IllegalStateException("Передача аудио для этой заметки уже выполняется"))
        }

        try {
            updateState(noteId, AudioTransferStage.DELETING, null, "Удаление аудио из облака...")
            val resp = syncRepository.executeAuthenticated { serverUrl, token ->
                apiClient.deleteAudio(serverUrl, token, noteId)
            }
            noteStore.updateRemoteAudioMetadata(
                noteId = noteId,
                provider = null,
                storageKey = null,
                expiresAt = null,
                sizeBytes = null,
                sha256 = null,
                noteRevision = resp.noteRevision
            )
            syncRepository.updateStorageUsage(resp.storage)
            return Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            releaseNoteOp(noteId)
        }
    }

    private suspend fun downloadWithResumeAndVerify(
        noteId: String,
        partFile: File,
        expectedSize: Long,
        knownSha: String?
    ): String {
        // Если файл уже докачан полностью с прошлой попытки и хеш совпадает — экономим сеть
        if (partFile.exists() && expectedSize > 0L && partFile.length() == expectedSize && !knownSha.isNullOrBlank()) {
            val existingSha = AndroidAudioSyncEncoder.computeFileSha256(partFile)
            if (existingSha.equals(knownSha, ignoreCase = true)) {
                return existingSha
            }
            partFile.delete()
        }

        // Если локальный .part больше ожидаемого — сбрасываем
        if (partFile.exists() && expectedSize > 0L && partFile.length() > expectedSize) {
            partFile.delete()
        }

        var resumeFrom = if (partFile.exists()) partFile.length() else 0L
        for (attempt in 0..1) {
            updateState(noteId, AudioTransferStage.DOWNLOADING, null, "Скачивание аудио...")
            val headerSha = syncRepository.executeAuthenticated { serverUrl, token ->
                apiClient.downloadAudioFile(
                    serverUrl = serverUrl,
                    accessToken = token,
                    noteId = noteId,
                    destFile = partFile,
                    resumeFromBytes = resumeFrom,
                    onProgress = { received, total ->
                        val effectiveTotal = if (total > 0L) total else expectedSize
                        val frac = if (effectiveTotal > 0L) {
                            (received.toFloat() / effectiveTotal.toFloat()).coerceIn(0f, 1f)
                        } else {
                            null
                        }
                        val detail = if (effectiveTotal > 0L) {
                            "Скачивание: ${formatMb(received)} / ${formatMb(effectiveTotal)}"
                        } else {
                            "Скачивание: ${formatMb(received)}"
                        }
                        updateState(noteId, AudioTransferStage.DOWNLOADING, frac, detail)
                    }
                )
            }?.lowercase(Locale.ROOT)

            val actualSha = AndroidAudioSyncEncoder.computeFileSha256(partFile)
            val expectedSha = headerSha ?: knownSha
            if (expectedSha.isNullOrBlank() || actualSha.equals(expectedSha, ignoreCase = true)) {
                return actualSha
            }

            // Несовпадение SHA-256 при докачке — сбрасываем .part и повторяем чистую закачку с 0 байт
            partFile.delete()
            if (resumeFrom > 0L && attempt == 0) {
                resumeFrom = 0L
                continue
            }
            throw IllegalStateException("Контрольная сумма скачанного аудиофайла не совпала")
        }

        throw IllegalStateException("Не удалось скачать аудиофайл")
    }

    private fun tryAcquireNoteOp(noteId: String): Boolean {
        synchronized(activeOpsLock) {
            return activeNoteOps.add(noteId)
        }
    }

    private fun releaseNoteOp(noteId: String) {
        synchronized(activeOpsLock) {
            activeNoteOps.remove(noteId)
        }
        _transferStates.update { it - noteId }
    }

    private fun updateState(noteId: String, stage: AudioTransferStage, progress: Float?, detail: String) {
        _transferStates.update { current ->
            current + (noteId to AudioTransferState(noteId, stage, progress, detail))
        }
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f МБ", mb)
    }
}
