package com.example.voicenote.shared

import kotlinx.serialization.json.Json

/**
 * Общие константы и настройки REST-протокола синхронизации VoiceNote.
 * Используются одновременно в :server, :app (Android) и будущем десктоп-клиенте.
 */
object SyncProtocol {
    const val PROTOCOL_VERSION = 1
    const val API_PREFIX = "/api/v1"

    // Системные эндпоинты
    const val HEALTH = "$API_PREFIX/health"
    const val SERVER_INFO = "$API_PREFIX/info"

    // Авторизация и устройства
    const val AUTH_REGISTER = "$API_PREFIX/auth/register"
    const val AUTH_LOGIN = "$API_PREFIX/auth/login"
    const val AUTH_REFRESH = "$API_PREFIX/auth/refresh"
    const val AUTH_LOGOUT = "$API_PREFIX/auth/logout"
    const val AUTH_ME = "$API_PREFIX/auth/me"
    const val AUTH_SESSIONS = "$API_PREFIX/auth/sessions"

    fun authSessionPath(sessionId: String): String = "$AUTH_SESSIONS/$sessionId"

    // Синхронизация заметок и транзитное аудио
    const val NOTES = "$API_PREFIX/notes"
    const val NOTES_SYNC = "$API_PREFIX/notes/sync"

    fun noteAudioPath(noteId: String): String = "$NOTES/$noteId/audio"

    // HTTP-заголовки для загрузки аудио
    const val HEADER_AUDIO_SHA256 = "X-Audio-Sha256"
    const val HEADER_AUDIO_DURATION_MS = "X-Audio-Duration-Ms"

    // Параметры сжатого аудио для транзитного буфера (AAC-LC в .m4a)
    const val AUDIO_SYNC_MIME_TYPE = "audio/mp4"
    const val AUDIO_SYNC_FILE_EXTENSION = "m4a"
    const val AUDIO_SYNC_SAMPLE_RATE = 16_000
    const val AUDIO_SYNC_CHANNELS = 1
    const val AUDIO_SYNC_DEFAULT_BITRATE_BPS = 32_000

    // Значения лимитов по умолчанию
    const val DEFAULT_AUDIO_TTL_HOURS = 168L // 7 дней
    const val DEFAULT_MAX_USER_AUDIO_BUFFER_BYTES = 300L * 1024L * 1024L // 300 МБ
    const val DEFAULT_MAX_SINGLE_AUDIO_BYTES = 60L * 1024L * 1024L // 60 МБ
    const val DEFAULT_SYNC_PAGE_LIMIT = 100
    const val MAX_SYNC_BATCH_SIZE = 200
}

/**
 * Идентификаторы провайдеров хранения аудио.
 * В v1 используется [TRANSIT]; остальные заложены под будущий BYOS без смены схемы БД и API.
 */
object AudioStorageProviders {
    const val TRANSIT = "transit"
    const val YANDEX_DISK = "yadisk"
    const val GOOGLE_DRIVE = "gdrive"
    const val WEBDAV = "webdav"
    const val S3 = "s3"
}

/**
 * Машиночитаемые коды ошибок API для корректной обработки и локализации в клиентах.
 */
object ApiErrorCodes {
    const val VALIDATION_ERROR = "VALIDATION_ERROR"
    const val INVALID_CREDENTIALS = "INVALID_CREDENTIALS"
    const val USERNAME_TAKEN = "USERNAME_TAKEN"
    const val REGISTRATION_DISABLED = "REGISTRATION_DISABLED"
    const val INVALID_INVITE_CODE = "INVALID_INVITE_CODE"
    const val UNAUTHORIZED = "UNAUTHORIZED"
    const val TOKEN_EXPIRED = "TOKEN_EXPIRED"
    const val NOT_FOUND = "NOT_FOUND"
    const val AUDIO_QUOTA_EXCEEDED = "AUDIO_QUOTA_EXCEEDED"
    const val AUDIO_TOO_LARGE = "AUDIO_TOO_LARGE"
    const val AUDIO_EXPIRED = "AUDIO_EXPIRED"
    const val AUDIO_HASH_MISMATCH = "AUDIO_HASH_MISMATCH"
    const val RATE_LIMITED = "RATE_LIMITED"
    const val INTERNAL_ERROR = "INTERNAL_ERROR"
}

/**
 * Единая конфигурация kotlinx.serialization для клиента и сервера.
 */
val VoiceNoteJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
