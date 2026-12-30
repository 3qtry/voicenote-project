package com.example.voicenote.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteMergePolicyTest {

    @Test
    fun perFieldMergeCombinesIndependentTitleAndSummaryEdits() {
        val serverNote = NoteSyncItemDto(
            id = "note-1",
            title = "Лекция 1",
            text = "Черновая расшифровка",
            summary = "Готовый конспект с ПК",
            modelUsed = "gigaam-ctc",
            summaryModelUsed = "qwen3.5-4b",
            durationMs = 5400_000L,
            createdAt = 1000L,
            titleUpdatedAt = 1100L,
            textUpdatedAt = 1200L,
            summaryUpdatedAt = 2000L,
            revision = 5L
        )
        val phoneNote = NoteSyncItemDto(
            id = "note-1",
            title = "Матанализ — Лекция 1",
            text = "Черновая расшифровка",
            summary = "",
            modelUsed = "gigaam-ctc",
            summaryModelUsed = null,
            durationMs = 5400_000L,
            createdAt = 1000L,
            titleUpdatedAt = 2500L,
            textUpdatedAt = 1200L,
            summaryUpdatedAt = 1000L,
            revision = 3L
        )

        val result = NoteMergePolicy.merge(
            existing = serverNote,
            incoming = phoneNote,
            incomingIsAuthoritativeServer = false
        )

        assertTrue(result.changed)
        assertEquals("Матанализ — Лекция 1", result.merged.title)
        assertEquals(2500L, result.merged.titleUpdatedAt)
        assertEquals("Готовый конспект с ПК", result.merged.summary)
        assertEquals("qwen3.5-4b", result.merged.summaryModelUsed)
        assertEquals(2000L, result.merged.summaryUpdatedAt)
        assertEquals(5L, result.merged.revision)
    }

    @Test
    fun tieBreakConvergesBetweenServerAndClient() {
        val serverNote = NoteSyncItemDto(
            id = "note-2",
            title = "Серверный заголовок",
            titleUpdatedAt = 5000L,
            revision = 10L
        )
        val clientNote = NoteSyncItemDto(
            id = "note-2",
            title = "Клиентский заголовок",
            titleUpdatedAt = 5000L,
            revision = 9L
        )

        // Сервер отклоняет равный timestamp
        val onServer = NoteMergePolicy.merge(
            existing = serverNote,
            incoming = clientNote,
            incomingIsAuthoritativeServer = false
        )
        assertFalse(onServer.changed)
        assertEquals("Серверный заголовок", onServer.merged.title)

        // Клиент принимает серверную версию при равном timestamp
        val onClient = NoteMergePolicy.merge(
            existing = clientNote,
            incoming = onServer.merged,
            incomingIsAuthoritativeServer = true
        )
        assertTrue(onClient.changed)
        assertEquals("Серверный заголовок", onClient.merged.title)
        assertEquals(10L, onClient.merged.revision)
    }

    @Test
    fun deletionTombstoneIsIrreversible() {
        val deletedServer = NoteSyncItemDto(
            id = "note-3",
            title = "Удалённая",
            titleUpdatedAt = 1000L,
            deletedAt = 3000L,
            revision = 7L
        )
        val editedClient = NoteSyncItemDto(
            id = "note-3",
            title = "Правка в офлайне",
            titleUpdatedAt = 4000L,
            deletedAt = null,
            revision = 6L
        )

        val merged = NoteMergePolicy.merge(
            existing = deletedServer,
            incoming = editedClient,
            incomingIsAuthoritativeServer = false
        )
        assertEquals(3000L, merged.merged.deletedAt)
    }

    @Test
    fun transitAudioRemainsServerOwned() {
        val audio = TransitAudioDto(
            storageKey = "u1/note-4.m4a",
            sizeBytes = 15_000_000L,
            sha256 = "b".repeat(64),
            uploadedAt = 1000L,
            expiresAt = 2000L
        )
        val serverNote = NoteSyncItemDto(
            id = "note-4",
            title = "Заметка",
            titleUpdatedAt = 1000L,
            revision = 4L,
            transitAudio = audio
        )
        val clientPushWithoutAudio = NoteSyncItemDto(
            id = "note-4",
            title = "Заметка",
            titleUpdatedAt = 1000L,
            revision = 4L,
            transitAudio = null
        )

        // Пуш клиента не затирает серверные метаданные аудио и не помечает запись как изменённую
        val onServer = NoteMergePolicy.merge(
            existing = serverNote,
            incoming = clientPushWithoutAudio,
            incomingIsAuthoritativeServer = false
        )
        assertFalse(onServer.changed)
        assertEquals(audio, onServer.merged.transitAudio)

        // А ответ сервера с null (после истечения TTL) очищает transitAudio на клиенте
        val expiredOnServer = serverNote.copy(revision = 5L, transitAudio = null)
        val onClient = NoteMergePolicy.merge(
            existing = serverNote,
            incoming = expiredOnServer,
            incomingIsAuthoritativeServer = true
        )
        assertTrue(onClient.changed)
        assertNull(onClient.merged.transitAudio)
        assertEquals(5L, onClient.merged.revision)
    }
}
