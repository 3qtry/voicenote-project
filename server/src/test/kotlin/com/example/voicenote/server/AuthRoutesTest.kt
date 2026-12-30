package com.example.voicenote.server

import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.ApiErrorResponse
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.HealthResponse
import com.example.voicenote.shared.LoginRequest
import com.example.voicenote.shared.MeResponse
import com.example.voicenote.shared.RefreshRequest
import com.example.voicenote.shared.RegisterRequest
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionsResponse
import com.example.voicenote.shared.SyncProtocol
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRoutesTest {

    @Test
    fun healthAndServerInfoReturnConfiguredCapabilities() = withVoiceNoteTestServer(
        allowRegistration = true,
        inviteCode = "SECRET-INVITE",
        audioTtlHours = 72L
    ) {
        val health = client.get(SyncProtocol.HEALTH)
        assertEquals(HttpStatusCode.OK, health.status)
        assertEquals("ok", health.body<HealthResponse>().status)

        val info = client.get(SyncProtocol.SERVER_INFO).body<ServerInfoResponse>()
        assertTrue(info.allowRegistration)
        assertTrue(info.inviteCodeRequired)
        assertEquals(72L, info.audioTtlHours)
    }

    @Test
    fun registerDuplicateUsernameCaseInsensitiveAndLoginFlow() = withVoiceNoteTestServer {
        val first = registerUser("Dexter_01", "MySecretPass1", "phone-1", "Phone")
        assertEquals("Dexter_01", first.user.username)

        // Тот же логин в другом регистре должен быть отклонён
        val dupResp = client.post(SyncProtocol.AUTH_REGISTER) {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("dexter_01", "AnotherPass1", "phone-2", "Tablet"))
        }
        assertEquals(HttpStatusCode.Conflict, dupResp.status)
        assertEquals(ApiErrorCodes.USERNAME_TAKEN, dupResp.body<ApiErrorResponse>().code)

        // Неверный пароль
        val badLogin = client.post(SyncProtocol.AUTH_LOGIN) {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("dexter_01", "WrongPass999", "phone-2", "Tablet"))
        }
        assertEquals(HttpStatusCode.Unauthorized, badLogin.status)
        assertEquals(ApiErrorCodes.INVALID_CREDENTIALS, badLogin.body<ApiErrorResponse>().code)

        // Вход со второго устройства
        val tabletLogin = client.post(SyncProtocol.AUTH_LOGIN) {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("dexter_01", "MySecretPass1", "tablet-1", "MatePad"))
        }
        assertEquals(HttpStatusCode.OK, tabletLogin.status)
        val tabletAuth = tabletLogin.body<AuthResponse>()
        assertEquals(first.user.id, tabletAuth.user.id)

        // Проверка /auth/me
        val me = client.get(SyncProtocol.AUTH_ME) {
            bearerAuth(tabletAuth.accessToken)
        }.body<MeResponse>()
        assertEquals("Dexter_01", me.user.username)
        assertEquals(0L, me.storage.usedAudioBytes)
    }

    @Test
    fun inviteCodeAndDisabledRegistrationAreEnforced() {
        withVoiceNoteTestServer(allowRegistration = false) {
            val resp = client.post(SyncProtocol.AUTH_REGISTER) {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest("alice", "Password123", "dev-1", "Phone"))
            }
            assertEquals(HttpStatusCode.Forbidden, resp.status)
            assertEquals(ApiErrorCodes.REGISTRATION_DISABLED, resp.body<ApiErrorResponse>().code)
        }

        withVoiceNoteTestServer(allowRegistration = true, inviteCode = "VIP-2026") {
            val bad = client.post(SyncProtocol.AUTH_REGISTER) {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest("alice", "Password123", "dev-1", "Phone", inviteCode = "WRONG"))
            }
            assertEquals(HttpStatusCode.Forbidden, bad.status)
            assertEquals(ApiErrorCodes.INVALID_INVITE_CODE, bad.body<ApiErrorResponse>().code)

            val ok = registerUser("alice", "Password123", "dev-1", "Phone", inviteCode = "VIP-2026")
            assertEquals("alice", ok.user.username)
        }
    }

    @Test
    fun refreshRotatesTokenAndRevokingSessionInvalidatesAccessImmediately() = withVoiceNoteTestServer {
        val phone = registerUser("bob_user", "Pass123456", "phone-id", "Phone")
        val pc = client.post(SyncProtocol.AUTH_LOGIN) {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest("bob_user", "Pass123456", "pc-id", "Desktop"))
        }.body<AuthResponse>()

        // Обновляем refresh-токен на телефоне
        val refreshed = client.post(SyncProtocol.AUTH_REFRESH) {
            contentType(ContentType.Application.Json)
            setBody(RefreshRequest(refreshToken = phone.refreshToken, deviceId = "phone-id"))
        }
        assertEquals(HttpStatusCode.OK, refreshed.status)
        val newPhone = refreshed.body<AuthResponse>()
        assertNotEquals(phone.refreshToken, newPhone.refreshToken)

        // Старый refresh-токен после ротации больше не действует
        val reuseOld = client.post(SyncProtocol.AUTH_REFRESH) {
            contentType(ContentType.Application.Json)
            setBody(RefreshRequest(refreshToken = phone.refreshToken, deviceId = "phone-id"))
        }
        assertEquals(HttpStatusCode.Unauthorized, reuseOld.status)

        // Проверяем список сессий с телефона: должны быть 2 устройства
        val sessions = client.get(SyncProtocol.AUTH_SESSIONS) {
            bearerAuth(newPhone.accessToken)
        }.body<SessionsResponse>().sessions
        assertEquals(2, sessions.size)
        assertTrue(sessions.any { it.id == newPhone.sessionId && it.isCurrent })
        assertTrue(sessions.any { it.id == pc.sessionId && !it.isCurrent })

        // Отзываем сессию ПК с телефона
        val revokeResp = client.delete(SyncProtocol.authSessionPath(pc.sessionId)) {
            bearerAuth(newPhone.accessToken)
        }
        assertEquals(HttpStatusCode.NoContent, revokeResp.status)

        // Действующий access-токен ПК должен немедленно получить 401
        val pcMe = client.get(SyncProtocol.AUTH_ME) {
            bearerAuth(pc.accessToken)
        }
        assertEquals(HttpStatusCode.Unauthorized, pcMe.status)

        // Сессия телефона при этом продолжает работать
        val phoneMe = client.get(SyncProtocol.AUTH_ME) {
            bearerAuth(newPhone.accessToken)
        }
        assertEquals(HttpStatusCode.OK, phoneMe.status)
        assertFalse(
            client.get(SyncProtocol.AUTH_SESSIONS) { bearerAuth(newPhone.accessToken) }
                .body<SessionsResponse>().sessions.any { it.id == pc.sessionId }
        )
    }
}
