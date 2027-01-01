package com.example.voicenote.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.voicenote.data.VoiceNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class SavedPackageResult(
    val directory: File,
    val savedFiles: List<File>
)

object NoteExporter {

    private const val COPY_BUFFER_BYTES = 256 * 1024

    fun hasExternalPackageStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun exportSummaryFile(
        context: Context,
        note: VoiceNote,
        currentTitle: String,
        currentSummary: String,
        asMarkdown: Boolean
    ) {
        if (currentSummary.isBlank()) {
            Toast.makeText(context, "Конспект ещё не создан", Toast.LENGTH_SHORT).show()
            return
        }
        val title = currentTitle.ifBlank { "Без названия" }
        val content = buildSummaryDocument(
            note = note,
            title = title,
            summary = currentSummary.trim(),
            asMarkdown = asMarkdown
        )
        shareExportedTextFile(
            context = context,
            baseName = "${title}_конспект",
            subject = "$title (конспект)",
            content = content,
            asMarkdown = asMarkdown
        )
    }

    fun exportTranscriptFile(
        context: Context,
        note: VoiceNote,
        currentTitle: String,
        currentText: String,
        asMarkdown: Boolean
    ) {
        if (currentText.isBlank()) {
            Toast.makeText(context, "Текст расшифровки пуст", Toast.LENGTH_SHORT).show()
            return
        }
        val title = currentTitle.ifBlank { "Без названия" }
        val content = buildTranscriptDocument(
            note = note,
            title = title,
            transcript = currentText,
            asMarkdown = asMarkdown
        )
        shareExportedTextFile(
            context = context,
            baseName = "${title}_расшифровка",
            subject = "$title (расшифровка)",
            content = content,
            asMarkdown = asMarkdown
        )
    }

    fun shareAudioFile(context: Context, note: VoiceNote, currentTitle: String) {
        val path = note.audioPath
        if (path.isNullOrBlank()) {
            Toast.makeText(context, "У заметки нет аудиофайла", Toast.LENGTH_SHORT).show()
            return
        }
        val audioFile = File(path)
        if (!audioFile.exists()) {
            Toast.makeText(context, "Аудиофайл не найден на устройстве", Toast.LENGTH_SHORT).show()
            return
        }

        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                audioFile
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, currentTitle.ifBlank { "Аудиозапись VoiceNote" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, "Отправить аудиозапись (.wav)"))
        }.onFailure { err ->
            Toast.makeText(
                context,
                "Не удалось отправить аудио: ${err.localizedMessage}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * Сохраняет пакет лекции в папку /storage/emulated/0/VoiceNote/<Название лекции>/:
     * - конспект.txt (если конспект создан)
     * - расшифровка.txt (если есть текст расшифровки)
     * - аудиозапись.wav (если к заметке прикреплён аудиофайл)
     */
    suspend fun saveLecturePackage(
        context: Context,
        note: VoiceNote,
        currentTitle: String,
        currentText: String,
        currentSummary: String
    ): Result<SavedPackageResult> = withContext(Dispatchers.IO) {
        runCatching {
            @Suppress("DEPRECATION")
            val storageRoot = Environment.getExternalStorageDirectory()
            val voiceNoteRoot = File(storageRoot, "VoiceNote")
            if (!voiceNoteRoot.exists() && !voiceNoteRoot.mkdirs()) {
                throw IllegalStateException("Не удалось создать папку VoiceNote в памяти устройства")
            }

            val folderName = sanitizeFolderName(
                currentTitle.ifBlank { "Лекция ${note.formattedDate()}" }
            )
            val lectureDir = File(voiceNoteRoot, folderName)
            if (!lectureDir.exists() && !lectureDir.mkdirs()) {
                throw IllegalStateException("Не удалось создать папку «$folderName»")
            }

            val displayTitle = currentTitle.ifBlank { "Без названия" }
            val savedFiles = mutableListOf<File>()

            if (currentSummary.isNotBlank()) {
                val summaryFile = File(lectureDir, "конспект.txt")
                val summaryContent = buildSummaryDocument(
                    note = note,
                    title = displayTitle,
                    summary = currentSummary.trim(),
                    asMarkdown = false
                )
                summaryFile.writeText(summaryContent, Charsets.UTF_8)
                savedFiles += summaryFile
            }

            if (currentText.isNotBlank()) {
                val transcriptFile = File(lectureDir, "расшифровка.txt")
                val transcriptContent = buildTranscriptDocument(
                    note = note,
                    title = displayTitle,
                    transcript = currentText,
                    asMarkdown = false
                )
                transcriptFile.writeText(transcriptContent, Charsets.UTF_8)
                savedFiles += transcriptFile
            }

            val audioPath = note.audioPath
            if (!audioPath.isNullOrBlank()) {
                val sourceAudio = File(audioPath)
                if (sourceAudio.exists() && sourceAudio.isFile) {
                    val targetAudio = File(lectureDir, "аудиозапись.wav")
                    copyFileBuffered(sourceAudio, targetAudio)
                    savedFiles += targetAudio
                }
            }

            val existingPhotos = note.photoPathList()
                .map { File(it) }
                .filter { it.exists() && it.isFile }
            if (existingPhotos.isNotEmpty()) {
                val photoDir = File(lectureDir, "photo")
                if (!photoDir.exists() && !photoDir.mkdirs()) {
                    throw IllegalStateException("Не удалось создать папку photo внутри «$folderName»")
                }
                existingPhotos.forEachIndexed { idx, srcPhoto ->
                    val ext = srcPhoto.extension.lowercase().ifBlank { "jpg" }
                    val targetPhoto = File(photoDir, "фото_${idx + 1}.$ext")
                    copyFileBuffered(srcPhoto, targetPhoto)
                    savedFiles += targetPhoto
                }
            }

            if (savedFiles.isNotEmpty()) {
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    savedFiles.map { it.absolutePath }.toTypedArray(),
                    null,
                    null
                )
            }

            SavedPackageResult(directory = lectureDir, savedFiles = savedFiles)
        }
    }

    fun suggestedSummaryFileName(title: String, asMarkdown: Boolean): String {
        val safe = sanitizeFileName("${title.ifBlank { "Без названия" }}_конспект")
        return "$safe.${if (asMarkdown) "md" else "txt"}"
    }

    fun suggestedTranscriptFileName(title: String, asMarkdown: Boolean): String {
        val safe = sanitizeFileName("${title.ifBlank { "Без названия" }}_расшифровка")
        return "$safe.${if (asMarkdown) "md" else "txt"}"
    }

    fun suggestedAudioFileName(title: String): String {
        val safe = sanitizeFileName("${title.ifBlank { "Аудиозапись" }}_аудио")
        return "$safe.wav"
    }

    suspend fun saveSummaryToUri(
        context: Context,
        targetUri: Uri,
        note: VoiceNote,
        currentTitle: String,
        currentSummary: String,
        asMarkdown: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val title = currentTitle.ifBlank { "Без названия" }
            val content = buildSummaryDocument(
                note = note,
                title = title,
                summary = currentSummary.trim(),
                asMarkdown = asMarkdown
            )
            writeTextToUri(context, targetUri, content)
        }
    }

    suspend fun saveTranscriptToUri(
        context: Context,
        targetUri: Uri,
        note: VoiceNote,
        currentTitle: String,
        currentText: String,
        asMarkdown: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val title = currentTitle.ifBlank { "Без названия" }
            val content = buildTranscriptDocument(
                note = note,
                title = title,
                transcript = currentText,
                asMarkdown = asMarkdown
            )
            writeTextToUri(context, targetUri, content)
        }
    }

    suspend fun saveAudioToUri(
        context: Context,
        targetUri: Uri,
        note: VoiceNote
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val path = note.audioPath
                ?: throw IllegalStateException("У заметки нет аудиофайла")
            val sourceAudio = File(path)
            if (!sourceAudio.exists() || !sourceAudio.isFile) {
                throw IllegalStateException("Аудиофайл не найден на устройстве")
            }
            val output = context.contentResolver.openOutputStream(targetUri)
                ?: throw IllegalStateException("Не удалось открыть выбранный файл для записи")
            output.use { dst ->
                BufferedInputStream(FileInputStream(sourceAudio), COPY_BUFFER_BYTES).use { src ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = src.read(buffer)
                        if (read <= 0) break
                        dst.write(buffer, 0, read)
                    }
                    dst.flush()
                }
            }
        }
    }

    private fun writeTextToUri(context: Context, targetUri: Uri, content: String) {
        val output = context.contentResolver.openOutputStream(targetUri)
            ?: throw IllegalStateException("Не удалось открыть выбранный файл для записи")
        output.use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    private fun shareExportedTextFile(
        context: Context,
        baseName: String,
        subject: String,
        content: String,
        asMarkdown: Boolean
    ) {
        runCatching {
            val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeName = sanitizeFileName(baseName)
            val ext = if (asMarkdown) "md" else "txt"
            val outFile = File(exportsDir, "$safeName.$ext")
            outFile.writeText(content, Charsets.UTF_8)

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )

            val mime = if (asMarkdown) "text/markdown" else "text/plain"
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, "Отправить файл .$ext"))
        }.onFailure { err ->
            Toast.makeText(
                context,
                "Не удалось экспортировать файл: ${err.localizedMessage}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun buildSummaryDocument(
        note: VoiceNote,
        title: String,
        summary: String,
        asMarkdown: Boolean
    ): String {
        return if (asMarkdown) {
            buildString {
                appendLine("# $title")
                appendLine()
                appendLine("- **Дата:** ${note.formattedDate()}")
                note.formattedDuration()?.let { appendLine("- **Длительность:** $it") }
                note.summaryModelUsed?.takeIf { it.isNotBlank() }?.let {
                    appendLine("- **Модель конспекта:** $it")
                }
                appendLine()
                appendLine("---")
                appendLine()
                append(summary)
            }
        } else {
            buildString {
                appendLine(title)
                appendLine("Дата: ${note.formattedDate()}")
                note.formattedDuration()?.let { appendLine("Длительность: $it") }
                note.summaryModelUsed?.takeIf { it.isNotBlank() }?.let {
                    appendLine("Модель конспекта: $it")
                }
                appendLine("----------------------------------------")
                appendLine()
                append(summary)
            }
        }
    }

    private fun buildTranscriptDocument(
        note: VoiceNote,
        title: String,
        transcript: String,
        asMarkdown: Boolean
    ): String {
        return if (asMarkdown) {
            buildString {
                appendLine("# $title")
                appendLine()
                appendLine("- **Дата:** ${note.formattedDate()}")
                note.formattedDuration()?.let { appendLine("- **Длительность:** $it") }
                note.modelUsed?.takeIf { it.isNotBlank() }?.let {
                    appendLine("- **Модель речи:** $it")
                }
                appendLine()
                appendLine("---")
                appendLine()
                append(transcript)
            }
        } else {
            buildString {
                appendLine(title)
                appendLine("Дата: ${note.formattedDate()}")
                note.formattedDuration()?.let { appendLine("Длительность: $it") }
                note.modelUsed?.takeIf { it.isNotBlank() }?.let {
                    appendLine("Модель речи: $it")
                }
                appendLine("----------------------------------------")
                appendLine()
                append(transcript)
            }
        }
    }

    private fun copyFileBuffered(source: File, destination: File) {
        BufferedInputStream(FileInputStream(source), COPY_BUFFER_BYTES).use { input ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    internal fun sanitizeFolderName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.')
        return cleaned.ifBlank { "Лекция" }.take(80)
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n]+"), "_")
            .replace(Regex("\\s+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return cleaned.ifBlank { "VoiceNote" }.take(70)
    }
}
