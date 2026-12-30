package com.example.voicenote.server.service

import com.example.voicenote.server.ApiException
import com.example.voicenote.server.ServerConfig
import com.example.voicenote.server.db.ServerDatabase
import com.example.voicenote.server.db.SessionsTable
import com.example.voicenote.server.db.TransitAudioTable
import com.example.voicenote.server.db.UsersTable
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.AuthValidation
import com.example.voicenote.shared.LoginRequest
import com.example.voicenote.shared.MeResponse
import com.example.voicenote.shared.RefreshRequest
import com.example.voicenote.shared.RegisterRequest
import com.example.voicenote.shared.SessionDto
import com.example.voicenote.shared.SessionsResponse
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.shared.UserProfileDto
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.util.UUID

class AuthService(
    private val db: ServerDatabase,
    private val config: ServerConfig,
    private val security: SecurityService,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {

    suspend fun register(request: RegisterRequest): AuthResponse {
        if (!config.allowRegistration) {
            throw ApiException(
                HttpStatusCode.Forbidden,
                ApiErrorCodes.REGISTRATION_DISABLED,
                "Регистрация на этом сервере отключена"
            )
        }

        val requiredInvite = config.inviteCode
        if (requiredInvite != null) {
            val provided = request.inviteCode?.trim().orEmpty()
            if (provided.isEmpty() || !security.constantTimeEquals(requiredInvite, provided)) {
                throw ApiException(
                    HttpStatusCode.Forbidden,
                    ApiErrorCodes.INVALID_INVITE_CODE,
                    "Неверный инвайт-код"
                )
            }
        }

        val usernameErr = AuthValidation.validateUsername(request.username)
        if (usernameErr != null) {
            throw ApiException(
                HttpStatusCode.BadRequest,
                ApiErrorCodes.VALIDATION_ERROR,
                "Некорректный логин: ${usernameErr.name}"
            )
        }
        val passwordErr = AuthValidation.validatePassword(request.password)
        if (passwordErr != null) {
            throw ApiException(
                HttpStatusCode.BadRequest,
                ApiErrorCodes.VALIDATION_ERROR,
                "Некорректный пароль: ${passwordErr.name}"
            )
        }
        val deviceErr = AuthValidation.validateDeviceId(request.deviceId)
        if (deviceErr != null) {
            throw ApiException(
                HttpStatusCode.BadRequest,
                ApiErrorCodes.VALIDATION_ERROR,
                "Некорректный идентификатор устройства"
            )
        }

        val displayName = AuthValidation.trimUsername(request.username)
        val normalized = AuthValidation.normalizeUsername(request.username)
        val deviceId = request.deviceId.trim()
        val deviceName = AuthValidation.sanitizeDeviceName(request.deviceName)
        val passwordHash = security.hashPassword(request.password)

        return db.dbQuery {
            val exists = UsersTable.selectAll()
                .where { UsersTable.usernameNormalized eq normalized }
                .any()
            if (exists) {
                throw ApiException(
                    HttpStatusCode.Conflict,
                    ApiErrorCodes.USERNAME_TAKEN,
                    "Пользователь с таким логином уже существует"
                )
            }

            val now = nowMs()
            val userId = UUID.randomUUID().toString()
            UsersTable.insert {
                it[id] = userId
                it[usernameNormalized] = normalized
                it[usernameDisplay] = displayName
                it[UsersTable.passwordHash] = passwordHash
                it[nextRevision] = 1L
                it[createdAt] = now
            }

            val userProfile = UserProfileDto(id = userId, username = displayName, createdAt = now)
            createSessionAndIssueTokens(
                user = userProfile,
                deviceId = deviceId,
                deviceName = deviceName,
                now = now
            )
        }
    }

    suspend fun login(request: LoginRequest): AuthResponse {
        val deviceErr = AuthValidation.validateDeviceId(request.deviceId)
        if (deviceErr != null) {
            throw ApiException(
                HttpStatusCode.BadRequest,
                ApiErrorCodes.VALIDATION_ERROR,
                "Некорректный идентификатор устройства"
            )
        }

        val normalized = AuthValidation.normalizeUsername(request.username)
        if (normalized.isEmpty() || request.password.isEmpty()) {
            throw ApiException(
                HttpStatusCode.Unauthorized,
                ApiErrorCodes.INVALID_CREDENTIALS,
                "Неверный логин или пароль"
            )
        }

        val userRecord = db.dbQuery {
            UsersTable.selectAll()
                .where { UsersTable.usernameNormalized eq normalized }
                .singleOrNull()
                ?.let { row ->
                    Triple(
                        UserProfileDto(
                            id = row[UsersTable.id],
                            username = row[UsersTable.usernameDisplay],
                            createdAt = row[UsersTable.createdAt]
                        ),
                        row[UsersTable.passwordHash],
                        Unit
                    )
                }
        }

        if (userRecord == null || !security.verifyPassword(request.password, userRecord.second)) {
            throw ApiException(
                HttpStatusCode.Unauthorized,
                ApiErrorCodes.INVALID_CREDENTIALS,
                "Неверный логин или пароль"
            )
        }

        val userProfile = userRecord.first
        val deviceId = request.deviceId.trim()
        val deviceName = AuthValidation.sanitizeDeviceName(request.deviceName)

        return db.dbQuery {
            val now = nowMs()
            // Обновляем существующую сессию этого же устройства, чтобы не копить дубликаты
            SessionsTable.deleteWhere {
                (SessionsTable.userId eq userProfile.id) and (SessionsTable.deviceId eq deviceId)
            }
            createSessionAndIssueTokens(
                user = userProfile,
                deviceId = deviceId,
                deviceName = deviceName,
                now = now
            )
        }
    }

    suspend fun refresh(request: RefreshRequest): AuthResponse {
        val rawToken = request.refreshToken.trim()
        val deviceId = request.deviceId.trim()
        if (rawToken.isEmpty() || deviceId.isEmpty()) {
            throw ApiException(
                HttpStatusCode.Unauthorized,
                ApiErrorCodes.UNAUTHORIZED,
                "Некорректный refresh-токен"
            )
        }

        val incomingHash = security.sha256Hex(rawToken)
        return db.dbQuery {
            val now = nowMs()
            val session = SessionsTable.selectAll()
                .where { SessionsTable.refreshTokenHash eq incomingHash }
                .singleOrNull()
                ?: throw ApiException(
                    HttpStatusCode.Unauthorized,
                    ApiErrorCodes.UNAUTHORIZED,
                    "Сессия не найдена или уже отозвана"
                )

            if (session[SessionsTable.deviceId] != deviceId) {
                throw ApiException(
                    HttpStatusCode.Unauthorized,
                    ApiErrorCodes.UNAUTHORIZED,
                    "Токен не соответствует устройству"
                )
            }

            if (session[SessionsTable.expiresAt] <= now) {
                SessionsTable.deleteWhere { SessionsTable.id eq session[SessionsTable.id] }
                throw ApiException(
                    HttpStatusCode.Unauthorized,
                    ApiErrorCodes.TOKEN_EXPIRED,
                    "Срок действия сессии истёк"
                )
            }

            val userId = session[SessionsTable.userId]
            val userRow = UsersTable.selectAll()
                .where { UsersTable.id eq userId }
                .singleOrNull()
                ?: throw ApiException(
                    HttpStatusCode.Unauthorized,
                    ApiErrorCodes.UNAUTHORIZED,
                    "Пользователь не найден"
                )

            val userProfile = UserProfileDto(
                id = userId,
                username = userRow[UsersTable.usernameDisplay],
                createdAt = userRow[UsersTable.createdAt]
            )
            val sessionId = session[SessionsTable.id]

            // Ротация refresh-токена при каждом обновлении
            val newRefreshToken = security.generateRefreshToken()
            val newRefreshHash = security.sha256Hex(newRefreshToken)
            val newRefreshExpiresAt = now + config.refreshTokenTtlMs

            SessionsTable.update({ SessionsTable.id eq sessionId }) {
                it[refreshTokenHash] = newRefreshHash
                it[lastUsedAt] = now
                it[expiresAt] = newRefreshExpiresAt
            }

            val (accessToken, accessExpiresAt) = security.createAccessToken(
                userId = userProfile.id,
                sessionId = sessionId,
                username = userProfile.username
            )

            AuthResponse(
                user = userProfile,
                sessionId = sessionId,
                accessToken = accessToken,
                accessTokenExpiresAt = accessExpiresAt,
                refreshToken = newRefreshToken,
                refreshTokenExpiresAt = newRefreshExpiresAt
            )
        }
    }

    suspend fun isSessionActive(userId: String, sessionId: String): Boolean {
        val now = nowMs()
        return db.dbQuery {
            SessionsTable.selectAll()
                .where {
                    (SessionsTable.id eq sessionId) and
                        (SessionsTable.userId eq userId) and
                        (SessionsTable.expiresAt greater now)
                }
                .any()
        }
    }

    suspend fun logout(userId: String, sessionId: String) {
        db.dbQuery {
            SessionsTable.deleteWhere {
                (SessionsTable.id eq sessionId) and (SessionsTable.userId eq userId)
            }
        }
    }

    suspend fun listSessions(userId: String, currentSessionId: String): SessionsResponse {
        val now = nowMs()
        val sessions = db.dbQuery {
            SessionsTable.selectAll()
                .where { (SessionsTable.userId eq userId) and (SessionsTable.expiresAt greater now) }
                .orderBy(SessionsTable.lastUsedAt, SortOrder.DESC)
                .map { row ->
                    val id = row[SessionsTable.id]
                    SessionDto(
                        id = id,
                        deviceId = row[SessionsTable.deviceId],
                        deviceName = row[SessionsTable.deviceName],
                        createdAt = row[SessionsTable.createdAt],
                        lastUsedAt = row[SessionsTable.lastUsedAt],
                        expiresAt = row[SessionsTable.expiresAt],
                        isCurrent = id == currentSessionId
                    )
                }
        }
        return SessionsResponse(sessions = sessions)
    }

    suspend fun revokeSession(userId: String, targetSessionId: String) {
        val deleted = db.dbQuery {
            SessionsTable.deleteWhere {
                (SessionsTable.id eq targetSessionId) and (SessionsTable.userId eq userId)
            }
        }
        if (deleted == 0) {
            throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "Сессия не найдена")
        }
    }

    suspend fun getMe(userId: String): MeResponse {
        val now = nowMs()
        return db.dbQuery {
            val userRow = UsersTable.selectAll()
                .where { UsersTable.id eq userId }
                .singleOrNull()
                ?: throw ApiException(HttpStatusCode.Unauthorized, ApiErrorCodes.UNAUTHORIZED, "Пользователь не найден")

            val activeAudioRows = TransitAudioTable.selectAll()
                .where { (TransitAudioTable.userId eq userId) and (TransitAudioTable.expiresAt greater now) }
                .toList()

            val usedBytes = activeAudioRows.sumOf { it[TransitAudioTable.sizeBytes] }
            MeResponse(
                user = UserProfileDto(
                    id = userRow[UsersTable.id],
                    username = userRow[UsersTable.usernameDisplay],
                    createdAt = userRow[UsersTable.createdAt]
                ),
                storage = StorageUsageDto(
                    usedAudioBytes = usedBytes,
                    maxAudioBufferBytes = config.maxUserAudioBufferBytes,
                    activeAudioCount = activeAudioRows.size,
                    audioTtlHours = config.audioTtlHours
                )
            )
        }
    }

    private fun Transaction.createSessionAndIssueTokens(
        user: UserProfileDto,
        deviceId: String,
        deviceName: String,
        now: Long
    ): AuthResponse {
        val sessionId = UUID.randomUUID().toString()
        val refreshToken = security.generateRefreshToken()
        val refreshHash = security.sha256Hex(refreshToken)
        val refreshExpiresAt = now + config.refreshTokenTtlMs

        SessionsTable.insert {
            it[id] = sessionId
            it[userId] = user.id
            it[SessionsTable.deviceId] = deviceId
            it[SessionsTable.deviceName] = deviceName
            it[refreshTokenHash] = refreshHash
            it[createdAt] = now
            it[lastUsedAt] = now
            it[expiresAt] = refreshExpiresAt
        }

        val (accessToken, accessExpiresAt) = security.createAccessToken(
            userId = user.id,
            sessionId = sessionId,
            username = user.username
        )

        return AuthResponse(
            user = user,
            sessionId = sessionId,
            accessToken = accessToken,
            accessTokenExpiresAt = accessExpiresAt,
            refreshToken = refreshToken,
            refreshTokenExpiresAt = refreshExpiresAt
        )
    }
}
