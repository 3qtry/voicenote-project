package com.example.voicenote.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.coroutineContext

class LlmModelManager(context: Context) {

    private data class StoredLlmMeta(
        val displayName: String? = null,
        val sourceRepo: String? = null,
        val fileName: String? = null,
        val mmprojFileName: String? = null
    )

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val prefs = appContext.getSharedPreferences("llm_model_prefs", Context.MODE_PRIVATE)
    private val modelsRootDir = File(appContext.filesDir, "llm_models").apply { mkdirs() }

    private val _installedModels = MutableStateFlow<List<InstalledLlmModel>>(emptyList())
    val installedModels: StateFlow<List<InstalledLlmModel>> = _installedModels.asStateFlow()

    private val _activeModelId = MutableStateFlow<String?>(prefs.getString(KEY_ACTIVE_LLM_ID, null))
    val activeModelId: StateFlow<String?> = _activeModelId.asStateFlow()

    private val _transferState = MutableStateFlow<LlmTransferState>(LlmTransferState.Idle)
    val transferState: StateFlow<LlmTransferState> = _transferState.asStateFlow()

    suspend fun refreshInstalledModels(): InstalledLlmModel? = withContext(Dispatchers.IO) {
        if (!modelsRootDir.exists()) modelsRootDir.mkdirs()

        val discovered = modelsRootDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.mapNotNull { dir -> inspectModelDirectory(dir) }
            ?.sortedBy { it.displayName.lowercase(Locale.ROOT) }
            ?: emptyList()

        _installedModels.value = discovered

        val savedId = prefs.getString(KEY_ACTIVE_LLM_ID, null)
        val active = discovered.firstOrNull { it.id == savedId } ?: discovered.firstOrNull()
        setActiveModelInternal(active?.id)
        active
    }

    fun getActiveModel(): InstalledLlmModel? {
        val currentId = _activeModelId.value
        return _installedModels.value.firstOrNull { it.id == currentId }
            ?: _installedModels.value.firstOrNull()
    }

    fun selectModel(modelId: String): InstalledLlmModel? {
        val target = _installedModels.value.firstOrNull { it.id == modelId } ?: return null
        setActiveModelInternal(target.id)
        return target
    }

    fun clearTransferError() {
        if (_transferState.value is LlmTransferState.Error) {
            _transferState.value = LlmTransferState.Idle
        }
    }

    suspend fun deleteModel(modelId: String): InstalledLlmModel? = withContext(Dispatchers.IO) {
        val targetDir = File(modelsRootDir, modelId)
        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        refreshInstalledModels()
    }

    suspend fun downloadPreset(preset: LlmHuggingFacePreset): Result<InstalledLlmModel> {
        return downloadGgufBundle(
            repoId = preset.repoId,
            mainRemotePath = preset.fileName,
            mmprojRemotePath = preset.mmprojFileName,
            targetFolderId = preset.id,
            displayName = preset.title
        )
    }

    /**
     * Поддерживает имя репозитория (например, "unsloth/Qwen3.5-2B-GGUF") с автопоиском
     * основного .gguf и проектора mmproj*.gguf, а также прямую ссылку на .gguf файл.
     */
    suspend fun downloadCustomHuggingFaceRepo(rawInput: String): Result<InstalledLlmModel> = withContext(Dispatchers.IO) {
        val cleaned = rawInput.trim()
            .removePrefix("https://huggingface.co/")
            .removePrefix("http://huggingface.co/")
            .trim('/')

        val parts = cleaned.split("/")
        if (parts.size < 2) {
            val msg = "Укажите репозиторий Hugging Face в формате автор/модель (например, unsloth/Qwen3.5-2B-GGUF)"
            _transferState.value = LlmTransferState.Error(msg)
            return@withContext Result.failure(IllegalArgumentException(msg))
        }

        val repoId = "${parts[0]}/${parts[1]}"
        val explicitGgufPath = if (parts.size >= 5 && (parts[2] == "blob" || parts[2] == "resolve")) {
            parts.drop(4).joinToString("/").takeIf { it.lowercase(Locale.ROOT).endsWith(".gguf") }
        } else if (parts.size >= 3 && parts.last().lowercase(Locale.ROOT).endsWith(".gguf")) {
            parts.drop(2).joinToString("/")
        } else {
            null
        }

        if (explicitGgufPath != null) {
            val shortName = explicitGgufPath.substringAfterLast('/')
            val folderId = uniqueFolderId(sanitizeFolderId("${parts[1]}_${shortName.removeSuffix(".gguf")}"))
            val displayName = shortName.removeSuffix(".gguf")
            return@withContext downloadGgufBundle(
                repoId = repoId,
                mainRemotePath = explicitGgufPath,
                mmprojRemotePath = null,
                targetFolderId = folderId,
                displayName = displayName
            )
        }

        try {
            _transferState.value = LlmTransferState.FetchingManifest(repoId)
            val apiUrl = "https://huggingface.co/api/models/$repoId"
            val manifestJson = fetchTextUrl(apiUrl)
            val rootObj = JsonParser.parseString(manifestJson).asJsonObject
            val siblings = rootObj.getAsJsonArray("siblings")
                ?.mapNotNull { it.asJsonObject.get("rfilename")?.asString }
                ?: emptyList()

            val chosenGguf = pickBestGgufFromRepo(siblings)
                ?: throw IllegalStateException("В репозитории $repoId не найдены файлы .gguf")
            val chosenMmproj = pickBestMmprojFromRepo(siblings)

            val shortName = chosenGguf.substringAfterLast('/')
            val folderId = sanitizeFolderId("${parts[0]}_${parts[1]}")
            val displayName = shortName.removeSuffix(".gguf")

            downloadGgufBundle(
                repoId = repoId,
                mainRemotePath = chosenGguf,
                mmprojRemotePath = chosenMmproj,
                targetFolderId = folderId,
                displayName = displayName
            )
        } catch (ce: CancellationException) {
            _transferState.value = LlmTransferState.Idle
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to inspect custom GGUF repo $repoId", e)
            val msg = "Ошибка загрузки модели: ${e.localizedMessage ?: e.javaClass.simpleName}"
            _transferState.value = LlmTransferState.Error(msg)
            Result.failure(e)
        }
    }

    /**
     * Импортирует один .gguf файл (только текст) или пару файлов (.gguf + mmproj*.gguf для работы с фото).
     */
    suspend fun importFromGgufUris(uris: List<Uri>): Result<InstalledLlmModel> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Файлы не выбраны"))
        }

        val uriInfos = uris.mapIndexed { idx, uri ->
            val (name, size) = queryUriInfo(uri)
            Triple(uri, name ?: "model_${idx + 1}.gguf", size)
        }
        val mainEntry = uriInfos.firstOrNull { !it.second.lowercase(Locale.ROOT).contains("mmproj") }
            ?: uriInfos.maxByOrNull { it.third }
            ?: uriInfos.first()
        val cleanBaseName = mainEntry.second.substringBeforeLast('.').ifBlank { "imported_llm" }

        val folderId = uniqueFolderId(sanitizeFolderId(cleanBaseName))
        val stagingDir = File(modelsRootDir, ".tmp_$folderId")

        try {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            val grandTotalBytes = uriInfos.sumOf { it.third }
            var totalCopied = 0L

            uriInfos.forEachIndexed { idx, (uri, rawName, _) ->
                coroutineContext.ensureActive()
                val fileName = if (rawName.lowercase(Locale.ROOT).endsWith(".gguf")) {
                    File(rawName).name
                } else {
                    "${sanitizeFolderId(rawName.substringBeforeLast('.'))}.gguf"
                }

                val label = if (uriInfos.size > 1) {
                    "Копирование (${idx + 1}/${uriInfos.size}): $rawName..."
                } else {
                    "Копирование $rawName..."
                }
                _transferState.value = LlmTransferState.Importing(
                    message = label,
                    copiedBytes = totalCopied,
                    totalBytes = grandTotalBytes
                )

                val outFile = File(stagingDir, fileName)
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Не удалось открыть выбранный файл $rawName")

                var lastEmitMs = 0L
                BufferedInputStream(input, COPY_BUFFER_BYTES).use { src ->
                    FileOutputStream(outFile).use { dst ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        var checkedHeader = false
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = src.read(buffer)
                            if (read <= 0) break
                            if (!checkedHeader) {
                                checkedHeader = true
                                if (!hasGgufMagicBytes(buffer, read)) {
                                    throw IllegalArgumentException(
                                        "Файл «$rawName» не соответствует формату GGUF"
                                    )
                                }
                            }
                            dst.write(buffer, 0, read)
                            totalCopied += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= 150L) {
                                lastEmitMs = now
                                _transferState.value = LlmTransferState.Importing(
                                    message = label,
                                    copiedBytes = totalCopied,
                                    totalBytes = grandTotalBytes
                                )
                            }
                        }
                    }
                }

                if (!isValidGgufFile(outFile)) {
                    throw IllegalStateException("Файл «$rawName» повреждён или не является GGUF")
                }
            }

            val inspectedStaging = inspectModelDirectory(stagingDir, overrideId = folderId)
                ?: throw IllegalStateException("Не найден основной .gguf файл модели (выберите модель, а не только mmproj)")

            writeMetaFile(
                dir = stagingDir,
                meta = StoredLlmMeta(
                    displayName = cleanBaseName,
                    sourceRepo = null,
                    fileName = inspectedStaging.fileName,
                    mmprojFileName = inspectedStaging.mmprojFileName
                )
            )

            val finalDir = File(modelsRootDir, folderId)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            refreshInstalledModels()
            setActiveModelInternal(folderId)
            _transferState.value = LlmTransferState.Idle

            val installed = getActiveModel()
                ?: inspectModelDirectory(finalDir, overrideId = folderId)
                ?: throw IllegalStateException("Не удалось проиндексировать импортированную модель")
            Result.success(installed)
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            _transferState.value = LlmTransferState.Idle
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import GGUF files", e)
            stagingDir.deleteRecursively()
            val msg = "Ошибка импорта GGUF: ${e.localizedMessage ?: e.javaClass.simpleName}"
            _transferState.value = LlmTransferState.Error(msg)
            Result.failure(e)
        }
    }

    private suspend fun downloadGgufBundle(
        repoId: String,
        mainRemotePath: String,
        mmprojRemotePath: String?,
        targetFolderId: String,
        displayName: String
    ): Result<InstalledLlmModel> = withContext(Dispatchers.IO) {
        val stagingDir = File(modelsRootDir, ".tmp_$targetFolderId")
        val filesToFetch = buildList {
            add(mainRemotePath)
            if (!mmprojRemotePath.isNullOrBlank()) {
                add(mmprojRemotePath)
            }
        }
        try {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            filesToFetch.forEachIndexed { idx, remotePath ->
                coroutineContext.ensureActive()
                val shortName = remotePath.substringAfterLast('/')
                val destFile = File(stagingDir, shortName)
                val fileUrl = "https://huggingface.co/$repoId/resolve/main/$remotePath"

                downloadFileWithProgress(
                    urlStr = fileUrl,
                    destFile = destFile,
                    modelTitle = displayName,
                    fileName = shortName,
                    fileIndex = idx + 1,
                    totalFiles = filesToFetch.size
                )

                if (!isValidGgufFile(destFile)) {
                    throw IllegalStateException("Скачанный файл $shortName не прошёл проверку формата GGUF")
                }
            }

            writeMetaFile(
                dir = stagingDir,
                meta = StoredLlmMeta(
                    displayName = displayName,
                    sourceRepo = repoId,
                    fileName = mainRemotePath.substringAfterLast('/'),
                    mmprojFileName = mmprojRemotePath?.substringAfterLast('/')
                )
            )

            val finalDir = File(modelsRootDir, targetFolderId)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            refreshInstalledModels()
            setActiveModelInternal(targetFolderId)
            _transferState.value = LlmTransferState.Idle

            val installed = getActiveModel()
                ?: inspectModelDirectory(finalDir, overrideId = targetFolderId)
                ?: throw IllegalStateException("Не удалось проиндексировать скачанную модель")
            Result.success(installed)
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            _transferState.value = LlmTransferState.Idle
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download GGUF bundle $repoId", e)
            stagingDir.deleteRecursively()
            val msg = "Ошибка загрузки модели: ${e.localizedMessage ?: e.javaClass.simpleName}"
            _transferState.value = LlmTransferState.Error(msg)
            Result.failure(e)
        }
    }

    private suspend fun downloadFileWithProgress(
        urlStr: String,
        destFile: File,
        modelTitle: String,
        fileName: String,
        fileIndex: Int,
        totalFiles: Int
    ) {
        val conn = openFollowingRedirects(urlStr)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code при скачивании $fileName")
            }
            val totalBytes = conn.contentLengthLong.coerceAtLeast(0L)
            var downloaded = 0L
            var lastEmitMs = 0L

            _transferState.value = LlmTransferState.Downloading(
                modelTitle = modelTitle,
                fileName = fileName,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
                downloadedBytes = 0L,
                totalBytes = totalBytes
            )

            BufferedInputStream(conn.inputStream, COPY_BUFFER_BYTES).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    var checkedHeader = false
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        if (!checkedHeader) {
                            checkedHeader = true
                            if (!hasGgufMagicBytes(buffer, read)) {
                                throw IllegalStateException("Сервер вернул файл $fileName не в формате GGUF")
                            }
                        }
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 150L) {
                            lastEmitMs = now
                            _transferState.value = LlmTransferState.Downloading(
                                modelTitle = modelTitle,
                                fileName = fileName,
                                fileIndex = fileIndex,
                                totalFiles = totalFiles,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes
                            )
                        }
                    }
                }
            }

            _transferState.value = LlmTransferState.Downloading(
                modelTitle = modelTitle,
                fileName = fileName,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
                downloadedBytes = downloaded,
                totalBytes = if (totalBytes > 0L) totalBytes else downloaded
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun inspectModelDirectory(dir: File, overrideId: String? = null): InstalledLlmModel? {
        if (!dir.exists() || !dir.isDirectory) return null
        val ggufFiles = dir.listFiles()
            ?.filter { it.isFile && it.name.lowercase(Locale.ROOT).endsWith(".gguf") && it.length() > 1024L }
            .orEmpty()
        if (ggufFiles.isEmpty()) return null

        val mmprojFile = ggufFiles.firstOrNull {
            it.name.lowercase(Locale.ROOT).contains("mmproj") && isValidGgufFile(it)
        }
        val mainFile = ggufFiles
            .filter { !it.name.lowercase(Locale.ROOT).contains("mmproj") }
            .maxByOrNull { it.length() }
            ?: return null

        if (!isValidGgufFile(mainFile)) return null

        val metaFile = File(dir, META_FILE_NAME)
        val meta = if (metaFile.exists()) {
            runCatching { gson.fromJson(metaFile.readText(), StoredLlmMeta::class.java) }.getOrNull()
        } else null

        val id = overrideId ?: dir.name
        val displayName = meta?.displayName?.takeIf { it.isNotBlank() }
            ?: mainFile.name.removeSuffix(".gguf")
        val totalSize = mainFile.length() + (mmprojFile?.length() ?: 0L)

        return InstalledLlmModel(
            id = id,
            displayName = displayName,
            directoryPath = dir.absolutePath,
            filePath = mainFile.absolutePath,
            fileName = mainFile.name,
            sizeBytes = totalSize,
            mmprojPath = mmprojFile?.absolutePath,
            mmprojFileName = mmprojFile?.name,
            sourceRepo = meta?.sourceRepo
        )
    }

    private fun pickBestGgufFromRepo(siblings: List<String>): String? {
        val candidates = siblings.filter { path ->
            val lower = path.substringAfterLast('/').lowercase(Locale.ROOT)
            lower.endsWith(".gguf") && !lower.contains("mmproj") && !lower.contains("-00001-of-")
        }
        if (candidates.isEmpty()) return null

        val priorityPatterns = listOf(
            "q4_k_m",
            "q4_k_s",
            "q4_0",
            "iq4_xs",
            "q5_k_m",
            "q3_k_m",
            "q8_0"
        )
        for (pat in priorityPatterns) {
            val match = candidates.firstOrNull {
                it.substringAfterLast('/').lowercase(Locale.ROOT).contains(pat)
            }
            if (match != null) return match
        }
        return candidates.first()
    }

    private fun pickBestMmprojFromRepo(siblings: List<String>): String? {
        val candidates = siblings.filter { path ->
            val lower = path.substringAfterLast('/').lowercase(Locale.ROOT)
            lower.endsWith(".gguf") && lower.contains("mmproj")
        }
        if (candidates.isEmpty()) return null

        val priorityPatterns = listOf("f16", "bf16", "q8_0")
        for (pat in priorityPatterns) {
            val match = candidates.firstOrNull {
                it.substringAfterLast('/').lowercase(Locale.ROOT).contains(pat)
            }
            if (match != null) return match
        }
        return candidates.first()
    }

    private fun fetchTextUrl(urlStr: String): String {
        val conn = openFollowingRedirects(urlStr)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code при обращении к $urlStr")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String, maxRedirects: Int = 8): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 90_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "VoiceNote-Android/1.2")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Пустой заголовок редиректа от $currentUrl")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Слишком много перенаправлений при загрузке $initialUrl")
    }

    private fun hasGgufMagicBytes(buffer: ByteArray, length: Int): Boolean {
        return length >= 4 &&
            buffer[0] == 'G'.code.toByte() &&
            buffer[1] == 'G'.code.toByte() &&
            buffer[2] == 'U'.code.toByte() &&
            buffer[3] == 'F'.code.toByte()
    }

    private fun isValidGgufFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 1024L) return false
        return runCatching {
            val magic = ByteArray(4)
            FileInputStream(file).use { fis ->
                val read = fis.read(magic)
                hasGgufMagicBytes(magic, read)
            }
        }.getOrDefault(false)
    }

    private fun writeMetaFile(dir: File, meta: StoredLlmMeta) {
        runCatching {
            File(dir, META_FILE_NAME).writeText(gson.toJson(meta), Charsets.UTF_8)
        }
    }

    private fun setActiveModelInternal(modelId: String?) {
        _activeModelId.value = modelId
        prefs.edit().apply {
            if (modelId == null) remove(KEY_ACTIVE_LLM_ID)
            else putString(KEY_ACTIVE_LLM_ID, modelId)
        }.apply()
    }

    private fun queryUriInfo(uri: Uri): Pair<String?, Long> {
        return runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    val size = if (!cursor.isNull(1)) cursor.getLong(1) else 0L
                    name to size.coerceAtLeast(0L)
                } else {
                    null to 0L
                }
            } ?: (null to 0L)
        }.getOrDefault(null to 0L)
    }

    private fun sanitizeFolderId(raw: String): String {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "_")
            .trim('_')
        return cleaned.ifBlank { "llm_model" }.take(64)
    }

    private fun uniqueFolderId(base: String): String {
        var candidate = base
        var suffix = 2
        while (File(modelsRootDir, candidate).exists()) {
            candidate = "${base}_$suffix"
            suffix++
        }
        return candidate
    }

    companion object {
        private const val TAG = "LlmModelManager"
        private const val META_FILE_NAME = "llm_meta.json"
        private const val KEY_ACTIVE_LLM_ID = "active_llm_model_id"
        private const val COPY_BUFFER_BYTES = 256 * 1024
    }
}
