package com.example.voicenote.asr

import android.content.Context
import android.os.Process
import android.util.Log
import com.example.voicenote.audio.WavStreamReader
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

sealed interface EngineState {
    data object NoModel : EngineState
    data class Loading(val modelName: String) : EngineState
    data class Ready(val model: InstalledAsrModel) : EngineState
    data class Error(val message: String) : EngineState
}

data class TranscribedChunk(
    val startSeconds: Float,
    val text: String
)

class SherpaAsrEngine(context: Context) {

    private val appContext = context.applicationContext
    private val engineMutex = Mutex()

    // Выделенный вычислительный поток с повышенным приоритетом планировщика для стабильной скорости в фоне
    private val inferenceExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            runnable.run()
        }, "SherpaAsrCompute").apply { isDaemon = true }
    }
    private val inferenceDispatcher = inferenceExecutor.asCoroutineDispatcher()

    private var recognizer: OfflineRecognizer? = null
    private var loadedModelId: String? = null

    private val _engineState = MutableStateFlow<EngineState>(EngineState.NoModel)
    val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

    suspend fun loadModel(model: InstalledAsrModel?, forceReload: Boolean = false): Boolean =
        withContext(inferenceDispatcher) {
            engineMutex.withLock {
                if (model == null) {
                    releaseInternal()
                    _engineState.value = EngineState.NoModel
                    return@withLock false
                }

                if (
                    !forceReload &&
                    loadedModelId == model.id &&
                    recognizer != null &&
                    _engineState.value is EngineState.Ready
                ) {
                    return@withLock true
                }

                _engineState.value = EngineState.Loading(model.displayName)
                releaseInternal()

                val result = runCatching {
                    val config = buildRecognizerConfig(model, DEFAULT_CPU_THREADS)
                    OfflineRecognizer(assetManager = null, config = config)
                }

                result.fold(
                    onSuccess = { instance ->
                        recognizer = instance
                        loadedModelId = model.id
                        _engineState.value = EngineState.Ready(model)
                        Log.i(TAG, "Loaded ASR model ${model.displayName} (${model.architecture}) with $DEFAULT_CPU_THREADS threads")
                        true
                    },
                    onFailure = { err ->
                        Log.e(TAG, "Failed to initialize OfflineRecognizer for ${model.displayName}", err)
                        releaseInternal()
                        _engineState.value = EngineState.Error(
                            "Не удалось загрузить модель ${model.displayName}: ${err.localizedMessage ?: "ошибка ONNX"}"
                        )
                        false
                    }
                )
            }
        }

    /**
     * Расшифровывает массив моно PCM 16 кГц (диапазон [-1, 1]) произвольной длины.
     */
    suspend fun transcribeSamples(
        samples: FloatArray,
        includeTimestamps: Boolean = true,
        onProgress: (suspend (progress: Float, partialFormattedText: String?) -> Unit)? = null
    ): Result<String> = withContext(inferenceDispatcher) {
        if (samples.isEmpty()) {
            return@withContext Result.success("")
        }

        engineMutex.withLock {
            val activeRecognizer = recognizer
                ?: return@withLock Result.failure(IllegalStateException("Модель распознавания не загружена"))

            val vad = createSileroVad()
            try {
                val chunks = mutableListOf<TranscribedChunk>()
                val totalSamples = samples.size
                val windowSize = VAD_WINDOW_SIZE
                var offset = 0

                if (vad != null) {
                    while (offset < totalSamples) {
                        coroutineContext.ensureActive()
                        val end = (offset + windowSize).coerceAtMost(totalSamples)
                        val slice = if (end - offset == windowSize) {
                            samples.copyOfRange(offset, end)
                        } else {
                            FloatArray(windowSize).also { padded ->
                                System.arraycopy(samples, offset, padded, 0, end - offset)
                            }
                        }
                        vad.acceptWaveform(slice)
                        offset = end

                        while (!vad.empty()) {
                            coroutineContext.ensureActive()
                            val segment = vad.front()
                            vad.pop()
                            val text = decodeSingleChunk(activeRecognizer, segment.samples)
                            if (text.isNotBlank()) {
                                val startSec = segment.start.toFloat() / SAMPLE_RATE.toFloat()
                                chunks += TranscribedChunk(startSec, text)
                                val formatted = formatChunks(chunks, includeTimestamps)
                                val progress = (offset.toFloat() / totalSamples.toFloat()).coerceIn(0f, 0.99f)
                                onProgress?.invoke(progress, formatted)
                            }
                        }
                    }

                    vad.flush()
                    while (!vad.empty()) {
                        coroutineContext.ensureActive()
                        val segment = vad.front()
                        vad.pop()
                        val text = decodeSingleChunk(activeRecognizer, segment.samples)
                        if (text.isNotBlank()) {
                            val startSec = segment.start.toFloat() / SAMPLE_RATE.toFloat()
                            chunks += TranscribedChunk(startSec, text)
                            val formatted = formatChunks(chunks, includeTimestamps)
                            onProgress?.invoke(0.99f, formatted)
                        }
                    }
                }

                if (chunks.isEmpty() && totalSamples <= SAMPLE_RATE * 25) {
                    val directText = decodeSingleChunk(activeRecognizer, samples)
                    if (directText.isNotBlank()) {
                        chunks += TranscribedChunk(0f, directText)
                    }
                }

                val finalFormatted = formatChunks(chunks, includeTimestamps)
                onProgress?.invoke(1.0f, finalFormatted)
                Result.success(finalFormatted)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Error during transcription", e)
                Result.failure(e)
            } finally {
                runCatching { vad?.release() }
            }
        }
    }

    /**
     * Потоково расшифровывает нормализованный 16 kHz Mono 16-bit WAV файл напрямую с диска.
     * Передаёт [newTextOrNull] только при появлении нового распознанного сегмента,
     * исключая лишние обращения к SQLite во время тишины.
     */
    suspend fun transcribeWavFile(
        wavFile: File,
        includeTimestamps: Boolean = true,
        onProgress: (suspend (progress: Float, newTextOrNull: String?) -> Unit)? = null
    ): Result<String> = withContext(inferenceDispatcher) {
        val wavInfo = WavStreamReader.inspectWav(wavFile)
            ?: return@withContext Result.failure(IllegalArgumentException("WAV-файл не найден или повреждён"))

        if (wavInfo.totalFrames <= 0L) {
            return@withContext Result.success("")
        }

        engineMutex.withLock {
            val activeRecognizer = recognizer
                ?: return@withLock Result.failure(IllegalStateException("Модель распознавания не загружена"))

            val vad = createSileroVad()
            try {
                val chunks = mutableListOf<TranscribedChunk>()

                if (vad != null) {
                    val paddedSlice = FloatArray(VAD_WINDOW_SIZE)
                    var lastProgressReportMs = 0L

                    WavStreamReader.forEachFloatChunk(
                        file = wavFile,
                        chunkSamples = VAD_WINDOW_SIZE
                    ) { chunkBuf, validCount, readBytes, totalBytes ->
                        coroutineContext.ensureActive()
                        val inputSlice = if (validCount == VAD_WINDOW_SIZE) {
                            chunkBuf
                        } else {
                            paddedSlice.fill(0f)
                            System.arraycopy(chunkBuf, 0, paddedSlice, 0, validCount)
                            paddedSlice
                        }

                        vad.acceptWaveform(inputSlice)
                        val progress = if (totalBytes > 0L) {
                            (readBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                        } else 0f

                        var emittedNewSegment = false
                        while (!vad.empty()) {
                            coroutineContext.ensureActive()
                            val segment = vad.front()
                            vad.pop()
                            val text = decodeSingleChunk(activeRecognizer, segment.samples)
                            if (text.isNotBlank()) {
                                val startSec = segment.start.toFloat() / SAMPLE_RATE.toFloat()
                                chunks += TranscribedChunk(startSec, text)
                                emittedNewSegment = true
                            }
                        }

                        val now = System.currentTimeMillis()
                        if (emittedNewSegment) {
                            lastProgressReportMs = now
                            onProgress?.invoke(progress, formatChunks(chunks, includeTimestamps))
                        } else if (now - lastProgressReportMs >= 500L) {
                            lastProgressReportMs = now
                            onProgress?.invoke(progress, null)
                        }
                    }

                    vad.flush()
                    while (!vad.empty()) {
                        coroutineContext.ensureActive()
                        val segment = vad.front()
                        vad.pop()
                        val text = decodeSingleChunk(activeRecognizer, segment.samples)
                        if (text.isNotBlank()) {
                            val startSec = segment.start.toFloat() / SAMPLE_RATE.toFloat()
                            chunks += TranscribedChunk(startSec, text)
                            onProgress?.invoke(0.99f, formatChunks(chunks, includeTimestamps))
                        }
                    }
                }

                if (chunks.isEmpty() && wavInfo.totalFrames <= SAMPLE_RATE * 25L) {
                    val shortSamples = FloatArray(wavInfo.totalFrames.toInt())
                    var writeIdx = 0
                    WavStreamReader.forEachFloatChunk(wavFile, chunkSamples = 2048) { buf, count, _, _ ->
                        val copyLen = count.coerceAtMost(shortSamples.size - writeIdx)
                        if (copyLen > 0) {
                            System.arraycopy(buf, 0, shortSamples, writeIdx, copyLen)
                            writeIdx += copyLen
                        }
                    }
                    val directText = decodeSingleChunk(activeRecognizer, shortSamples)
                    if (directText.isNotBlank()) {
                        chunks += TranscribedChunk(0f, directText)
                    }
                }

                val finalFormatted = formatChunks(chunks, includeTimestamps)
                onProgress?.invoke(1.0f, finalFormatted)
                Result.success(finalFormatted)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Error during WAV file transcription", e)
                Result.failure(e)
            } finally {
                runCatching { vad?.release() }
            }
        }
    }

    fun release() {
        releaseInternal()
        _engineState.value = EngineState.NoModel
    }

    fun createLiveSession(includeTimestamps: Boolean = true): LiveVadSession {
        return LiveVadSession(includeTimestamps)
    }

    inner class LiveVadSession(
        private val includeTimestamps: Boolean
    ) : java.io.Closeable {

        private val vad: Vad? = createSileroVad()
        private val frameBuffer = FloatArray(VAD_WINDOW_SIZE)
        private var frameFill = 0
        private val chunks = mutableListOf<TranscribedChunk>()

        private val maxFallbackSamples = SAMPLE_RATE * 15
        private var fallbackSamples = FloatArray(0)
        private var totalSamplesFed = 0L
        private var closed = false

        suspend fun acceptPcmChunk(pcm: FloatArray): String? = withContext(inferenceDispatcher) {
            if (closed || pcm.isEmpty()) return@withContext null

            if (chunks.isEmpty() && totalSamplesFed < maxFallbackSamples) {
                val canKeep = (maxFallbackSamples - fallbackSamples.size).coerceAtMost(pcm.size)
                if (canKeep > 0) {
                    val grown = fallbackSamples.copyOf(fallbackSamples.size + canKeep)
                    System.arraycopy(pcm, 0, grown, fallbackSamples.size, canKeep)
                    fallbackSamples = grown
                }
            }
            totalSamplesFed += pcm.size

            val activeVad = vad ?: return@withContext null
            var srcIdx = 0
            var emittedNewText = false

            while (srcIdx < pcm.size) {
                coroutineContext.ensureActive()
                val toCopy = (VAD_WINDOW_SIZE - frameFill).coerceAtMost(pcm.size - srcIdx)
                System.arraycopy(pcm, srcIdx, frameBuffer, frameFill, toCopy)
                frameFill += toCopy
                srcIdx += toCopy

                if (frameFill == VAD_WINDOW_SIZE) {
                    activeVad.acceptWaveform(frameBuffer)
                    frameFill = 0
                    if (drainReadySegments(activeVad)) {
                        emittedNewText = true
                    }
                }
            }

            if (emittedNewText) {
                fallbackSamples = FloatArray(0)
                formatChunks(chunks, includeTimestamps)
            } else {
                null
            }
        }

        suspend fun finishAndFlush(): String = withContext(inferenceDispatcher) {
            if (closed) return@withContext formatChunks(chunks, includeTimestamps)
            try {
                val activeVad = vad
                if (activeVad != null) {
                    if (frameFill > 0) {
                        for (i in frameFill until VAD_WINDOW_SIZE) {
                            frameBuffer[i] = 0f
                        }
                        activeVad.acceptWaveform(frameBuffer)
                        frameFill = 0
                    }
                    activeVad.flush()
                    drainReadySegments(activeVad)
                }

                if (chunks.isEmpty() && fallbackSamples.isNotEmpty() && totalSamplesFed <= maxFallbackSamples) {
                    val directText = engineMutex.withLock {
                        val activeRec = recognizer
                        if (activeRec != null) decodeSingleChunk(activeRec, fallbackSamples) else ""
                    }
                    if (directText.isNotBlank()) {
                        chunks += TranscribedChunk(0f, directText)
                    }
                }

                formatChunks(chunks, includeTimestamps)
            } finally {
                close()
            }
        }

        private suspend fun drainReadySegments(activeVad: Vad): Boolean {
            var added = false
            while (!activeVad.empty()) {
                coroutineContext.ensureActive()
                val segment = activeVad.front()
                activeVad.pop()
                val decoded = engineMutex.withLock {
                    val activeRec = recognizer
                    if (activeRec != null) decodeSingleChunk(activeRec, segment.samples) else ""
                }
                if (decoded.isNotBlank()) {
                    val startSec = segment.start.toFloat() / SAMPLE_RATE.toFloat()
                    chunks += TranscribedChunk(startSec, decoded)
                    added = true
                }
            }
            return added
        }

        override fun close() {
            if (closed) return
            closed = true
            fallbackSamples = FloatArray(0)
            runCatching { vad?.release() }
        }
    }

    private fun decodeSingleChunk(activeRecognizer: OfflineRecognizer, chunkSamples: FloatArray): String {
        if (chunkSamples.isEmpty()) return ""
        val stream = activeRecognizer.createStream()
        return try {
            stream.acceptWaveform(chunkSamples, SAMPLE_RATE)
            activeRecognizer.decode(stream)
            activeRecognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun createSileroVad(): Vad? {
        return runCatching {
            val sileroConfig = SileroVadModelConfig(
                model = VAD_ASSET_NAME,
                threshold = 0.45f,
                minSilenceDuration = 0.45f,
                minSpeechDuration = 0.25f,
                windowSize = VAD_WINDOW_SIZE,
                maxSpeechDuration = 22.0f
            )
            // Для компактного Silero VAD (окно 32 мс) 1 поток работает быстрее и не создаёт лишней синхронизации
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = sileroConfig,
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            Vad(assetManager = appContext.assets, config = vadConfig)
        }.onFailure { err ->
            Log.e(TAG, "Failed to initialize Silero VAD from assets", err)
        }.getOrNull()
    }

    private fun buildRecognizerConfig(model: InstalledAsrModel, numThreads: Int): OfflineRecognizerConfig {
        val modelConfig = OfflineModelConfig().apply {
            this.tokens = model.tokensPath
            this.numThreads = numThreads
            this.provider = "cpu"
            this.debug = false
        }

        val featConfig = FeatureConfig().apply {
            this.sampleRate = SAMPLE_RATE
        }

        val recognizerConfig = OfflineRecognizerConfig().apply {
            this.featConfig = featConfig
            this.modelConfig = modelConfig
        }

        when (model.architecture) {
            AsrArchitecture.NEMO_TRANSDUCER_GIGAAM -> {
                featConfig.featureDim = 64
                modelConfig.transducer = OfflineTransducerModelConfig(
                    encoder = model.encoderPath,
                    decoder = model.decoderPath.orEmpty(),
                    joiner = model.joinerPath.orEmpty()
                )
                modelConfig.modelType = "nemo_transducer"
                // greedy_search заметно быстрее и экономичнее в фоне, пока не подключён словарь hotwords
                recognizerConfig.decodingMethod = "greedy_search"
            }

            AsrArchitecture.NEMO_CTC_GIGAAM -> {
                featConfig.featureDim = 64
                modelConfig.nemo = OfflineNemoEncDecCtcModelConfig(
                    model = model.encoderPath
                )
                recognizerConfig.decodingMethod = "greedy_search"
            }

            AsrArchitecture.TRANSDUCER_GENERIC -> {
                featConfig.featureDim = 80
                modelConfig.transducer = OfflineTransducerModelConfig(
                    encoder = model.encoderPath,
                    decoder = model.decoderPath.orEmpty(),
                    joiner = model.joinerPath.orEmpty()
                )
                recognizerConfig.decodingMethod = "greedy_search"
            }

            AsrArchitecture.WHISPER -> {
                featConfig.featureDim = 80
                modelConfig.whisper = OfflineWhisperModelConfig().apply {
                    encoder = model.encoderPath
                    decoder = model.decoderPath.orEmpty()
                    language = "ru"
                    task = "transcribe"
                }
                recognizerConfig.decodingMethod = "greedy_search"
            }
        }

        return recognizerConfig
    }

    private fun formatChunks(chunks: List<TranscribedChunk>, includeTimestamps: Boolean): String {
        if (chunks.isEmpty()) return ""
        if (!includeTimestamps || chunks.size == 1 && chunks.first().startSeconds < 3f) {
            return chunks.joinToString(separator = " ") { it.text }
        }
        return chunks.joinToString(separator = "\n\n") { chunk ->
            "[${formatTimestamp(chunk.startSeconds)}] ${chunk.text}"
        }
    }

    private fun formatTimestamp(secondsFloat: Float): String {
        val totalSecs = secondsFloat.toLong().coerceAtLeast(0L)
        val hours = totalSecs / 3600L
        val mins = (totalSecs % 3600L) / 60L
        val secs = totalSecs % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    private fun releaseInternal() {
        runCatching { recognizer?.release() }
        recognizer = null
        loadedModelId = null
    }

    companion object {
        private const val TAG = "SherpaAsrEngine"
        const val DEFAULT_CPU_THREADS = 4
        const val SAMPLE_RATE = 16000
        const val VAD_WINDOW_SIZE = 512
        private const val VAD_ASSET_NAME = "silero_vad.onnx"
    }
}
