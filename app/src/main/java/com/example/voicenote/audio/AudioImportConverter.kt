package com.example.voicenote.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

data class ConvertedAudioResult(
    val wavFile: File,
    val originalDisplayName: String,
    val durationMs: Long
)

class AudioImportConverter(context: Context) {

    private val appContext = context.applicationContext
    private val audioStorageDir = File(appContext.filesDir, "audio").apply { mkdirs() }

    fun createTargetWavFile(noteId: String): File {
        if (!audioStorageDir.exists()) audioStorageDir.mkdirs()
        return File(audioStorageDir, "note_$noteId.wav")
    }

    fun queryDisplayName(uri: Uri): String {
        val queried = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Импортированная запись"
    }

    /**
     * Конвертирует произвольный аудиофайл (.m4a, .mp3, .wav, .ogg, .opus, .aac, .flac, .amr)
     * в нормализованный 16 kHz Mono 16-bit PCM WAV на диске без перегрузки ОЗУ.
     */
    suspend fun convertUriToNormalizedWav(
        uri: Uri,
        noteId: String,
        onDecodeProgress: (suspend (Float) -> Unit)? = null
    ): ConvertedAudioResult = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(uri)
        val outWavFile = createTargetWavFile(noteId)
        var tempSourceFile: File? = null

        try {
            // Копируем во временный файл, если провайдер не отдаёт прямой seekable FileDescriptor
            val directDecoded = runCatching {
                decodeWithMediaCodec(
                    uri = uri,
                    localFallbackFile = null,
                    outWavFile = outWavFile,
                    onProgress = onDecodeProgress
                )
            }

            val durationMs = if (directDecoded.isSuccess) {
                directDecoded.getOrThrow()
            } else {
                tempSourceFile = copyUriToTempCache(uri, noteId)
                // Если это нестандартный 24/32-bit PCM WAV, пробуем прямой WAV-парсер при отказе MediaCodec
                val viaTempCodec = runCatching {
                    decodeWithMediaCodec(
                        uri = null,
                        localFallbackFile = tempSourceFile,
                        outWavFile = outWavFile,
                        onProgress = onDecodeProgress
                    )
                }
                if (viaTempCodec.isSuccess) {
                    viaTempCodec.getOrThrow()
                } else {
                    Log.w(TAG, "MediaCodec failed for $displayName, trying direct RIFF WAV fallback", viaTempCodec.exceptionOrNull())
                    decodeRawWavFallback(
                        sourceFile = tempSourceFile,
                        outWavFile = outWavFile,
                        onProgress = onDecodeProgress
                    )
                }
            }

            ConvertedAudioResult(
                wavFile = outWavFile,
                originalDisplayName = displayName,
                durationMs = durationMs
            )
        } catch (e: Exception) {
            if (outWavFile.exists()) outWavFile.delete()
            throw e
        } finally {
            tempSourceFile?.delete()
        }
    }

    /**
     * Конвертирует уже скачанный локальный аудиофайл (например, `.m4a` из транзитного буфера)
     * в нормализованный 16 kHz Mono 16-bit PCM WAV без промежуточного копирования через ContentResolver.
     */
    suspend fun convertLocalFileToNormalizedWav(
        sourceFile: File,
        noteId: String,
        onDecodeProgress: (suspend (Float) -> Unit)? = null
    ): ConvertedAudioResult = withContext(Dispatchers.IO) {
        val outWavFile = createTargetWavFile(noteId)
        try {
            val viaCodec = runCatching {
                decodeWithMediaCodec(
                    uri = null,
                    localFallbackFile = sourceFile,
                    outWavFile = outWavFile,
                    onProgress = onDecodeProgress
                )
            }
            val durationMs = if (viaCodec.isSuccess) {
                viaCodec.getOrThrow()
            } else {
                Log.w(TAG, "MediaCodec failed for local file ${sourceFile.name}, trying raw WAV fallback", viaCodec.exceptionOrNull())
                decodeRawWavFallback(
                    sourceFile = sourceFile,
                    outWavFile = outWavFile,
                    onProgress = onDecodeProgress
                )
            }
            ConvertedAudioResult(
                wavFile = outWavFile,
                originalDisplayName = sourceFile.name,
                durationMs = durationMs
            )
        } catch (e: Exception) {
            if (outWavFile.exists()) outWavFile.delete()
            throw e
        }
    }

    private fun copyUriToTempCache(uri: Uri, noteId: String): File {
        val tmp = File(appContext.cacheDir, "import_src_$noteId.tmp")
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Не удалось открыть выбранный аудиофайл")
        input.use { src ->
            FileOutputStream(tmp).use { dst ->
                src.copyTo(dst, bufferSize = 64 * 1024)
            }
        }
        return tmp
    }

    private suspend fun decodeWithMediaCodec(
        uri: Uri?,
        localFallbackFile: File?,
        outWavFile: File,
        onProgress: (suspend (Float) -> Unit)?
    ): Long {
        val extractor = MediaExtractor()
        var pfd: android.os.ParcelFileDescriptor? = null
        var codec: MediaCodec? = null

        try {
            if (localFallbackFile != null) {
                extractor.setDataSource(localFallbackFile.absolutePath)
            } else if (uri != null) {
                pfd = appContext.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Провайдер не предоставил дескриптор файла")
                if (pfd.statSize > 0L) {
                    extractor.setDataSource(pfd.fileDescriptor, 0L, pfd.statSize)
                } else {
                    extractor.setDataSource(pfd.fileDescriptor)
                }
            } else {
                throw IllegalArgumentException("Не задан источник аудио")
            }

            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = format
                    break
                }
            }

            if (audioTrackIndex < 0 || trackFormat == null) {
                throw IllegalArgumentException("В выбранном файле не найдена аудиодорожка")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Неизвестный MIME-тип аудиодорожки")

            val totalDurationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else 0L

            var currentSampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else WavFileWriter.TARGET_SAMPLE_RATE

            var currentChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 1

            var currentPcmEncoding = getPcmEncodingFromFormat(trackFormat)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            WavFileWriter(outWavFile, WavFileWriter.TARGET_SAMPLE_RATE).use { wavWriter ->
                var resampler = StreamingMonoResampler(
                    srcRate = currentSampleRate,
                    dstRate = WavFileWriter.TARGET_SAMPLE_RATE,
                    writer = wavWriter
                )

                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var monoScratch = FloatArray(4096)
                var lastProgressEmitMs = 0L

                while (!outputDone) {
                    coroutineContext.ensureActive()

                    if (!inputDone) {
                        val inBufIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inBufIndex >= 0) {
                            val inBuf = codec.getInputBuffer(inBufIndex)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inBufIndex,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inBufIndex, 0, sampleSize, ptsUs, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIndex >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIndex)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)

                                val monoFrames = extractMonoFloats(
                                    buffer = outBuf,
                                    byteCount = bufferInfo.size,
                                    channels = currentChannels,
                                    pcmEncoding = currentPcmEncoding,
                                    outMono = monoScratch
                                ) { neededSize ->
                                    monoScratch = FloatArray(neededSize)
                                    monoScratch
                                }

                                if (monoFrames > 0) {
                                    resampler.process(monoScratch, monoFrames)
                                }

                                if (totalDurationUs > 0L && onProgress != null) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastProgressEmitMs >= 120L) {
                                        lastProgressEmitMs = now
                                        val frac = (bufferInfo.presentationTimeUs.toFloat() / totalDurationUs.toFloat())
                                            .coerceIn(0f, 1f)
                                        onProgress(frac)
                                    }
                                }
                            }

                            codec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }

                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFormat = codec.outputFormat
                            val newRate = if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            } else currentSampleRate
                            val newChannels = if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            } else currentChannels
                            currentPcmEncoding = getPcmEncodingFromFormat(newFormat)
                            currentChannels = newChannels
                            if (newRate != currentSampleRate && newRate > 0) {
                                resampler.flush()
                                currentSampleRate = newRate
                                resampler = StreamingMonoResampler(
                                    srcRate = currentSampleRate,
                                    dstRate = WavFileWriter.TARGET_SAMPLE_RATE,
                                    writer = wavWriter
                                )
                            }
                        }
                    }
                }

                resampler.flush()
                onProgress?.invoke(1.0f)
                return wavWriter.durationMs
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { pfd?.close() }
        }
    }

    /**
     * Запасной потоковый декодер для нестандартных PCM WAV (8/16/24/32-bit int и 32-bit IEEE float).
     */
    private suspend fun decodeRawWavFallback(
        sourceFile: File,
        outWavFile: File,
        onProgress: (suspend (Float) -> Unit)?
    ): Long {
        val info = WavStreamReader.inspectWav(sourceFile)
            ?: throw IllegalArgumentException("Не удалось распознать аудиоформат файла")

        if (info.audioFormat != 1 && info.audioFormat != 3) {
            throw IllegalArgumentException("Неподдерживаемый кодек WAV (format=${info.audioFormat})")
        }

        val bytesPerSample = (info.bitsPerSample / 8).coerceAtLeast(1)
        val frameSize = (bytesPerSample * info.channels).coerceAtLeast(1)

        WavFileWriter(outWavFile, WavFileWriter.TARGET_SAMPLE_RATE).use { wavWriter ->
            val resampler = StreamingMonoResampler(
                srcRate = info.sampleRate,
                dstRate = WavFileWriter.TARGET_SAMPLE_RATE,
                writer = wavWriter
            )

            FileInputStream(sourceFile).use { fis ->
                var toSkip = info.dataOffset
                while (toSkip > 0L) {
                    val s = fis.skip(toSkip)
                    if (s <= 0L) break
                    toSkip -= s
                }

                BufferedInputStream(fis, 64 * 1024).use { bis ->
                    val framesPerChunk = 2048
                    val rawBuf = ByteArray(framesPerChunk * frameSize)
                    val monoBuf = FloatArray(framesPerChunk)
                    var readTotal = 0L
                    var lastEmit = 0L

                    while (readTotal < info.dataSizeBytes) {
                        coroutineContext.ensureActive()
                        val maxRead = (info.dataSizeBytes - readTotal).coerceAtMost(rawBuf.size.toLong()).toInt()
                        val n = bis.read(rawBuf, 0, maxRead)
                        if (n <= 0) break
                        val usableFrames = n / frameSize
                        if (usableFrames <= 0) break

                        val bb = ByteBuffer.wrap(rawBuf, 0, usableFrames * frameSize).order(ByteOrder.LITTLE_ENDIAN)
                        for (f in 0 until usableFrames) {
                            var sum = 0f
                            for (c in 0 until info.channels) {
                                val sample = when {
                                    info.audioFormat == 3 && info.bitsPerSample == 32 -> bb.float
                                    info.bitsPerSample == 16 -> bb.short / 32768.0f
                                    info.bitsPerSample == 8 -> ((bb.get().toInt() and 0xFF) - 128) / 128.0f
                                    info.bitsPerSample == 24 -> {
                                        val b0 = bb.get().toInt() and 0xFF
                                        val b1 = bb.get().toInt() and 0xFF
                                        val b2 = bb.get().toInt()
                                        val int24 = (b2 shl 16) or (b1 shl 8) or b0
                                        int24 / 8388608.0f
                                    }
                                    info.bitsPerSample == 32 -> bb.int / 2147483648.0f
                                    else -> 0f
                                }
                                sum += sample
                            }
                            monoBuf[f] = (sum / info.channels.toFloat()).coerceIn(-1f, 1f)
                        }

                        resampler.process(monoBuf, usableFrames)
                        readTotal += usableFrames * frameSize

                        if (info.dataSizeBytes > 0L && onProgress != null) {
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                onProgress((readTotal.toFloat() / info.dataSizeBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }

            resampler.flush()
            onProgress?.invoke(1.0f)
            return wavWriter.durationMs
        }
    }

    private fun getPcmEncodingFromFormat(format: MediaFormat): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
    }

    private inline fun extractMonoFloats(
        buffer: ByteBuffer,
        byteCount: Int,
        channels: Int,
        pcmEncoding: Int,
        outMono: FloatArray,
        resize: (Int) -> FloatArray
    ): Int {
        val safeChannels = channels.coerceAtLeast(1)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val totalFloats = byteCount / 4
                val frames = totalFloats / safeChannels
                val target = if (outMono.size < frames) resize(frames) else outMono
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        sum += buffer.float
                    }
                    target[f] = (sum / safeChannels).coerceIn(-1f, 1f)
                }
                frames
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = byteCount / safeChannels
                val target = if (outMono.size < frames) resize(frames) else outMono
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        val unsigned = buffer.get().toInt() and 0xFF
                        sum += (unsigned - 128) / 128.0f
                    }
                    target[f] = (sum / safeChannels).coerceIn(-1f, 1f)
                }
                frames
            }

            else -> {
                val totalShorts = byteCount / 2
                val frames = totalShorts / safeChannels
                val target = if (outMono.size < frames) resize(frames) else outMono
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        sum += buffer.short / 32768.0f
                    }
                    target[f] = (sum / safeChannels).coerceIn(-1f, 1f)
                }
                frames
            }
        }
    }

    /**
     * Потоковый ресемплер в 16 кГц с антиалиасинговым усреднением при понижении частоты
     * (48/44.1 кГц -> 16 кГц) и линейной интерполяцией при повышении (8 кГц -> 16 кГц).
     */
    private class StreamingMonoResampler(
        private val srcRate: Int,
        private val dstRate: Int,
        private val writer: WavFileWriter
    ) {
        private val outBuf = ShortArray(2048)
        private var outCount = 0

        // Состояние для понижения частоты (box-filter area averaging)
        private val step = srcRate.toDouble() / dstRate.toDouble()
        private var accSum = 0.0
        private var accWeight = 0.0

        // Состояние для повышения частоты (линейная интерполяция)
        private var hasPrev = false
        private var prevSample = 0f
        private var upPos = 0.0

        fun process(monoSamples: FloatArray, length: Int) {
            if (length <= 0) return

            if (srcRate == dstRate) {
                for (i in 0 until length) {
                    emitShort(floatToPcm16(monoSamples[i]))
                }
                return
            }

            if (srcRate > dstRate) {
                // Антиалиасинговое интегрирование по окну шириной step входных отсчётов
                for (i in 0 until length) {
                    val sample = monoSamples[i].toDouble()
                    var remaining = 1.0
                    while (accWeight + remaining >= step) {
                        val needed = step - accWeight
                        accSum += sample * needed
                        val averaged = (accSum / step).toFloat()
                        emitShort(floatToPcm16(averaged))
                        remaining -= needed
                        accSum = 0.0
                        accWeight = 0.0
                    }
                    if (remaining > 1e-9) {
                        accSum += sample * remaining
                        accWeight += remaining
                    }
                }
            } else {
                // Линейная интерполяция (например, 8000 -> 16000 Гц)
                var idx = 0
                if (!hasPrev) {
                    prevSample = monoSamples[0]
                    hasPrev = true
                    upPos = 0.0
                    idx = 1
                }
                while (idx < length) {
                    val curr = monoSamples[idx]
                    while (upPos <= 1.0) {
                        val interp = (prevSample + (curr - prevSample) * upPos.toFloat())
                        emitShort(floatToPcm16(interp))
                        upPos += step
                    }
                    upPos -= 1.0
                    prevSample = curr
                    idx++
                }
            }
        }

        fun flush() {
            if (srcRate > dstRate && accWeight > step * 0.5) {
                val averaged = (accSum / accWeight).toFloat()
                emitShort(floatToPcm16(averaged))
                accSum = 0.0
                accWeight = 0.0
            }
            flushBuffer()
        }

        private fun emitShort(value: Short) {
            outBuf[outCount++] = value
            if (outCount == outBuf.size) {
                flushBuffer()
            }
        }

        private fun flushBuffer() {
            if (outCount > 0) {
                writer.writeSamples(outBuf, 0, outCount)
                outCount = 0
            }
        }

        private fun floatToPcm16(value: Float): Short {
            val clamped = value.coerceIn(-1.0f, 1.0f)
            val scaled = (clamped * 32767.0f).toInt()
            return scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    companion object {
        private const val TAG = "AudioImportConverter"
        private const val TIMEOUT_US = 10_000L
    }
}
