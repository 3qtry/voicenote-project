package com.example.voicenote.audio

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Потоковая запись стандартного PCM 16-bit Mono WAV (16 000 Гц).
 * Не держит аудиоданные в оперативной памяти и обновляет RIFF-заголовок при закрытии.
 */
class WavFileWriter(
    private val outputFile: File,
    private val sampleRate: Int = TARGET_SAMPLE_RATE
) : Closeable {

    private val fos: BufferedOutputStream
    private var totalPcmBytesWritten: Long = 0L
    private var closed = false
    private val scratchBuffer = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)

    val totalSamplesWritten: Long
        get() = totalPcmBytesWritten / 2L

    val durationMs: Long
        get() = (totalSamplesWritten * 1000L) / sampleRate.toLong()

    init {
        outputFile.parentFile?.mkdirs()
        fos = BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024)
        // Резервируем 44 байта под стандартный WAV-заголовок
        fos.write(ByteArray(HEADER_SIZE))
    }

    fun writeSamples(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset) {
        if (closed || length <= 0) return
        var idx = offset
        val end = offset + length
        val maxShortsPerChunk = scratchBuffer.capacity() / 2

        while (idx < end) {
            val count = (end - idx).coerceAtMost(maxShortsPerChunk)
            scratchBuffer.clear()
            for (i in 0 until count) {
                scratchBuffer.putShort(samples[idx + i])
            }
            val byteLen = count * 2
            fos.write(scratchBuffer.array(), 0, byteLen)
            totalPcmBytesWritten += byteLen
            idx += count
        }
    }

    fun flushHeader() {
        fos.flush()
        updateWavHeader()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            fos.flush()
            fos.close()
            updateWavHeader()
        } catch (_: IOException) {
        }
    }

    private fun updateWavHeader() {
        if (!outputFile.exists()) return
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val clampedDataSize = totalPcmBytesWritten.coerceAtMost(0xFFFFFFFFL)
        val riffChunkSize = (36L + clampedDataSize).coerceAtMost(0xFFFFFFFFL)

        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte())
            put('I'.code.toByte())
            put('F'.code.toByte())
            put('F'.code.toByte())
            putInt(riffChunkSize.toInt())
            put('W'.code.toByte())
            put('A'.code.toByte())
            put('V'.code.toByte())
            put('E'.code.toByte())

            put('f'.code.toByte())
            put('m'.code.toByte())
            put('t'.code.toByte())
            put(' '.code.toByte())
            putInt(16) // PCM fmt chunk size
            putShort(1.toShort()) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())

            put('d'.code.toByte())
            put('a'.code.toByte())
            put('t'.code.toByte())
            put('a'.code.toByte())
            putInt(clampedDataSize.toInt())
        }

        RandomAccessFile(outputFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
    }

    companion object {
        const val HEADER_SIZE = 44
        const val TARGET_SAMPLE_RATE = 16000
    }
}

/**
 * Потоковое чтение нормализованного 16-bit Mono PCM WAV файла чанками FloatArray [-1, 1]
 * без загрузки всего файла в память.
 */
object WavStreamReader {

    data class WavInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val audioFormat: Int,
        val dataOffset: Long,
        val dataSizeBytes: Long
    ) {
        val totalFrames: Long
            get() {
                val bytesPerFrame = (channels * (bitsPerSample / 8)).coerceAtLeast(1)
                return dataSizeBytes / bytesPerFrame.toLong()
            }

        val durationMs: Long
            get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate.toLong() else 0L
    }

    fun inspectWav(file: File): WavInfo? {
        if (!file.exists() || file.length() < 44L) return null
        RandomAccessFile(file, "r").use { raf ->
            val riffHeader = ByteArray(12)
            if (raf.read(riffHeader) != 12) return null
            val riff = String(riffHeader, 0, 4, Charsets.US_ASCII)
            val wave = String(riffHeader, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") return null

            var audioFormat = 1
            var channels = 1
            var sampleRate = 16000
            var bitsPerSample = 16
            var foundFmt = false

            val chunkHeader = ByteArray(8)
            while (raf.filePointer + 8L <= raf.length()) {
                if (raf.read(chunkHeader) != 8) break
                val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val chunkSize = ByteBuffer.wrap(chunkHeader, 4, 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .int
                    .toLong() and 0xFFFFFFFFL

                if (chunkId == "fmt ") {
                    val fmtBytes = ByteArray(chunkSize.coerceAtMost(64L).toInt())
                    raf.readFully(fmtBytes)
                    val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                    if (fmtBytes.size >= 16) {
                        audioFormat = bb.short.toInt() and 0xFFFF
                        channels = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        bb.int // byteRate
                        bb.short // blockAlign
                        bitsPerSample = bb.short.toInt() and 0xFFFF
                        foundFmt = true
                    }
                    val remaining = chunkSize - fmtBytes.size
                    if (remaining > 0) raf.seek(raf.filePointer + remaining)
                } else if (chunkId == "data" && foundFmt) {
                    val dataOffset = raf.filePointer
                    val availableBytes = (raf.length() - dataOffset).coerceAtLeast(0L)
                    val actualDataSize = if (chunkSize in 1L..availableBytes) chunkSize else availableBytes
                    return WavInfo(
                        sampleRate = sampleRate,
                        channels = channels,
                        bitsPerSample = bitsPerSample,
                        audioFormat = audioFormat,
                        dataOffset = dataOffset,
                        dataSizeBytes = actualDataSize
                    )
                } else {
                    val skip = chunkSize + (chunkSize % 2L)
                    raf.seek((raf.filePointer + skip).coerceAtMost(raf.length()))
                }
            }
        }
        return null
    }

    /**
     * Читает нормализованный 16 kHz Mono 16-bit PCM WAV кусками по [chunkSamples] отсчётов.
     */
    suspend fun forEachFloatChunk(
        file: File,
        chunkSamples: Int = 512,
        onChunk: suspend (samples: FloatArray, validCount: Int, readBytes: Long, totalBytes: Long) -> Unit
    ) {
        val info = inspectWav(file)
            ?: throw IllegalArgumentException("Некорректный или повреждённый WAV-файл: ${file.name}")
        if (info.audioFormat != 1 || info.channels != 1 || info.bitsPerSample != 16) {
            throw IllegalArgumentException(
                "Ожидался 16-bit Mono PCM WAV, получен format=${info.audioFormat}, ch=${info.channels}, bits=${info.bitsPerSample}"
            )
        }

        val totalBytes = info.dataSizeBytes
        if (totalBytes <= 0L) return

        FileInputStream(file).use { fis ->
            var toSkip = info.dataOffset
            while (toSkip > 0L) {
                val skipped = fis.skip(toSkip)
                if (skipped <= 0L) break
                toSkip -= skipped
            }

            BufferedInputStream(fis, 64 * 1024).use { bis ->
                val byteBuf = ByteArray(chunkSamples * 2)
                val floatBuf = FloatArray(chunkSamples)
                var totalRead = 0L

                while (totalRead < totalBytes) {
                    val maxToRead = (totalBytes - totalRead).coerceAtMost(byteBuf.size.toLong()).toInt()
                    var filled = 0
                    while (filled < maxToRead) {
                        val n = bis.read(byteBuf, filled, maxToRead - filled)
                        if (n <= 0) break
                        filled += n
                    }
                    // Выравниваем по 2 байта (16-bit sample)
                    val alignedBytes = filled and 0x7FFFFFFE
                    if (alignedBytes <= 0) break

                    val sampleCount = alignedBytes / 2
                    var bIdx = 0
                    for (i in 0 until sampleCount) {
                        val lo = byteBuf[bIdx].toInt() and 0xFF
                        val hi = byteBuf[bIdx + 1].toInt()
                        val pcmShort = ((hi shl 8) or lo).toShort()
                        floatBuf[i] = pcmShort / 32768.0f
                        bIdx += 2
                    }

                    totalRead += alignedBytes
                    onChunk(floatBuf, sampleCount, totalRead, totalBytes)

                    if (filled < maxToRead) break
                }
            }
        }
    }
}
