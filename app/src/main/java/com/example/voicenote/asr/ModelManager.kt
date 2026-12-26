package com.example.voicenote.asr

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
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

class ModelManager(context: Context) {

    private data class StoredModelMeta(
        val displayName: String? = null,
        val architecture: String? = null,
        val sourceRepo: String? = null,
        val installedCommitSha: String? = null,
        val installedRepoLastModified: String? = null
    )

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val prefs = appContext.getSharedPreferences("asr_model_prefs", Context.MODE_PRIVATE)
    private val modelsRootDir = File(appContext.filesDir, "models").apply { mkdirs() }

    private val _installedModels = MutableStateFlow<List<InstalledAsrModel>>(emptyList())
    val installedModels: StateFlow<List<InstalledAsrModel>> = _installedModels.asStateFlow()

    private val _activeModelId = MutableStateFlow<String?>(prefs.getString(KEY_ACTIVE_MODEL_ID, null))
    val activeModelId: StateFlow<String?> = _activeModelId.asStateFlow()

    private val _transferState = MutableStateFlow<ModelTransferState>(ModelTransferState.Idle)
    val transferState: StateFlow<ModelTransferState> = _transferState.asStateFlow()

    private val _modelsWithUpdates = MutableStateFlow<Set<String>>(
        prefs.getStringSet(KEY_MODELS_WITH_UPDATES, emptySet())?.toSet() ?: emptySet()
    )
    val modelsWithUpdates: StateFlow<Set<String>> = _modelsWithUpdates.asStateFlow()

    private val _lastUpdateCheckMs = MutableStateFlow(prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L))
    val lastUpdateCheckMs: StateFlow<Long> = _lastUpdateCheckMs.asStateFlow()

    private val _isCheckingUpdates = MutableStateFlow(false)
    val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

    suspend fun refreshInstalledModels(): InstalledAsrModel? = withContext(Dispatchers.IO) {
        if (!modelsRootDir.exists()) modelsRootDir.mkdirs()

        val discovered = modelsRootDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.mapNotNull { dir -> inspectModelDirectory(dir) }
            ?.sortedBy { it.displayName.lowercase(Locale.ROOT) }
            ?: emptyList()

        _installedModels.value = discovered

        // Очищаем флаги обновлений для удалённых вручную папок
        val installedIds = discovered.map { it.id }.toSet()
        val filteredUpdates = _modelsWithUpdates.value.intersect(installedIds)
        if (filteredUpdates.size != _modelsWithUpdates.value.size) {
            saveModelsWithUpdates(filteredUpdates)
        }

        val savedId = prefs.getString(KEY_ACTIVE_MODEL_ID, null)
        val active = discovered.firstOrNull { it.id == savedId } ?: discovered.firstOrNull()
        setActiveModelInternal(active?.id)
        active
    }

    fun getActiveModel(): InstalledAsrModel? {
        val currentId = _activeModelId.value
        return _installedModels.value.firstOrNull { it.id == currentId }
    }

    fun selectModel(modelId: String): InstalledAsrModel? {
        val target = _installedModels.value.firstOrNull { it.id == modelId } ?: return null
        setActiveModelInternal(target.id)
        return target
    }

    fun clearTransferError() {
        if (_transferState.value is ModelTransferState.Error) {
            _transferState.value = ModelTransferState.Idle
        }
    }

    suspend fun deleteModel(modelId: String): InstalledAsrModel? = withContext(Dispatchers.IO) {
        val targetDir = File(modelsRootDir, modelId)
        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        saveModelsWithUpdates(_modelsWithUpdates.value - modelId)
        refreshInstalledModels()
    }

    suspend fun checkForUpdatesIfDue(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - _lastUpdateCheckMs.value < UPDATE_CHECK_INTERVAL_MS) {
            return _modelsWithUpdates.value
        }
        return checkForModelUpdates()
    }

    /**
     * Проверяет наличие новых коммитов/весов в репозиториях Hugging Face для установленных моделей.
     */
    suspend fun checkForModelUpdates(): Set<String> = withContext(Dispatchers.IO) {
        if (_isCheckingUpdates.value) return@withContext _modelsWithUpdates.value
        _isCheckingUpdates.value = true
        try {
            if (_installedModels.value.isEmpty()) {
                refreshInstalledModels()
            }
            val models = _installedModels.value
            if (models.isEmpty()) {
                recordLastUpdateCheck(System.currentTimeMillis())
                saveModelsWithUpdates(emptySet())
                return@withContext emptySet()
            }

            val updatedSet = _modelsWithUpdates.value.toMutableSet()
            var anyNetworkSuccess = false
            var checkedAnyRemote = false

            for (model in models) {
                coroutineContext.ensureActive()
                val repoId = model.sourceRepo
                    ?: AsrModelPresets.presets.firstOrNull { it.id == model.id }?.repoId
                if (repoId.isNullOrBlank()) continue
                checkedAnyRemote = true

                runCatching {
                    val apiUrl = "https://huggingface.co/api/models/$repoId"
                    val json = fetchTextUrl(apiUrl)
                    val obj = JsonParser.parseString(json).asJsonObject
                    val remoteSha = obj.get("sha")?.takeIf { !it.isJsonNull }?.asString
                    val remoteLastModified = obj.get("lastModified")?.takeIf { !it.isJsonNull }?.asString
                    anyNetworkSuccess = true

                    val dir = File(model.directoryPath)
                    val metaFile = File(dir, META_FILE_NAME)
                    val existingMeta = if (metaFile.exists()) {
                        runCatching { gson.fromJson(metaFile.readText(), StoredModelMeta::class.java) }.getOrNull()
                    } else null

                    val localSha = existingMeta?.installedCommitSha
                    if (!localSha.isNullOrBlank()) {
                        if (!remoteSha.isNullOrBlank() && remoteSha != localSha) {
                            updatedSet += model.id
                        } else {
                            updatedSet -= model.id
                        }
                    } else {
                        // Миграция для моделей, скачанных до появления трекинга SHA коммита
                        val remoteModifiedMs = parseIsoTimestampMs(remoteLastModified)
                        val localEncoderModifiedMs = File(model.encoderPath).lastModified()
                        if (remoteModifiedMs != null && remoteModifiedMs > localEncoderModifiedMs + 60_000L) {
                            updatedSet += model.id
                        } else {
                            updatedSet -= model.id
                            if (!remoteSha.isNullOrBlank()) {
                                writeMetaFile(
                                    dir = dir,
                                    meta = (existingMeta ?: StoredModelMeta(displayName = model.displayName)).copy(
                                        sourceRepo = repoId,
                                        installedCommitSha = remoteSha,
                                        installedRepoLastModified = remoteLastModified
                                    )
                                )
                            }
                        }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Update check skipped for ${model.id} ($repoId): ${err.message}")
                }
            }

            if (!checkedAnyRemote || anyNetworkSuccess) {
                recordLastUpdateCheck(System.currentTimeMillis())
                saveModelsWithUpdates(updatedSet)
            }
            _modelsWithUpdates.value
        } finally {
            _isCheckingUpdates.value = false
        }
    }

    suspend fun downloadPreset(preset: HuggingFacePreset): Result<InstalledAsrModel> {
        return downloadFromHuggingFace(
            repoId = preset.repoId,
            subDirPrefix = preset.subDirPrefix,
            targetFolderId = preset.id,
            displayName = preset.title,
            architectureHint = preset.architectureHint
        )
    }

    suspend fun downloadCustomHuggingFaceRepo(rawInput: String): Result<InstalledAsrModel> {
        val cleaned = rawInput.trim()
            .removePrefix("https://huggingface.co/")
            .removePrefix("http://huggingface.co/")
            .trim('/')
        val parts = cleaned.split("/")
        if (parts.size < 2) {
            val msg = "Укажите репозиторий в формате автор/модель (например, Altushkins/GigaAM-v4-onnx)"
            _transferState.value = ModelTransferState.Error(msg)
            return Result.failure(IllegalArgumentException(msg))
        }
        val repoId = "${parts[0]}/${parts[1]}"
        val subDir = if (parts.size > 4 && (parts[2] == "tree" || parts[2] == "blob")) {
            parts.drop(4).joinToString("/").let { if (it.isNotEmpty()) "$it/" else "" }
        } else if (parts.size > 2) {
            parts.drop(2).joinToString("/").let { if (it.isNotEmpty()) "$it/" else "" }
        } else {
            ""
        }
        val folderId = sanitizeFolderId(repoId.replace("/", "_") + if (subDir.isNotEmpty()) "_${subDir.trim('/')}" else "")
        val title = if (subDir.isNotEmpty()) "${parts[1]} (${subDir.trim('/')})" else parts[1]
        return downloadFromHuggingFace(
            repoId = repoId,
            subDirPrefix = subDir,
            targetFolderId = folderId,
            displayName = title,
            architectureHint = null
        )
    }

    suspend fun downloadFromHuggingFace(
        repoId: String,
        subDirPrefix: String = "",
        targetFolderId: String = sanitizeFolderId(repoId),
        displayName: String = repoId,
        architectureHint: AsrArchitecture? = null
    ): Result<InstalledAsrModel> = withContext(Dispatchers.IO) {
        val stagingDir = File(modelsRootDir, ".tmp_$targetFolderId")
        try {
            _transferState.value = ModelTransferState.FetchingManifest(repoId)
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            val apiUrl = "https://huggingface.co/api/models/$repoId"
            val manifestJson = fetchTextUrl(apiUrl)
            val rootObj = JsonParser.parseString(manifestJson).asJsonObject
            val remoteSha = rootObj.get("sha")?.takeIf { !it.isJsonNull }?.asString
            val remoteLastModified = rootObj.get("lastModified")?.takeIf { !it.isJsonNull }?.asString
            val siblings = rootObj.getAsJsonArray("siblings")
                ?.mapNotNull { it.asJsonObject.get("rfilename")?.asString }
                ?: emptyList()

            val scopedFiles = if (subDirPrefix.isNotBlank()) {
                siblings.filter { it.startsWith(subDirPrefix) }
            } else {
                siblings
            }

            val filesToDownload = selectModelFilesFromRepo(scopedFiles)
            if (filesToDownload.isEmpty()) {
                throw IllegalStateException("В репозитории $repoId не найдены совместимые ONNX-файлы и tokens.txt")
            }

            filesToDownload.forEachIndexed { index, rfilename ->
                coroutineContext.ensureActive()
                val shortName = rfilename.substringAfterLast('/')
                val destFile = File(stagingDir, shortName)
                val fileUrl = "https://huggingface.co/$repoId/resolve/main/$rfilename"
                downloadFileWithProgress(
                    urlStr = fileUrl,
                    destFile = destFile,
                    modelTitle = displayName,
                    currentFileName = shortName,
                    fileIndex = index + 1,
                    totalFiles = filesToDownload.size
                )
            }

            writeMetaFile(
                dir = stagingDir,
                meta = StoredModelMeta(
                    displayName = displayName,
                    architecture = architectureHint?.name,
                    sourceRepo = repoId,
                    installedCommitSha = remoteSha,
                    installedRepoLastModified = remoteLastModified
                )
            )

            val verified = inspectModelDirectory(stagingDir, overrideId = targetFolderId)
                ?: throw IllegalStateException("Скачанные файлы не прошли проверку структуры модели")

            val finalDir = File(modelsRootDir, targetFolderId)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            saveModelsWithUpdates(_modelsWithUpdates.value - targetFolderId)
            refreshInstalledModels()
            setActiveModelInternal(targetFolderId)
            _transferState.value = ModelTransferState.Idle

            val installed = getActiveModel() ?: verified.copy(directoryPath = finalDir.absolutePath)
            Result.success(installed)
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            _transferState.value = ModelTransferState.Idle
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download model from $repoId", e)
            stagingDir.deleteRecursively()
            val errMsg = "Ошибка загрузки модели: ${e.localizedMessage ?: e.javaClass.simpleName}"
            _transferState.value = ModelTransferState.Error(errMsg)
            Result.failure(e)
        }
    }

    suspend fun importFromZipUri(uri: Uri): Result<InstalledAsrModel> = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(uri)?.substringBeforeLast('.') ?: "imported_model"
        val folderId = uniqueFolderId(sanitizeFolderId(rawName))
        val stagingDir = File(modelsRootDir, ".tmp_$folderId")
        try {
            _transferState.value = ModelTransferState.Importing("Распаковка архива $rawName...")
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            val canonicalStaging = stagingDir.canonicalPath + File.separator
            val inputStream = appContext.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Не удалось открыть выбранный ZIP-файл")

            inputStream.use { raw ->
                ZipInputStream(BufferedInputStream(raw)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        coroutineContext.ensureActive()
                        if (!entry.isDirectory) {
                            val lower = entry.name.lowercase(Locale.ROOT)
                            val allowed = lower.endsWith(".onnx") ||
                                lower.endsWith(".onnx.data") ||
                                lower.endsWith(".txt") ||
                                lower.endsWith(".vocab") ||
                                lower.endsWith("model_meta.json")
                            if (allowed) {
                                val cleanName = File(entry.name).name
                                val outFile = File(stagingDir, cleanName)
                                if (!outFile.canonicalPath.startsWith(canonicalStaging)) {
                                    throw SecurityException("Некорректный путь внутри архива: ${entry.name}")
                                }
                                FileOutputStream(outFile).use { fos ->
                                    zis.copyTo(fos, bufferSize = 64 * 1024)
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            if (!File(stagingDir, META_FILE_NAME).exists()) {
                writeMetaFile(
                    dir = stagingDir,
                    meta = StoredModelMeta(displayName = rawName)
                )
            }

            val verified = inspectModelDirectory(stagingDir, overrideId = folderId)
                ?: throw IllegalStateException(
                    "В архиве не найден полный набор файлов модели (нужны tokens.txt и файлы .onnx)"
                )

            val finalDir = File(modelsRootDir, folderId)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            refreshInstalledModels()
            setActiveModelInternal(folderId)
            _transferState.value = ModelTransferState.Idle

            val installed = getActiveModel() ?: verified
            Result.success(installed)
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            _transferState.value = ModelTransferState.Idle
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import ZIP model", e)
            stagingDir.deleteRecursively()
            val msg = "Ошибка импорта архива: ${e.localizedMessage ?: e.javaClass.simpleName}"
            _transferState.value = ModelTransferState.Error(msg)
            Result.failure(e)
        }
    }

    suspend fun importFromMultipleFiles(uris: List<Uri>): Result<InstalledAsrModel> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Файлы не выбраны"))
        }
        val folderId = uniqueFolderId("custom_model_${System.currentTimeMillis() / 1000}")
        val stagingDir = File(modelsRootDir, ".tmp_$folderId")
        try {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            uris.forEachIndexed { idx, uri ->
                coroutineContext.ensureActive()
                val fileName = queryDisplayName(uri) ?: "file_$idx"
                _transferState.value = ModelTransferState.Importing(
                    "Копирование $fileName (${idx + 1}/${uris.size})..."
                )
                val outFile = File(stagingDir, File(fileName).name)
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Не удалось прочитать файл $fileName")
                input.use { src ->
                    FileOutputStream(outFile).use { dst ->
                        src.copyTo(dst, bufferSize = 64 * 1024)
                    }
                }
            }

            val autoTitle = guessDisplayNameFromFiles(stagingDir, folderId)
            writeMetaFile(
                dir = stagingDir,
                meta = StoredModelMeta(displayName = autoTitle)
            )

            val verified = inspectModelDirectory(stagingDir, overrideId = folderId)
                ?: throw IllegalStateException(
                    "Выбран неполный набор файлов. Выберите вместе tokens.txt и ONNX-файлы модели (encoder, decoder, joiner или model.onnx)."
                )

            val finalDir = File(modelsRootDir, folderId)
            if (!stagingDir.renameTo(finalDir)) {
                stagingDir.copyRecursively(finalDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            refreshInstalledModels()
            setActiveModelInternal(folderId)
            _transferState.value = ModelTransferState.Idle

            val installed = getActiveModel() ?: verified
            Result.success(installed)
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            _transferState.value = ModelTransferState.Idle
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import model files", e)
            stagingDir.deleteRecursively()
            val msg = "Ошибка импорта файлов: ${e.localizedMessage ?: e.javaClass.simpleName}"
            _transferState.value = ModelTransferState.Error(msg)
            Result.failure(e)
        }
    }

    private fun selectModelFilesFromRepo(allPaths: List<String>): List<String> {
        if (allPaths.isEmpty()) return emptyList()

        val byParent = allPaths.groupBy { path ->
            if (path.contains('/')) path.substringBeforeLast('/') else ""
        }

        val candidateDirs = byParent.entries.sortedByDescending { (dir, files) ->
            val hasTokens = files.any { it.lowercase(Locale.ROOT).endsWith("tokens.txt") }
            val hasJoiner = files.any {
                val n = it.substringAfterLast('/').lowercase(Locale.ROOT)
                n.endsWith(".onnx") && (n.contains("joiner") || n.contains("joint"))
            }
            val isRnntNamed = dir.lowercase(Locale.ROOT).contains("rnnt")
            (if (hasTokens) 100 else 0) + (if (hasJoiner) 50 else 0) + (if (isRnntNamed) 20 else 0)
        }

        for ((_, files) in candidateDirs) {
            val tokens = files.firstOrNull {
                it.substringAfterLast('/').lowercase(Locale.ROOT).contains("tokens") &&
                    it.lowercase(Locale.ROOT).endsWith(".txt")
            } ?: continue

            val onnxFiles = files.filter { it.lowercase(Locale.ROOT).endsWith(".onnx") }
            if (onnxFiles.isEmpty()) continue

            val encoder = pickBestOnnx(onnxFiles) { it.contains("encoder") }
            val decoder = pickBestOnnx(onnxFiles) { it.contains("decoder") }
            val joiner = pickBestOnnx(onnxFiles) { it.contains("joiner") || it.contains("joint") }

            val chosen = mutableListOf<String>()
            if (encoder != null && decoder != null && joiner != null) {
                chosen += listOf(encoder, decoder, joiner, tokens)
            } else if (encoder != null && decoder != null) {
                chosen += listOf(encoder, decoder, tokens)
            } else {
                val ctcModel = pickBestOnnx(onnxFiles) { it.contains("model") }
                    ?: pickBestOnnx(onnxFiles) { true }
                if (ctcModel != null) {
                    chosen += listOf(ctcModel, tokens)
                }
            }

            if (chosen.isNotEmpty()) {
                val extras = chosen.mapNotNull { selected ->
                    val dataCandidate = "$selected.data"
                    files.firstOrNull { it == dataCandidate }
                }
                return chosen + extras
            }
        }
        return emptyList()
    }

    private fun pickBestOnnx(onnxPaths: List<String>, predicate: (String) -> Boolean): String? {
        val matching = onnxPaths.filter { predicate(it.substringAfterLast('/').lowercase(Locale.ROOT)) }
        if (matching.isEmpty()) return null
        return matching.firstOrNull { it.lowercase(Locale.ROOT).endsWith(".int8.onnx") }
            ?: matching.first()
    }

    private fun inspectModelDirectory(dir: File, overrideId: String? = null): InstalledAsrModel? {
        if (!dir.exists() || !dir.isDirectory) return null

        val allFiles = dir.walkTopDown().maxDepth(3).filter { it.isFile && it.length() > 0L }.toList()
        if (allFiles.isEmpty()) return null

        val tokensFile = allFiles.firstOrNull {
            val lower = it.name.lowercase(Locale.ROOT)
            lower.endsWith(".txt") && lower.contains("tokens")
        } ?: return null

        val onnxFiles = allFiles.filter { it.name.lowercase(Locale.ROOT).endsWith(".onnx") }
        if (onnxFiles.isEmpty()) return null

        val metaFile = File(dir, META_FILE_NAME)
        val meta = if (metaFile.exists()) {
            runCatching { gson.fromJson(metaFile.readText(), StoredModelMeta::class.java) }.getOrNull()
        } else null

        val metaArch = meta?.architecture?.let {
            runCatching { AsrArchitecture.valueOf(it) }.getOrNull()
        }

        val encoder = pickBestLocalOnnx(onnxFiles) { it.contains("encoder") }
        val decoder = pickBestLocalOnnx(onnxFiles) { it.contains("decoder") }
        val joiner = pickBestLocalOnnx(onnxFiles) { it.contains("joiner") || it.contains("joint") }

        val id = overrideId ?: dir.name
        val combinedHints = listOfNotNull(id, meta?.displayName, meta?.sourceRepo)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        val looksLikeWhisper = combinedHints.contains("whisper")
        val looksLikeGenericZipformer = combinedHints.contains("zipformer") && !combinedHints.contains("giga")

        val architecture: AsrArchitecture
        val primaryEncoder: File
        var primaryDecoder: File? = null
        var primaryJoiner: File? = null

        if (encoder != null && decoder != null && joiner != null) {
            primaryEncoder = encoder
            primaryDecoder = decoder
            primaryJoiner = joiner
            architecture = metaArch ?: if (looksLikeGenericZipformer) {
                AsrArchitecture.TRANSDUCER_GENERIC
            } else {
                AsrArchitecture.NEMO_TRANSDUCER_GIGAAM
            }
        } else if (encoder != null && decoder != null && (metaArch == AsrArchitecture.WHISPER || looksLikeWhisper)) {
            primaryEncoder = encoder
            primaryDecoder = decoder
            architecture = AsrArchitecture.WHISPER
        } else if (encoder != null && decoder != null) {
            primaryEncoder = encoder
            primaryDecoder = decoder
            architecture = metaArch ?: AsrArchitecture.WHISPER
        } else {
            val singleModel = pickBestLocalOnnx(onnxFiles) { it.contains("model") } ?: onnxFiles.first()
            primaryEncoder = singleModel
            architecture = metaArch ?: AsrArchitecture.NEMO_CTC_GIGAAM
        }

        val totalSize = allFiles.sumOf { it.length() }
        val displayName = meta?.displayName?.takeIf { it.isNotBlank() } ?: id
        val resolvedRepo = meta?.sourceRepo
            ?: AsrModelPresets.presets.firstOrNull { it.id == id }?.repoId

        return InstalledAsrModel(
            id = id,
            displayName = displayName,
            architecture = architecture,
            directoryPath = dir.absolutePath,
            encoderPath = primaryEncoder.absolutePath,
            decoderPath = primaryDecoder?.absolutePath,
            joinerPath = primaryJoiner?.absolutePath,
            tokensPath = tokensFile.absolutePath,
            totalSizeBytes = totalSize,
            sourceRepo = resolvedRepo
        )
    }

    private fun pickBestLocalOnnx(files: List<File>, predicate: (String) -> Boolean): File? {
        val matching = files.filter { predicate(it.name.lowercase(Locale.ROOT)) }
        if (matching.isEmpty()) return null
        return matching.firstOrNull { it.name.lowercase(Locale.ROOT).endsWith(".int8.onnx") }
            ?: matching.first()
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

    private suspend fun downloadFileWithProgress(
        urlStr: String,
        destFile: File,
        modelTitle: String,
        currentFileName: String,
        fileIndex: Int,
        totalFiles: Int
    ) {
        val conn = openFollowingRedirects(urlStr)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code при скачивании $currentFileName")
            }
            val totalBytes = conn.contentLengthLong.coerceAtLeast(0L)
            var downloaded = 0L
            var lastEmitMs = 0L

            _transferState.value = ModelTransferState.Downloading(
                modelTitle = modelTitle,
                currentFileName = currentFileName,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
                downloadedBytes = 0L,
                totalBytes = totalBytes
            )

            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 120L) {
                            lastEmitMs = now
                            _transferState.value = ModelTransferState.Downloading(
                                modelTitle = modelTitle,
                                currentFileName = currentFileName,
                                fileIndex = fileIndex,
                                totalFiles = totalFiles,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes
                            )
                        }
                    }
                }
            }

            _transferState.value = ModelTransferState.Downloading(
                modelTitle = modelTitle,
                currentFileName = currentFileName,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
                downloadedBytes = downloaded,
                totalBytes = if (totalBytes > 0L) totalBytes else downloaded
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String, maxRedirects: Int = 6): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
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

    private fun parseIsoTimestampMs(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                sdf.parse(iso)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun saveModelsWithUpdates(ids: Set<String>) {
        _modelsWithUpdates.value = ids
        prefs.edit().putStringSet(KEY_MODELS_WITH_UPDATES, ids).apply()
    }

    private fun recordLastUpdateCheck(timestampMs: Long) {
        _lastUpdateCheckMs.value = timestampMs
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, timestampMs).apply()
    }

    private fun writeMetaFile(dir: File, meta: StoredModelMeta) {
        runCatching {
            File(dir, META_FILE_NAME).writeText(gson.toJson(meta), Charsets.UTF_8)
        }
    }

    private fun setActiveModelInternal(modelId: String?) {
        _activeModelId.value = modelId
        prefs.edit().apply {
            if (modelId == null) remove(KEY_ACTIVE_MODEL_ID)
            else putString(KEY_ACTIVE_MODEL_ID, modelId)
        }.apply()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private fun guessDisplayNameFromFiles(dir: File, fallback: String): String {
        val names = dir.listFiles()?.map { it.name.lowercase(Locale.ROOT) }.orEmpty()
        return when {
            names.any { it.contains("giga") } -> "GigaAM (локальный импорт)"
            names.any { it.contains("whisper") } -> "Whisper (локальный импорт)"
            names.any { it.contains("joiner") } -> "RNN-T модель ($fallback)"
            else -> "Локальная ONNX модель ($fallback)"
        }
    }

    private fun sanitizeFolderId(raw: String): String {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "_")
            .trim('_')
        return cleaned.ifBlank { "asr_model" }.take(64)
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
        private const val TAG = "ModelManager"
        private const val KEY_ACTIVE_MODEL_ID = "active_asr_model_id"
        private const val KEY_MODELS_WITH_UPDATES = "models_with_updates"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_model_update_check_ms"
        private const val META_FILE_NAME = "model_meta.json"
        const val UPDATE_CHECK_INTERVAL_MS = 3L * 24L * 60L * 60L * 1000L
    }
}
