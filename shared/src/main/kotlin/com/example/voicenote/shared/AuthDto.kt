package com.example.voicenote.shared

import kotlinx.serialization.Serializable

@Serializable
data class HealthResponse(
    val status: String = "ok",
    val protocolVersion: Int = SyncProtocol.PROTOCOL_VERSION
)

@Serializable
data class ServerInfoResponse(
    val protocolVersion: Int = SyncProtocol.PROTOCOL_VERSION,
    val serverVersion: String,
    val allowRegistration: Boolean,
    val inviteCodeRequired: Boolean,
    val audioTtlHours: Long,
    val maxUserAudioBufferBytes: Long,
    val maxSingleAudioBytes: Long
)

@Serializable
data class RegisterRequest(
    val username: String,
    val password: String,
    val deviceId: String,
    val deviceName: String,
    val inviteCode: String? = null
)

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val deviceId: String,
    val deviceName: String
)

@Serializable
data class RefreshRequest(
    val refreshToken: String,
    val deviceId: String
)

@Serializable
data class LogoutRequest(
    val refreshToken: String? = null
)

@Serializable
data class UserProfileDto(
    val id: String,
    val username: String,
    val createdAt: Long
)

@Serializable
data class AuthResponse(
    val user: UserProfileDto,
    val sessionId: String,
    val accessToken: String,
    val accessTokenExpiresAt: Long,
    val refreshToken: String,
    val refreshTokenExpiresAt: Long
)

@Serializable
data class SessionDto(
    val id: String,
    val deviceId: String,
    val deviceName: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val expiresAt: Long,
    val isCurrent: Boolean = false
)

@Serializable
data class SessionsResponse(
    val sessions: List<SessionDto>
)

@Serializable
data class StorageUsageDto(
    val usedAudioBytes: Long,
    val maxAudioBufferBytes: Long,
    val activeAudioCount: Int,
    val audioTtlHours: Long
)

@Serializable
data class MeResponse(
    val user: UserProfileDto,
    val storage: StorageUsageDto
)

@Serializable
data class ApiErrorResponse(
    val code: String,
    val message: String
)
