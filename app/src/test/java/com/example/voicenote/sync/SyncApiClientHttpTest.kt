package com.example.voicenote.sync

import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.ApiErrorResponse
import com.example.voicenote.shared.AudioUploadResponse
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.shared.SyncProtocol
import com.example.voicenote.shared.TransitAudioDto
import com.example.voicenote.shared.VoiceNoteJson
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

class SyncApiClientHttpTest {

    @Test
    fun clientHandlesJsonErrorsAndStreamingAudioRange() = runBlocking {
        val sampleAudio = ByteArray(2048) { (it % 199).toByte() }
        val expectedSha = "c".repeat(64)
        var receivedUpload: ByteArray? = null

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(SyncProtocol.SERVER_INFO) { ex ->
            val payload = VoiceNoteJson.encodeToString(
                ServerInfoResponse(
                    serverVersion = "1.0.0",
                    allowRegistration = true,
                    inviteCodeRequired = false,
                    audioTtlHours = 168L,
                    maxUserAudioBufferBytes = 314_572_800L,
                    maxSingleAudioBytes = 62_914_560L
                )
            ).toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }

        server.createContext(SyncProtocol.AUTH_ME) { ex ->
            val err = VoiceNoteJson.encodeToString(
                ApiErrorResponse(ApiErrorCodes.UNAUTHORIZED, "Токен истёк")
            ).toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(401, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }

        server.createContext(SyncProtocol.noteAudioPath("note-42")) { ex ->
            when (ex.requestMethod) {
                "PUT" -> {
                    receivedUpload = ex.requestBody.readBytes()
                    val resp = VoiceNoteJson.encodeToString(
                        AudioUploadResponse(
                            noteId = "note-42",
                            audio = TransitAudioDto(
                                storageKey = "u/note-42.m4a",
                                sizeBytes = receivedUpload!!.size.toLong(),
                                sha256 = expectedSha,
                                uploadedAt = 100L,
                                expiresAt = 200L
                            ),
                            noteRevision = 9L,
                            storage = StorageUsageDto(receivedUpload!!.size.toLong(), 10_000L, 1, 168L)
                        )
                    ).toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }

                "GET" -> {
                    val range = ex.requestHeaders.getFirst("Range")
                    ex.responseHeaders.add(SyncProtocol.HEADER_AUDIO_SHA256, expectedSha)
                    if (range != null && range.startsWith("bytes=")) {
                        val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                        val slice = sampleAudio.copyOfRange(start, sampleAudio.size)
                        ex.sendResponseHeaders(206, slice.size.toLong())
                        ex.responseBody.use { it.write(slice) }
                    } else {
                        ex.sendResponseHeaders(200, sampleAudio.size.toLong())
                        ex.responseBody.use { it.write(sampleAudio) }
                    }
                }
            }
        }

        server.start()
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val tempDir = Files.createTempDirectory("voicenote-client-test-").toFile()

        try {
            val client = SyncApiClient()

            // 1. JSON GET
            val info = client.getServerInfo(baseUrl)
            assertEquals("1.0.0", info.serverVersion)
            assertEquals(168L, info.audioTtlHours)

            // 2. Error JSON parsing
            try {
                client.getMe(baseUrl, "bad-token")
                fail("Ожидалось SyncApiException")
            } catch (e: SyncApiException) {
                assertEquals(401, e.httpCode)
                assertEquals(ApiErrorCodes.UNAUTHORIZED, e.errorCode)
                assertEquals("Токен истёк", e.message)
            }

            // 3. Streaming PUT upload
            val srcFile = File(tempDir, "upload.m4a").apply { writeBytes(sampleAudio) }
            val uploadResp = client.uploadAudioFile(
                serverUrl = baseUrl,
                accessToken = "tok",
                noteId = "note-42",
                audioFile = srcFile,
                sha256 = expectedSha,
                durationMs = 60_000L
            )
            assertEquals(9L, uploadResp.noteRevision)
            assertArrayEquals(sampleAudio, receivedUpload)

            // 4. Resumable Range GET download (первая половина уже на диске, докачиваем вторую)
            val dstFile = File(tempDir, "download.m4a").apply {
                writeBytes(sampleAudio.copyOfRange(0, 1024))
            }
            val shaHeader = client.downloadAudioFile(
                serverUrl = baseUrl,
                accessToken = "tok",
                noteId = "note-42",
                destFile = dstFile,
                resumeFromBytes = 1024L
            )
            assertEquals(expectedSha, shaHeader)
            assertArrayEquals(sampleAudio, dstFile.readBytes())
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }
}
