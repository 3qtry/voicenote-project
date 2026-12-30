package com.example.voicenote.update

import android.content.Context
import android.os.Build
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
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long = 0L,
    val publishedAt: String? = null
) {
    fun formattedSize(): String? {
        if (apkSizeBytes <= 0L) return null
        val mb = apkSizeBytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f МБ", mb)
    }
}

sealed interface AppUpdateDownloadState {
    data object Idle : AppUpdateDownloadState
    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : AppUpdateDownloadState {
        val progressFraction: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }
    }
    data class ReadyToInstall(val apkFile: File) : AppUpdateDownloadState
    data class Error(val message: String) : AppUpdateDownloadState
}

enum class AppUpdateCheckOutcome {
    UPDATE_AVAILABLE,
    UP_TO_DATE,
    FAILED
}

/**
 * Проверяет новые релизы VoiceNote на GitHub (3qtry/voicenote-project),
 * хранит состояние скрытия модального окна пользователем и скачивает APK для установки.
 */
class AppUpdateManager(context: Context) {

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val updatesCacheDir = File(appContext.cacheDir, "updates").apply { mkdirs() }

    val currentVersionName: String = readInstalledVersionName(appContext)

    private val _availableUpdate = MutableStateFlow<AppReleaseInfo?>(loadCachedUpdateIfStillNewer())
    val availableUpdate: StateFlow<AppReleaseInfo?> = _availableUpdate.asStateFlow()

    private val _dismissedTag = MutableStateFlow<String?>(prefs.getString(KEY_DISMISSED_TAG, null))
    val dismissedTag: StateFlow<String?> = _dismissedTag.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _downloadState = MutableStateFlow<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
    val downloadState: StateFlow<AppUpdateDownloadState> = _downloadState.asStateFlow()

    suspend fun checkForAppUpdateIfDue(): AppUpdateCheckOutcome {
        val now = System.currentTimeMillis()
        val lastCheckMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (now - lastCheckMs < AUTO_CHECK_INTERVAL_MS) {
            return if (_availableUpdate.value != null) {
                AppUpdateCheckOutcome.UPDATE_AVAILABLE
            } else {
                AppUpdateCheckOutcome.UP_TO_DATE
            }
        }
        return checkForAppUpdate()
    }

    suspend fun checkForAppUpdate(): AppUpdateCheckOutcome = withContext(Dispatchers.IO) {
        if (_isCheckingUpdate.value) {
            return@withContext if (_availableUpdate.value != null) {
                AppUpdateCheckOutcome.UPDATE_AVAILABLE
            } else {
                AppUpdateCheckOutcome.UP_TO_DATE
            }
        }
        _isCheckingUpdate.value = true
        try {
            val response = fetchLatestReleaseJson()
            if (response.notFound) {
                // Релизов в репозитории ещё нет
                prefs.edit()
                    .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                    .remove(KEY_CACHED_RELEASE_JSON)
                    .apply()
                _availableUpdate.value = null
                return@withContext AppUpdateCheckOutcome.UP_TO_DATE
            }
            val body = response.body ?: return@withContext AppUpdateCheckOutcome.FAILED

            val parsed = parseLatestReleaseJson(
                json = body,
                supportedAbis = Build.SUPPORTED_ABIS.toList()
            )
            prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()

            if (parsed != null && isRemoteVersionNewer(currentVersionName, parsed.versionName)) {
                saveCachedUpdate(parsed)
                _availableUpdate.value = parsed
                AppUpdateCheckOutcome.UPDATE_AVAILABLE
            } else {
                clearCachedUpdate()
                _availableUpdate.value = null
                AppUpdateCheckOutcome.UP_TO_DATE
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "GitHub app update check failed: ${e.message}")
            AppUpdateCheckOutcome.FAILED
        } finally {
            _isCheckingUpdate.value = false
        }
    }

    fun dismissUpdateDialogForCurrentRelease() {
        val tag = _availableUpdate.value?.tagName ?: return
        _dismissedTag.value = tag
        prefs.edit().putString(KEY_DISMISSED_TAG, tag).apply()
    }

    fun clearDownloadState() {
        if (_downloadState.value !is AppUpdateDownloadState.Downloading) {
            _downloadState.value = AppUpdateDownloadState.Idle
        }
    }

    suspend fun downloadUpdateApk(release: AppReleaseInfo): Result<File> = withContext(Dispatchers.IO) {
        val downloadUrl = release.apkDownloadUrl
        if (downloadUrl.isNullOrBlank()) {
            val err = IllegalStateException("В этом релизе нет прикреплённого APK-файла.")
            _downloadState.value = AppUpdateDownloadState.Error(err.message ?: "APK не найден")
            return@withContext Result.failure(err)
        }

        if (!updatesCacheDir.exists()) updatesCacheDir.mkdirs()
        val safeTag = release.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(updatesCacheDir, "VoiceNote_$safeTag.apk")
        val tempFile = File(updatesCacheDir, "VoiceNote_$safeTag.apk.part")

        // Если этот APK уже скачан полностью, сразу переходим к установке
        if (targetFile.exists() && targetFile.length() > 1024L &&
            (release.apkSizeBytes <= 0L || targetFile.length() == release.apkSizeBytes)
        ) {
            _downloadState.value = AppUpdateDownloadState.ReadyToInstall(targetFile)
            return@withContext Result.success(targetFile)
        }

        // Очищаем старые кэшированные APK
        updatesCacheDir.listFiles()?.forEach { f ->
            if (f.name != targetFile.name) {
                runCatching { f.delete() }
            }
        }
        if (tempFile.exists()) tempFile.delete()

        _downloadState.value = AppUpdateDownloadState.Downloading(0L, release.apkSizeBytes)

        try {
            downloadFileFollowingRedirects(
                initialUrl = downloadUrl,
                destFile = tempFile,
                expectedSizeBytes = release.apkSizeBytes,
                onProgress = { downloaded, total ->
                    _downloadState.value = AppUpdateDownloadState.Downloading(downloaded, total)
                }
            )

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            _downloadState.value = AppUpdateDownloadState.ReadyToInstall(targetFile)
            Result.success(targetFile)
        } catch (ce: CancellationException) {
            runCatching { tempFile.delete() }
            _downloadState.value = AppUpdateDownloadState.Idle
            throw ce
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            val msg = "Не удалось скачать обновление: ${e.localizedMessage ?: "ошибка сети"}"
            Log.e(TAG, msg, e)
            _downloadState.value = AppUpdateDownloadState.Error(msg)
            Result.failure(e)
        }
    }

    private data class HttpTextResponse(
        val body: String?,
        val notFound: Boolean = false
    )

    private fun fetchLatestReleaseJson(): HttpTextResponse {
        val conn = (URL(LATEST_RELEASE_API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            val code = conn.responseCode
            when (code) {
                HttpURLConnection.HTTP_NOT_FOUND -> HttpTextResponse(body = null, notFound = true)
                in 200..299 -> HttpTextResponse(
                    body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                )
                else -> {
                    Log.w(TAG, "GitHub API returned HTTP $code")
                    HttpTextResponse(body = null)
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun downloadFileFollowingRedirects(
        initialUrl: String,
        destFile: File,
        expectedSizeBytes: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        var currentUrl = initialUrl
        var redirects = 0
        var conn: HttpURLConnection? = null

        try {
            while (true) {
                coroutineContext.ensureActive()
                conn?.disconnect()
                val nextConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/octet-stream")
                }
                conn = nextConn
                val code = nextConn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = nextConn.getHeaderField("Location")
                        ?: throw IllegalStateException("Перенаправление без адреса Location")
                    redirects++
                    if (redirects > 6) throw IllegalStateException("Слишком много перенаправлений")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code при загрузке APK")
                }

                val contentLen = nextConn.contentLengthLong.takeIf { it > 0L } ?: expectedSizeBytes
                var downloaded = 0L
                var lastEmitMs = 0L

                BufferedInputStream(nextConn.inputStream, 64 * 1024).use { input ->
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
                                onProgress(downloaded, contentLen)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, contentLen)
                break
            }
        } finally {
            conn?.disconnect()
        }
    }

    private fun loadCachedUpdateIfStillNewer(): AppReleaseInfo? {
        val raw = prefs.getString(KEY_CACHED_RELEASE_JSON, null) ?: return null
        val cached = runCatching { gson.fromJson(raw, AppReleaseInfo::class.java) }.getOrNull()
            ?: return null
        return if (isRemoteVersionNewer(currentVersionName, cached.versionName)) {
            cached
        } else {
            clearCachedUpdate()
            null
        }
    }

    private fun saveCachedUpdate(info: AppReleaseInfo) {
        prefs.edit().putString(KEY_CACHED_RELEASE_JSON, gson.toJson(info)).apply()
    }

    private fun clearCachedUpdate() {
        prefs.edit().remove(KEY_CACHED_RELEASE_JSON).apply()
    }

    companion object {
        private const val TAG = "AppUpdateManager"
        const val GITHUB_OWNER = "3qtry"
        const val GITHUB_REPO = "voicenote-project"
        const val RELEASES_PAGE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"
        private const val LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        private const val USER_AGENT = "VoiceNote-Android-Updater"

        private const val PREFS_NAME = "app_update_prefs"
        private const val KEY_LAST_CHECK_MS = "last_app_update_check_ms"
        private const val KEY_CACHED_RELEASE_JSON = "cached_app_release_json"
        private const val KEY_DISMISSED_TAG = "dismissed_app_release_tag"

        // Автопроверка при старте не чаще раза в 6 часов (лимит GitHub API — 60 запросов/час)
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

        private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

        internal fun readInstalledVersionName(context: Context): String {
            return runCatching {
                @Suppress("DEPRECATION")
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                info.versionName?.takeIf { it.isNotBlank() } ?: "1.0"
            }.getOrDefault("1.0")
        }

        internal fun normalizeVersion(raw: String): String {
            return raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .trim()
        }

        /**
         * Извлекает числовые сегменты версии (например, "v1.4.2-rc1" -> [1, 4, 2]).
         */
        internal fun parseVersionParts(raw: String): List<Int> {
            val cleaned = normalizeVersion(raw)
                .substringBefore('-')
                .substringBefore('+')
            if (cleaned.isBlank()) return emptyList()
            return cleaned.split(".")
                .mapNotNull { part -> part.trim().takeWhile { it.isDigit() }.toIntOrNull() }
        }

        /**
         * Возвращает true, если [remoteVersion] строго новее [localVersion].
         */
        fun isRemoteVersionNewer(localVersion: String, remoteVersion: String): Boolean {
            val localParts = parseVersionParts(localVersion)
            val remoteParts = parseVersionParts(remoteVersion)
            if (localParts.isEmpty() || remoteParts.isEmpty()) return false

            val maxLen = maxOf(localParts.size, remoteParts.size)
            for (i in 0 until maxLen) {
                val l = localParts.getOrElse(i) { 0 }
                val r = remoteParts.getOrElse(i) { 0 }
                if (r != l) return r > l
            }
            return false
        }

        /**
         * Парсит JSON ответа GitHub `/releases/latest` и выбирает наиболее подходящий `.apk` asset.
         */
        internal fun parseLatestReleaseJson(
            json: String,
            supportedAbis: List<String> = emptyList()
        ): AppReleaseInfo? {
            val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
                ?: return null
            if (root.get("draft")?.takeIf { !it.isJsonNull }?.asBoolean == true) return null
            if (root.get("prerelease")?.takeIf { !it.isJsonNull }?.asBoolean == true) return null

            val tagName = root.get("tag_name")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return null
            val versionName = normalizeVersion(tagName)
            if (parseVersionParts(versionName).isEmpty()) return null

            val name = root.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "VoiceNote $tagName"
            val body = root.get("body")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val htmlUrl = root.get("html_url")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: RELEASES_PAGE_URL
            val publishedAt = root.get("published_at")?.takeIf { !it.isJsonNull }?.asString?.trim()

            data class ApkAsset(val name: String, val url: String, val size: Long)

            val apkAssets = mutableListOf<ApkAsset>()
            val assetsArr = root.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
            assetsArr?.forEach { elem ->
                if (!elem.isJsonObject) return@forEach
                val obj = elem.asJsonObject
                val assetName = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val dlUrl = obj.get("browser_download_url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val size = obj.get("size")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                if (assetName.lowercase(Locale.ROOT).endsWith(".apk") && dlUrl.startsWith("https://")) {
                    apkAssets += ApkAsset(assetName, dlUrl, size)
                }
            }

            val chosenApk = selectBestApkAsset(apkAssets, supportedAbis) { it.name }

            return AppReleaseInfo(
                tagName = tagName,
                versionName = versionName,
                title = name,
                releaseNotes = body,
                htmlUrl = htmlUrl,
                apkDownloadUrl = chosenApk?.url,
                apkFileName = chosenApk?.name,
                apkSizeBytes = chosenApk?.size ?: 0L,
                publishedAt = publishedAt
            )
        }

        private fun <T> selectBestApkAsset(
            assets: List<T>,
            supportedAbis: List<String>,
            nameSelector: (T) -> String
        ): T? {
            if (assets.isEmpty()) return null
            if (assets.size == 1) return assets.first()

            for (abi in supportedAbis) {
                val abiLower = abi.lowercase(Locale.ROOT)
                val exact = assets.firstOrNull { nameSelector(it).lowercase(Locale.ROOT).contains(abiLower) }
                if (exact != null) return exact
            }
            val universal = assets.firstOrNull { asset ->
                val lower = nameSelector(asset).lowercase(Locale.ROOT)
                lower.contains("universal") || KNOWN_ABIS.none { lower.contains(it) }
            }
            return universal ?: assets.first()
        }

        /**
         * Очищает Markdown-разметку GitHub Release Notes для аккуратного чтения в модальном окне.
         */
        fun formatReleaseNotesForDisplay(rawMarkdown: String): String {
            if (rawMarkdown.isBlank()) return ""
            return rawMarkdown
                .replace("\r\n", "\n")
                .lineSequence()
                .map { it.trimEnd() }
                .filterNot { it.trim().matches(Regex("^[-*_]{3,}$")) }
                .map { line ->
                    val trimmed = line.trimStart()
                    when {
                        trimmed.startsWith("### ") -> trimmed.removePrefix("### ").trim()
                        trimmed.startsWith("## ") -> trimmed.removePrefix("## ").trim()
                        trimmed.startsWith("# ") -> trimmed.removePrefix("# ").trim()
                        trimmed.startsWith("- ") -> "• " + trimmed.removePrefix("- ")
                        trimmed.startsWith("* ") -> "• " + trimmed.removePrefix("* ")
                        else -> line
                    }
                        .replace("**", "")
                        .replace("__", "")
                        .replace("`", "")
                }
                .joinToString("\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
        }
    }
}
