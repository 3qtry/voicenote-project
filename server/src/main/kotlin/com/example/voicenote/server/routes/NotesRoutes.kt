package com.example.voicenote.server.routes

import com.example.voicenote.server.AUTH_JWT_NAME
import com.example.voicenote.server.service.NoteSyncService
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.SyncProtocol
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

fun Route.notesRoutes(noteSyncService: NoteSyncService) {
    authenticate(AUTH_JWT_NAME) {
        get(SyncProtocol.NOTES) {
            val principal = call.requireAuthPrincipal()
            val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
            val limit = call.request.queryParameters["limit"]?.toIntOrNull()
                ?: SyncProtocol.DEFAULT_SYNC_PAGE_LIMIT
            val delta = noteSyncService.getDelta(
                userId = principal.userId,
                sinceRevision = since,
                limit = limit
            )
            call.respond(HttpStatusCode.OK, delta)
        }

        post(SyncProtocol.NOTES_SYNC) {
            val principal = call.requireAuthPrincipal()
            val request = call.receive<NotesSyncPushRequest>()
            val result = noteSyncService.syncPush(principal.userId, request)
            call.respond(HttpStatusCode.OK, result)
        }
    }
}
