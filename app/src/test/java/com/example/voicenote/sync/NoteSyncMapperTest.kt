package com.example.voicenote.sync

import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.shared.AudioStorageProviders
import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.TransitAudioDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSyncMapperTest {

    @Test
    fun mergeRemoteIntoLocalPreservesLocalAudioAndPhotos() {
        val local = VoiceNote(
            id = "n-1",
            title = "Лекция 1 (переименовано на телефоне)",
            text = "Старая расшифровка",
            audioPath = "/data/user/0/app/files/audio/note_n-1.wav",
            durationMs = 3600_000L,
            status = NoteStatus.READY.name,
            modelUsed = "GigaAM-CTC",
            summary = "",
            summaryModelUsed = null,
            photoPaths = "/data/user/0/app/files/photos/n-1/board.jpg",
            createdAt = 1000L,
            updatedAt = 2500L,
            ownerUserId = "u-1",
            serverRevision = 2L,
            isDirty = true,
            titleUpdatedAt = 2500L,
            textUpdatedAt = 1000L,
            summaryUpdatedAt = 0L,
            localAudioSha256 = "localhash123"
        )

        val remote = NoteSyncItemDto(
            id = "n-1",
            title = "Лекция 1",
            text = "Точная расшифровка с ПК",
            summary = "# Конспект с ПК",
            modelUsed = "GigaAM-RNNT",
            summaryModelUsed = "Qwen3.5-4B",
            durationMs = 3600_000L,
            createdAt = 1000L,
            titleUpdatedAt = 1000L,
            textUpdatedAt = 2000L,
            summaryUpdatedAt = 2200L,
            revision = 4L,
            transitAudio = TransitAudioDto(
                provider = AudioStorageProviders.TRANSIT,
                storageKey = "u-1/n-1.m4a",
                sizeBytes = 12_000_000L,
                sha256 = "a".repeat(64),
                uploadedAt = 1500L,
                expiresAt = 9999_999L
            )
        )

        val merged = NoteSyncMapper.mergeRemoteIntoLocal(local, remote, ownerUserId = "u-1")

        // Сохранилось локальное более новое название + серверные текст и конспект
        assertEquals("Лекция 1 (переименовано на телефоне)", merged.title)
        assertEquals("Точная расшифровка с ПК", merged.text)
        assertEquals("# Конспект с ПК", merged.summary)
        assertEquals("GigaAM-RNNT", merged.modelUsed)
        assertEquals("Qwen3.5-4B", merged.summaryModelUsed)

        // Локальные файлы не затёрлись!
        assertEquals("/data/user/0/app/files/audio/note_n-1.wav", merged.audioPath)
        assertEquals("/data/user/0/app/files/photos/n-1/board.jpg", merged.photoPaths)
        assertEquals("localhash123", merged.localAudioSha256)

        // Метаданные транзитного аудио и ревизия обновились
        assertEquals("u-1/n-1.m4a", merged.remoteAudioKey)
        assertEquals(4L, merged.serverRevision)

        // Так как локальный title новее серверного — isDirty остался true для отправки на Push
        assertTrue(merged.isDirty)
    }

    @Test
    fun mergeRemoteDeletionClearsMediaMetadata() {
        val local = VoiceNote(
            id = "n-2",
            title = "Заметка",
            audioPath = "/tmp/a.wav",
            photoPaths = "/tmp/p.jpg",
            ownerUserId = "u-1",
            serverRevision = 3L,
            isDirty = false
        )
        val remoteDeleted = NoteSyncItemDto(
            id = "n-2",
            title = "Заметка",
            deletedAt = 5000L,
            revision = 4L
        )

        val merged = NoteSyncMapper.mergeRemoteIntoLocal(local, remoteDeleted, ownerUserId = "u-1")
        assertEquals(5000L, merged.deletedAt)
        assertNull(merged.audioPath)
        assertEquals("", merged.photoPaths)
        assertNull(merged.remoteAudioKey)
        assertFalse(merged.isDirty)
    }
}
