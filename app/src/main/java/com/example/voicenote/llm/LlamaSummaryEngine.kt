package com.example.voicenote.llm

import android.os.Process
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.ladenthin.llama.LlamaModel
import net.ladenthin.llama.args.ReasoningFormat
import net.ladenthin.llama.callback.LoadProgressCallback
import net.ladenthin.llama.parameters.InferenceParameters
import net.ladenthin.llama.parameters.ModelParameters
import net.ladenthin.llama.value.ChatMessage
import net.ladenthin.llama.value.ContentPart
import net.ladenthin.llama.value.StopReason
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Локальный движок создания конспектов на базе llama.cpp (net.ladenthin:llama-android).
 * Строго on-demand:
 * - Загружает модель только при нажатии «Создать конспект» и гарантированно освобождает в finally.
 * - Если фотографии не прикреплены, проектор mmproj НЕ загружается (экономит время и ОЗУ).
 * - Если фотографии прикреплены, загружает mmproj, по очереди разбирает формулы/задачи в LaTeX,
 *   а затем объединяет их с расшифровкой речи в единый Markdown-конспект.
 * - Использует увеличенное окно контекста (8192 / 10240) и автоматическую дописку при MAX_TOKENS,
 *   чтобы конспект никогда не обрывался на полуслове.
 */
class LlamaSummaryEngine {

    private data class GenerationResult(
        val text: String,
        val stopReason: StopReason
    )

    private val mutex = Mutex()

    private val computeDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            }
            runnable.run()
        }, "VoiceNote-LLM").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()

    /**
     * Генерирует структурированный конспект для [sourceTranscript] и опциональных [imageFiles].
     *
     * @param onProgress вызывается по ходу загрузки модели, разбора фото, map-частей и потоковой генерации:
     *   (progressFraction 0..1 или null, statusLabel, livePreviewTextOrNull)
     */
    suspend fun summarize(
        model: InstalledLlmModel,
        noteTitle: String,
        sourceTranscript: String,
        imageFiles: List<File> = emptyList(),
        style: SummaryStyle = SummaryStyle.MEDIUM,
        onProgress: suspend (progress: Float?, statusLabel: String, liveSummaryText: String?) -> Unit
    ): Result<String> = withContext(computeDispatcher) {
        mutex.withLock {
            val cleaned = SummaryTextProcessor.prepareTranscriptForSummary(sourceTranscript)
            val validImages = imageFiles.filter { it.exists() && it.isFile && it.length() > 0L }
            val needsVision = validImages.isNotEmpty()

            if (cleaned.length < 30 && !needsVision) {
                return@withLock Result.failure(
                    IllegalArgumentException("Текст заметки слишком короткий для создания конспекта (или прикрепите фото).")
                )
            }

            val ggufFile = File(model.filePath)
            if (!ggufFile.exists() || ggufFile.length() < 1024L) {
                return@withLock Result.failure(
                    IllegalStateException("Файл модели ${model.fileName} не найден на устройстве.")
                )
            }

            val mmprojFile = model.mmprojPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 1024L }
            if (needsVision && mmprojFile == null) {
                return@withLock Result.failure(
                    IllegalStateException(
                        "Модель «${model.displayName}» не поддерживает изображения (нет проектора mmproj). " +
                            "Установите Qwen3.5-2B или Qwen3.5-4B в менеджере моделей."
                    )
                )
            }

            var llamaModel: LlamaModel? = null
            try {
                coroutineContext.ensureActive()
                val loadLabel = if (needsVision) {
                    "Загрузка модели и проектора (Vision)..."
                } else {
                    "Загрузка модели ${model.displayName}..."
                }
                onProgress(0.02f, loadLabel, null)

                val cancelledFlag = AtomicBoolean(false)
                val cancelLoadHandle = coroutineContext[Job]?.invokeOnCompletion {
                    cancelledFlag.set(true)
                }

                val modelParams = ModelParameters()
                    .setModel(ggufFile.absolutePath)
                    .setCtxSize(if (needsVision || style == SummaryStyle.DETAILED) VISION_CONTEXT_TOKENS else TEXT_CONTEXT_TOKENS)
                    .setThreads(LLM_THREADS)
                    .setThreadsBatch(LLM_THREADS)
                    .setBatchSize(512)
                    .setUbatchSize(256)
                    .setGpuLayers(0)
                    .enableJinja()
                    .setReasoningFormat(ReasoningFormat.NONE)
                    .setReasoningBudget(0)
                    .setChatTemplateKwargs(mapOf("enable_thinking" to "false"))
                    .skipWarmup()
                    .disableLog()

                // Подключаем mmproj-проектор ТОЛЬКО если пользователь прикрепил фотографии
                if (needsVision && mmprojFile != null) {
                    modelParams
                        .setMmproj(mmprojFile.absolutePath)
                        .setMmprojOffload(false)
                }

                var lastLoadPct = -1
                llamaModel = try {
                    LlamaModel(
                        modelParams,
                        LoadProgressCallback { frac ->
                            if (cancelledFlag.get()) {
                                false
                            } else {
                                val pct = (frac * 100f).toInt().coerceIn(0, 100)
                                if (pct != lastLoadPct && pct % 10 == 0) {
                                    lastLoadPct = pct
                                    Log.d(TAG, "Loading GGUF ${model.fileName}: $pct%")
                                }
                                true
                            }
                        }
                    )
                } finally {
                    cancelLoadHandle?.dispose()
                }

                coroutineContext.ensureActive()

                // Этап 1: если есть фото, разбираем каждое изображение в Markdown + LaTeX
                val visualNotes: String? = if (needsVision) {
                    extractVisualMaterials(
                        model = llamaModel,
                        images = validImages,
                        progressStart = 0.06f,
                        progressEnd = if (cleaned.length >= 30) 0.45f else 0.70f,
                        onProgress = onProgress
                    )
                } else {
                    null
                }

                coroutineContext.ensureActive()

                // Этап 2: сборка единого связного конспекта (текст + формулы/решения с фото)
                val textStageStart = if (needsVision) {
                    if (cleaned.length >= 30) 0.45f else 0.70f
                } else {
                    0.10f
                }

                val cappedVisuals = visualNotes?.let { raw ->
                    SummaryTextProcessor.trimAtNaturalBoundary(raw, MAX_VISUAL_NOTES_CHARS)
                }

                val singlePassBudget = if (!cappedVisuals.isNullOrBlank()) {
                    (SummaryTextProcessor.SINGLE_PASS_MAX_CHARS - cappedVisuals.length / 2)
                        .coerceAtLeast(3_500)
                } else {
                    SummaryTextProcessor.SINGLE_PASS_MAX_CHARS
                }

                val chunks = if (cleaned.length >= 30) {
                    SummaryTextProcessor.splitIntoChunks(
                        cleanedText = cleaned,
                        maxChunkChars = SummaryTextProcessor.MAP_CHUNK_MAX_CHARS
                    )
                } else {
                    emptyList()
                }

                val finalMaxTokens = finalMaxTokensFor(style, hasVisuals = !cappedVisuals.isNullOrBlank())
                val continuationMaxTokens = continuationMaxTokensFor(style)
                val systemPrompt = SummaryTextProcessor.systemPromptForStyle(style)

                val finalSummary = if (chunks.isEmpty() || (cleaned.length <= singlePassBudget && chunks.size <= 1)) {
                    onProgress(textStageStart, "Генерация конспекта (${style.badgeLabel.lowercase()})...", null)
                    val userPrompt = SummaryTextProcessor.buildSinglePassUserPrompt(
                        noteTitle = noteTitle,
                        transcript = if (cleaned.length >= 30) cleaned else "",
                        visualMaterialsMarkdown = cappedVisuals,
                        style = style
                    )
                    generateFinalWithContinuation(
                        model = llamaModel,
                        baseMessages = listOf(
                            ChatMessage("system", systemPrompt),
                            ChatMessage("user", userPrompt)
                        ),
                        style = style,
                        maxTokens = finalMaxTokens,
                        continuationMaxTokens = continuationMaxTokens,
                        progressStart = textStageStart,
                        statusLabel = "Генерация конспекта (${style.badgeLabel.lowercase()})...",
                        onProgress = onProgress
                    )
                } else {
                    runMapReduceSummary(
                        model = llamaModel,
                        noteTitle = noteTitle,
                        chunks = chunks,
                        visualMaterialsMarkdown = cappedVisuals,
                        style = style,
                        stageStart = textStageStart,
                        finalMaxTokens = finalMaxTokens,
                        continuationMaxTokens = continuationMaxTokens,
                        onProgress = onProgress
                    )
                }

                val polished = SummaryTextProcessor.stripThinkTags(finalSummary).trim()
                if (polished.isBlank()) {
                    return@withLock Result.failure(
                        IllegalStateException("Модель не сгенерировала текст конспекта. Попробуйте другую модель.")
                    )
                }

                onProgress(1f, "Конспект готов", polished)
                Result.success(polished)
            } catch (ce: CancellationException) {
                Log.i(TAG, "Summarization cancelled by user")
                throw ce
            } catch (e: Throwable) {
                Log.e(TAG, "Summarization failed", e)
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                Result.failure(RuntimeException(msg, e))
            } finally {
                // Гарантированно выгружаем веса LLM и проектора, полностью освобождая ОЗУ планшета
                runCatching { llamaModel?.close() }
                    .onFailure { err -> Log.w(TAG, "Error closing LlamaModel", err) }
            }
        }
    }

    private suspend fun extractVisualMaterials(
        model: LlamaModel,
        images: List<File>,
        progressStart: Float,
        progressEnd: Float,
        onProgress: suspend (progress: Float?, statusLabel: String, liveSummaryText: String?) -> Unit
    ): String {
        val total = images.size
        val perPhotoSpan = (progressEnd - progressStart) / total.toFloat()
        val extractedParts = mutableListOf<String>()

        images.forEachIndexed { idx, file ->
            coroutineContext.ensureActive()
            val photoNum = idx + 1
            val base = progressStart + idx * perPhotoSpan
            val statusLabel = "Анализ фото $photoNum из $total (LaTeX)..."
            onProgress(base, statusLabel, null)

            val jpegBytes = ImagePreprocessor.prepareJpegForVision(
                imageFile = file,
                maxSidePx = VISION_MAX_IMAGE_SIDE_PX,
                jpegQuality = 88
            )

            val prompt = SummaryTextProcessor.buildVisionOcrUserPrompt(photoNum, total)
            val messages = listOf(
                ChatMessage("system", SummaryTextProcessor.systemPromptVisionOcr()),
                ChatMessage.userMultimodal(
                    ContentPart.imageBytes(jpegBytes, "image/jpeg"),
                    ContentPart.text(prompt)
                )
            )

            val extracted = generateMessagesStreaming(
                model = model,
                messages = messages,
                maxTokens = VISION_OCR_MAX_TOKENS,
                onTokenStream = { _, generatedTokens ->
                    val sub = (generatedTokens.toFloat() / VISION_OCR_MAX_TOKENS).coerceIn(0f, 1f)
                    onProgress((base + sub * perPhotoSpan).coerceIn(progressStart, progressEnd), statusLabel, null)
                }
            )

            val clean = SummaryTextProcessor.stripThinkTags(extracted.text).trim()
            if (clean.isNotEmpty()) {
                extractedParts += "### Фото $photoNum\n$clean"
            }
        }

        return extractedParts.joinToString("\n\n")
    }

    private suspend fun runMapReduceSummary(
        model: LlamaModel,
        noteTitle: String,
        chunks: List<String>,
        visualMaterialsMarkdown: String?,
        style: SummaryStyle,
        stageStart: Float,
        finalMaxTokens: Int,
        continuationMaxTokens: Int,
        onProgress: suspend (progress: Float?, statusLabel: String, liveSummaryText: String?) -> Unit
    ): String {
        val mapEnd = 0.78f
        val mapRange = (mapEnd - stageStart).coerceAtLeast(0.15f)
        val stageSpan = mapRange / chunks.size.toFloat()
        val partialNotes = mutableListOf<String>()
        val systemPrompt = SummaryTextProcessor.systemPromptForStyle(style)
        val mapMaxTokens = mapChunkMaxTokensFor(style)

        for ((index, chunk) in chunks.withIndex()) {
            coroutineContext.ensureActive()
            val partNum = index + 1
            val base = stageStart + index * stageSpan

            val statusLabel = "Анализ части $partNum из ${chunks.size}..."
            onProgress(base, statusLabel, null)

            val mapPrompt = SummaryTextProcessor.buildMapChunkUserPrompt(partNum, chunks.size, chunk, style)
            val chunkResult = generateMessagesStreaming(
                model = model,
                messages = listOf(
                    ChatMessage("system", systemPrompt),
                    ChatMessage("user", mapPrompt)
                ),
                maxTokens = mapMaxTokens,
                onTokenStream = { _, generatedTokens ->
                    val subFrac = (generatedTokens.toFloat() / mapMaxTokens).coerceIn(0f, 1f)
                    onProgress((base + subFrac * stageSpan).coerceIn(stageStart, mapEnd), statusLabel, null)
                }
            )
            val cleanedChunkNote = SummaryTextProcessor.stripThinkTags(chunkResult.text).trim()
            if (cleanedChunkNote.isNotEmpty()) {
                partialNotes += cleanedChunkNote
            }
        }

        coroutineContext.ensureActive()

        val reduceBudget = if (!visualMaterialsMarkdown.isNullOrBlank()) {
            (SummaryTextProcessor.SINGLE_PASS_MAX_CHARS - visualMaterialsMarkdown.length / 2)
                .coerceAtLeast(3_500)
        } else {
            SummaryTextProcessor.SINGLE_PASS_MAX_CHARS
        }

        var combined = partialNotes.joinToString("\n\n")
        var compressionRound = 0
        while (combined.length > reduceBudget && compressionRound < 2) {
            compressionRound++
            val metaChunks = SummaryTextProcessor.splitIntoChunks(
                cleanedText = combined,
                maxChunkChars = SummaryTextProcessor.MAP_CHUNK_MAX_CHARS
            )
            if (metaChunks.size <= 1) break
            val compressedParts = mutableListOf<String>()
            for ((idx, mc) in metaChunks.withIndex()) {
                coroutineContext.ensureActive()
                onProgress(0.80f, "Сжатие материалов (${idx + 1}/${metaChunks.size})...", null)
                val prompt = SummaryTextProcessor.buildMapChunkUserPrompt(idx + 1, metaChunks.size, mc, style)
                val res = generateMessagesStreaming(
                    model = model,
                    messages = listOf(
                        ChatMessage("system", systemPrompt),
                        ChatMessage("user", prompt)
                    ),
                    maxTokens = mapMaxTokens,
                    onTokenStream = { _, _ -> }
                )
                val clean = SummaryTextProcessor.stripThinkTags(res.text).trim()
                if (clean.isNotEmpty()) compressedParts += clean
            }
            combined = compressedParts.joinToString("\n\n")
        }

        if (combined.length > reduceBudget) {
            combined = SummaryTextProcessor.trimAtNaturalBoundary(combined, reduceBudget)
        }

        onProgress(0.82f, "Сборка итогового конспекта...", null)
        val reducePrompt = SummaryTextProcessor.buildReduceUserPrompt(
            noteTitle = noteTitle,
            combinedNotes = combined,
            visualMaterialsMarkdown = visualMaterialsMarkdown,
            style = style
        )
        return generateFinalWithContinuation(
            model = model,
            baseMessages = listOf(
                ChatMessage("system", systemPrompt),
                ChatMessage("user", reducePrompt)
            ),
            style = style,
            maxTokens = finalMaxTokens,
            continuationMaxTokens = continuationMaxTokens,
            progressStart = 0.82f,
            statusLabel = "Сборка итогового конспекта...",
            onProgress = onProgress
        )
    }

    /**
     * Генерирует итоговый конспект и, если модель упёрлась в лимит MAX_TOKENS на полуслове,
     * автоматически делает дописку до логического завершения.
     */
    private suspend fun generateFinalWithContinuation(
        model: LlamaModel,
        baseMessages: List<ChatMessage>,
        style: SummaryStyle,
        maxTokens: Int,
        continuationMaxTokens: Int,
        progressStart: Float,
        statusLabel: String,
        onProgress: suspend (progress: Float?, statusLabel: String, liveSummaryText: String?) -> Unit
    ): String {
        val firstPassEnd = 0.96f
        val firstResult = generateMessagesStreaming(
            model = model,
            messages = baseMessages,
            maxTokens = maxTokens,
            onTokenStream = { currentText, generatedTokens ->
                val frac = (progressStart + (generatedTokens.toFloat() / maxTokens) * (firstPassEnd - progressStart))
                    .coerceIn(progressStart, firstPassEnd)
                onProgress(frac, statusLabel, currentText)
            }
        )

        var fullText = firstResult.text
        if (firstResult.stopReason == StopReason.MAX_TOKENS && fullText.isNotBlank()) {
            coroutineContext.ensureActive()
            Log.i(TAG, "Final summary hit MAX_TOKENS; requesting seamless continuation")
            onProgress(0.96f, "Завершение конспекта...", fullText)

            val continuationMessages = baseMessages + listOf(
                ChatMessage("assistant", fullText),
                ChatMessage("user", SummaryTextProcessor.continuationUserPrompt(style))
            )
            val contResult = generateMessagesStreaming(
                model = model,
                messages = continuationMessages,
                maxTokens = continuationMaxTokens,
                onTokenStream = { contSoFar, generatedTokens ->
                    val frac = (0.96f + (generatedTokens.toFloat() / continuationMaxTokens) * 0.03f)
                        .coerceIn(0.96f, 0.99f)
                    val combinedLive = SummaryTextProcessor.stitchContinuation(fullText, contSoFar)
                    onProgress(frac, "Завершение конспекта...", combinedLive)
                }
            )
            if (contResult.text.isNotBlank()) {
                fullText = SummaryTextProcessor.stitchContinuation(fullText, contResult.text)
            }
        }
        return fullText
    }

    private suspend fun generateMessagesStreaming(
        model: LlamaModel,
        messages: List<ChatMessage>,
        maxTokens: Int,
        onTokenStream: suspend (cleanedSoFar: String, tokenCount: Int) -> Unit
    ): GenerationResult {
        val params = InferenceParameters.empty()
            .withMessages(messages)
            .withNPredict(maxTokens)
            .withTemperature(0.28f)
            .withTopP(0.9f)
            .withTopK(40)
            .withRepeatPenalty(1.06f)
            .withReasoningFormat(ReasoningFormat.NONE)
            .withReasoningBudgetTokens(0)
            .withChatTemplateKwargs(mapOf("enable_thinking" to "false"))

        val rawBuilder = StringBuilder()
        var tokenCount = 0
        var lastEmitMs = 0L
        var lastStopReason = StopReason.NONE

        val iterable = model.generateChat(params)
        val iterator = iterable.iterator()
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion {
            runCatching { iterator.cancel() }
        }

        try {
            while (iterator.hasNext()) {
                coroutineContext.ensureActive()
                val chunk = iterator.next()
                val piece = chunk.text
                if (!piece.isNullOrEmpty()) {
                    rawBuilder.append(piece)
                    tokenCount++
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= STREAM_EMIT_INTERVAL_MS) {
                        lastEmitMs = now
                        val visible = SummaryTextProcessor.stripThinkTags(rawBuilder.toString())
                        if (visible.isNotEmpty()) {
                            onTokenStream(visible, tokenCount)
                        }
                    }
                }
                if (chunk.stop) {
                    lastStopReason = chunk.stopReason ?: StopReason.EOS
                    break
                }
            }
        } finally {
            cancelHandle?.dispose()
            runCatching { iterator.close() }
        }

        val finalVisible = SummaryTextProcessor.stripThinkTags(rawBuilder.toString()).trim()
        if (finalVisible.isNotEmpty()) {
            onTokenStream(finalVisible, tokenCount)
        }
        return GenerationResult(text = finalVisible, stopReason = lastStopReason)
    }

    private fun mapChunkMaxTokensFor(style: SummaryStyle): Int = when (style) {
        SummaryStyle.SHORT -> MAP_CHUNK_SHORT_MAX_TOKENS
        SummaryStyle.MEDIUM -> MAP_CHUNK_MEDIUM_MAX_TOKENS
        SummaryStyle.DETAILED -> MAP_CHUNK_DETAILED_MAX_TOKENS
    }

    private fun finalMaxTokensFor(style: SummaryStyle, hasVisuals: Boolean): Int = when (style) {
        SummaryStyle.SHORT -> if (hasVisuals) FINAL_SHORT_WITH_VISION_MAX_TOKENS else FINAL_SHORT_MAX_TOKENS
        SummaryStyle.MEDIUM -> if (hasVisuals) FINAL_MEDIUM_WITH_VISION_MAX_TOKENS else FINAL_MEDIUM_MAX_TOKENS
        SummaryStyle.DETAILED -> if (hasVisuals) FINAL_DETAILED_WITH_VISION_MAX_TOKENS else FINAL_DETAILED_MAX_TOKENS
    }

    private fun continuationMaxTokensFor(style: SummaryStyle): Int = when (style) {
        SummaryStyle.SHORT -> CONTINUATION_SHORT_MAX_TOKENS
        SummaryStyle.MEDIUM -> CONTINUATION_MEDIUM_MAX_TOKENS
        SummaryStyle.DETAILED -> CONTINUATION_DETAILED_MAX_TOKENS
    }

    companion object {
        private const val TAG = "LlamaSummaryEngine"
        private const val TEXT_CONTEXT_TOKENS = 8192
        private const val VISION_CONTEXT_TOKENS = 10240
        private const val LLM_THREADS = 4
        private const val VISION_MAX_IMAGE_SIDE_PX = 1280
        private const val VISION_OCR_MAX_TOKENS = 1536

        private const val MAP_CHUNK_SHORT_MAX_TOKENS = 380
        private const val MAP_CHUNK_MEDIUM_MAX_TOKENS = 700
        private const val MAP_CHUNK_DETAILED_MAX_TOKENS = 1100

        private const val FINAL_SHORT_MAX_TOKENS = 768
        private const val FINAL_SHORT_WITH_VISION_MAX_TOKENS = 1024
        private const val FINAL_MEDIUM_MAX_TOKENS = 3584
        private const val FINAL_MEDIUM_WITH_VISION_MAX_TOKENS = 4096
        private const val FINAL_DETAILED_MAX_TOKENS = 4608
        private const val FINAL_DETAILED_WITH_VISION_MAX_TOKENS = 5120

        private const val CONTINUATION_SHORT_MAX_TOKENS = 384
        private const val CONTINUATION_MEDIUM_MAX_TOKENS = 1024
        private const val CONTINUATION_DETAILED_MAX_TOKENS = 1536

        private const val MAX_VISUAL_NOTES_CHARS = 6_500
        private const val STREAM_EMIT_INTERVAL_MS = 280L
    }
}
