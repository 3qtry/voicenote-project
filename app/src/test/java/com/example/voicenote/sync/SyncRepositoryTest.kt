package com.example.voicenote.sync

import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.LoginRequest
import com.example.voicenote.shared.MeResponse
import com.example.voicenote.shared.NoteMergePolicy
import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.NotesDeltaResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.NotesSyncPushResponse
import com.example.voicenote.shared.RefreshRequest
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.shared.UserProfileDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncRepositoryTest {

    @Test
    fun syncClaimsOfflineNotesPullsDeltaSkipsInProgressNotesAndPushesDirty() = runBlocking {
        var now = 10_000L
        val accountStore = InMemoryAccountStore()
        val noteStore = InMemorySyncNoteStore()
        val fakeApi = FakeSyncApiClient()

        // Локальная офлайн-заметка до входа (READY) + заметка в процессе записи (не должна пушиться)
        noteStore.notes["local-ready"] = VoiceNote(
            id = "local-ready",
            title = "Локальная лекция",
            text = "Текст",
            status = NoteStatus.READY.name,
            ownerUserId = null,
            isDirty = true,
            createdAt = 1000L,
            updatedAt = 1000L,
            titleUpdatedAt = 1000L,
            textUpdatedAt = 1000L
        )
        noteStore.notes["local-recording"] = VoiceNote(
            id = "local-recording",
            title = "Запись идёт...",
            text = "промежуточный буфер",
            status = NoteStatus.RECORDING.name,
            ownerUserId = null,
            isDirty = true,
            createdAt = 2000L,
            updatedAt = 2000L
        )

        // На сервере уже есть заметка с другого устройства
        fakeApi.serverNotes["remote-1"] = NoteSyncItemDto(
            id = "remote-1",
            title = "С планшета",
            text = "Расшифровка с планшета",
            summary = "Конспект",
            createdAt = 500L,
            titleUpdatedAt = 500L,
            textUpdatedAt = 500L,
            summaryUpdatedAt = 600L,
            revision = 1L
        )
        fakeApi.serverRevision = 1L

        val repo = SyncRepository(
            accountStore = accountStore,
            noteStore = noteStore,
            apiClient = fakeApi,
            nowMs = { now }
        )

        val loginRes = repo.login("https://sync.example.com", "alice", "Password123")
        assertTrue(loginRes.isSuccess)

        // После login автоматически выполнился syncNow()
        assertEquals("С планшета", noteStore.notes["remote-1"]?.title)
        assertEquals("user-1", noteStore.notes["local-ready"]?.ownerUserId)
        assertFalse(noteStore.notes["local-ready"]!!.isDirty)
        assertTrue(fakeApi.serverNotes.containsKey("local-ready"))

        // Заметка в статусе RECORDING не должна уйти на сервер!
        assertFalse(fakeApi.serverNotes.containsKey("local-recording"))
        assertTrue(noteStore.notes["local-recording"]!!.isDirty)
    }

    @Test
    fun expiredAccessTokenAutoRefreshesAndRetriesRequest() = runBlocking {
        val accountStore = InMemoryAccountStore()
        val noteStore = InMemorySyncNoteStore()
        val fakeApi = FakeSyncApiClient()

        // Кладём сессию с просроченным access-токеном (сервер вернёт 401 на первый токен)
        accountStore.saveAuthSession(
            serverUrl = "https://sync.example.com",
            auth = AuthResponse(
                user = UserProfileDto("user-1", "alice", 100L),
                sessionId = "sess-1",
                accessToken = "expired-token",
                accessTokenExpiresAt = 999_999_999L, // клиент думает что свежий, но сервер отклонит 401
                refreshToken = "valid-refresh-1",
                refreshTokenExpiresAt = 999_999_999L
            )
        )
        fakeApi.validAccessToken = "fresh-token-after-refresh"
        fakeApi.expectedRefreshToken = "valid-refresh-1"

        val repo = SyncRepository(
            accountStore = accountStore,
            noteStore = noteStore,
            apiClient = fakeApi,
            nowMs = { 50_000L }
        )

        val syncRes = repo.syncNow()
        assertTrue(syncRes.isSuccess)
        assertEquals(1, fakeApi.refreshCallCount)
        assertEquals("fresh-token-after-refresh", accountStore.currentSession().accessToken)
        assertFalse(accountStore.currentSession().requiresReauth)
    }

    @Test
    fun invalidRefreshMarksRequiresReauthWithoutDeletingLocalNotes() = runBlocking {
        val accountStore = InMemoryAccountStore()
        val noteStore = InMemorySyncNoteStore()
        val fakeApi = FakeSyncApiClient()

        noteStore.notes["keep-me"] = VoiceNote(
            id = "keep-me",
            title = "Важная лекция",
            ownerUserId = "user-1",
            isDirty = true
        )
        accountStore.saveAuthSession(
            serverUrl = "https://sync.example.com",
            auth = AuthResponse(
                user = UserProfileDto("user-1", "alice", 100L),
                sessionId = "sess-1",
                accessToken = "expired-token",
                accessTokenExpiresAt = 1L,
                refreshToken = "revoked-refresh",
                refreshTokenExpiresAt = 999_999_999L
            )
        )
        fakeApi.expectedRefreshToken = "some-other-refresh"

        val repo = SyncRepository(
            accountStore = accountStore,
            noteStore = noteStore,
            apiClient = fakeApi,
            nowMs = { 50_000L }
        )

        val res = repo.syncNow()
        assertTrue(res.isFailure)
        assertTrue(accountStore.currentSession().requiresReauth)
        // Локальные заметки должны остаться в целости!
        assertEquals("Важная лекция", noteStore.notes["keep-me"]?.title)
    }

    @Test
    fun logoutSupportsKeepLocallyAndClearPolicies() = runBlocking {
        val accountStore = InMemoryAccountStore()
        val noteStore = InMemorySyncNoteStore()
        val fakeApi = FakeSyncApiClient()

        val repo = SyncRepository(accountStore, noteStore, fakeApi, nowMs = { 10_000L })

        // 1. KEEP_LOCALLY
        repo.login("https://sync.example.com", "alice", "Password123")
        noteStore.notes["n1"] = VoiceNote(id = "n1", title = "A", ownerUserId = "user-1", serverRevision = 5L, isDirty = false)
        repo.logout(LogoutLocalDataPolicy.KEEP_LOCALLY)
        assertFalse(accountStore.currentSession().isLoggedIn)
        assertNull(noteStore.notes["n1"]?.ownerUserId)
        assertEquals(0L, noteStore.notes["n1"]?.serverRevision)

        // 2. CLEAR_LOCAL_ACCOUNT_DATA
        repo.login("https://sync.example.com", "alice", "Password123")
        repo.logout(LogoutLocalDataPolicy.CLEAR_LOCAL_ACCOUNT_DATA)
        assertTrue(noteStore.notes.isEmpty())
    }

    private class InMemoryAccountStore : AccountStore {
        private val _session = MutableStateFlow(AccountSessionState(deviceId = "dev-test", deviceName = "TestPhone"))
        override val sessionState: StateFlow<AccountSessionState> = _session.asStateFlow()

        private val _settings = MutableStateFlow(SyncSettings())
        override val syncSettings: StateFlow<SyncSettings> = _settings.asStateFlow()

        override fun saveServerUrl(serverUrl: String) {
            _session.value = _session.value.copy(serverUrl = serverUrl)
        }

        override fun saveAuthSession(serverUrl: String, auth: AuthResponse, resetRevisionIfUserChanged: Boolean) {
            val prev = _session.value
            val rev = if (!resetRevisionIfUserChanged || (prev.userId == auth.user.id && prev.serverUrl == serverUrl)) {
                prev.lastSyncedRevision
            } else {
                0L
            }
            _session.value = prev.copy(
                serverUrl = serverUrl,
                userId = auth.user.id,
                username = auth.user.username,
                sessionId = auth.sessionId,
                accessToken = auth.accessToken,
                accessTokenExpiresAt = auth.accessTokenExpiresAt,
                refreshToken = auth.refreshToken,
                refreshTokenExpiresAt = auth.refreshTokenExpiresAt,
                lastSyncedRevision = rev,
                requiresReauth = false
            )
        }

        override fun updateSyncCursor(lastSyncedRevision: Long, lastSyncAtMs: Long) {
            _session.value = _session.value.copy(
                lastSyncedRevision = maxOf(_session.value.lastSyncedRevision, lastSyncedRevision),
                lastSyncAtMs = lastSyncAtMs
            )
        }

        override fun markRequiresReauth() {
            _session.value = _session.value.copy(accessToken = null, refreshToken = null, requiresReauth = true)
        }

        override fun clearAuthSession() {
            _session.value = AccountSessionState(
                serverUrl = _session.value.serverUrl,
                deviceId = _session.value.deviceId,
                deviceName = _session.value.deviceName
            )
        }

        override fun setAutoUploadUntranscribedAudio(enabled: Boolean) {
            _settings.value = _settings.value.copy(autoUploadUntranscribedAudio = enabled)
        }

        override fun setAudioSyncWifiOnly(enabled: Boolean) {
            _settings.value = _settings.value.copy(audioSyncWifiOnly = enabled)
        }

        override fun setAutoTranscribeAfterRecording(enabled: Boolean) {
            _settings.value = _settings.value.copy(autoTranscribeAfterRecording = enabled)
        }
    }

    private class InMemorySyncNoteStore : SyncNoteStore {
        val notes = LinkedHashMap<String, VoiceNote>()
        val deletedMediaIds = mutableListOf<String>()

        override suspend fun getNoteById(id: String): VoiceNote? = notes[id]

        override suspend fun upsertSyncedNoteDirectly(note: VoiceNote) {
            notes[note.id] = note
        }

        override suspend fun getDirtyNotesForUser(userId: String): List<VoiceNote> =
            notes.values.filter { it.ownerUserId == userId && it.isDirty }

        override suspend fun claimUnownedNotes(userId: String) {
            notes.keys.toList().forEach { id ->
                val n = notes[id]!!
                if (n.ownerUserId == null && n.deletedAt == null) {
                    notes[id] = n.copy(ownerUserId = userId, isDirty = true)
                }
            }
        }

        override suspend fun purgeSyncedTombstones(userId: String) {
            notes.entries.removeIf { it.value.ownerUserId == userId && it.value.deletedAt != null && !it.value.isDirty }
        }

        override suspend fun detachNotesFromUser(userId: String) {
            notes.entries.removeIf { it.value.ownerUserId == userId && it.value.deletedAt != null }
            notes.keys.toList().forEach { id ->
                val n = notes[id]!!
                if (n.ownerUserId == userId) {
                    notes[id] = n.copy(ownerUserId = null, serverRevision = 0L, isDirty = true, remoteAudioKey = null)
                }
            }
        }

        override suspend fun clearAllLocalDataForUser(userId: String) {
            notes.entries.removeIf { it.value.ownerUserId == userId }
        }

        override fun deleteLocalMediaFiles(note: VoiceNote) {
            deletedMediaIds += note.id
        }
    }

    private class FakeSyncApiClient : SyncApiClient() {
        var validAccessToken = "access-1"
        var expectedRefreshToken = "refresh-1"
        var refreshCallCount = 0
        var serverRevision = 0L
        val serverNotes = LinkedHashMap<String, NoteSyncItemDto>()

        override suspend fun login(serverUrl: String, request: LoginRequest): AuthResponse {
            return AuthResponse(
                user = UserProfileDto("user-1", request.username, 100L),
                sessionId = "sess-1",
                accessToken = validAccessToken,
                accessTokenExpiresAt = 999_999_999L,
                refreshToken = expectedRefreshToken,
                refreshTokenExpiresAt = 999_999_999L
            )
        }

        override suspend fun refresh(serverUrl: String, request: RefreshRequest): AuthResponse {
            refreshCallCount++
            if (request.refreshToken != expectedRefreshToken) {
                throw SyncApiException(401, "UNAUTHORIZED", "Invalid refresh")
            }
            expectedRefreshToken = "refresh-${refreshCallCount + 1}"
            return AuthResponse(
                user = UserProfileDto("user-1", "alice", 100L),
                sessionId = "sess-1",
                accessToken = validAccessToken,
                accessTokenExpiresAt = 999_999_999L,
                refreshToken = expectedRefreshToken,
                refreshTokenExpiresAt = 999_999_999L
            )
        }

        override suspend fun logout(serverUrl: String, accessToken: String) = Unit

        override suspend fun getMe(serverUrl: String, accessToken: String): MeResponse {
            checkToken(accessToken)
            return MeResponse(
                user = UserProfileDto("user-1", "alice", 100L),
                storage = StorageUsageDto(0L, 300L * 1024 * 1024, 0, 168L)
            )
        }

        override suspend fun getNotesDelta(
            serverUrl: String,
            accessToken: String,
            sinceRevision: Long,
            limit: Int
        ): NotesDeltaResponse {
            checkToken(accessToken)
            val filtered = serverNotes.values.filter { it.revision > sinceRevision }.sortedBy { it.revision }
            return NotesDeltaResponse(
                notes = filtered.take(limit),
                latestRevision = serverRevision,
                hasMore = filtered.size > limit,
                serverTimeMs = 10_000L
            )
        }

        override suspend fun pushNotes(
            serverUrl: String,
            accessToken: String,
            request: NotesSyncPushRequest
        ): NotesSyncPushResponse {
            checkToken(accessToken)
            val result = mutableListOf<NoteSyncItemDto>()
            for (item in request.notes) {
                val existing = serverNotes[item.id]
                val saved = if (existing == null) {
                    serverRevision++
                    item.copy(revision = serverRevision)
                } else {
                    val m = NoteMergePolicy.merge(existing, item, incomingIsAuthoritativeServer = false)
                    if (m.changed) {
                        serverRevision++
                        m.merged.copy(revision = serverRevision)
                    } else {
                        existing
                    }
                }
                serverNotes[item.id] = saved
                result += saved
            }
            return NotesSyncPushResponse(result, serverRevision, 10_000L)
        }

        private fun checkToken(token: String) {
            if (token != validAccessToken) {
                throw SyncApiException(401, "UNAUTHORIZED", "Expired token")
            }
        }
    }
}
