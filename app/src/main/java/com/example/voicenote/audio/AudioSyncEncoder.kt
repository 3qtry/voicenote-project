package com.example.voicenote.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.example.voicenote.shared.SyncProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class EncodedAudioResult(
    val outputFile: File,
    val sizeBytes: Long,
    val sha256: String,
    val durationMs: Long
)

interface SyncAudioEncoder {
    suspend fun encodeWavToM4a(
        sourceWav: File,
        targetM4a: File,
        bitrateBps: Int = SyncProtocol.AUDIO_SYNC_DEFAULT_BITRATE_BPS,
        onProgress: (suspend (Float) -> Unit)? = null
    ): EncodedAudioResult
}

/**
 * Потоковое сжатие 16-bit PCM WAV в AAC-LC `.m4a` через встроенные MediaCodec + MediaMuxer.
 * Работает на всех устройствах начиная с Android 9 (API 28) без сторонних нативных библиотек.
 * Для 16 kHz Mono при 32 kbps уменьшает размер записи примерно в 8–10 раз (~14 МБ/час).
 */
class AndroidAudioSyncEncoder : SyncAudioEncoder {

    override suspend fun encodeWavToM4a(
        sourceWav: File,
        targetM4a: File,
        bitrateBps: Int,
        onProgress: (suspend (Float) -> Unit)?
    ): EncodedAudioResult = withContext(Dispatchers.IO) {
        val wavInfo = WavStreamReader.inspectWav(sourceWav)
            ?: throw IllegalArgumentException("Некорректный или повреждённый WAV-файл: ${sourceWav.name}")
        if (wavInfo.audioFormat != 1 || wavInfo.bitsPerSample != 16 || wavInfo.channels <= 0) {
            throw IllegalArgumentException(
                "Ожидался 16-bit PCM WAV, получен format=${wavInfo.audioFormat}, ch=${wavInfo.channels}, bits=${wavInfo.bitsPerSample}"
            )
        }
        if (wavInfo.dataSizeBytes <= 0L) {
            throw IllegalArgumentException("WAV-файл не содержит аудиоданных")
        }

        targetM4a.parentFile?.mkdirs()
        if (targetM4a.exists()) targetM4a.delete()

        val sampleRate = wavInfo.sampleRate
        val channels = wavInfo.channels
        val bytesPerFrame = channels * 2
        val totalPcmBytes = wavInfo.dataSizeBytes

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRate,
            channels
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BUFFER_SIZE)
        }

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(targetM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var lastMuxedPtsUs = -1L

            FileInputStream(sourceWav).use { fis ->
                var toSkip = wavInfo.dataOffset
                while (toSkip > 0L) {
                    val skipped = fis.skip(toSkip)
                    if (skipped <= 0L) break
                    toSkip -= skipped
                }

                BufferedInputStream(fis, 64 * 1024).use { bis ->
                    val bufferInfo = MediaCodec.BufferInfo()
                    val readScratch = ByteArray(MAX_INPUT_BUFFER_SIZE)
                    var totalBytesRead = 0L
                    var totalFramesFed = 0L
                    var inputDone = false
                    var outputDone = false
                    var lastProgressEmitMs = 0L

                    while (!outputDone) {
                        coroutineContext.ensureActive()

                        if (!inputDone) {
                            val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                            if (inIdx >= 0) {
                                val inBuf = codec.getInputBuffer(inIdx)
                                if (inBuf != null) {
                                    inBuf.clear()
                                    val remainingPcm = totalPcmBytes - totalBytesRead
                                    val maxRead = minOf(
                                        remainingPcm,
                                        inBuf.capacity().toLong(),
                                        readScratch.size.toLong()
                                    ).toInt()
                                    val alignedMax = (maxRead / bytesPerFrame) * bytesPerFrame

                                    if (alignedMax <= 0) {
                                        val eosPtsUs = (totalFramesFed * 1_000_000L) / sampleRate.toLong()
                                        codec.queueInputBuffer(
                                            inIdx,
                                            0,
                                            0,
                                            eosPtsUs,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                        )
                                        inputDone = true
                                    } else {
                                        var filled = 0
                                        while (filled < alignedMax) {
                                            val n = bis.read(readScratch, filled, alignedMax - filled)
                                            if (n <= 0) break
                                            filled += n
                                        }
                                        val usable = (filled / bytesPerFrame) * bytesPerFrame
                                        if (usable <= 0) {
                                            val eosPtsUs = (totalFramesFed * 1_000_000L) / sampleRate.toLong()
                                            codec.queueInputBuffer(
                                                inIdx,
                                                0,
                                                0,
                                                eosPtsUs,
                                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                            )
                                            inputDone = true
                                        } else {
                                            inBuf.put(readScratch, 0, usable)
                                            val ptsUs = (totalFramesFed * 1_000_000L) / sampleRate.toLong()
                                            codec.queueInputBuffer(inIdx, 0, usable, ptsUs, 0)
                                            totalBytesRead += usable
                                            totalFramesFed += usable / bytesPerFrame

                                            if (onProgress != null) {
                                                val now = System.currentTimeMillis()
                                                if (now - lastProgressEmitMs >= 120L) {
                                                    lastProgressEmitMs = now
                                                    onProgress((totalBytesRead.toFloat() / totalPcmBytes.toFloat()).coerceIn(0f, 0.99f))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        var draining = true
                        while (draining && !outputDone) {
                            val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                            when {
                                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                    draining = false
                                }

                                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    if (!muxerStarted) {
                                        trackIndex = muxer.addTrack(codec.outputFormat)
                                        muxer.start()
                                        muxerStarted = true
                                    }
                                }

                                outIdx >= 0 -> {
                                    val outBuf = codec.getOutputBuffer(outIdx)
                                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                    if (!isConfig && outBuf != null && bufferInfo.size > 0 && muxerStarted && trackIndex >= 0) {
                                        outBuf.position(bufferInfo.offset)
                                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                        // Защищаем монотонность PTS для строгих реализаций MediaMuxer
                                        if (bufferInfo.presentationTimeUs < lastMuxedPtsUs) {
                                            bufferInfo.presentationTimeUs = lastMuxedPtsUs
                                        } else {
                                            lastMuxedPtsUs = bufferInfo.presentationTimeUs
                                        }
                                        muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                                    }

                                    codec.releaseOutputBuffer(outIdx, false)
                                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                        outputDone = true
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            muxer.release()
            muxer = null

            codec.stop()
            codec.release()
            codec = null

            if (!targetM4a.exists() || targetM4a.length() <= 0L) {
                throw IllegalStateException("Кодировщик AAC не сформировал итоговый файл")
            }

            val sha256 = computeFileSha256(targetM4a)
            onProgress?.invoke(1.0f)

            EncodedAudioResult(
                outputFile = targetM4a,
                sizeBytes = targetM4a.length(),
                sha256 = sha256,
                durationMs = wavInfo.durationMs
            )
        } catch (e: Exception) {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { if (targetM4a.exists()) targetM4a.delete() }
            throw e
        }
    }

    companion object {
        private const val TIMEOUT_US = 10_000L
        private const val MAX_INPUT_BUFFER_SIZE = 16 * 1024

        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = bis.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
