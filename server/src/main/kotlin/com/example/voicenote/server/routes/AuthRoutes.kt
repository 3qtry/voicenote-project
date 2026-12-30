package com.example.voicenote.server.routes

import com.example.voicenote.server.ApiException
import com.example.voicenote.server.AUTH_JWT_NAME
import com.example.voicenote.server.RATE_LIMIT_AUTH_NAME
import com.example.voicenote.server.service.AuthPrincipal
import com.example.voicenote.server.service.AuthService
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.LoginRequest
import com.example.voicenote.shared.RefreshRequest
import com.example.voicenote.shared.RegisterRequest
import com.example.voicenote.shared.SyncProtocol
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post

fun ApplicationCall.requireAuthPrincipal(): AuthPrincipal {
    return principal<AuthPrincipal>()
        ?: throw ApiException(HttpStatusCode.Unauthorized, ApiErrorCodes.UNAUTHORIZED, "Требуется авторизация")
}

fun Route.authRoutes(authService: AuthService) {
    rateLimit(RateLimitName(RATE_LIMIT_AUTH_NAME)) {
        post(SyncProtocol.AUTH_REGISTER) {
            val request = call.receive<RegisterRequest>()
            val response = authService.register(request)
            call.respond(HttpStatusCode.Created, response)
        }

        post(SyncProtocol.AUTH_LOGIN) {
            val request = call.receive<LoginRequest>()
            val response = authService.login(request)
            call.respond(HttpStatusCode.OK, response)
        }

        post(SyncProtocol.AUTH_REFRESH) {
            val request = call.receive<RefreshRequest>()
            val response = authService.refresh(request)
            call.respond(HttpStatusCode.OK, response)
        }
    }

    authenticate(AUTH_JWT_NAME) {
        post(SyncProtocol.AUTH_LOGOUT) {
            val principal = call.requireAuthPrincipal()
            authService.logout(principal.userId, principal.sessionId)
            call.respond(HttpStatusCode.NoContent)
        }

        get(SyncProtocol.AUTH_ME) {
            val principal = call.requireAuthPrincipal()
            val response = authService.getMe(principal.userId)
            call.respond(HttpStatusCode.OK, response)
        }

        get(SyncProtocol.AUTH_SESSIONS) {
            val principal = call.requireAuthPrincipal()
            val response = authService.listSessions(principal.userId, principal.sessionId)
            call.respond(HttpStatusCode.OK, response)
        }

        delete("${SyncProtocol.AUTH_SESSIONS}/{sessionId}") {
            val principal = call.requireAuthPrincipal()
            val targetId = call.parameters["sessionId"].orEmpty()
            if (targetId.isBlank()) {
                throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.VALIDATION_ERROR, "Не указан sessionId")
            }
            authService.revokeSession(principal.userId, targetId)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
