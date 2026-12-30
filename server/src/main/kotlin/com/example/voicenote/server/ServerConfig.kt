package com.example.voicenote.server

import com.example.voicenote.shared.SyncProtocol
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.SecureRandom

data class ServerConfig(
    val host: String = "0.0.0.0",
    val port: Int = 8080,
    val dataDir: Path = Paths.get("data"),
    val jwtSecret: String,
    val jwtIssuer: String = "voicenote-sync",
    val jwtAudience: String = "voicenote-clients",
    val accessTokenTtlMinutes: Long = 30L,
    val refreshTokenTtlDays: Long = 30L,
    val allowRegistration: Boolean = true,
    val inviteCode: String? = null,
    val audioTtlHours: Long = SyncProtocol.DEFAULT_AUDIO_TTL_HOURS,
    val maxUserAudioBufferBytes: Long = SyncProtocol.DEFAULT_MAX_USER_AUDIO_BUFFER_BYTES,
    val maxSingleAudioBytes: Long = SyncProtocol.DEFAULT_MAX_SINGLE_AUDIO_BYTES,
    val cleanupIntervalMinutes: Long = 30L,
    val rateLimitEnabled: Boolean = true,
    val bcryptCost: Int = 12,
    val serverVersion: String = "1.0.0"
) {
    val dbPath: Path
        get() = dataDir.resolve("voicenote.db")

    val audioStorageDir: Path
        get() = dataDir.resolve("audio")

    val accessTokenTtlMs: Long
        get() = accessTokenTtlMinutes * 60_000L

    val refreshTokenTtlMs: Long
        get() = refreshTokenTtlDays * 24L * 60L * 60_000L

    val audioTtlMs: Long
        get() = audioTtlHours * 60L * 60_000L

    companion object {
        private val logger = LoggerFactory.getLogger(ServerConfig::class.java)

        fun fromEnv(env: Map<String, String> = System.getenv()): ServerConfig {
            val dataDir = Paths.get(env["DATA_DIR"]?.takeIf { it.isNotBlank() } ?: "data")
                .toAbsolutePath()
                .normalize()
            Files.createDirectories(dataDir)

            val jwtSecret = resolveJwtSecret(env["JWT_SECRET"], dataDir)
            val inviteCode = env["INVITE_CODE"]?.trim()?.takeIf { it.isNotEmpty() }

            val maxUserMb = env["MAX_USER_AUDIO_BUFFER_MB"]?.toLongOrNull()?.coerceAtLeast(1L)
                ?: (SyncProtocol.DEFAULT_MAX_USER_AUDIO_BUFFER_BYTES / (1024L * 1024L))
            val maxSingleMb = env["MAX_SINGLE_AUDIO_MB"]?.toLongOrNull()?.coerceAtLeast(1L)
                ?: (SyncProtocol.DEFAULT_MAX_SINGLE_AUDIO_BYTES / (1024L * 1024L))

            return ServerConfig(
                host = env["HOST"]?.takeIf { it.isNotBlank() } ?: "0.0.0.0",
                port = env["PORT"]?.toIntOrNull()?.coerceIn(1, 65535) ?: 8080,
                dataDir = dataDir,
                jwtSecret = jwtSecret,
                jwtIssuer = env["JWT_ISSUER"]?.takeIf { it.isNotBlank() } ?: "voicenote-sync",
                jwtAudience = env["JWT_AUDIENCE"]?.takeIf { it.isNotBlank() } ?: "voicenote-clients",
                accessTokenTtlMinutes = env["ACCESS_TOKEN_TTL_MINUTES"]?.toLongOrNull()?.coerceAtLeast(1L) ?: 30L,
                refreshTokenTtlDays = env["REFRESH_TOKEN_TTL_DAYS"]?.toLongOrNull()?.coerceAtLeast(1L) ?: 30L,
                allowRegistration = env["ALLOW_REGISTRATION"]?.lowercase()?.let { it != "false" && it != "0" } ?: true,
                inviteCode = inviteCode,
                audioTtlHours = env["AUDIO_TTL_HOURS"]?.toLongOrNull()?.coerceAtLeast(1L)
                    ?: SyncProtocol.DEFAULT_AUDIO_TTL_HOURS,
                maxUserAudioBufferBytes = maxUserMb * 1024L * 1024L,
                maxSingleAudioBytes = maxSingleMb * 1024L * 1024L,
                cleanupIntervalMinutes = env["CLEANUP_INTERVAL_MINUTES"]?.toLongOrNull()?.coerceAtLeast(1L) ?: 30L,
                rateLimitEnabled = env["RATE_LIMIT_ENABLED"]?.lowercase()?.let { it != "false" && it != "0" } ?: true,
                bcryptCost = env["BCRYPT_COST"]?.toIntOrNull()?.coerceIn(4, 14) ?: 12
            )
        }

        private fun resolveJwtSecret(envSecret: String?, dataDir: Path): String {
            val trimmed = envSecret?.trim()
            if (!trimmed.isNullOrEmpty()) {
                require(trimmed.length >= 16) {
                    "JWT_SECRET должен быть длиной не менее 16 символов"
                }
                return trimmed
            }

            val secretFile = dataDir.resolve(".jwt_secret")
            if (Files.exists(secretFile)) {
                val stored = Files.readString(secretFile).trim()
                if (stored.length >= 32) {
                    logger.warn("JWT_SECRET не задан в env — используется сохранённый секрет из {}", secretFile)
                    return stored
                }
            }

            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            val generated = bytes.joinToString("") { "%02x".format(it) }
            Files.writeString(secretFile, generated)
            logger.warn(
                "JWT_SECRET не задан в env — сгенерирован и сохранён новый секрет в {}. Для продакшена рекомендуется задавать JWT_SECRET явно.",
                secretFile
            )
            return generated
        }
    }
}
