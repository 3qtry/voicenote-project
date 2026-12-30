package com.example.voicenote.server

import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.ApiErrorResponse
import com.example.voicenote.shared.AudioDeleteResponse
import com.example.voicenote.shared.AudioStorageProviders
import com.example.voicenote.shared.AudioUploadResponse
import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.NotesDeltaResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.SyncProtocol
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitAudioRoutesTest {

    @Test
    fun uploadDownloadRangeAndShaValidation() = withVoiceNoteTestServer(
        maxUserAudioBufferBytes = 100_000L,
        maxSingleAudioBytes = 50_000L
    ) {
        val auth = registerUser("audio_user")
        val noteId = "note-audio-1"

        // Сначала синхронизируем метаданные заметки
        client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(NotesSyncPushRequest(listOf(NoteSyncItemDto(id = noteId, title = "Лекция", createdAt = 100L))))
        }

        val payload = ByteArray(1024) { idx -> (idx % 251).toByte() }
        val payloadSha = sha256Hex(payload)

        // Ошибочный SHA-256 должен отклоняться
        val badShaResp = client.put(SyncProtocol.noteAudioPath(noteId)) {
            bearerAuth(auth.accessToken)
            header(HttpHeaders.ContentType, SyncProtocol.AUDIO_SYNC_MIME_TYPE)
            header(SyncProtocol.HEADER_AUDIO_SHA256, "0".repeat(64))
            setBody(payload)
        }
        assertEquals(HttpStatusCode.BadRequest, badShaResp.status)
        assertEquals(ApiErrorCodes.AUDIO_HASH_MISMATCH, badShaResp.body<ApiErrorResponse>().code)

        // Корректная загрузка
        val uploadResp = client.put(SyncProtocol.noteAudioPath(noteId)) {
            bearerAuth(auth.accessToken)
            header(HttpHeaders.ContentType, SyncProtocol.AUDIO_SYNC_MIME_TYPE)
            header(SyncProtocol.HEADER_AUDIO_SHA256, payloadSha)
            header(SyncProtocol.HEADER_AUDIO_DURATION_MS, "5400000")
            setBody(payload)
        }
        assertEquals(HttpStatusCode.OK, uploadResp.status)
        val uploaded = uploadResp.body<AudioUploadResponse>()
        assertEquals(AudioStorageProviders.TRANSIT, uploaded.audio.provider)
        assertEquals(payload.size.toLong(), uploaded.audio.sizeBytes)
        assertEquals(payloadSha, uploaded.audio.sha256)
        assertEquals(1, uploaded.storage.activeAudioCount)
        assertEquals(payload.size.toLong(), uploaded.storage.usedAudioBytes)

        // Дельта-синк на втором устройстве видит transitAudio
        val delta = client.get(SyncProtocol.NOTES) {
            bearerAuth(auth.accessToken)
            parameter("since", 0)
        }.body<NotesDeltaResponse>()
        val syncedNote = delta.notes.single()
        assertNotNull(syncedNote.transitAudio)
        assertEquals(5_400_000L, syncedNote.durationMs)
        assertEquals(payloadSha, syncedNote.transitAudio?.sha256)

        // Полное скачивание
        val fullDownload = client.get(SyncProtocol.noteAudioPath(noteId)) {
            bearerAuth(auth.accessToken)
        }
        assertEquals(HttpStatusCode.OK, fullDownload.status)
        assertEquals(payloadSha, fullDownload.headers[SyncProtocol.HEADER_AUDIO_SHA256])
        assertArrayEquals(payload, fullDownload.readRawBytes())

        // Частичное скачивание (Range для докачки)
        val partial = client.get(SyncProtocol.noteAudioPath(noteId)) {
            bearerAuth(auth.accessToken)
            header(HttpHeaders.Range, "bytes=100-199")
        }
        assertEquals(HttpStatusCode.PartialContent, partial.status)
        assertArrayEquals(payload.copyOfRange(100, 200), partial.readRawBytes())
    }

    @Test
    fun quotaAndSingleFileLimitsAndManualDelete() = withVoiceNoteTestServer(
        maxUserAudioBufferBytes = 1500L,
        maxSingleAudioBytes = 1000L
    ) {
        val auth = registerUser("quota_user")
        client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(
                NotesSyncPushRequest(
                    listOf(
                        NoteSyncItemDto(id = "q-1", title = "1", createdAt = 10L),
                        NoteSyncItemDto(id = "q-2", title = "2", createdAt = 20L)
                    )
                )
            )
        }

        // Файл больше maxSingleAudioBytes (1000) -> 413 AUDIO_TOO_LARGE
        val tooBig = client.put(SyncProtocol.noteAudioPath("q-1")) {
            bearerAuth(auth.accessToken)
            setBody(ByteArray(1001) { 1 })
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, tooBig.status)
        assertEquals(ApiErrorCodes.AUDIO_TOO_LARGE, tooBig.body<ApiErrorResponse>().code)

        // Первый файл 900 байт — ок (буфер 900 / 1500)
        val firstOk = client.put(SyncProtocol.noteAudioPath("q-1")) {
            bearerAuth(auth.accessToken)
            setBody(ByteArray(900) { 2 })
        }
        assertEquals(HttpStatusCode.OK, firstOk.status)

        // Второй файл 800 байт (900 + 800 > 1500) -> 413 AUDIO_QUOTA_EXCEEDED
        val quotaFail = client.put(SyncProtocol.noteAudioPath("q-2")) {
            bearerAuth(auth.accessToken)
            setBody(ByteArray(800) { 3 })
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, quotaFail.status)
        assertEquals(ApiErrorCodes.AUDIO_QUOTA_EXCEEDED, quotaFail.body<ApiErrorResponse>().code)

        // Удаляем первый файл -> квота освобождается
        val delResp = client.delete(SyncProtocol.noteAudioPath("q-1")) {
            bearerAuth(auth.accessToken)
        }.body<AudioDeleteResponse>()
        assertTrue(delResp.deleted)
        assertEquals(0L, delResp.storage.usedAudioBytes)

        // Теперь второй файл помещается
        val secondOk = client.put(SyncProtocol.noteAudioPath("q-2")) {
            bearerAuth(auth.accessToken)
            setBody(ByteArray(800) { 3 })
        }
        assertEquals(HttpStatusCode.OK, secondOk.status)
    }

    @Test
    fun ttlExpirationAndBackgroundCleanupRemovesBlobAndBumpsRevision() = withVoiceNoteTestServer(
        audioTtlHours = 24L
    ) {
        val auth = registerUser("ttl_user")
        val noteId = "ttl-note"
        client.post(SyncProtocol.NOTES_SYNC) {
            bearerAuth(auth.accessToken)
            contentType(ContentType.Application.Json)
            setBody(NotesSyncPushRequest(listOf(NoteSyncItemDto(id = noteId, title = "TTL", createdAt = 100L))))
        }

        val uploaded = client.put(SyncProtocol.noteAudioPath(noteId)) {
            bearerAuth(auth.accessToken)
            setBody(ByteArray(256) { 7 })
        }.body<AudioUploadResponse>()
        val storageKey = uploaded.audio.storageKey
        val revBeforeExpiry = uploaded.noteRevision
        assertNotNull(runtime.blobStore.resolveExistingFile(storageKey))

        // Сдвигаем часы на 25 часов вперёд (аудио просрочено, при этом перелогинимся для свежего accessToken)
        clock.advanceByMs(25L * 60L * 60L * 1000L)
        val freshAuth = registerUser("ttl_user_other_check") // проверяем что часы работают
        assertNotNull(freshAuth.accessToken)

        // Обновляем токен основного пользователя через refresh
        val refreshed = client.post(SyncProtocol.AUTH_REFRESH) {
            contentType(ContentType.Application.Json)
            setBody(com.example.voicenote.shared.RefreshRequest(auth.refreshToken, "device-1"))
        }.body<com.example.voicenote.shared.AuthResponse>()

        // Скачивание просроченного аудио возвращает 410 Gone
        val expiredDownload = client.get(SyncProtocol.noteAudioPath(noteId)) {
            bearerAuth(refreshed.accessToken)
        }
        assertEquals(HttpStatusCode.Gone, expiredDownload.status)
        assertEquals(ApiErrorCodes.AUDIO_EXPIRED, expiredDownload.body<ApiErrorResponse>().code)

        // Запускаем TTL-очистку
        val cleanup = runtime.transitAudioService.cleanupExpired()
        assertEquals(1, cleanup.expiredAudioDeleted)
        assertNull(runtime.blobStore.resolveExistingFile(storageKey))

        // Ревизия заметки выросла, и дельта сообщает клиентам, что transitAudio = null
        val delta = client.get(SyncProtocol.NOTES) {
            bearerAuth(refreshed.accessToken)
            parameter("since", revBeforeExpiry)
        }.body<NotesDeltaResponse>()
        assertEquals(1, delta.notes.size)
        assertNull(delta.notes.single().transitAudio)
        assertTrue(delta.notes.single().revision > revBeforeExpiry)
    }
}
