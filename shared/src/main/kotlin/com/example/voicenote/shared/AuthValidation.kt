package com.example.voicenote.shared

import java.net.URI
import java.util.Locale

enum class ValidationErrorCode {
    USERNAME_EMPTY,
    USERNAME_TOO_SHORT,
    USERNAME_TOO_LONG,
    USERNAME_INVALID_CHARS,
    PASSWORD_EMPTY,
    PASSWORD_TOO_SHORT,
    PASSWORD_TOO_LONG,
    DEVICE_ID_INVALID,
    NOTE_ID_INVALID,
    SERVER_URL_EMPTY,
    SERVER_URL_INVALID_SCHEME,
    SERVER_URL_INVALID_FORMAT
}

/**
 * Общие правила нормализации и валидации входных данных.
 * Исключают расхождения между проверками на клиенте и сервере.
 */
object AuthValidation {
    const val MIN_USERNAME_LENGTH = 3
    const val MAX_USERNAME_LENGTH = 32
    const val MIN_PASSWORD_LENGTH = 8
    const val MAX_PASSWORD_LENGTH = 128
    const val MAX_DEVICE_ID_LENGTH = 128
    const val MAX_DEVICE_NAME_LENGTH = 100
    const val MAX_NOTE_ID_LENGTH = 64

    private val USERNAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{2,31}$")
    private val NOTE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
    private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")

    fun trimUsername(raw: String): String = raw.trim()

    fun normalizeUsername(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    fun validateUsername(raw: String): ValidationErrorCode? {
        val trimmed = trimUsername(raw)
        if (trimmed.isEmpty()) return ValidationErrorCode.USERNAME_EMPTY
        if (trimmed.length < MIN_USERNAME_LENGTH) return ValidationErrorCode.USERNAME_TOO_SHORT
        if (trimmed.length > MAX_USERNAME_LENGTH) return ValidationErrorCode.USERNAME_TOO_LONG
        if (!USERNAME_REGEX.matches(trimmed) || trimmed.contains("..")) {
            return ValidationErrorCode.USERNAME_INVALID_CHARS
        }
        return null
    }

    fun validatePassword(raw: String): ValidationErrorCode? {
        if (raw.isBlank()) return ValidationErrorCode.PASSWORD_EMPTY
        if (raw.length < MIN_PASSWORD_LENGTH) return ValidationErrorCode.PASSWORD_TOO_SHORT
        if (raw.length > MAX_PASSWORD_LENGTH) return ValidationErrorCode.PASSWORD_TOO_LONG
        return null
    }

    fun validateDeviceId(raw: String): ValidationErrorCode? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_DEVICE_ID_LENGTH) {
            return ValidationErrorCode.DEVICE_ID_INVALID
        }
        return null
    }

    fun sanitizeDeviceName(raw: String?): String {
        val cleaned = raw?.trim()?.take(MAX_DEVICE_NAME_LENGTH).orEmpty()
        return cleaned.ifEmpty { "Unknown device" }
    }

    fun validateNoteId(raw: String): ValidationErrorCode? {
        if (!NOTE_ID_REGEX.matches(raw)) return ValidationErrorCode.NOTE_ID_INVALID
        return null
    }

    fun isValidSha256Hex(raw: String?): Boolean {
        return raw != null && SHA256_REGEX.matches(raw)
    }

    /**
     * Проверяет и нормализует базовый URL сервера (удаляет хвостовые `/`).
     */
    fun validateServerUrl(raw: String): Pair<String?, ValidationErrorCode?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null to ValidationErrorCode.SERVER_URL_EMPTY

        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return null to ValidationErrorCode.SERVER_URL_INVALID_FORMAT

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return null to ValidationErrorCode.SERVER_URL_INVALID_SCHEME
        }
        if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.query != null || uri.fragment != null) {
            return null to ValidationErrorCode.SERVER_URL_INVALID_FORMAT
        }
        if (uri.port != -1 && uri.port !in 1..65535) {
            return null to ValidationErrorCode.SERVER_URL_INVALID_FORMAT
        }

        val normalizedPath = (uri.rawPath ?: "").trimEnd('/')
        val portSuffix = if (uri.port != -1) ":${uri.port}" else ""
        val normalized = "$scheme://${uri.host}$portSuffix$normalizedPath"
        return normalized to null
    }
}
