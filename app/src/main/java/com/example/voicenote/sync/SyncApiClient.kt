package com.example.voicenote.sync

import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.ApiErrorResponse
import com.example.voicenote.shared.AudioDeleteResponse
import com.example.voicenote.shared.AudioUploadResponse
import com.example.voicenote.shared.AuthResponse
import com.example.voicenote.shared.HealthResponse
import com.example.voicenote.shared.LoginRequest
import com.example.voicenote.shared.MeResponse
import com.example.voicenote.shared.NotesDeltaResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.NotesSyncPushResponse
import com.example.voicenote.shared.RefreshRequest
import com.example.voicenote.shared.RegisterRequest
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionsResponse
import com.example.voicenote.shared.SyncProtocol
import com.example.voicenote.shared.VoiceNoteJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class SyncApiException(
    val httpCode: Int,
    val errorCode: String,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    val isUnauthorized: Boolean
        get() = httpCode == 401

    val isNetworkError: Boolean
        get() = httpCode == 0
}

/**
 * HTTP-клиент протокола синхронизации VoiceNote поверх встроенного HttpURLConnection.
 * Не зависит от Android SDK и переиспользует общие DTO и VoiceNoteJson из :shared.
 */
open class SyncApiClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val mediaReadTimeoutMs: Int = 120_000
) {
    open suspend fun checkHealth(serverUrl: String): HealthResponse =
        requestJson("GET", "$serverUrl${SyncProtocol.HEALTH}", responseSerializer = serializer())

    open suspend fun getServerInfo(serverUrl: String): ServerInfoResponse =
        requestJson("GET", "$serverUrl${SyncProtocol.SERVER_INFO}", responseSerializer = serializer())

    open suspend fun register(serverUrl: String, request: RegisterRequest): AuthResponse =
        requestJsonWithBody(
            method = "POST",
            url = "$serverUrl${SyncProtocol.AUTH_REGISTER}",
            requestBody = request,
            requestSerializer = serializer(),
            responseSerializer = serializer()
        )

    open suspend fun login(serverUrl: String, request: LoginRequest): AuthResponse =
        requestJsonWithBody(
            method = "POST",
            url = "$serverUrl${SyncProtocol.AUTH_LOGIN}",
            requestBody = request,
            requestSerializer = serializer(),
            responseSerializer = serializer()
        )

    open suspend fun refresh(serverUrl: String, request: RefreshRequest): AuthResponse =
        requestJsonWithBody(
            method = "POST",
            url = "$serverUrl${SyncProtocol.AUTH_REFRESH}",
            requestBody = request,
            requestSerializer = serializer(),
            responseSerializer = serializer()
        )

    open suspend fun logout(serverUrl: String, accessToken: String) {
        requestNoContent(
            method = "POST",
            url = "$serverUrl${SyncProtocol.AUTH_LOGOUT}",
            accessToken = accessToken
        )
    }

    open suspend fun getMe(serverUrl: String, accessToken: String): MeResponse =
        requestJson(
            method = "GET",
            url = "$serverUrl${SyncProtocol.AUTH_ME}",
            accessToken = accessToken,
            responseSerializer = serializer()
        )

    open suspend fun getSessions(serverUrl: String, accessToken: String): SessionsResponse =
        requestJson(
            method = "GET",
            url = "$serverUrl${SyncProtocol.AUTH_SESSIONS}",
            accessToken = accessToken,
            responseSerializer = serializer()
        )

    open suspend fun revokeSession(serverUrl: String, accessToken: String, sessionId: String) {
        requestNoContent(
            method = "DELETE",
            url = "$serverUrl${SyncProtocol.authSessionPath(sessionId)}",
            accessToken = accessToken
        )
    }

    open suspend fun getNotesDelta(
        serverUrl: String,
        accessToken: String,
        sinceRevision: Long,
        limit: Int = SyncProtocol.DEFAULT_SYNC_PAGE_LIMIT
    ): NotesDeltaResponse =
        requestJson(
            method = "GET",
            url = "$serverUrl${SyncProtocol.NOTES}?since=$sinceRevision&limit=$limit",
            accessToken = accessToken,
            responseSerializer = serializer()
        )

    open suspend fun pushNotes(
        serverUrl: String,
        accessToken: String,
        request: NotesSyncPushRequest
    ): NotesSyncPushResponse =
        requestJsonWithBody(
            method = "POST",
            url = "$serverUrl${SyncProtocol.NOTES_SYNC}",
            accessToken = accessToken,
            requestBody = request,
            requestSerializer = serializer(),
            responseSerializer = serializer()
        )

    open suspend fun uploadAudioFile(
        serverUrl: String,
        accessToken: String,
        noteId: String,
        audioFile: File,
        sha256: String,
        durationMs: Long,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null
    ): AudioUploadResponse = withContext(Dispatchers.IO) {
        val totalBytes = audioFile.length()
        val fullUrl = "$serverUrl${SyncProtocol.noteAudioPath(noteId)}"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = connectTimeoutMs
                readTimeout = mediaReadTimeoutMs
                doOutput = true
                setFixedLengthStreamingMode(totalBytes)
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", SyncProtocol.AUDIO_SYNC_MIME_TYPE)
                setRequestProperty("Accept", "application/json")
                setRequestProperty(SyncProtocol.HEADER_AUDIO_SHA256, sha256)
                if (durationMs > 0L) {
                    setRequestProperty(SyncProtocol.HEADER_AUDIO_DURATION_MS, durationMs.toString())
                }
            }

            BufferedInputStream(FileInputStream(audioFile), STREAM_BUFFER_SIZE).use { src ->
                BufferedOutputStream(conn.outputStream, STREAM_BUFFER_SIZE).use { dst ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    var sent = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = src.read(buf)
                        if (read <= 0) break
                        dst.write(buf, 0, read)
                        sent += read
                        onProgress?.invoke(sent, totalBytes)
                    }
                    dst.flush()
                }
            }

            val code = conn.responseCode
            val bodyText = readResponseBody(conn, code)
            if (code !in 200..299) {
                throw parseServerError(code, bodyText)
            }
            VoiceNoteJson.decodeFromString(serializer(), bodyText)
        } catch (e: SyncApiException) {
            throw e
        } catch (e: IOException) {
            throw mapNetworkException(e)
        } finally {
            conn?.disconnect()
        }
    }

    open suspend fun downloadAudioFile(
        serverUrl: String,
        accessToken: String,
        noteId: String,
        destFile: File,
        resumeFromBytes: Long = 0L,
        onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): String? = withContext(Dispatchers.IO) {
        val fullUrl = "$serverUrl${SyncProtocol.noteAudioPath(noteId)}"
        var conn: HttpURLConnection? = null
        try {
            val existingLength = if (resumeFromBytes > 0L && destFile.exists()) {
                resumeFromBytes.coerceAtMost(destFile.length())
            } else {
                0L
            }

            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = mediaReadTimeoutMs
                setRequestProperty("Authorization", "Bearer $accessToken")
                if (existingLength > 0L) {
                    setRequestProperty("Range", "bytes=$existingLength-")
                }
            }

            val code = conn.responseCode
            if (code !in listOf(200, 206)) {
                val errBody = readResponseBody(conn, code)
                throw parseServerError(code, errBody)
            }

            val append = code == 206 && existingLength > 0L
            val contentLength = conn.contentLengthLong
            val totalExpected = if (contentLength > 0L) {
                if (append) existingLength + contentLength else contentLength
            } else {
                -1L
            }

            destFile.parentFile?.mkdirs()
            var received = if (append) existingLength else 0L
            BufferedInputStream(conn.inputStream, STREAM_BUFFER_SIZE).use { src ->
                BufferedOutputStream(FileOutputStream(destFile, append), STREAM_BUFFER_SIZE).use { dst ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = src.read(buf)
                        if (read <= 0) break
                        dst.write(buf, 0, read)
                        received += read
                        onProgress?.invoke(received, totalExpected)
                    }
                    dst.flush()
                }
            }

            conn.getHeaderField(SyncProtocol.HEADER_AUDIO_SHA256)
        } catch (e: SyncApiException) {
            throw e
        } catch (e: IOException) {
            throw mapNetworkException(e)
        } finally {
            conn?.disconnect()
        }
    }

    open suspend fun deleteAudio(
        serverUrl: String,
        accessToken: String,
        noteId: String
    ): AudioDeleteResponse =
        requestJson(
            method = "DELETE",
            url = "$serverUrl${SyncProtocol.noteAudioPath(noteId)}",
            accessToken = accessToken,
            responseSerializer = serializer()
        )

    private suspend fun <Resp> requestJson(
        method: String,
        url: String,
        accessToken: String? = null,
        responseSerializer: KSerializer<Resp>
    ): Resp = requestJsonInternal(
        method = method,
        url = url,
        accessToken = accessToken,
        encodedBody = null,
        responseSerializer = responseSerializer
    )

    private suspend fun <Req, Resp> requestJsonWithBody(
        method: String,
        url: String,
        accessToken: String? = null,
        requestBody: Req,
        requestSerializer: KSerializer<Req>,
        responseSerializer: KSerializer<Resp>
    ): Resp {
        val payload = VoiceNoteJson.encodeToString(requestSerializer, requestBody).toByteArray(Charsets.UTF_8)
        return requestJsonInternal(
            method = method,
            url = url,
            accessToken = accessToken,
            encodedBody = payload,
            responseSerializer = responseSerializer
        )
    }

    private suspend fun <Resp> requestJsonInternal(
        method: String,
        url: String,
        accessToken: String? = null,
        encodedBody: ByteArray?,
        responseSerializer: KSerializer<Resp>
    ): Resp = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                if (!accessToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $accessToken")
                }
                if (encodedBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }

            if (encodedBody != null) {
                conn.setFixedLengthStreamingMode(encodedBody.size)
                conn.outputStream.use { it.write(encodedBody) }
            }

            val code = conn.responseCode
            val bodyText = readResponseBody(conn, code)
            if (code !in 200..299) {
                throw parseServerError(code, bodyText)
            }
            VoiceNoteJson.decodeFromString(responseSerializer, bodyText)
        } catch (e: SyncApiException) {
            throw e
        } catch (e: IOException) {
            throw mapNetworkException(e)
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun requestNoContent(
        method: String,
        url: String,
        accessToken: String
    ) = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val bodyText = readResponseBody(conn, code)
                throw parseServerError(code, bodyText)
            }
        } catch (e: SyncApiException) {
            throw e
        } catch (e: IOException) {
            throw mapNetworkException(e)
        } finally {
            conn?.disconnect()
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun parseServerError(code: Int, rawBody: String): SyncApiException {
        val parsed = runCatching {
            if (rawBody.isNotBlank()) VoiceNoteJson.decodeFromString<ApiErrorResponse>(rawBody) else null
        }.getOrNull()

        if (parsed != null) {
            return SyncApiException(httpCode = code, errorCode = parsed.code, message = parsed.message)
        }

        val fallbackMessage = when (code) {
            401 -> "Требуется повторный вход в аккаунт"
            403 -> "Доступ запрещён"
            404 -> "Ресурс не найден на сервере"
            413 -> "Превышен допустимый размер данных"
            429 -> "Слишком много запросов, попробуйте позже"
            in 500..599 -> "Ошибка сервера ($code)"
            else -> "Ошибка ответа сервера (HTTP $code)"
        }
        return SyncApiException(
            httpCode = code,
            errorCode = ApiErrorCodes.INTERNAL_ERROR,
            message = fallbackMessage
        )
    }

    private fun mapNetworkException(e: IOException): SyncApiException {
        val msg = when (e) {
            is UnknownHostException -> "Сервер не найден. Проверьте адрес и подключение к интернету."
            is SocketTimeoutException -> "Сервер не отвечает (превышено время ожидания)."
            is ConnectException -> "Не удалось подключиться к серверу."
            is SSLException -> "Ошибка защищённого соединения (HTTPS/SSL)."
            else -> "Сетевая ошибка: ${e.localizedMessage ?: e.javaClass.simpleName}"
        }
        return SyncApiException(
            httpCode = 0,
            errorCode = "NETWORK_ERROR",
            message = msg,
            cause = e
        )
    }

    companion object {
        private const val STREAM_BUFFER_SIZE = 64 * 1024
    }
}
