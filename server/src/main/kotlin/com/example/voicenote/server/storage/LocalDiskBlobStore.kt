package com.example.voicenote.server.storage

import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

class LocalDiskBlobStore(
    rootDir: Path
) : BlobStore {

    private val root: Path = rootDir.toAbsolutePath().normalize()
    private val tmpDir: Path = root.resolve(".tmp")

    init {
        Files.createDirectories(root)
        Files.createDirectories(tmpDir)
    }

    override fun stageUpload(input: InputStream, maxBytes: Long): StagedBlob {
        val tempFile = tmpDir.resolve("upload_${UUID.randomUUID()}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L

        try {
            BufferedOutputStream(Files.newOutputStream(tempFile), BUFFER_SIZE).use { out ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue

                    totalBytes += read
                    if (totalBytes > maxBytes) {
                        throw BlobTooLargeException(maxBytes)
                    }
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
                out.flush()
            }

            if (totalBytes <= 0L) {
                throw EmptyBlobException()
            }

            val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            return StagedBlob(
                tempFile = tempFile,
                sizeBytes = totalBytes,
                sha256 = sha256Hex
            )
        } catch (t: Throwable) {
            runCatching { Files.deleteIfExists(tempFile) }
            throw t
        }
    }

    override fun commitStaged(staged: StagedBlob, storageKey: String) {
        val target = resolveSafePath(storageKey)
        target.parent?.let { Files.createDirectories(it) }
        try {
            Files.move(
                staged.tempFile,
                target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(staged.tempFile, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override fun discardStaged(staged: StagedBlob) {
        runCatching { Files.deleteIfExists(staged.tempFile) }
    }

    override fun resolveExistingFile(storageKey: String): File? {
        val target = resolveSafePath(storageKey)
        return if (Files.isRegularFile(target)) target.toFile() else null
    }

    override fun delete(storageKey: String): Boolean {
        val target = resolveSafePath(storageKey)
        return Files.deleteIfExists(target)
    }

    private fun resolveSafePath(storageKey: String): Path {
        require(storageKey.isNotBlank() && !storageKey.startsWith("/")) {
            "Некорректный ключ хранилища"
        }
        val resolved = root.resolve(storageKey).normalize()
        require(resolved.startsWith(root) && resolved != root && !resolved.startsWith(tmpDir)) {
            "Попытка выхода за пределы директории хранилища: $storageKey"
        }
        return resolved
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
    }
}
