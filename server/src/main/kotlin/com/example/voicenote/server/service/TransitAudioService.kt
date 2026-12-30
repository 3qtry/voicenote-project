package com.example.voicenote.server.service

import com.example.voicenote.server.ApiException
import com.example.voicenote.server.ServerConfig
import com.example.voicenote.server.db.NotesTable
import com.example.voicenote.server.db.ServerDatabase
import com.example.voicenote.server.db.SessionsTable
import com.example.voicenote.server.db.TransitAudioTable
import com.example.voicenote.server.storage.BlobStore
import com.example.voicenote.server.storage.BlobTooLargeException
import com.example.voicenote.server.storage.EmptyBlobException
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.AudioDeleteResponse
import com.example.voicenote.shared.AudioStorageProviders
import com.example.voicenote.shared.AudioUploadResponse
import com.example.voicenote.shared.AuthValidation
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.shared.SyncProtocol
import com.example.voicenote.shared.TransitAudioDto
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.lessEq
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory
import java.io.File
import java.io.InputStream
import java.util.Locale

data class AudioDownloadResult(
    val file: File,
    val metadata: TransitAudioDto
)

data class CleanupSummary(
    val expiredAudioDeleted: Int,
    val expiredSessionsDeleted: Int
)

class TransitAudioService(
    private val db: ServerDatabase,
    private val blobStore: BlobStore,
    private val config: ServerConfig,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val logger = LoggerFactory.getLogger(TransitAudioService::class.java)

    suspend fun uploadAudio(
        userId: String,
        noteId: String,
        inputStream: InputStream,
        contentType: String?,
        expectedSha256: String?,
        durationMsHeader: Long?
    ): AudioUploadResponse {
        if (AuthValidation.validateNoteId(noteId) != null) {
            throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.VALIDATION_ERROR, "Некорректный noteId")
        }

        val normalizedExpectedSha = expectedSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (normalizedExpectedSha != null && !AuthValidation.isValidSha256Hex(normalizedExpectedSha)) {
            throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.VALIDATION_ERROR, "Некорректный формат X-Audio-Sha256")
        }

        // Проверяем существование заметки до приёма тела
        val noteExistsAndActive = db.dbQuery {
            val row = NotesTable.selectAll()
                .where { (NotesTable.userId eq userId) and (NotesTable.id eq noteId) }
                .singleOrNull()
            row != null && row[NotesTable.deletedAt] == null
        }
        if (!noteExistsAndActive) {
            throw ApiException(
                HttpStatusCode.NotFound,
                ApiErrorCodes.NOT_FOUND,
                "Заметка не найдена. Сначала синхронизируйте метаданные заметки."
            )
        }

        // Стримим загрузку на диск вне транзакции SQLite
        val staged = try {
            withContext(Dispatchers.IO) {
                blobStore.stageUpload(inputStream, config.maxSingleAudioBytes)
            }
        } catch (_: BlobTooLargeException) {
            throw ApiException(
                HttpStatusCode.PayloadTooLarge,
                ApiErrorCodes.AUDIO_TOO_LARGE,
                "Размер аудиофайла превышает лимит ${config.maxSingleAudioBytes / (1024L * 1024L)} МБ"
            )
        } catch (_: EmptyBlobException) {
            throw ApiException(
                HttpStatusCode.BadRequest,
                ApiErrorCodes.VALIDATION_ERROR,
                "Пустой аудиофайл"
            )
        }

        try {
            if (normalizedExpectedSha != null && normalizedExpectedSha != staged.sha256) {
                throw ApiException(
                    HttpStatusCode.BadRequest,
                    ApiErrorCodes.AUDIO_HASH_MISMATCH,
                    "Контрольная сумма SHA-256 загруженного аудио не совпадает"
                )
            }

            val resolvedContentType = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
                ?: SyncProtocol.AUDIO_SYNC_MIME_TYPE
            val storageKey = "$userId/$noteId.${SyncProtocol.AUDIO_SYNC_FILE_EXTENSION}"
            val now = nowMs()
            val expiresAt = now + config.audioTtlMs

            return db.dbQuery {
                // Повторно проверяем, что заметку не удалили во время загрузки
                val noteRow = NotesTable.selectAll()
                    .where { (NotesTable.userId eq userId) and (NotesTable.id eq noteId) }
                    .singleOrNull()
                if (noteRow == null || noteRow[NotesTable.deletedAt] != null) {
                    throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "Заметка удалена")
                }

                // Считаем текущее занятое место пользователя (без учёта перезаписываемого файла и просроченных)
                val otherActiveBytes = TransitAudioTable.selectAll()
                    .where {
                        (TransitAudioTable.userId eq userId) and
                            (TransitAudioTable.noteId neq noteId) and
                            (TransitAudioTable.expiresAt greater now)
                    }
                    .sumOf { it[TransitAudioTable.sizeBytes] }

                if (otherActiveBytes + staged.sizeBytes > config.maxUserAudioBufferBytes) {
                    throw ApiException(
                        HttpStatusCode.PayloadTooLarge,
                        ApiErrorCodes.AUDIO_QUOTA_EXCEEDED,
                        "Превышен лимит транзитного буфера (${config.maxUserAudioBufferBytes / (1024L * 1024L)} МБ). Удалите старое аудио из облака или дождитесь истечения TTL."
                    )
                }

                blobStore.commitStaged(staged, storageKey)

                val existingAudio = TransitAudioTable.selectAll()
                    .where { (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq noteId) }
                    .singleOrNull()

                if (existingAudio == null) {
                    TransitAudioTable.insert {
                        it[TransitAudioTable.noteId] = noteId
                        it[TransitAudioTable.userId] = userId
                        it[provider] = AudioStorageProviders.TRANSIT
                        it[TransitAudioTable.storageKey] = storageKey
                        it[TransitAudioTable.contentType] = resolvedContentType
                        it[sizeBytes] = staged.sizeBytes
                        it[sha256] = staged.sha256
                        it[uploadedAt] = now
                        it[TransitAudioTable.expiresAt] = expiresAt
                    }
                } else {
                    TransitAudioTable.update({ (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq noteId) }) {
                        it[provider] = AudioStorageProviders.TRANSIT
                        it[TransitAudioTable.storageKey] = storageKey
                        it[TransitAudioTable.contentType] = resolvedContentType
                        it[sizeBytes] = staged.sizeBytes
                        it[sha256] = staged.sha256
                        it[uploadedAt] = now
                        it[TransitAudioTable.expiresAt] = expiresAt
                    }
                }

                // Инкрементируем ревизию заметки, чтобы другие устройства увидели появление аудио
                val newRev = allocateNextRevision(userId)
                NotesTable.update({ (NotesTable.userId eq userId) and (NotesTable.id eq noteId) }) {
                    it[revision] = newRev
                    if (durationMsHeader != null && durationMsHeader > 0L && noteRow[NotesTable.durationMs] <= 0L) {
                        it[durationMs] = durationMsHeader
                    }
                }

                val audioDto = TransitAudioDto(
                    provider = AudioStorageProviders.TRANSIT,
                    storageKey = storageKey,
                    contentType = resolvedContentType,
                    sizeBytes = staged.sizeBytes,
                    sha256 = staged.sha256,
                    uploadedAt = now,
                    expiresAt = expiresAt
                )

                AudioUploadResponse(
                    noteId = noteId,
                    audio = audioDto,
                    noteRevision = newRev,
                    storage = computeStorageUsage(userId, now)
                )
            }
        } catch (t: Throwable) {
            blobStore.discardStaged(staged)
            throw t
        }
    }

    suspend fun getAudioForDownload(userId: String, noteId: String): AudioDownloadResult {
        if (AuthValidation.validateNoteId(noteId) != null) {
            throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.VALIDATION_ERROR, "Некорректный noteId")
        }

        val now = nowMs()
        val metadata = db.dbQuery {
            TransitAudioTable.selectAll()
                .where { (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq noteId) }
                .singleOrNull()
                ?.toTransitAudioDto()
        } ?: throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "Аудиофайл не найден в облаке")

        if (metadata.expiresAt <= now) {
            throw ApiException(HttpStatusCode.Gone, ApiErrorCodes.AUDIO_EXPIRED, "Срок хранения аудио в буфере истёк")
        }

        val file = blobStore.resolveExistingFile(metadata.storageKey)
            ?: throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "Файл отсутствует на диске сервера")

        return AudioDownloadResult(file = file, metadata = metadata)
    }

    suspend fun deleteAudio(userId: String, noteId: String): AudioDeleteResponse {
        if (AuthValidation.validateNoteId(noteId) != null) {
            throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.VALIDATION_ERROR, "Некорректный noteId")
        }

        val now = nowMs()
        var keyToDelete: String? = null

        val response = db.dbQuery {
            val row = TransitAudioTable.selectAll()
                .where { (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq noteId) }
                .singleOrNull()

            if (row == null) {
                return@dbQuery AudioDeleteResponse(
                    noteId = noteId,
                    deleted = false,
                    noteRevision = currentUserRevision(userId),
                    storage = computeStorageUsage(userId, now)
                )
            }

            keyToDelete = row[TransitAudioTable.storageKey]
            TransitAudioTable.deleteWhere {
                (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq noteId)
            }

            val newRev = allocateNextRevision(userId)
            NotesTable.update({ (NotesTable.userId eq userId) and (NotesTable.id eq noteId) }) {
                it[revision] = newRev
            }

            AudioDeleteResponse(
                noteId = noteId,
                deleted = true,
                noteRevision = newRev,
                storage = computeStorageUsage(userId, now)
            )
        }

        keyToDelete?.let { key ->
            runCatching { blobStore.delete(key) }
        }

        return response
    }

    suspend fun cleanupExpired(): CleanupSummary {
        val now = nowMs()
        val expiredBlobs = mutableListOf<String>()

        val (audioCount, sessionCount) = db.dbQuery {
            val expiredRows = TransitAudioTable.selectAll()
                .where { TransitAudioTable.expiresAt lessEq now }
                .toList()

            for (row in expiredRows) {
                val userId = row[TransitAudioTable.userId]
                val noteId = row[TransitAudioTable.noteId]
                expiredBlobs += row[TransitAudioTable.storageKey]

                TransitAudioTable.deleteWhere {
                    (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq noteId)
                }

                // Повышаем ревизию заметки, чтобы клиенты обновили статус «аудио истекло»
                val newRev = allocateNextRevision(userId)
                NotesTable.update({ (NotesTable.userId eq userId) and (NotesTable.id eq noteId) }) {
                    it[revision] = newRev
                }
            }

            val deletedSessions = SessionsTable.deleteWhere { SessionsTable.expiresAt lessEq now }
            expiredRows.size to deletedSessions
        }

        expiredBlobs.forEach { key ->
            runCatching { blobStore.delete(key) }
                .onFailure { err -> logger.warn("Не удалось удалить просроченный файл {}: {}", key, err.message) }
        }

        if (audioCount > 0 || sessionCount > 0) {
            logger.info("TTL-очистка: удалено {} просроченных аудио и {} истёкших сессий", audioCount, sessionCount)
        }

        return CleanupSummary(
            expiredAudioDeleted = audioCount,
            expiredSessionsDeleted = sessionCount
        )
    }

    private fun Transaction.computeStorageUsage(userId: String, now: Long): StorageUsageDto {
        val activeRows = TransitAudioTable.selectAll()
            .where { (TransitAudioTable.userId eq userId) and (TransitAudioTable.expiresAt greater now) }
            .toList()
        return StorageUsageDto(
            usedAudioBytes = activeRows.sumOf { it[TransitAudioTable.sizeBytes] },
            maxAudioBufferBytes = config.maxUserAudioBufferBytes,
            activeAudioCount = activeRows.size,
            audioTtlHours = config.audioTtlHours
        )
    }
}
