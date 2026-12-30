package com.example.voicenote.server

import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.NotesDeltaResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.NotesSyncPushResponse
import com.example.voicenote.shared.SyncProtocol
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSyncRoutesTest {

    @Test
    fun pushAndPaginatedDeltaSyncAcrossDevices() = withVoiceNoteTestServer {
        val auth = registerUser("student1")

        val pushResp = client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    notes = listOf(
                        NoteSyncItemDto(id = "n-1", title = "Лекция 1", text = "Текст 1", createdAt = 100L, titleUpdatedAt = 100L, textUpdatedAt = 100L),
                        NoteSyncItemDto(id = "n-2", title = "Лекция 2", text = "Текст 2", createdAt = 200L, titleUpdatedAt = 200L, textUpdatedAt = 200L),
                        NoteSyncItemDto(id = "n-3", title = "Лекция 3", text = "Текст 3", createdAt = 300L, titleUpdatedAt = 300L, textUpdatedAt = 300L)
                    )
                )
            )
        }
        assertEquals(HttpStatusCode.OK, pushResp.status)
        val pushed = pushResp.body<NotesSyncPushResponse>()
        assertEquals(3, pushed.notes.size)
        assertEquals(3L, pushed.latestRevision)

        // Первая страница дельты (limit = 2)
        val page1 = client.get(SyncProtocol.NOTES) {
            bearerAuth(auth.accessToken)
            parameter("since", 0)
            parameter("limit", 2)
        }.body<NotesDeltaResponse>()
        assertEquals(2, page1.notes.size)
        assertTrue(page1.hasMore)
        assertEquals(2L, page1.latestRevision)

        // Вторая страница дельты
        val page2 = client.get(SyncProtocol.NOTES) {
            bearerAuth(auth.accessToken)
            parameter("since", page1.latestRevision)
            parameter("limit", 2)
        }.body<NotesDeltaResponse>()
        assertEquals(1, page2.notes.size)
        assertFalse(page2.hasMore)
        assertEquals("n-3", page2.notes.first().id)
        assertEquals(3L, page2.latestRevision)
    }

    @Test
    fun perFieldMergePreservesTitleAndSummaryAndIdempotentPushDoesNotBumpRevision() = withVoiceNoteTestServer {
        val auth = registerUser("student2")

        val base = NoteSyncItemDto(
            id = "lecture-1",
            title = "Черновик",
            text = "[00:00] Введение",
            summary = "",
            createdAt = 1000L,
            titleUpdatedAt = 1000L,
            textUpdatedAt = 1000L,
            summaryUpdatedAt = 1000L
        )
        val firstPush = client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(NotesSyncPushRequest(listOf(base)))
        }.body<NotesSyncPushResponse>()
        assertEquals(1L, firstPush.latestRevision)

        // Повторный идентичный пуш не должен повышать ревизию
        val idempotentPush = client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(NotesSyncPushRequest(listOf(base)))
        }.body<NotesSyncPushResponse>()
        assertEquals(1L, idempotentPush.latestRevision)

        // ПК загружает сгенерированный конспект
        client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    listOf(
                        base.copy(
                            summary = "# Конспект лекции",
                            summaryModelUsed = "Qwen3.5-4B",
                            summaryUpdatedAt = 2000L
                        )
                    )
                )
            )
        }

        // Телефон в офлайне переименовал заголовок (не зная про конспект) и пушит
        val mergedResp = client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    listOf(
                        base.copy(
                            title = "Линейная алгебра",
                            titleUpdatedAt = 2500L
                        )
                    )
                )
            )
        }.body<NotesSyncPushResponse>()

        val merged = mergedResp.notes.single()
        assertEquals("Линейная алгебра", merged.title)
        assertEquals("# Конспект лекции", merged.summary)
        assertEquals("Qwen3.5-4B", merged.summaryModelUsed)
        assertEquals(3L, merged.revision)
    }

    @Test
    fun tombstoneDeletionAndUserIsolation() = withVoiceNoteTestServer {
        val userA = registerUser("user_a")
        val userB = registerUser("user_b")

        client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(userA.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    listOf(
                        NoteSyncItemDto(
                            id = "shared-uuid",
                            title = "Секрет A",
                            createdAt = 100L,
                            titleUpdatedAt = 100L
                        )
                    )
                )
            )
        }

        // Пользователь B не видит заметку пользователя A
        val deltaB = client.get(SyncProtocol.NOTES) {
            bearerAuth(userB.accessToken)
        }.body<NotesDeltaResponse>()
        assertTrue(deltaB.notes.isEmpty())

        // Пользователь B пушит заметку с таким же UUID — данные A не должны пострадать
        client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(userB.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    listOf(
                        NoteSyncItemDto(
                            id = "shared-uuid",
                            title = "Заметка B",
                            createdAt = 200L,
                            titleUpdatedAt = 5000L
                        )
                    )
                )
            )
        }

        val deltaA = client.get(SyncProtocol.NOTES) {
            bearerAuth(userA.accessToken)
        }.body<NotesDeltaResponse>()
        assertEquals("Секрет A", deltaA.notes.single().title)

        // Пользователь A удаляет заметку через tombstone
        val deletedPush = client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(userA.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    listOf(
                        deltaA.notes.single().copy(deletedAt = 9000L)
                    )
                )
            )
        }.body<NotesSyncPushResponse>()
        assertNotNull(deletedPush.notes.single().deletedAt)
        assertEquals(9000L, deletedPush.notes.single().deletedAt)
    }
}
