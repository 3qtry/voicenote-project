package com.example.voicenote.sync

import android.content.Context
import android.os.Build
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.AuthValidation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class AccountSessionState(
    val serverUrl: String = "",
    val deviceId: String = "",
    val deviceName: String = "Android",
    val userId: String? = null,
    val username: String? = null,
    val sessionId: String? = null,
    val accessToken: String? = null,
    val accessTokenExpiresAt: Long = 0L,
    val refreshToken: String? = null,
    val refreshTokenExpiresAt: Long = 0L,
    val lastSyncedRevision: Long = 0L,
    val lastSyncAtMs: Long = 0L,
    val requiresReauth: Boolean = false
) {
    val isLoggedIn: Boolean
        get() = !userId.isNullOrBlank() && !refreshToken.isNullOrBlank() && serverUrl.isNotBlank()
}

data class SyncSettings(
    /** Автоматически отправлять в транзитный буфер аудио заметок без расшифровки. */
    val autoUploadUntranscribedAudio: Boolean = false,
    /** Загружать и скачивать транзитное аудио только по Wi-Fi. */
    val audioSyncWifiOnly: Boolean = true,
    /**
     * Запускать автоматическую расшифровку во время/после записи с микрофона.
     * Отключение полезно на слабом смартфоне: запись сохраняется как WAV без нагрузки на CPU
     * и может быть передана в транзитный буфер для расшифровки на планшете или ПК.
     */
    val autoTranscribeAfterRecording: Boolean = true
)

interface AccountStore {
    val sessionState: StateFlow<AccountSessionState>
    val syncSettings: StateFlow<SyncSettings>

    fun currentSession(): AccountSessionState = sessionState.value
    fun currentSettings(): SyncSettings = syncSettings.value

    fun saveServerUrl(serverUrl: String)
    fun saveAuthSession(serverUrl: String, auth: AuthResponse, resetRevisionIfUserChanged: Boolean = true)
    fun updateSyncCursor(lastSyncedRevision: Long, lastSyncAtMs: Long)
    fun markRequiresReauth()
    fun clearAuthSession()

    fun setAutoUploadUntranscribedAudio(enabled: Boolean)
    fun setAudioSyncWifiOnly(enabled: Boolean)
    fun setAutoTranscribeAfterRecording(enabled: Boolean)
}

class AndroidAccountStorage(
    context: Context,
    private val cipher: AndroidKeystoreTokenCipher = AndroidKeystoreTokenCipher()
) : AccountStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _sessionState = MutableStateFlow(loadSessionState())
    override val sessionState: StateFlow<AccountSessionState> = _sessionState.asStateFlow()

    private val _syncSettings = MutableStateFlow(loadSyncSettings())
    override val syncSettings: StateFlow<SyncSettings> = _syncSettings.asStateFlow()

    private fun getOrCreateDeviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    private fun buildDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val raw = when {
            model.isEmpty() -> "Android"
            manufacturer.isNotEmpty() && !model.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $model"
            else -> model
        }
        return AuthValidation.sanitizeDeviceName(raw)
    }

    private fun loadSessionState(): AccountSessionState {
        val deviceId = getOrCreateDeviceId()
        val userId = prefs.getString(KEY_USER_ID, null)?.takeIf { it.isNotBlank() }
        val accessToken = cipher.decrypt(prefs.getString(KEY_ACCESS_TOKEN_ENC, null))
        val refreshToken = cipher.decrypt(prefs.getString(KEY_REFRESH_TOKEN_ENC, null))
        val storedReauth = prefs.getBoolean(KEY_REQUIRES_REAUTH, false)
        // Если userId сохранён, но расшифровать refreshToken не удалось (например, после сброса Keystore)
        val brokenTokens = userId != null && refreshToken.isNullOrBlank()

        return AccountSessionState(
            serverUrl = prefs.getString(KEY_SERVER_URL, "").orEmpty(),
            deviceId = deviceId,
            deviceName = buildDeviceName(),
            userId = userId,
            username = prefs.getString(KEY_USERNAME, null),
            sessionId = prefs.getString(KEY_SESSION_ID, null),
            accessToken = accessToken,
            accessTokenExpiresAt = prefs.getLong(KEY_ACCESS_EXPIRES_AT, 0L),
            refreshToken = refreshToken,
            refreshTokenExpiresAt = prefs.getLong(KEY_REFRESH_EXPIRES_AT, 0L),
            lastSyncedRevision = prefs.getLong(KEY_LAST_SYNCED_REVISION, 0L),
            lastSyncAtMs = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
            requiresReauth = storedReauth || brokenTokens
        )
    }

    private fun loadSyncSettings(): SyncSettings {
        return SyncSettings(
            autoUploadUntranscribedAudio = prefs.getBoolean(KEY_AUTO_UPLOAD_UNTRANSCRIBED, false),
            audioSyncWifiOnly = prefs.getBoolean(KEY_AUDIO_WIFI_ONLY, true),
            autoTranscribeAfterRecording = prefs.getBoolean(KEY_AUTO_TRANSCRIBE_AFTER_REC, true)
        )
    }

    override fun saveServerUrl(serverUrl: String) {
        val trimmed = serverUrl.trim().trimEnd('/')
        prefs.edit().putString(KEY_SERVER_URL, trimmed).apply()
        _sessionState.value = _sessionState.value.copy(serverUrl = trimmed)
    }

    override fun saveAuthSession(
        serverUrl: String,
        auth: AuthResponse,
        resetRevisionIfUserChanged: Boolean
    ) {
        val current = _sessionState.value
        val normalizedUrl = serverUrl.trim().trimEnd('/')
        val sameUserAndServer = current.userId == auth.user.id && current.serverUrl == normalizedUrl
        val revision = if (!resetRevisionIfUserChanged || sameUserAndServer) {
            current.lastSyncedRevision
        } else {
            0L
        }
        val lastSync = if (sameUserAndServer) current.lastSyncAtMs else 0L

        val encAccess = cipher.encrypt(auth.accessToken)
        val encRefresh = cipher.encrypt(auth.refreshToken)

        prefs.edit()
            .putString(KEY_SERVER_URL, normalizedUrl)
            .putString(KEY_USER_ID, auth.user.id)
            .putString(KEY_USERNAME, auth.user.username)
            .putString(KEY_SESSION_ID, auth.sessionId)
            .putString(KEY_ACCESS_TOKEN_ENC, encAccess)
            .putLong(KEY_ACCESS_EXPIRES_AT, auth.accessTokenExpiresAt)
            .putString(KEY_REFRESH_TOKEN_ENC, encRefresh)
            .putLong(KEY_REFRESH_EXPIRES_AT, auth.refreshTokenExpiresAt)
            .putLong(KEY_LAST_SYNCED_REVISION, revision)
            .putLong(KEY_LAST_SYNC_AT, lastSync)
            .putBoolean(KEY_REQUIRES_REAUTH, false)
            .apply()

        _sessionState.value = current.copy(
            serverUrl = normalizedUrl,
            userId = auth.user.id,
            username = auth.user.username,
            sessionId = auth.sessionId,
            accessToken = auth.accessToken,
            accessTokenExpiresAt = auth.accessTokenExpiresAt,
            refreshToken = auth.refreshToken,
            refreshTokenExpiresAt = auth.refreshTokenExpiresAt,
            lastSyncedRevision = revision,
            lastSyncAtMs = lastSync,
            requiresReauth = false
        )
    }

    override fun updateSyncCursor(lastSyncedRevision: Long, lastSyncAtMs: Long) {
        val current = _sessionState.value
        val resolvedRev = maxOf(current.lastSyncedRevision, lastSyncedRevision)
        prefs.edit()
            .putLong(KEY_LAST_SYNCED_REVISION, resolvedRev)
            .putLong(KEY_LAST_SYNC_AT, lastSyncAtMs)
            .apply()
        _sessionState.value = current.copy(
            lastSyncedRevision = resolvedRev,
            lastSyncAtMs = lastSyncAtMs
        )
    }

    override fun markRequiresReauth() {
        prefs.edit()
            .remove(KEY_ACCESS_TOKEN_ENC)
            .remove(KEY_REFRESH_TOKEN_ENC)
            .putBoolean(KEY_REQUIRES_REAUTH, true)
            .apply()
        _sessionState.value = _sessionState.value.copy(
            accessToken = null,
            accessTokenExpiresAt = 0L,
            refreshToken = null,
            refreshTokenExpiresAt = 0L,
            requiresReauth = true
        )
    }

    override fun clearAuthSession() {
        prefs.edit()
            .remove(KEY_USER_ID)
            .remove(KEY_USERNAME)
            .remove(KEY_SESSION_ID)
            .remove(KEY_ACCESS_TOKEN_ENC)
            .remove(KEY_ACCESS_EXPIRES_AT)
            .remove(KEY_REFRESH_TOKEN_ENC)
            .remove(KEY_REFRESH_EXPIRES_AT)
            .remove(KEY_LAST_SYNCED_REVISION)
            .remove(KEY_LAST_SYNC_AT)
            .putBoolean(KEY_REQUIRES_REAUTH, false)
            .apply()

        _sessionState.value = _sessionState.value.copy(
            userId = null,
            username = null,
            sessionId = null,
            accessToken = null,
            accessTokenExpiresAt = 0L,
            refreshToken = null,
            refreshTokenExpiresAt = 0L,
            lastSyncedRevision = 0L,
            lastSyncAtMs = 0L,
            requiresReauth = false
        )
    }

    override fun setAutoUploadUntranscribedAudio(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPLOAD_UNTRANSCRIBED, enabled).apply()
        _syncSettings.value = _syncSettings.value.copy(autoUploadUntranscribedAudio = enabled)
    }

    override fun setAudioSyncWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUDIO_WIFI_ONLY, enabled).apply()
        _syncSettings.value = _syncSettings.value.copy(audioSyncWifiOnly = enabled)
    }

    override fun setAutoTranscribeAfterRecording(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_TRANSCRIBE_AFTER_REC, enabled).apply()
        _syncSettings.value = _syncSettings.value.copy(autoTranscribeAfterRecording = enabled)
    }

    companion object {
        private const val PREFS_NAME = "voicenote_account_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_USERNAME = "username"
        private const val KEY_SESSION_ID = "session_id"
        private const val KEY_ACCESS_TOKEN_ENC = "access_token_enc"
        private const val KEY_ACCESS_EXPIRES_AT = "access_expires_at"
        private const val KEY_REFRESH_TOKEN_ENC = "refresh_token_enc"
        private const val KEY_REFRESH_EXPIRES_AT = "refresh_expires_at"
        private const val KEY_LAST_SYNCED_REVISION = "last_synced_revision"
        private const val KEY_LAST_SYNC_AT = "last_sync_at"
        private const val KEY_REQUIRES_REAUTH = "requires_reauth"
        private const val KEY_AUTO_UPLOAD_UNTRANSCRIBED = "auto_upload_untranscribed_audio"
        private const val KEY_AUDIO_WIFI_ONLY = "audio_sync_wifi_only"
        private const val KEY_AUTO_TRANSCRIBE_AFTER_REC = "auto_transcribe_after_recording"
    }
}
