package com.example.voicenote.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory

fun main() {
    val logger = LoggerFactory.getLogger("VoiceNoteMain")
    val config = ServerConfig.fromEnv()
    logger.info(
        "Запуск VoiceNote Sync Server v{} на {}:{}, DATA_DIR={}, AUDIO_TTL={}ч, буфер={}МБ",
        config.serverVersion,
        config.host,
        config.port,
        config.dataDir,
        config.audioTtlHours,
        config.maxUserAudioBufferBytes / (1024L * 1024L)
    )

    embeddedServer(Netty, host = config.host, port = config.port) {
        configureVoiceNoteServer(config)
    }.start(wait = true)
}
