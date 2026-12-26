package com.example.voicenote.asr

import java.util.Locale

enum class AsrArchitecture(val label: String) {
    NEMO_TRANSDUCER_GIGAAM("GigaAM RNN-T (64 mel)"),
    NEMO_CTC_GIGAAM("GigaAM CTC (64 mel)"),
    TRANSDUCER_GENERIC("Transducer (80 mel)"),
    WHISPER("Whisper (80 mel)")
}

data class InstalledAsrModel(
    val id: String,
    val displayName: String,
    val architecture: AsrArchitecture,
    val directoryPath: String,
    val encoderPath: String,
    val decoderPath: String? = null,
    val joinerPath: String? = null,
    val tokensPath: String,
    val totalSizeBytes: Long,
    val sourceRepo: String? = null
) {
    fun formattedSize(): String {
        val mb = totalSizeBytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f МБ", mb)
    }
}

data class HuggingFacePreset(
    val id: String,
    val title: String,
    val description: String,
    val repoId: String,
    val subDirPrefix: String = "",
    val approxSizeMb: Int,
    val architectureHint: AsrArchitecture,
    val recommended: Boolean = false
)

sealed interface ModelTransferState {
    data object Idle : ModelTransferState
    data class FetchingManifest(val repoId: String) : ModelTransferState
    data class Downloading(
        val modelTitle: String,
        val currentFileName: String,
        val fileIndex: Int,
        val totalFiles: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : ModelTransferState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else null
    }
    data class Importing(val message: String) : ModelTransferState
    data class Error(val message: String) : ModelTransferState
}

object AsrModelPresets {
    val presets: List<HuggingFacePreset> = listOf(
        HuggingFacePreset(
            id = "gigaam-v4-ru-en-rnnt-punct",
            title = "GigaAM-v4 RU+EN (RNN-T, с пунктуацией, INT8)",
            description = "Рекомендуемая модель для лекций и конспектов. Русский язык и английские термины, автоматическая расстановка знаков препинания и заглавных букв.",
            repoId = "Dmitriy-yiu/sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28",
            subDirPrefix = "",
            approxSizeMb = 248,
            architectureHint = AsrArchitecture.NEMO_TRANSDUCER_GIGAAM,
            recommended = true
        ),
        HuggingFacePreset(
            id = "gigaam-v4-ru-en-ctc",
            title = "GigaAM-v4 RU+EN Fast (CTC, INT8)",
            description = "Облегчённая однофайловая CTC-версия GigaAM-v4 для быстрой расшифровки с минимальной нагрузкой на процессор (без автопунктуации).",
            repoId = "Altushkins/GigaAM-v4-onnx",
            subDirPrefix = "gigaam-v4-ru-en/",
            approxSizeMb = 242,
            architectureHint = AsrArchitecture.NEMO_CTC_GIGAAM,
            recommended = false
        )
    )
}
