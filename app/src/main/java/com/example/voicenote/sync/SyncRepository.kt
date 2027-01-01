package com.example.voicenote.sync

import com.example.voicenote.data.NoteRepository
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.shared.AuthValidation
import com.example.voicenote.shared.LoginRequest
import com.example.voicenote.shared.MeResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.RefreshRequest
import com.example.voicenote.shared.RegisterRequest
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionDto
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.shared.SyncProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface SyncNoteStore {
    suspend fun getNoteById(id: String): VoiceNote?
    suspend fun upsertSyncedNoteDirectly(note: VoiceNote)
    suspend fun getDirtyNotesForUser(userId: String): List<VoiceNote>
    suspend fun claimUnownedNotes(userId: String)
    suspend fun purgeSyncedTombstones(userId: String)
    suspend fun detachNotesFromUser(userId: String)
    suspend fun clearAllLocalDataForUser(userId: String)
    fun deleteLocalMediaFiles(note: VoiceNote)
}

class RoomSyncNoteStore(
    private val noteRepository: NoteRepository
) : SyncNoteStore {
    override suspend fun getNoteById(id: String): VoiceNote? = noteRepository.getNoteById(id)
    override suspend fun upsertSyncedNoteDirectly(note: VoiceNote) = noteRepository.upsertSyncedNoteDirectly(note)
    override suspend fun getDirtyNotesForUser(userId: String): List<VoiceNote> =
        noteRepository.getDirtyNotesForUser(userId)

    override suspend fun claimUnownedNotes(userId: String) = noteRepository.claimUnownedNotes(userId)
    override suspend fun purgeSyncedTombstones(userId: String) = noteRepository.purgeSyncedTombstones(userId)
    override suspend fun detachNotesFromUser(userId: String) = noteRepository.detachNotesFromUser(userId)
    override suspend fun clearAllLocalDataForUser(userId: String) =
        noteRepository.clearAllLocalDataForUser(userId)

    override fun deleteLocalMediaFiles(note: VoiceNote) = noteRepository.deleteLocalMediaFiles(note)
}

sealed interface SyncState {
    data object Idle : SyncState
    data object Syncing : SyncState
    data class Success(val syncedAtMs: Long, val pulledCount: Int, val pushedCount: Int) : SyncState
    data class Error(val message: String, val requiresReauth: Boolean = false) : SyncState
}

enum class ServerCheckStatus {
    NONE,
    AVAILABLE,
    UNAVAILABLE
}

enum class LogoutLocalDataPolicy {
    KEEP_LOCALLY,
    CLEAR_LOCAL_ACCOUNT_DATA
}

data class SyncRunResult(
    val pulledCount: Int,
    val pushedCount: Int,
    val latestRevision: Long
)

class SyncRepository(
    private val accountStore: AccountStore,
    private val noteStore: SyncNoteStore,
    private val apiClient: SyncApiClient,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val onLoginSucceeded: () -> Unit = {},
    private val onLogoutCompleted: () -> Unit = {}
) {
    private val syncMutex = Mutex()
    private val tokenRefreshMutex = Mutex()

    val sessionState: StateFlow<AccountSessionState> = accountStore.sessionState
    val syncSettings: StateFlow<SyncSettings> = accountStore.syncSettings

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private val _storageUsage = MutableStateFlow<StorageUsageDto?>(null)
    val storageUsage: StateFlow<StorageUsageDto?> = _storageUsage.asStateFlow()

    private val _serverInfo = MutableStateFlow<ServerInfoResponse?>(null)
    val serverInfo: StateFlow<ServerInfoResponse?> = _serverInfo.asStateFlow()

    private val _serverCheckStatus = MutableStateFlow(ServerCheckStatus.NONE)
    val serverCheckStatus: StateFlow<ServerCheckStatus> = _serverCheckStatus.asStateFlow()

    fun clearServerCheckStatus() {
        _serverCheckStatus.value = ServerCheckStatus.NONE
    }

    suspend fun fetchServerInfo(rawServerUrl: String): Result<ServerInfoResponse> {
        _serverCheckStatus.value = ServerCheckStatus.NONE
        val (normalized, err) = AuthValidation.validateServerUrl(rawServerUrl)
        if (normalized == null) {
            _serverInfo.value = null
            _serverCheckStatus.value = ServerCheckStatus.UNAVAILABLE
            return Result.failure(IllegalArgumentException(describeValidationError(err)))
        }
        return runCatching {
            val info = apiClient.getServerInfo(normalized)
            accountStore.saveServerUrl(normalized)
            _serverInfo.value = info
            _serverCheckStatus.value = ServerCheckStatus.AVAILABLE
            info
        }.onFailure {
            _serverInfo.value = null
            _serverCheckStatus.value = ServerCheckStatus.UNAVAILABLE
        }
    }

    suspend fun register(
        rawServerUrl: String,
        username: String,
        password: String,
        inviteCode: String? = null
    ): Result<AccountSessionState> {
        val (serverUrl, urlErr) = AuthValidation.validateServerUrl(rawServerUrl)
        if (serverUrl == null) {
            return Result.failure(IllegalArgumentException(describeValidationError(urlErr)))
        }
        AuthValidation.validateUsername(username)?.let {
            return Result.failure(IllegalArgumentException(describeValidationError(it)))
        }
        AuthValidation.validatePassword(password)?.let {
            return Result.failure(IllegalArgumentException(describeValidationError(it)))
        }

        val current = accountStore.currentSession()
        return runCatching {
            val auth = apiClient.register(
                serverUrl = serverUrl,
                request = RegisterRequest(
                    username = AuthValidation.trimUsername(username),
                    password = password,
                    deviceId = current.deviceId,
                    deviceName = current.deviceName,
                    inviteCode = inviteCode?.trim()?.takeIf { it.isNotEmpty() }
                )
            )
            accountStore.saveAuthSession(serverUrl, auth, resetRevisionIfUserChanged = true)
            noteStore.claimUnownedNotes(auth.user.id)
            onLoginSucceeded()
            refreshProfileUsage()
            syncNow()
            accountStore.currentSession()
        }
    }

    suspend fun login(
        rawServerUrl: String,
        username: String,
        password: String
    ): Result<AccountSessionState> {
        val (serverUrl, urlErr) = AuthValidation.validateServerUrl(rawServerUrl)
        if (serverUrl == null) {
            return Result.failure(IllegalArgumentException(describeValidationError(urlErr)))
        }
        if (username.isBlank() || password.isEmpty()) {
            return Result.failure(IllegalArgumentException("Введите логин и пароль"))
        }

        val current = accountStore.currentSession()
        return runCatching {
            val auth = apiClient.login(
                serverUrl = serverUrl,
                request = LoginRequest(
                    username = AuthValidation.trimUsername(username),
                    password = password,
                    deviceId = current.deviceId,
                    deviceName = current.deviceName
                )
            )
            // Если на устройстве был другой аккаунт — отвязываем его заметки, чтобы не смешать данные
            val previousUserId = current.userId
            if (previousUserId != null && previousUserId != auth.user.id) {
                noteStore.detachNotesFromUser(previousUserId)
            }
            accountStore.saveAuthSession(serverUrl, auth, resetRevisionIfUserChanged = true)
            noteStore.claimUnownedNotes(auth.user.id)
            onLoginSucceeded()
            refreshProfileUsage()
            syncNow()
            accountStore.currentSession()
        }
    }

    suspend fun logout(policy: LogoutLocalDataPolicy = LogoutLocalDataPolicy.KEEP_LOCALLY): Result<Unit> {
        return syncMutex.withLock {
            runCatching {
                val session = accountStore.currentSession()
                if (session.isLoggedIn && !session.accessToken.isNullOrBlank()) {
                    runCatching { apiClient.logout(session.serverUrl, session.accessToken) }
                }

                val userId = session.userId
                if (userId != null) {
                    when (policy) {
                        LogoutLocalDataPolicy.KEEP_LOCALLY -> noteStore.detachNotesFromUser(userId)
                        LogoutLocalDataPolicy.CLEAR_LOCAL_ACCOUNT_DATA -> noteStore.clearAllLocalDataForUser(userId)
                    }
                }

                accountStore.clearAuthSession()
                _storageUsage.value = null
                _syncState.value = SyncState.Idle
                onLogoutCompleted()
            }
        }
    }

    suspend fun refreshProfileUsage(): Result<MeResponse> {
        return runCatching {
            val me = executeAuthenticated { serverUrl, token ->
                apiClient.getMe(serverUrl, token)
            }
            _storageUsage.value = me.storage
            me
        }
    }

    suspend fun fetchSessions(): Result<List<SessionDto>> {
        return runCatching {
            executeAuthenticated { serverUrl, token ->
                apiClient.getSessions(serverUrl, token).sessions
            }
        }
    }

    suspend fun revokeSession(sessionId: String): Result<Unit> {
        return runCatching {
            executeAuthenticated { serverUrl, token ->
                apiClient.revokeSession(serverUrl, token, sessionId)
            }
        }
    }

    /**
     * Полный цикл offline-first синхронизации заметок:
     * 1. Привязка неразмеченных локальных заметок к аккаунту.
     * 2. Постраничный Pull дельты с сервера (с сохранением локальных аудио и фото).
     * 3. Пакетный Push локальных изменений (`isDirty = true`, только READY/ERROR).
     * 4. Очистка уже синхронизированных локальных tombstones.
     */
    suspend fun syncNow(): Result<SyncRunResult> {
        val initialSession = accountStore.currentSession()
        if (!initialSession.isLoggedIn) {
            return Result.failure(IllegalStateException("Вход в аккаунт не выполнен"))
        }

        return syncMutex.withLock {
            val session = accountStore.currentSession()
            val userId = session.userId
                ?: return@withLock Result.failure(IllegalStateException("Вход в аккаунт не выполнен"))

            _syncState.value = SyncState.Syncing
            try {
                noteStore.claimUnownedNotes(userId)

                // 1. Pull дельты с сервера
                var cursor = session.lastSyncedRevision
                var pulledCount = 0
                do {
                    val delta = executeAuthenticated { serverUrl, token ->
                        apiClient.getNotesDelta(
                            serverUrl = serverUrl,
                            accessToken = token,
                            sinceRevision = cursor,
                            limit = SyncProtocol.DEFAULT_SYNC_PAGE_LIMIT
                        )
                    }
                    for (remote in delta.notes) {
                        val local = noteStore.getNoteById(remote.id)
                        val merged = NoteSyncMapper.mergeRemoteIntoLocal(
                            local = local,
                            remote = remote,
                            ownerUserId = userId
                        )
                        if (merged.deletedAt != null && local != null) {
                            noteStore.deleteLocalMediaFiles(local)
                        }
                        noteStore.upsertSyncedNoteDirectly(merged)
                        pulledCount++
                    }
                    cursor = maxOf(cursor, delta.latestRevision)
                    accountStore.updateSyncCursor(cursor, nowMs())
                } while (delta.hasMore)

                // 2. Push локальных несинхронизированных правок (пропускаем RECORDING/TRANSCRIBING/SUMMARIZING)
                val dirtyNotes = noteStore.getDirtyNotesForUser(userId)
                    .filter { it.isSyncEligibleStatus() }
                var pushedCount = 0

                if (dirtyNotes.isNotEmpty()) {
                    for (batch in dirtyNotes.chunked(SyncProtocol.MAX_SYNC_BATCH_SIZE)) {
                        val pushResponse = executeAuthenticated { serverUrl, token ->
                            apiClient.pushNotes(
                                serverUrl = serverUrl,
                                accessToken = token,
                                request = NotesSyncPushRequest(
                                    notes = batch.map { NoteSyncMapper.toSyncDto(it) },
                                    clientTimeMs = nowMs()
                                )
                            )
                        }
                        for (serverItem in pushResponse.notes) {
                            val currentLocal = noteStore.getNoteById(serverItem.id)
                            val merged = NoteSyncMapper.mergeRemoteIntoLocal(
                                local = currentLocal,
                                remote = serverItem,
                                ownerUserId = userId
                            ).copy(isDirty = false)
                            if (merged.deletedAt != null && currentLocal != null) {
                                noteStore.deleteLocalMediaFiles(currentLocal)
                            }
                            noteStore.upsertSyncedNoteDirectly(merged)
                            pushedCount++
                        }
                        cursor = maxOf(cursor, pushResponse.latestRevision)
                    }
                }

                // 3. Очищаем локальные tombstones, уже подтверждённые сервером
                noteStore.purgeSyncedTombstones(userId)

                val finishedAt = nowMs()
                accountStore.updateSyncCursor(cursor, finishedAt)
                _syncState.value = SyncState.Success(
                    syncedAtMs = finishedAt,
                    pulledCount = pulledCount,
                    pushedCount = pushedCount
                )
                Result.success(
                    SyncRunResult(
                        pulledCount = pulledCount,
                        pushedCount = pushedCount,
                        latestRevision = cursor
                    )
                )
            } catch (e: SyncApiException) {
                val reauth = e.isUnauthorized && accountStore.currentSession().requiresReauth
                _syncState.value = SyncState.Error(message = e.message, requiresReauth = reauth)
                Result.failure(e)
            } catch (e: Exception) {
                _syncState.value = SyncState.Error(message = e.localizedMessage ?: "Ошибка синхронизации")
                Result.failure(e)
            }
        }
    }

    /**
     * Выполняет авторизованный запрос, автоматически обновляя access-токен при истечении или HTTP 401.
     */
    suspend fun <T> executeAuthenticated(block: suspend (serverUrl: String, accessToken: String) -> T): T {
        val session = accountStore.currentSession()
        if (!session.isLoggedIn) {
            throw SyncApiException(401, "UNAUTHORIZED", "Вход в аккаунт не выполнен")
        }

        val validToken = ensureFreshAccessToken(forceRefresh = false)
        return try {
            block(session.serverUrl, validToken)
        } catch (e: SyncApiException) {
            if (!e.isUnauthorized) throw e
            val refreshedToken = ensureFreshAccessToken(forceRefresh = true)
            block(session.serverUrl, refreshedToken)
        }
    }

    private suspend fun ensureFreshAccessToken(forceRefresh: Boolean): String {
        return tokenRefreshMutex.withLock {
            val session = accountStore.currentSession()
            val now = nowMs()
            val currentAccess = session.accessToken
            val isStillFresh = !forceRefresh &&
                !currentAccess.isNullOrBlank() &&
                session.accessTokenExpiresAt > now + ACCESS_TOKEN_REFRESH_MARGIN_MS

            if (isStillFresh) {
                return@withLock currentAccess
            }

            val refreshToken = session.refreshToken
            if (refreshToken.isNullOrBlank() || session.serverUrl.isBlank()) {
                accountStore.markRequiresReauth()
                throw SyncApiException(401, "UNAUTHORIZED", "Сессия истекла — войдите снова")
            }

            try {
                val refreshed = apiClient.refresh(
                    serverUrl = session.serverUrl,
                    request = RefreshRequest(
                        refreshToken = refreshToken,
                        deviceId = session.deviceId
                    )
                )
                accountStore.saveAuthSession(
                    serverUrl = session.serverUrl,
                    auth = refreshed,
                    resetRevisionIfUserChanged = false
                )
                refreshed.accessToken
            } catch (e: SyncApiException) {
                if (e.isUnauthorized) {
                    accountStore.markRequiresReauth()
                }
                throw e
            }
        }
    }

    fun updateStorageUsage(usage: StorageUsageDto) {
        _storageUsage.value = usage
    }

    private fun describeValidationError(code: com.example.voicenote.shared.ValidationErrorCode?): String {
        return when (code) {
            com.example.voicenote.shared.ValidationErrorCode.USERNAME_EMPTY -> "Введите логин"
            com.example.voicenote.shared.ValidationErrorCode.USERNAME_TOO_SHORT -> "Логин должен быть не короче 3 символов"
            com.example.voicenote.shared.ValidationErrorCode.USERNAME_TOO_LONG -> "Логин не должен превышать 32 символа"
            com.example.voicenote.shared.ValidationErrorCode.USERNAME_INVALID_CHARS ->
                "Логин может содержать только латинские буквы, цифры, «.», «_», «-» и начинаться с буквы или цифры"
            com.example.voicenote.shared.ValidationErrorCode.PASSWORD_EMPTY -> "Введите пароль"
            com.example.voicenote.shared.ValidationErrorCode.PASSWORD_TOO_SHORT -> "Пароль должен быть не короче 8 символов"
            com.example.voicenote.shared.ValidationErrorCode.PASSWORD_TOO_LONG -> "Пароль слишком длинный"
            com.example.voicenote.shared.ValidationErrorCode.SERVER_URL_EMPTY -> "Укажите адрес сервера"
            com.example.voicenote.shared.ValidationErrorCode.SERVER_URL_INVALID_SCHEME ->
                "Адрес сервера должен начинаться с https:// или http://"
            com.example.voicenote.shared.ValidationErrorCode.SERVER_URL_INVALID_FORMAT ->
                "Некорректный формат адреса сервера"
            else -> "Некорректные данные"
        }
    }

    companion object {
        private const val ACCESS_TOKEN_REFRESH_MARGIN_MS = 60_000L
    }
}
