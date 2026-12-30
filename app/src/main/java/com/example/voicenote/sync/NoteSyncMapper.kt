package com.example.voicenote.sync

import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.shared.AudioStorageProviders
import com.example.voicenote.shared.NoteMergePolicy
import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.TransitAudioDto

object NoteSyncMapper {

    fun toSyncDto(note: VoiceNote): NoteSyncItemDto {
        val remoteAudio = if (
            !note.remoteAudioKey.isNullOrBlank() &&
            note.remoteAudioExpiresAt != null &&
            note.remoteAudioSizeBytes != null &&
            !note.remoteAudioSha256.isNullOrBlank()
        ) {
            TransitAudioDto(
                provider = note.remoteAudioProvider ?: AudioStorageProviders.TRANSIT,
                storageKey = note.remoteAudioKey,
                sizeBytes = note.remoteAudioSizeBytes,
                sha256 = note.remoteAudioSha256,
                uploadedAt = 0L,
                expiresAt = note.remoteAudioExpiresAt
            )
        } else {
            null
        }

        return NoteSyncItemDto(
            id = note.id,
            title = note.title,
            text = note.text,
            summary = note.summary,
            modelUsed = note.modelUsed,
            summaryModelUsed = note.summaryModelUsed,
            durationMs = note.durationMs,
            createdAt = note.createdAt,
            titleUpdatedAt = note.titleUpdatedAt,
            textUpdatedAt = note.textUpdatedAt,
            summaryUpdatedAt = note.summaryUpdatedAt,
            deletedAt = note.deletedAt,
            revision = note.serverRevision,
            transitAudio = remoteAudio
        )
    }

    /**
     * Сливает серверную версию заметки с локальной, гарантированно сохраняя
     * локальные `audioPath`, `photoPaths` и `localAudioSha256`.
     */
    fun mergeRemoteIntoLocal(
        local: VoiceNote?,
        remote: NoteSyncItemDto,
        ownerUserId: String
    ): VoiceNote {
        if (local == null) {
            val latestTs = maxOf(remote.createdAt, remote.titleUpdatedAt, remote.textUpdatedAt, remote.summaryUpdatedAt)
            return VoiceNote(
                id = remote.id,
                title = remote.title,
                text = remote.text,
                audioPath = null,
                durationMs = remote.durationMs,
                status = NoteStatus.READY.name,
                modelUsed = remote.modelUsed,
                summary = remote.summary,
                summaryModelUsed = remote.summaryModelUsed,
                photoPaths = "",
                createdAt = remote.createdAt,
                updatedAt = latestTs,
                ownerUserId = ownerUserId,
                deletedAt = remote.deletedAt,
                serverRevision = remote.revision,
                isDirty = false,
                titleUpdatedAt = remote.titleUpdatedAt,
                textUpdatedAt = remote.textUpdatedAt,
                summaryUpdatedAt = remote.summaryUpdatedAt,
                remoteAudioProvider = remote.transitAudio?.provider,
                remoteAudioKey = remote.transitAudio?.storageKey,
                remoteAudioExpiresAt = remote.transitAudio?.expiresAt,
                remoteAudioSizeBytes = remote.transitAudio?.sizeBytes,
                remoteAudioSha256 = remote.transitAudio?.sha256,
                localAudioSha256 = null
            )
        }

        val mergedDto = NoteMergePolicy.merge(
            existing = toSyncDto(local),
            incoming = remote,
            incomingIsAuthoritativeServer = true
        ).merged

        // Если локальное поле оказалось новее серверного — сохраняем isDirty=true для последующего Push
        val hasLocalUnsyncedContent = local.isDirty && (
            mergedDto.title != remote.title ||
                mergedDto.text != remote.text ||
                mergedDto.summary != remote.summary ||
                mergedDto.modelUsed != remote.modelUsed ||
                mergedDto.summaryModelUsed != remote.summaryModelUsed ||
                mergedDto.deletedAt != remote.deletedAt
            )

        val latestTs = maxOf(
            local.updatedAt,
            mergedDto.titleUpdatedAt,
            mergedDto.textUpdatedAt,
            mergedDto.summaryUpdatedAt,
            mergedDto.deletedAt ?: 0L
        )

        val deleted = mergedDto.deletedAt != null
        return local.copy(
            title = mergedDto.title,
            text = mergedDto.text,
            durationMs = mergedDto.durationMs,
            modelUsed = mergedDto.modelUsed,
            summary = mergedDto.summary,
            summaryModelUsed = mergedDto.summaryModelUsed,
            // Локальные аудио и фото не трогаем, пока заметка не удалена
            audioPath = if (deleted) null else local.audioPath,
            photoPaths = if (deleted) "" else local.photoPaths,
            localAudioSha256 = if (deleted) null else local.localAudioSha256,
            createdAt = mergedDto.createdAt,
            updatedAt = latestTs,
            ownerUserId = ownerUserId,
            deletedAt = mergedDto.deletedAt,
            serverRevision = maxOf(local.serverRevision, remote.revision),
            isDirty = hasLocalUnsyncedContent,
            titleUpdatedAt = mergedDto.titleUpdatedAt,
            textUpdatedAt = mergedDto.textUpdatedAt,
            summaryUpdatedAt = mergedDto.summaryUpdatedAt,
            remoteAudioProvider = if (deleted) null else mergedDto.transitAudio?.provider,
            remoteAudioKey = if (deleted) null else mergedDto.transitAudio?.storageKey,
            remoteAudioExpiresAt = if (deleted) null else mergedDto.transitAudio?.expiresAt,
            remoteAudioSizeBytes = if (deleted) null else mergedDto.transitAudio?.sizeBytes,
            remoteAudioSha256 = if (deleted) null else mergedDto.transitAudio?.sha256
        )
    }
}
