package com.example.voicenote.server.routes

import com.example.voicenote.server.ServerConfig
import com.example.voicenote.shared.HealthResponse
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SyncProtocol
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.systemRoutes(config: ServerConfig) {
    get(SyncProtocol.HEALTH) {
        call.respond(HealthResponse())
    }

    get(SyncProtocol.SERVER_INFO) {
        call.respond(
            ServerInfoResponse(
                protocolVersion = SyncProtocol.PROTOCOL_VERSION,
                serverVersion = config.serverVersion,
                allowRegistration = config.allowRegistration,
                inviteCodeRequired = config.inviteCode != null,
                audioTtlHours = config.audioTtlHours,
                maxUserAudioBufferBytes = config.maxUserAudioBufferBytes,
                maxSingleAudioBytes = config.maxSingleAudioBytes
            )
        )
    }
}
