package com.example.voicenote.server.storage

import java.io.File
import java.io.InputStream
import java.nio.file.Path

data class StagedBlob(
    val tempFile: Path,
    val sizeBytes: Long,
    val sha256: String
)

class BlobTooLargeException(val maxBytes: Long) : RuntimeException("Размер файла превышает лимит $maxBytes байт")

class EmptyBlobException : RuntimeException("Пустой аудиофайл")

/**
 * Абстракция хранилища бинарных аудиофайлов.
 * Сейчас используется локальный диск VPS; позже без изменения роутов можно подставить S3/R2.
 */
interface BlobStore {
    fun stageUpload(input: InputStream, maxBytes: Long): StagedBlob
    fun commitStaged(staged: StagedBlob, storageKey: String)
    fun discardStaged(staged: StagedBlob)
    fun resolveExistingFile(storageKey: String): File?
    fun delete(storageKey: String): Boolean
}
