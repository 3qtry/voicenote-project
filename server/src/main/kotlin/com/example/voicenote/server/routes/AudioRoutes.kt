package com.example.voicenote.server.routes

import com.example.voicenote.server.AUTH_JWT_NAME
import com.example.voicenote.server.service.TransitAudioService
import com.example.voicenote.shared.SyncProtocol
import io.ktor.http.ContentDisposition
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.utils.io.jvm.javaio.toInputStream

fun Route.audioRoutes(transitAudioService: TransitAudioService) {
    authenticate(AUTH_JWT_NAME) {
        put("${SyncProtocol.NOTES}/{noteId}/audio") {
            val principal = call.requireAuthPrincipal()
            val noteId = call.parameters["noteId"].orEmpty()
            val contentType = call.request.header(HttpHeaders.ContentType)
            val expectedSha256 = call.request.header(SyncProtocol.HEADER_AUDIO_SHA256)
            val durationMs = call.request.header(SyncProtocol.HEADER_AUDIO_DURATION_MS)?.toLongOrNull()

            val response = call.receiveChannel().toInputStream().use { inputStream ->
                transitAudioService.uploadAudio(
                    userId = principal.userId,
                    noteId = noteId,
                    inputStream = inputStream,
                    contentType = contentType,
                    expectedSha256 = expectedSha256,
                    durationMsHeader = durationMs
                )
            }
            call.respond(HttpStatusCode.OK, response)
        }

        get("${SyncProtocol.NOTES}/{noteId}/audio") {
            val principal = call.requireAuthPrincipal()
            val noteId = call.parameters["noteId"].orEmpty()
            val download = transitAudioService.getAudioForDownload(principal.userId, noteId)

            call.response.header(SyncProtocol.HEADER_AUDIO_SHA256, download.metadata.sha256)
            call.response.header(HttpHeaders.ETag, "\"${download.metadata.sha256}\"")
            call.response.header(
                HttpHeaders.ContentDisposition,
                ContentDisposition.Attachment
                    .withParameter(
                        ContentDisposition.Parameters.FileName,
                        "$noteId.${SyncProtocol.AUDIO_SYNC_FILE_EXTENSION}"
                    )
                    .toString()
            )
            call.respondFile(download.file)
        }

        delete("${SyncProtocol.NOTES}/{noteId}/audio") {
            val principal = call.requireAuthPrincipal()
            val noteId = call.parameters["noteId"].orEmpty()
            val response = transitAudioService.deleteAudio(principal.userId, noteId)
            call.respond(HttpStatusCode.OK, response)
        }
    }
}
