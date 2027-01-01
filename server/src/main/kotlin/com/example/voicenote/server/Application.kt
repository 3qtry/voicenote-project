package com.example.voicenote.server

import com.example.voicenote.server.db.ServerDatabase
import com.example.voicenote.server.routes.audioRoutes
import com.example.voicenote.server.routes.authRoutes
import com.example.voicenote.server.routes.notesRoutes
import com.example.voicenote.server.routes.systemRoutes
import com.example.voicenote.server.service.AuthPrincipal
import com.example.voicenote.server.service.AuthService
import com.example.voicenote.server.service.NoteSyncService
import com.example.voicenote.server.service.SecurityService
import com.example.voicenote.server.service.TransitAudioService
import com.example.voicenote.server.storage.BlobStore
import com.example.voicenote.server.storage.LocalDiskBlobStore
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.ApiErrorResponse
import com.example.voicenote.shared.SyncProtocol
import com.example.voicenote.shared.VoiceNoteJson
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import kotlin.time.Duration.Companion.minutes

const val AUTH_JWT_NAME = "auth-jwt"
const val RATE_LIMIT_AUTH_NAME = "auth-rate-limit"

data class ServerRuntime(
    val database: ServerDatabase,
    val blobStore: BlobStore,
    val securityService: SecurityService,
    val authService: AuthService,
    val noteSyncService: NoteSyncService,
    val transitAudioService: TransitAudioService
)

fun Application.configureVoiceNoteServer(
    config: ServerConfig,
    database: ServerDatabase = ServerDatabase.openSqlite(config.dbPath),
    blobStore: BlobStore = LocalDiskBlobStore(config.audioStorageDir),
    nowMs: () -> Long = { System.currentTimeMillis() },
    startBackgroundCleanup: Boolean = true,
    closeDatabaseOnStop: Boolean = true
): ServerRuntime {
    val logger = LoggerFactory.getLogger("VoiceNoteServer")

    val securityService = SecurityService(config = config, nowMs = nowMs)
    val authService = AuthService(db = database, config = config, security = securityService, nowMs = nowMs)
    val noteSyncService = NoteSyncService(db = database, blobStore = blobStore, nowMs = nowMs)
    val transitAudioService = TransitAudioService(
        db = database,
        blobStore = blobStore,
        config = config,
        nowMs = nowMs
    )

    install(CallLogging) {
        level = Level.INFO
        filter { call -> call.request.path() != SyncProtocol.HEALTH }
    }

    install(ContentNegotiation) {
        json(VoiceNoteJson)
    }

    install(AutoHeadResponse)
    install(PartialContent)

    install(Compression) {
        gzip {
            priority = 1.0
            matchContentType(ContentType.Application.Json)
        }
    }

    install(RateLimit) {
        register(RateLimitName(RATE_LIMIT_AUTH_NAME)) {
            rateLimiter(
                limit = if (config.rateLimitEnabled) 20 else 100_000,
                refillPeriod = 1.minutes
            )
        }
    }

    install(StatusPages) {
        exception<ApiException> { call, cause ->
            call.respond(cause.status, ApiErrorResponse(code = cause.code, message = cause.message))
        }
        exception<BadRequestException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(
                    code = ApiErrorCodes.VALIDATION_ERROR,
                    message = cause.cause?.message ?: cause.message ?: "Некорректный формат запроса"
                )
            )
        }
        exception<ContentTransformationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(
                    code = ApiErrorCodes.VALIDATION_ERROR,
                    message = cause.message ?: "Некорректное тело запроса"
                )
            )
        }
        exception<SerializationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse(
                    code = ApiErrorCodes.VALIDATION_ERROR,
                    message = cause.message ?: "Ошибка разбора JSON"
                )
            )
        }
        exception<Throwable> { call, cause ->
            if (cause is CancellationException) throw cause
            logger.error("Необработанная ошибка сервера", cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                ApiErrorResponse(
                    code = ApiErrorCodes.INTERNAL_ERROR,
                    message = "Внутренняя ошибка сервера"
                )
            )
        }
        status(HttpStatusCode.TooManyRequests) { call, status ->
            call.respond(
                status,
                ApiErrorResponse(
                    code = ApiErrorCodes.RATE_LIMITED,
                    message = "Слишком много запросов, попробуйте позже"
                )
            )
        }
    }

    install(Authentication) {
        jwt(AUTH_JWT_NAME) {
            realm = config.jwtIssuer
            verifier(securityService.buildJwtVerifier())
            validate { credential ->
                val userId = credential.payload.subject ?: return@validate null
                val sessionId = credential.payload.getClaim(SecurityService.CLAIM_SESSION_ID).asString()
                    ?: return@validate null
                val username = credential.payload.getClaim(SecurityService.CLAIM_USERNAME).asString()
                    ?: return@validate null
                if (!authService.isSessionActive(userId, sessionId)) {
                    return@validate null
                }
                AuthPrincipal(userId = userId, sessionId = sessionId, username = username)
            }
            challenge { _, _ ->
                call.respond(
                    HttpStatusCode.Unauthorized,
                    ApiErrorResponse(
                        code = ApiErrorCodes.UNAUTHORIZED,
                        message = "Токен недействителен или срок его действия истёк"
                    )
                )
            }
        }
    }

    routing {
        systemRoutes(config)
        authRoutes(authService)
        notesRoutes(noteSyncService)
        audioRoutes(transitAudioService)
    }

    val cleanupJob = if (startBackgroundCleanup) {
        launch {
            while (isActive) {
                runCatching { transitAudioService.cleanupExpired() }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        logger.error("Ошибка фоновой TTL-очистки", err)
                    }
                delay(config.cleanupIntervalMinutes.minutes)
            }
        }
    } else {
        null
    }

    monitor.subscribe(ApplicationStopping) {
        cleanupJob?.cancel()
        if (closeDatabaseOnStop) {
            runCatching { database.close() }
        }
    }

    return ServerRuntime(
        database = database,
        blobStore = blobStore,
        securityService = securityService,
        authService = authService,
        noteSyncService = noteSyncService,
        transitAudioService = transitAudioService
    )
}
