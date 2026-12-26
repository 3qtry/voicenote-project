package com.example.voicenote.llm

import java.util.Locale

data class InstalledLlmModel(
    val id: String,
    val displayName: String,
    val directoryPath: String,
    val filePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val mmprojPath: String? = null,
    val mmprojFileName: String? = null,
    val sourceRepo: String? = null
) {
    val supportsVision: Boolean
        get() = !mmprojPath.isNullOrBlank()

    fun formattedSize(): String {
        val mb = sizeBytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f ГБ", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f МБ", mb)
        }
    }
}

data class LlmHuggingFacePreset(
    val id: String,
    val title: String,
    val description: String,
    val repoId: String,
    val fileName: String,
    val mmprojFileName: String? = null,
    val approxSizeLabel: String,
    val recommended: Boolean = false
)

sealed interface LlmTransferState {
    data object Idle : LlmTransferState
    data class FetchingManifest(val repoId: String) : LlmTransferState
    data class Downloading(
        val modelTitle: String,
        val fileName: String,
        val fileIndex: Int = 1,
        val totalFiles: Int = 1,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : LlmTransferState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else null
    }
    data class Importing(
        val message: String,
        val copiedBytes: Long = 0L,
        val totalBytes: Long = 0L
    ) : LlmTransferState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) {
                (copiedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else null
    }
    data class Error(val message: String) : LlmTransferState
}

object LlmModelPresets {
    val presets: List<LlmHuggingFacePreset> = listOf(
        LlmHuggingFacePreset(
            id = "qwen3.5-2b-q4km",
            title = "Qwen3.5-2B (Q4_K_M + Vision, быстрая)",
            description = "Универсальная модель для конспектов и разбора фото (формулы в LaTeX, слайды, задачи). Если фото не прикреплены, проектор не загружается и модель работает быстро в текстовом режиме.",
            repoId = "unsloth/Qwen3.5-2B-GGUF",
            fileName = "Qwen3.5-2B-Q4_K_M.gguf",
            mmprojFileName = "mmproj-F16.gguf",
            approxSizeLabel = "~1.8 ГБ",
            recommended = true
        ),
        LlmHuggingFacePreset(
            id = "qwen3.5-4b-q4km",
            title = "Qwen3.5-4B (Q4_K_M + Vision, качество)",
            description = "Усиленная модель на 4B параметров: точнее читает рукописные формулы с доски и лучше формулирует русский текст конспекта. Проектор также подключается только при наличии фото.",
            repoId = "unsloth/Qwen3.5-4B-GGUF",
            fileName = "Qwen3.5-4B-Q4_K_M.gguf",
            mmprojFileName = "mmproj-F16.gguf",
            approxSizeLabel = "~3.2 ГБ",
            recommended = false
        )
    )
}
