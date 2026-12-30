package com.example.voicenote.sync

import com.example.voicenote.audio.AndroidAudioSyncEncoder
import com.example.voicenote.audio.ConvertedAudioResult
import com.example.voicenote.audio.EncodedAudioResult
import com.example.voicenote.audio.SyncAudioEncoder
import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.AudioDeleteResponse
import com.example.voicenote.shared.AudioStorageProviders
import com.example.voicenote.shared.AudioUploadResponse
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.NotesDeltaResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.NotesSyncPushResponse
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.shared.TransitAudioDto
import com.example.voicenote.shared.UserProfileDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

class TransitAudioManagerTest {

    @Test
    fun uploadSyncsUnsyncedNoteFirstEncodesAndCleansTempFile() = runBlocking {
        val tempDir = Files.createTempDirectory("voicenote-audio-mgr-").toFile()
        try {
            val wavFile = File(tempDir, "note_n1.wav").apply { writeBytes(ByteArray(2048) { 5 }) }
            val encodedPayload = ByteArray(256) { (it % 127).toByte() }
            val encodedSha = sha256(encodedPayload)

            val env = createTestHarness(tempDir, encodedPayload, encodedSha)
            env.notes["n1"] = VoiceNote(
                id = "n1",
                title = "Лекция без синка",
                audioPath = wavFile.absolutePath,
                durationMs = 120_000L,
                status = NoteStatus.READY.name,
                ownerUserId = "u1",
                serverRevision = 0L,
                isDirty = true
            )

            val res = env.manager.uploadNoteAudio("n1")
            assertTrue(res.isSuccess)
            assertNotNull(res.getOrNull())
            assertTrue("Заметка должна была синхронизироваться до загрузки аудио", env.api.pushCalls >= 1)
            assertEquals(1, env.api.uploadCalls)

            val updated = env.notes["n1"]!!
            assertEquals("u1/n1.m4a", updated.remoteAudioKey)
            assertEquals(encodedSha, updated.remoteAudioSha256)
            assertEquals(encodedSha, updated.localAudioSha256)
            assertEquals(encodedPayload.size.toLong(), env.syncRepo.storageUsage.value?.usedAudioBytes)

            // Временный upload-файл удалён
            assertFalse(File(File(tempDir, "sync_audio"), "upload_n1.m4a").exists())

            // В авто-режиме повторная отправка того же хеша пропускается
            val autoRes = env.manager.uploadNoteAudio("n1", skipIfAlreadySyncedSameHash = true)
            assertTrue(autoRes.isSuccess)
            assertNull(autoRes.getOrNull())
            assertEquals(1, env.api.uploadCalls)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadResumesPartFileAndRetriesCleanIfCorrupted() = runBlocking {
        val tempDir = Files.createTempDirectory("voicenote-audio-dl-").toFile()
        try {
            val remoteM4a = ByteArray(1024) { (it * 3 % 251).toByte() }
            val remoteSha = sha256(remoteM4a)
            val env = createTestHarness(tempDir, remoteM4a, remoteSha)
            env.api.remoteAudioPayload = remoteM4a
            env.api.remoteAudioSha = remoteSha

            env.notes["n2"] = VoiceNote(
                id = "n2",
                title = "С телефона",
                audioPath = null,
                ownerUserId = "u1",
                serverRevision = 5L,
                isDirty = false,
                remoteAudioProvider = AudioStorageProviders.TRANSIT,
                remoteAudioKey = "u1/n2.m4a",
                remoteAudioExpiresAt = 9_999_999L,
                remoteAudioSizeBytes = remoteM4a.size.toLong(),
                remoteAudioSha256 = remoteSha
            )

            // Кейс 1: валидный частичный .part (512 байт) -> докачка с 512 байт
            val syncCache = File(tempDir, "sync_audio").apply { mkdirs() }
            val partFile = File(syncCache, "download_n2.m4a.part").apply {
                writeBytes(remoteM4a.copyOfRange(0, 512))
            }

            val dlRes = env.manager.downloadNoteAudio("n2")
            assertTrue(dlRes.isSuccess)
            assertEquals(listOf(512L), env.api.downloadResumeOffsets)
            assertFalse(partFile.exists())
            assertNotNull(env.notes["n2"]?.audioPath)
            assertEquals(remoteSha, env.notes["n2"]?.localAudioSha256)

            // Кейс 2: битый .part (неверные байты) -> после несовпадения SHA-256 автоповтор с 0 байт
            env.api.downloadResumeOffsets.clear()
            partFile.writeBytes(ByteArray(300) { 99 })
            val retryRes = env.manager.downloadNoteAudio("n2")
            assertTrue(retryRes.isSuccess)
            assertEquals(listOf(300L, 0L), env.api.downloadResumeOffsets)
            assertFalse(partFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun download410ExpiredClearsRemoteMetadataAndDeleteFreesQuota() = runBlocking {
        val tempDir = Files.createTempDirectory("voicenote-audio-exp-").toFile()
        try {
            val env = createTestHarness(tempDir, ByteArray(128), sha256(ByteArray(128)))
            env.notes["n3"] = VoiceNote(
                id = "n3",
                title = "Старая",
                ownerUserId = "u1",
                serverRevision = 3L,
                isDirty = false,
                remoteAudioProvider = AudioStorageProviders.TRANSIT,
                remoteAudioKey = "u1/n3.m4a",
                remoteAudioExpiresAt = 9_999_999L,
                remoteAudioSizeBytes = 128L,
                remoteAudioSha256 = "d".repeat(64)
            )
            env.api.failDownloadWith = SyncApiException(410, ApiErrorCodes.AUDIO_EXPIRED, "Срок истёк")

            val expiredRes = env.manager.downloadNoteAudio("n3")
            assertTrue(expiredRes.isFailure)
            assertNull(env.notes["n3"]?.remoteAudioKey)
            assertNull(env.notes["n3"]?.remoteAudioExpiresAt)

            // Удаление активного аудио очищает метаданные и обновляет storageUsage
            env.notes["n4"] = VoiceNote(
                id = "n4",
                title = "Активная",
                ownerUserId = "u1",
                serverRevision = 4L,
                isDirty = false,
                remoteAudioProvider = AudioStorageProviders.TRANSIT,
                remoteAudioKey = "u1/n4.m4a",
                remoteAudioExpiresAt = 9_999_999L,
                remoteAudioSizeBytes = 500L,
                remoteAudioSha256 = "e".repeat(64)
            )
            val delRes = env.manager.deleteRemoteAudio("n4")
            assertTrue(delRes.isSuccess)
            assertNull(env.notes["n4"]?.remoteAudioKey)
            assertEquals(0L, env.syncRepo.storageUsage.value?.usedAudioBytes)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val tmp = Files.createTempFile("sha-", ".bin").toFile()
        return try {
            tmp.writeBytes(bytes)
            AndroidAudioSyncEncoder.computeFileSha256(tmp)
        } finally {
            tmp.delete()
        }
    }

    private data class Harness(
        val notes: MutableMap<String, VoiceNote>,
        val api: FakeTransitApi,
        val syncRepo: SyncRepository,
        val manager: TransitAudioManager
    )

    private fun createTestHarness(tempDir: File, encodedPayload: ByteArray, encodedSha: String): Harness {
        val notes = LinkedHashMap<String, VoiceNote>()
        val api = FakeTransitApi()

        val accountStore = object : AccountStore {
            private val _session = MutableStateFlow(
                AccountSessionState(
                    serverUrl = "https://sync.example.com",
                    deviceId = "dev-1",
                    deviceName = "Test",
                    userId = "u1",
                    username = "alice",
                    sessionId = "s1",
                    accessToken = "tok",
                    accessTokenExpiresAt = 9_999_999L,
                    refreshToken = "ref",
                    refreshTokenExpiresAt = 9_999_999L
                )
            )
            override val sessionState: StateFlow<AccountSessionState> = _session.asStateFlow()
            private val _settings = MutableStateFlow(SyncSettings())
            override val syncSettings: StateFlow<SyncSettings> = _settings.asStateFlow()
            override fun saveServerUrl(serverUrl: String) = Unit
            override fun saveAuthSession(serverUrl: String, auth: AuthResponse, resetRevisionIfUserChanged: Boolean) = Unit
            override fun updateSyncCursor(lastSyncedRevision: Long, lastSyncAtMs: Long) {
                _session.value = _session.value.copy(lastSyncedRevision = lastSyncedRevision, lastSyncAtMs = lastSyncAtMs)
            }
            override fun markRequiresReauth() = Unit
            override fun clearAuthSession() = Unit
            override fun setAutoUploadUntranscribedAudio(enabled: Boolean) = Unit
            override fun setAudioSyncWifiOnly(enabled: Boolean) = Unit
            override fun setAutoTranscribeAfterRecording(enabled: Boolean) = Unit
        }

        val syncNoteStore = object : SyncNoteStore {
            override suspend fun getNoteById(id: String): VoiceNote? = notes[id]
            override suspend fun upsertSyncedNoteDirectly(note: VoiceNote) { notes[note.id] = note }
            override suspend fun getDirtyNotesForUser(userId: String): List<VoiceNote> =
                notes.values.filter { it.ownerUserId == userId && it.isDirty }
            override suspend fun claimUnownedNotes(userId: String) = Unit
            override suspend fun purgeSyncedTombstones(userId: String) = Unit
            override suspend fun detachNotesFromUser(userId: String) = Unit
            override suspend fun clearAllLocalDataForUser(userId: String) = Unit
            override fun deleteLocalMediaFiles(note: VoiceNote) = Unit
        }

        val audioNoteStore = object : TransitAudioNoteStore {
            override suspend fun getNoteById(id: String): VoiceNote? = notes[id]
            override suspend fun updateRemoteAudioMetadata(
                noteId: String,
                provider: String?,
                storageKey: String?,
                expiresAt: Long?,
                sizeBytes: Long?,
                sha256: String?,
                noteRevision: Long
            ) {
                val cur = notes[noteId] ?: return
                notes[noteId] = cur.copy(
                    remoteAudioProvider = provider,
                    remoteAudioKey = storageKey,
                    remoteAudioExpiresAt = expiresAt,
                    remoteAudioSizeBytes = sizeBytes,
                    remoteAudioSha256 = sha256,
                    serverRevision = maxOf(cur.serverRevision, noteRevision)
                )
            }

            override suspend fun updateLocalAudioFile(
                noteId: String,
                audioPath: String,
                durationMs: Long,
                localSha256: String?
            ) {
                val cur = notes[noteId] ?: return
                notes[noteId] = cur.copy(
                    audioPath = audioPath,
                    durationMs = if (durationMs > 0L) durationMs else cur.durationMs,
                    localAudioSha256 = localSha256
                )
            }
        }

        val fakeEncoder = object : SyncAudioEncoder {
            override suspend fun encodeWavToM4a(
                sourceWav: File,
                targetM4a: File,
                bitrateBps: Int,
                onProgress: (suspend (Float) -> Unit)?
            ): EncodedAudioResult {
                targetM4a.parentFile?.mkdirs()
                targetM4a.writeBytes(encodedPayload)
                onProgress?.invoke(1f)
                return EncodedAudioResult(targetM4a, encodedPayload.size.toLong(), encodedSha, 120_000L)
            }
        }

        val fakeDecoder = object : SyncAudioDecoder {
            override suspend fun decodeToNormalizedWav(
                sourceFile: File,
                noteId: String,
                onProgress: (suspend (Float) -> Unit)?
            ): ConvertedAudioResult {
                val outWav = File(tempDir, "decoded_$noteId.wav").apply { writeBytes(ByteArray(1024)) }
                onProgress?.invoke(1f)
                return ConvertedAudioResult(outWav, sourceFile.name, 90_000L)
            }
        }

        val syncRepo = SyncRepository(accountStore, syncNoteStore, api, nowMs = { 10_000L })
        val manager = TransitAudioManager(
            syncRepository = syncRepo,
            apiClient = api,
            noteStore = audioNoteStore,
            audioEncoder = fakeEncoder,
            audioDecoder = fakeDecoder,
            cacheRootDir = tempDir,
            nowMs = { 10_000L }
        )

        return Harness(notes, api, syncRepo, manager)
    }

    private class FakeTransitApi : SyncApiClient() {
        var pushCalls = 0
        var uploadCalls = 0
        var rev = 1L
        var remoteAudioPayload: ByteArray = ByteArray(0)
        var remoteAudioSha: String = ""
        var failDownloadWith: SyncApiException? = null
        val downloadResumeOffsets = mutableListOf<Long>()

        override suspend fun getNotesDelta(
            serverUrl: String,
            accessToken: String,
            sinceRevision: Long,
            limit: Int
        ): NotesDeltaResponse = NotesDeltaResponse(emptyList(), rev, false, 10_000L)

        override suspend fun pushNotes(
            serverUrl: String,
            accessToken: String,
            request: NotesSyncPushRequest
        ): NotesSyncPushResponse {
            pushCalls++
            val saved = request.notes.map {
                rev++
                it.copy(revision = rev)
            }
            return NotesSyncPushResponse(saved, rev, 10_000L)
        }

        override suspend fun uploadAudioFile(
            serverUrl: String,
            accessToken: String,
            noteId: String,
            audioFile: File,
            sha256: String,
            durationMs: Long,
            onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)?
        ): AudioUploadResponse {
            uploadCalls++
            val size = audioFile.length()
            onProgress?.invoke(size, size)
            rev++
            return AudioUploadResponse(
                noteId = noteId,
                audio = TransitAudioDto(
                    storageKey = "u1/$noteId.m4a",
                    sizeBytes = size,
                    sha256 = sha256,
                    uploadedAt = 10_000L,
                    expiresAt = 9_999_999L
                ),
                noteRevision = rev,
                storage = StorageUsageDto(size, 300L * 1024 * 1024, 1, 168L)
            )
        }

        override suspend fun downloadAudioFile(
            serverUrl: String,
            accessToken: String,
            noteId: String,
            destFile: File,
            resumeFromBytes: Long,
            onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)?
        ): String? {
            failDownloadWith?.let { throw it }
            downloadResumeOffsets += resumeFromBytes
            val start = resumeFromBytes.toInt().coerceIn(0, remoteAudioPayload.size)
            val slice = remoteAudioPayload.copyOfRange(start, remoteAudioPayload.size)
            FileOutputStream(destFile, start > 0).use { it.write(slice) }
            onProgress?.invoke(destFile.length(), remoteAudioPayload.size.toLong())
            return remoteAudioSha
        }

        override suspend fun deleteAudio(
            serverUrl: String,
            accessToken: String,
            noteId: String
        ): AudioDeleteResponse {
            rev++
            return AudioDeleteResponse(
                noteId = noteId,
                deleted = true,
                noteRevision = rev,
                storage = StorageUsageDto(0L, 300L * 1024 * 1024, 0, 168L)
            )
        }
    }
}
