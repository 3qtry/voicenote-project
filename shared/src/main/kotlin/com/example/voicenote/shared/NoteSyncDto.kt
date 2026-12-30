package com.example.voicenote.shared

import kotlinx.serialization.Serializable

/**
 * Метаданные сжатого аудиофайла в транзитном буфере (или будущем BYOS-провайдере).
 */
@Serializable
data class TransitAudioDto(
    val provider: String = AudioStorageProviders.TRANSIT,
    val storageKey: String,
    val contentType: String = SyncProtocol.AUDIO_SYNC_MIME_TYPE,
    val sizeBytes: Long,
    val sha256: String,
    val uploadedAt: Long,
    val expiresAt: Long
)

/**
 * Представление заметки в протоколе синхронизации.
 * Локальные пути аудио (`audioPath`) и фото доски (`photoPaths`) в v1 не синхронизируются
 * и сохраняются на каждом устройстве независимо.
 */
@Serializable
data class NoteSyncItemDto(
    val id: String,
    val title: String = "",
    val text: String = "",
    val summary: String = "",
    val modelUsed: String? = null,
    val summaryModelUsed: String? = null,
    val durationMs: Long = 0L,
    val createdAt: Long = 0L,
    val titleUpdatedAt: Long = 0L,
    val textUpdatedAt: Long = 0L,
    val summaryUpdatedAt: Long = 0L,
    val deletedAt: Long? = null,
    val revision: Long = 0L,
    val transitAudio: TransitAudioDto? = null
)

@Serializable
data class NotesDeltaResponse(
    val notes: List<NoteSyncItemDto>,
    val latestRevision: Long,
    val hasMore: Boolean = false,
    val serverTimeMs: Long
)

@Serializable
data class NotesSyncPushRequest(
    val notes: List<NoteSyncItemDto>,
    val clientTimeMs: Long = 0L
)

@Serializable
data class NotesSyncPushResponse(
    val notes: List<NoteSyncItemDto>,
    val latestRevision: Long,
    val serverTimeMs: Long
)

@Serializable
data class AudioUploadResponse(
    val noteId: String,
    val audio: TransitAudioDto,
    val noteRevision: Long,
    val storage: StorageUsageDto
)

@Serializable
data class AudioDeleteResponse(
    val noteId: String,
    val deleted: Boolean,
    val noteRevision: Long,
    val storage: StorageUsageDto
)
