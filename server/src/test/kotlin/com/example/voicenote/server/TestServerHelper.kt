package com.example.voicenote.server

import com.example.voicenote.server.db.ServerDatabase
import com.example.voicenote.server.storage.LocalDiskBlobStore
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.RegisterRequest
import com.example.voicenote.shared.SyncProtocol
import com.example.voicenote.shared.VoiceNoteJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

class MutableClock(initialMs: Long = 1_750_000_000_000L) {
    private val current = AtomicLong(initialMs)
    fun now(): Long = current.get()
    fun advanceByMs(deltaMs: Long) {
        current.addAndGet(deltaMs)
    }
}

class TestEnv(
    val tempDir: Path,
    val config: ServerConfig,
    val clock: MutableClock,
    val runtime: ServerRuntime,
    val client: HttpClient
)

fun withVoiceNoteTestServer(
    allowRegistration: Boolean = true,
    inviteCode: String? = null,
    audioTtlHours: Long = 168L,
    maxUserAudioBufferBytes: Long = 1024L * 1024L,
    maxSingleAudioBytes: Long = 512L * 1024L,
    block: suspend TestEnv.() -> Unit
) {
    val tempDir = Files.createTempDirectory("voicenote-server-test-")
    val clock = MutableClock()
    val config = ServerConfig(
        dataDir = tempDir,
        jwtSecret = "test-jwt-secret-0123456789abcdef0123456789abcdef",
        allowRegistration = allowRegistration,
        inviteCode = inviteCode,
        audioTtlHours = audioTtlHours,
        maxUserAudioBufferBytes = maxUserAudioBufferBytes,
        maxSingleAudioBytes = maxSingleAudioBytes,
        rateLimitEnabled = false,
        bcryptCost = 4
    )
    val db = ServerDatabase.openSqlite(config.dbPath)
    val blobStore = LocalDiskBlobStore(config.audioStorageDir)

    try {
        testApplication {
            lateinit var runtime: ServerRuntime
            application {
                runtime = configureVoiceNoteServer(
                    config = config,
                    database = db,
                    blobStore = blobStore,
                    nowMs = { clock.now() },
                    startBackgroundCleanup = false,
                    closeDatabaseOnStop = false
                )
            }

            val jsonClient = createJsonClient()
            // Запускаем приложение перед обращением к runtime
            startApplication()
            val env = TestEnv(
                tempDir = tempDir,
                config = config,
                clock = clock,
                runtime = runtime,
                client = jsonClient
            )
            env.block()
        }
    } finally {
        runCatching { db.close() }
        runCatching {
            tempDir.toFile().deleteRecursively()
        }
    }
}

private fun ApplicationTestBuilder.createJsonClient(): HttpClient = createClient {
    install(ContentNegotiation) {
        json(VoiceNoteJson)
    }
}

suspend fun TestEnv.registerUser(
    username: String,
    password: String = "StrongPass123",
    deviceId: String = "device-1",
    deviceName: String = "Pixel Test",
    inviteCode: String? = null
): AuthResponse {
    val resp = client.post(SyncProtocol.AUTH_REGISTER) {
        contentType(ContentType.Application.Json)
        setBody(
            RegisterRequest(
                username = username,
                password = password,
                deviceId = deviceId,
                deviceName = deviceName,
                inviteCode = inviteCode
            )
        )
    }
    check(resp.status.value == 201) { "Ожидался 201 при регистрации $username, получен ${resp.status}" }
    return resp.body()
}

fun sha256Hex(bytes: ByteArray): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
