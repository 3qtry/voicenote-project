package com.example.voicenote.viewmodel

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.voicenote.VoiceNoteApp
import com.example.voicenote.asr.AsrModelPresets
import com.example.voicenote.asr.EngineState
import com.example.voicenote.asr.HuggingFacePreset
import com.example.voicenote.asr.InstalledAsrModel
import com.example.voicenote.asr.ModelTransferState
import com.example.voicenote.asr.SherpaAsrEngine
import com.example.voicenote.audio.AudioPlaybackState
import com.example.voicenote.audio.NoteAudioPlayer
import com.example.voicenote.audio.WavStreamReader
import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.llm.InstalledLlmModel
import com.example.voicenote.llm.LlmHuggingFacePreset
import com.example.voicenote.llm.LlmTransferState
import com.example.voicenote.llm.SummaryStyle
import com.example.voicenote.service.RecordingService
import com.example.voicenote.service.TranscriptionWorkItem
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionDto
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.sync.AccountSessionState
import com.example.voicenote.sync.AudioTransferState
import com.example.voicenote.sync.LogoutLocalDataPolicy
import com.example.voicenote.sync.ServerCheckStatus
import com.example.voicenote.sync.SyncSettings
import com.example.voicenote.sync.SyncState
import com.example.voicenote.update.AppReleaseInfo
import com.example.voicenote.worker.AudioUploadWorker
import com.example.voicenote.update.AppUpdateCheckOutcome
import com.example.voicenote.update.AppUpdateDownloadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

enum class ActiveMenuDialog {
    NONE,
    MODELS,
    ACCOUNT,
    SETTINGS
}

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceNoteViewModel(application: Application) : AndroidViewModel(application) {

    private val voiceApp = application as VoiceNoteApp
    private val noteRepository = voiceApp.noteRepository
    private val modelManager = voiceApp.modelManager
    private val asrEngine = voiceApp.asrEngine
    private val llmModelManager = voiceApp.llmModelManager
    private val audioImporter = voiceApp.audioImporter
    private val transcriptionCoordinator = voiceApp.transcriptionCoordinator
    private val appUpdateManager = voiceApp.appUpdateManager
    private val accountStorage = voiceApp.accountStorage
    private val syncRepository = voiceApp.syncRepository
    private val transitAudioManager = voiceApp.transitAudioManager
    private val audioPlayer = NoteAudioPlayer(viewModelScope)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val notes: StateFlow<List<VoiceNote>> = _searchQuery
        .flatMapLatest { query -> noteRepository.observeNotes(query) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedNoteId = MutableStateFlow<String?>(null)
    val selectedNoteId: StateFlow<String?> = _selectedNoteId.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    val isTranscribing: StateFlow<Boolean> = transcriptionCoordinator.isTranscribing
    val transcriptionStatusText: StateFlow<String?> = transcriptionCoordinator.statusText
    val transcriptionProgress: StateFlow<Float?> = transcriptionCoordinator.progress
    val summarizingNoteId: StateFlow<String?> = transcriptionCoordinator.summarizingNoteId

    private val _localUiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages = merge(_localUiMessages.asSharedFlow(), transcriptionCoordinator.uiMessages)

    private val _durationText = MutableStateFlow("00:00")
    val durationText: StateFlow<String> = _durationText.asStateFlow()

    private val _activeMenuDialog = MutableStateFlow(ActiveMenuDialog.NONE)
    val activeMenuDialog: StateFlow<ActiveMenuDialog> = _activeMenuDialog.asStateFlow()

    private val _modelManagerInitialTab = MutableStateFlow(0)
    val modelManagerInitialTab: StateFlow<Int> = _modelManagerInitialTab.asStateFlow()

    val installedModels: StateFlow<List<InstalledAsrModel>> = modelManager.installedModels
    val activeModelId: StateFlow<String?> = modelManager.activeModelId
    val modelTransferState: StateFlow<ModelTransferState> = modelManager.transferState
    val modelsWithUpdates: StateFlow<Set<String>> = modelManager.modelsWithUpdates
    val isCheckingModelUpdates: StateFlow<Boolean> = modelManager.isCheckingUpdates
    val lastModelUpdateCheckMs: StateFlow<Long> = modelManager.lastUpdateCheckMs
    val engineState: StateFlow<EngineState> = asrEngine.engineState

    val installedLlmModels: StateFlow<List<InstalledLlmModel>> = llmModelManager.installedModels
    val activeLlmModelId: StateFlow<String?> = llmModelManager.activeModelId
    val llmTransferState: StateFlow<LlmTransferState> = llmModelManager.transferState

    val currentAppVersion: String = appUpdateManager.currentVersionName
    val availableAppUpdate: StateFlow<AppReleaseInfo?> = appUpdateManager.availableUpdate
    val dismissedAppUpdateTag: StateFlow<String?> = appUpdateManager.dismissedTag
    val isCheckingAppUpdate: StateFlow<Boolean> = appUpdateManager.isCheckingUpdate
    val appUpdateDownloadState: StateFlow<AppUpdateDownloadState> = appUpdateManager.downloadState
    private val _forceShowAppUpdateDialog = MutableStateFlow(false)
    val forceShowAppUpdateDialog: StateFlow<Boolean> = _forceShowAppUpdateDialog.asStateFlow()

    val playbackState: StateFlow<AudioPlaybackState> = audioPlayer.state

    val accountSession: StateFlow<AccountSessionState> = syncRepository.sessionState
    val syncSettings: StateFlow<SyncSettings> = syncRepository.syncSettings
    val syncState: StateFlow<SyncState> = syncRepository.syncState
    val storageUsage: StateFlow<StorageUsageDto?> = syncRepository.storageUsage
    val serverInfo: StateFlow<ServerInfoResponse?> = syncRepository.serverInfo
    val serverCheckStatus: StateFlow<ServerCheckStatus> = syncRepository.serverCheckStatus
    val audioTransferStates: StateFlow<Map<String, AudioTransferState>> = transitAudioManager.transferStates

    private val _accountBusy = MutableStateFlow(false)
    val accountBusy: StateFlow<Boolean> = _accountBusy.asStateFlow()

    private val _accountError = MutableStateFlow<String?>(null)
    val accountError: StateFlow<String?> = _accountError.asStateFlow()

    private val _accountSessions = MutableStateFlow<List<SessionDto>>(emptyList())
    val accountSessions: StateFlow<List<SessionDto>> = _accountSessions.asStateFlow()

    private val _isLoadingSessions = MutableStateFlow(false)
    val isLoadingSessions: StateFlow<Boolean> = _isLoadingSessions.asStateFlow()

    private val audioTransferJobs = mutableMapOf<String, Job>()

    private val appPrefs = application.getSharedPreferences("asr_model_prefs", Context.MODE_PRIVATE)
    private val _keepScreenOnTranscribing = MutableStateFlow(
        appPrefs.getBoolean("keep_screen_on_transcribing", false)
    )
    val keepScreenOnTranscribing: StateFlow<Boolean> = _keepScreenOnTranscribing.asStateFlow()

    private var modelDownloadJob: Job? = null
    private var llmDownloadJob: Job? = null
    private var appUpdateDownloadJob: Job? = null
    private var liveStreamingJob: Job? = null
    private var activeLiveSession: SherpaAsrEngine.LiveVadSession? = null
    private var titleAutosaveJob: Job? = null
    private var textAutosaveJob: Job? = null
    private var summaryAutosaveJob: Job? = null

    private val _boundService = MutableStateFlow<RecordingService?>(null)
    private var isBound = false
    private var serviceJob: Job? = null
    private var activeRecordingNoteId: String? = null
    private var activeRecordingWavFile: File? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as RecordingService.RecordingBinder
            val recService = binder.getService()
            _boundService.value = recService
            isBound = true

            serviceJob?.cancel()
            serviceJob = viewModelScope.launch {
                launch {
                    recService.isRecording.collect { recording ->
                        _isRecording.value = recording
                    }
                }
                launch {
                    recService.isPaused.collect { paused ->
                        _isPaused.value = paused
                    }
                }
                launch {
                    recService.audioLevel.collect { level ->
                        _audioLevel.value = level
                    }
                }
                launch {
                    recService.durationSeconds.collect { seconds ->
                        if (!isTranscribing.value) {
                            val mins = seconds / 60
                            val secs = seconds % 60
                            _durationText.value = String.format(Locale.US, "%02d:%02d", mins, secs)
                        }
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            _boundService.value = null
            isBound = false
            serviceJob?.cancel()
        }
    }

    init {
        bindRecordingService()
        viewModelScope.launch {
            transcriptionCoordinator.createdNoteEvents.collect { createdId ->
                _selectedNoteId.value = createdId
            }
        }
    }

    private fun bindRecordingService() {
        val intent = Intent(getApplication(), RecordingService::class.java)
        getApplication<Application>().bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectNote(id: String?) {
        _selectedNoteId.value = id
    }

    fun createEmptyNote() {
        viewModelScope.launch {
            val newNote = VoiceNote(
                title = "",
                text = "",
                status = NoteStatus.READY.name
            )
            noteRepository.upsertNote(newNote)
            _selectedNoteId.value = newNote.id
        }
    }

    // Аудиоплеер
    fun togglePlayAudio(audioPath: String) {
        if (_isRecording.value) return
        audioPlayer.togglePlayPause(audioPath)
    }

    fun seekAudioTo(audioPath: String, targetMs: Long) {
        if (_isRecording.value) return
        audioPlayer.seekTo(audioPath, targetMs)
    }

    fun playAudioFromTimestamp(audioPath: String, targetMs: Long) {
        if (_isRecording.value) return
        audioPlayer.playFromTimestamp(audioPath, targetMs)
    }

    fun skipAudioRelative(audioPath: String, deltaMs: Long) {
        if (_isRecording.value) return
        audioPlayer.skipRelative(audioPath, deltaMs)
    }

    fun cyclePlaybackSpeed() {
        audioPlayer.cycleSpeed()
    }

    // Диалоги меню: Модели (Речь + LLM), Аккаунт, Настройки
    fun openModelManager(initialTab: Int = 0) {
        modelManager.clearTransferError()
        llmModelManager.clearTransferError()
        _modelManagerInitialTab.value = initialTab.coerceIn(0, 1)
        _activeMenuDialog.value = ActiveMenuDialog.MODELS
    }

    fun openAccountDialog() {
        _accountError.value = null
        _activeMenuDialog.value = ActiveMenuDialog.ACCOUNT
        if (accountSession.value.isLoggedIn) {
            refreshAccountDashboard()
        }
    }

    fun openSettingsDialog() {
        _activeMenuDialog.value = ActiveMenuDialog.SETTINGS
    }

    fun closeMenuDialog() {
        _activeMenuDialog.value = ActiveMenuDialog.NONE
    }

    // Аккаунт и синхронизация
    fun clearAccountError() {
        _accountError.value = null
    }

    fun resetServerCheckStatus() {
        syncRepository.clearServerCheckStatus()
    }

    fun checkSyncServer(rawServerUrl: String) {
        if (_accountBusy.value) return
        viewModelScope.launch {
            _accountBusy.value = true
            _accountError.value = null
            val res = syncRepository.fetchServerInfo(rawServerUrl)
            res.fold(
                onSuccess = {
                    _localUiMessages.tryEmit("Сервер работает")
                },
                onFailure = { err ->
                    _accountError.value = err.localizedMessage ?: "Не удалось подключиться к серверу"
                }
            )
            _accountBusy.value = false
        }
    }

    fun registerAccount(
        rawServerUrl: String,
        username: String,
        password: String,
        inviteCode: String?
    ) {
        if (_accountBusy.value) return
        viewModelScope.launch {
            _accountBusy.value = true
            _accountError.value = null
            val res = syncRepository.register(rawServerUrl, username, password, inviteCode)
            res.fold(
                onSuccess = { session ->
                    _localUiMessages.tryEmit("Аккаунт @${session.username} создан и синхронизирован")
                    refreshAccountSessions()
                },
                onFailure = { err ->
                    _accountError.value = err.localizedMessage ?: "Ошибка регистрации"
                }
            )
            _accountBusy.value = false
        }
    }

    fun loginAccount(rawServerUrl: String, username: String, password: String) {
        if (_accountBusy.value) return
        viewModelScope.launch {
            _accountBusy.value = true
            _accountError.value = null
            val res = syncRepository.login(rawServerUrl, username, password)
            res.fold(
                onSuccess = { session ->
                    _localUiMessages.tryEmit("Вход выполнен: @${session.username}")
                    refreshAccountSessions()
                },
                onFailure = { err ->
                    _accountError.value = err.localizedMessage ?: "Не удалось войти"
                }
            )
            _accountBusy.value = false
        }
    }

    fun logoutAccount(policy: LogoutLocalDataPolicy) {
        if (_accountBusy.value) return
        viewModelScope.launch {
            _accountBusy.value = true
            _accountError.value = null
            if (policy == LogoutLocalDataPolicy.CLEAR_LOCAL_ACCOUNT_DATA) {
                audioPlayer.stop()
                _selectedNoteId.value = null
            }
            val res = syncRepository.logout(policy)
            res.fold(
                onSuccess = {
                    _accountSessions.value = emptyList()
                    _localUiMessages.tryEmit("Выход из аккаунта выполнен")
                },
                onFailure = { err ->
                    _accountError.value = err.localizedMessage ?: "Ошибка при выходе"
                }
            )
            _accountBusy.value = false
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            _accountError.value = null
            val res = syncRepository.syncNow()
            res.fold(
                onSuccess = { outcome ->
                    syncRepository.refreshProfileUsage()
                    val summary = when {
                        outcome.pulledCount == 0 && outcome.pushedCount == 0 -> "Все заметки актуальны"
                        else -> "Синхронизировано: получено ${outcome.pulledCount}, отправлено ${outcome.pushedCount}"
                    }
                    _localUiMessages.tryEmit(summary)
                },
                onFailure = { err ->
                    _accountError.value = err.localizedMessage ?: "Ошибка синхронизации"
                }
            )
        }
    }

    fun refreshAccountDashboard() {
        viewModelScope.launch {
            syncRepository.refreshProfileUsage()
            refreshAccountSessions()
        }
    }

    fun refreshAccountSessions() {
        if (_isLoadingSessions.value || !accountSession.value.isLoggedIn) return
        viewModelScope.launch {
            _isLoadingSessions.value = true
            syncRepository.fetchSessions().onSuccess { list ->
                _accountSessions.value = list
            }.onFailure { err ->
                _accountError.value = err.localizedMessage ?: "Не удалось загрузить список устройств"
            }
            _isLoadingSessions.value = false
        }
    }

    fun revokeAccountSession(sessionId: String) {
        viewModelScope.launch {
            syncRepository.revokeSession(sessionId).fold(
                onSuccess = {
                    _accountSessions.value = _accountSessions.value.filterNot { it.id == sessionId }
                    _localUiMessages.tryEmit("Устройство отключено")
                },
                onFailure = { err ->
                    _accountError.value = err.localizedMessage ?: "Не удалось отключить устройство"
                }
            )
        }
    }

    // Модели LLM для создания конспектов (строго on-demand, не загружаются до нажатия «Создать конспект»)
    fun selectLlmModel(modelId: String) {
        llmModelManager.selectModel(modelId)
    }

    fun deleteInstalledLlmModel(modelId: String) {
        viewModelScope.launch {
            llmModelManager.deleteModel(modelId)
        }
    }

    fun downloadLlmPreset(preset: LlmHuggingFacePreset) {
        if (llmDownloadJob?.isActive == true) return
        llmDownloadJob = viewModelScope.launch {
            llmModelManager.downloadPreset(preset)
        }
    }

    fun downloadCustomLlmRepo(repoInput: String) {
        if (llmDownloadJob?.isActive == true) return
        llmDownloadJob = viewModelScope.launch {
            llmModelManager.downloadCustomHuggingFaceRepo(repoInput)
        }
    }

    fun importLlmGgufFiles(uris: List<Uri>) {
        if (llmDownloadJob?.isActive == true || uris.isEmpty()) return
        llmDownloadJob = viewModelScope.launch {
            llmModelManager.importFromGgufUris(uris)
        }
    }

    fun cancelLlmDownload() {
        llmDownloadJob?.cancel()
        llmDownloadJob = null
    }

    fun attachPhotosToNote(noteId: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            noteRepository.addPhotosToNote(noteId, uris)
        }
    }

    fun removePhotoFromNote(noteId: String, photoPath: String) {
        viewModelScope.launch {
            noteRepository.removePhotoFromNote(noteId, photoPath)
        }
    }

    /**
     * Запускает локальную генерацию конспекта по расшифрованной заметке и опциональным фото
     * (только по нажатию пользователя; без фото проектор mmproj не загружается).
     */
    fun summarizeNote(
        noteId: String,
        currentTitle: String? = null,
        currentText: String? = null,
        photoPaths: List<String>? = null,
        style: SummaryStyle = SummaryStyle.MEDIUM
    ) {
        if (_isRecording.value || isTranscribing.value) {
            _localUiMessages.tryEmit("Дождитесь завершения текущей записи или обработки")
            return
        }

        val activeLlm = llmModelManager.getActiveModel()
        if (activeLlm == null) {
            openModelManager(initialTab = 1)
            return
        }

        viewModelScope.launch {
            val existing = noteRepository.getNoteById(noteId) ?: return@launch
            val resolvedTitle = currentTitle ?: existing.title
            val resolvedText = currentText ?: existing.text
            val resolvedPhotos = (photoPaths ?: existing.photoPathList())
                .filter { File(it).exists() }

            if (resolvedPhotos.isNotEmpty() && !activeLlm.supportsVision) {
                _localUiMessages.tryEmit(
                    "Выбранная модель не поддерживает фото. Установите Qwen3.5-2B или Qwen3.5-4B (с Vision)"
                )
                openModelManager(initialTab = 1)
                return@launch
            }

            if (resolvedTitle != existing.title || resolvedText != existing.text) {
                noteRepository.upsertNote(
                    existing.copy(
                        title = resolvedTitle,
                        text = resolvedText,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            if (resolvedText.trim().length < 30 && resolvedPhotos.isEmpty()) {
                _localUiMessages.tryEmit("Для создания конспекта нужен текст расшифровки или прикреплённые фото")
                return@launch
            }

            transcriptionCoordinator.enqueueAndStartService(
                context = getApplication(),
                items = listOf(
                    TranscriptionWorkItem.SummarizeNoteItem(
                        noteId = existing.id,
                        noteTitle = resolvedTitle.ifBlank { "Заметка" },
                        sourceText = resolvedText,
                        photoPaths = resolvedPhotos,
                        style = style
                    )
                )
            )
        }
    }

    fun checkModelUpdatesNow() {
        viewModelScope.launch {
            val hadModels = installedModels.value.isNotEmpty()
            if (hadModels) {
                modelManager.checkForModelUpdates()
            }
            val appOutcome = appUpdateManager.checkForAppUpdate()
            when (appOutcome) {
                AppUpdateCheckOutcome.UPDATE_AVAILABLE -> {
                    _activeMenuDialog.value = ActiveMenuDialog.NONE
                    appUpdateManager.clearDownloadState()
                    _forceShowAppUpdateDialog.value = true
                }
                AppUpdateCheckOutcome.UP_TO_DATE -> {
                    if (!hadModels) {
                        _localUiMessages.tryEmit("Установлена последняя версия VoiceNote (v$currentAppVersion)")
                    }
                }
                AppUpdateCheckOutcome.FAILED -> {
                    _localUiMessages.tryEmit("Не удалось проверить обновления на GitHub")
                }
            }
        }
    }

    fun checkAppUpdateNow() {
        viewModelScope.launch {
            when (appUpdateManager.checkForAppUpdate()) {
                AppUpdateCheckOutcome.UPDATE_AVAILABLE -> {
                    _activeMenuDialog.value = ActiveMenuDialog.NONE
                    appUpdateManager.clearDownloadState()
                    _forceShowAppUpdateDialog.value = true
                }
                AppUpdateCheckOutcome.UP_TO_DATE -> {
                    _localUiMessages.tryEmit("Установлена последняя версия VoiceNote (v$currentAppVersion)")
                }
                AppUpdateCheckOutcome.FAILED -> {
                    _localUiMessages.tryEmit("Не удалось проверить обновления на GitHub")
                }
            }
        }
    }

    fun openAppUpdateDialog() {
        if (availableAppUpdate.value == null) return
        _activeMenuDialog.value = ActiveMenuDialog.NONE
        appUpdateManager.clearDownloadState()
        _forceShowAppUpdateDialog.value = true
    }

    fun dismissAppUpdateDialog() {
        if (appUpdateDownloadState.value is AppUpdateDownloadState.Downloading) return
        _forceShowAppUpdateDialog.value = false
        appUpdateManager.clearDownloadState()
        appUpdateManager.dismissUpdateDialogForCurrentRelease()
    }

    fun startAppUpdateDownload() {
        val release = availableAppUpdate.value ?: return
        if (appUpdateDownloadJob?.isActive == true) return
        appUpdateDownloadJob = viewModelScope.launch {
            appUpdateManager.downloadUpdateApk(release)
        }
    }

    fun cancelAppUpdateDownload() {
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = null
        appUpdateManager.clearDownloadState()
    }

    fun clearAppUpdateDownloadState() {
        appUpdateManager.clearDownloadState()
    }

    fun setKeepScreenOnTranscribing(enabled: Boolean) {
        _keepScreenOnTranscribing.value = enabled
        appPrefs.edit().putBoolean("keep_screen_on_transcribing", enabled).apply()
    }

    fun updateInstalledModel(model: InstalledAsrModel) {
        if (modelDownloadJob?.isActive == true) return
        val matchingPreset = AsrModelPresets.presets.firstOrNull { it.id == model.id }
        if (matchingPreset != null) {
            downloadPresetModel(matchingPreset)
            return
        }
        val repo = model.sourceRepo ?: return
        modelDownloadJob = viewModelScope.launch {
            val result = modelManager.downloadFromHuggingFace(
                repoId = repo,
                targetFolderId = model.id,
                displayName = model.displayName,
                architectureHint = model.architecture
            )
            result.onSuccess { installed ->
                asrEngine.loadModel(installed)
            }
        }
    }

    fun activateModel(modelId: String) {
        val chosen = modelManager.selectModel(modelId) ?: return
        viewModelScope.launch {
            asrEngine.loadModel(chosen)
        }
    }

    fun deleteInstalledModel(modelId: String) {
        viewModelScope.launch {
            val nextActive = modelManager.deleteModel(modelId)
            asrEngine.loadModel(nextActive)
        }
    }

    fun downloadPresetModel(preset: HuggingFacePreset) {
        if (modelDownloadJob?.isActive == true) return
        modelDownloadJob = viewModelScope.launch {
            val result = modelManager.downloadPreset(preset)
            result.onSuccess { installed ->
                asrEngine.loadModel(installed)
            }
        }
    }

    fun downloadCustomRepoModel(repoInput: String) {
        if (modelDownloadJob?.isActive == true) return
        modelDownloadJob = viewModelScope.launch {
            val result = modelManager.downloadCustomHuggingFaceRepo(repoInput)
            result.onSuccess { installed ->
                asrEngine.loadModel(installed)
            }
        }
    }

    fun cancelModelDownload() {
        modelDownloadJob?.cancel()
        modelDownloadJob = null
    }

    fun importModelFromZip(uri: Uri) {
        if (modelDownloadJob?.isActive == true) return
        modelDownloadJob = viewModelScope.launch {
            val result = modelManager.importFromZipUri(uri)
            result.onSuccess { installed ->
                asrEngine.loadModel(installed)
            }
        }
    }

    fun importModelFromFiles(uris: List<Uri>) {
        if (modelDownloadJob?.isActive == true || uris.isEmpty()) return
        modelDownloadJob = viewModelScope.launch {
            val result = modelManager.importFromMultipleFiles(uris)
            result.onSuccess { installed ->
                asrEngine.loadModel(installed)
            }
        }
    }

    /**
     * Отправляет выбранные аудиофайлы в Foreground-сервис TranscriptionService,
     * который продолжает декодирование и расшифровку даже при свёрнутом приложении и выключенном экране.
     */
    fun importAudioFiles(uris: List<Uri>) {
        if (uris.isEmpty() || _isRecording.value) return

        if (engineState.value !is EngineState.Ready) {
            openModelManager()
        }

        val resolver = getApplication<Application>().contentResolver
        uris.forEach { uri ->
            runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        val workItems = uris.mapIndexed { idx, uri ->
            TranscriptionWorkItem.ImportUriItem(
                uri = uri,
                batchIndex = idx + 1,
                batchTotal = uris.size
            )
        }
        transcriptionCoordinator.enqueueAndStartService(getApplication(), workItems)
    }

    fun retranscribeNote(noteId: String) {
        if (_isRecording.value || isTranscribing.value) return
        if (engineState.value !is EngineState.Ready) {
            openModelManager()
            return
        }

        viewModelScope.launch {
            val existing = noteRepository.getNoteById(noteId) ?: return@launch
            val path = existing.audioPath ?: return@launch
            val wavFile = File(path)
            if (!wavFile.exists()) {
                noteRepository.upsertNote(
                    existing.copy(
                        text = "${existing.text}\n\n[Исходный аудиофайл не найден на диске]".trim(),
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return@launch
            }

            transcriptionCoordinator.enqueueAndStartService(
                context = getApplication(),
                items = listOf(
                    TranscriptionWorkItem.TranscribeWavItem(
                        noteId = existing.id,
                        wavFile = wavFile,
                        durationMs = existing.durationMs,
                        labelName = existing.title.ifBlank { "Заметка" },
                        isRetranscribe = true
                    )
                )
            )
        }
    }

    fun cancelTranscription() {
        transcriptionCoordinator.requestCancelAll()
    }

    fun setAutoTranscribeAfterRecording(enabled: Boolean) {
        accountStorage.setAutoTranscribeAfterRecording(enabled)
    }

    fun setAutoUploadUntranscribedAudio(enabled: Boolean) {
        accountStorage.setAutoUploadUntranscribedAudio(enabled)
    }

    fun setAudioSyncWifiOnly(enabled: Boolean) {
        accountStorage.setAudioSyncWifiOnly(enabled)
    }

    fun uploadNoteAudio(noteId: String) {
        if (audioTransferJobs[noteId]?.isActive == true) return
        audioTransferJobs[noteId] = viewModelScope.launch {
            val result = transitAudioManager.uploadNoteAudio(noteId, skipIfAlreadySyncedSameHash = false)
            result.fold(
                onSuccess = { resp ->
                    val ttlHours = resp?.storage?.audioTtlHours ?: 168L
                    val days = (ttlHours / 24L).coerceAtLeast(1L)
                    _localUiMessages.tryEmit("Аудио отправлено в облачный буфер (хранится $days дн.)")
                },
                onFailure = { err ->
                    _localUiMessages.tryEmit(err.localizedMessage ?: "Не удалось отправить аудио")
                }
            )
            audioTransferJobs.remove(noteId)
        }
    }

    fun downloadNoteAudio(noteId: String, andTranscribe: Boolean = false) {
        if (audioTransferJobs[noteId]?.isActive == true) return
        audioTransferJobs[noteId] = viewModelScope.launch {
            val result = transitAudioManager.downloadNoteAudio(noteId)
            result.fold(
                onSuccess = {
                    if (andTranscribe) {
                        if (engineState.value is EngineState.Ready) {
                            retranscribeNote(noteId)
                        } else {
                            _localUiMessages.tryEmit("Аудио скачано. Установите модель ASR в менеджере моделей для расшифровки.")
                            openModelManager(initialTab = 0)
                        }
                    } else {
                        _localUiMessages.tryEmit("Аудио скачано и готово к прослушиванию")
                    }
                },
                onFailure = { err ->
                    _localUiMessages.tryEmit(err.localizedMessage ?: "Не удалось скачать аудио")
                }
            )
            audioTransferJobs.remove(noteId)
        }
    }

    fun deleteRemoteAudio(noteId: String) {
        if (audioTransferJobs[noteId]?.isActive == true) return
        audioTransferJobs[noteId] = viewModelScope.launch {
            val result = transitAudioManager.deleteRemoteAudio(noteId)
            result.fold(
                onSuccess = {
                    _localUiMessages.tryEmit("Аудио удалено из облачного буфера")
                },
                onFailure = { err ->
                    _localUiMessages.tryEmit(err.localizedMessage ?: "Не удалось удалить аудио из облака")
                }
            )
            audioTransferJobs.remove(noteId)
        }
    }

    fun cancelAudioTransfer(noteId: String) {
        audioTransferJobs.remove(noteId)?.cancel()
    }

    /**
     * Потоковая запись с микрофона в WAV на диск + опциональная живая расшифровка.
     * Если отключена авто-расшифровка, запись работает даже без установленной ASR-модели.
     */
    fun startRecording() {
        if (_isRecording.value || isTranscribing.value) return
        val autoTranscribe = accountStorage.currentSettings().autoTranscribeAfterRecording
        val readyEngine = engineState.value as? EngineState.Ready
        if (autoTranscribe && readyEngine == null) {
            openModelManager()
            return
        }

        val context = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return
        }

        audioPlayer.stop()
        _durationText.value = "00:00"

        val note = VoiceNote(
            title = "Запись идёт...",
            text = if (autoTranscribe) {
                "Говорите: готовые предложения с таймкодами будут появляться здесь прямо по ходу записи..."
            } else {
                "Идёт запись аудио без автоматической расшифровки..."
            },
            status = NoteStatus.RECORDING.name,
            modelUsed = if (autoTranscribe) readyEngine?.model?.displayName else null
        )
        val outWavFile = audioImporter.createTargetWavFile(note.id)
        val noteWithPath = note.copy(audioPath = outWavFile.absolutePath)

        activeRecordingNoteId = noteWithPath.id
        activeRecordingWavFile = outWavFile
        _selectedNoteId.value = noteWithPath.id

        viewModelScope.launch {
            noteRepository.upsertNote(noteWithPath)
        }

        if (!isBound) {
            bindRecordingService()
        }

        liveStreamingJob?.cancel()
        if (autoTranscribe) {
            val session = asrEngine.createLiveSession(includeTimestamps = true)
            activeLiveSession = session
            val targetId = noteWithPath.id

            liveStreamingJob = viewModelScope.launch {
                _boundService
                    .filterNotNull()
                    .flatMapLatest { svc -> svc.pcmChunkFlow }
                    .collect { chunk ->
                        val partialTranscript = session.acceptPcmChunk(chunk)
                        if (!partialTranscript.isNullOrBlank()) {
                            noteRepository.updateText(targetId, partialTranscript)
                        }
                    }
            }
        } else {
            activeLiveSession = null
            liveStreamingJob = null
        }

        val intent = Intent(context, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_OUTPUT_PATH, outWavFile.absolutePath)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun togglePauseRecording() {
        val svc = _boundService.value ?: return
        if (!_isRecording.value) return
        if (_isPaused.value) {
            svc.resumeRecording()
        } else {
            svc.pauseRecording()
        }
    }

    fun stopRecording() {
        if (!_isRecording.value) return

        val targetNoteId = activeRecordingNoteId ?: _selectedNoteId.value
        val expectedWavFile = activeRecordingWavFile
        val liveSession = activeLiveSession
        val streamingJob = liveStreamingJob

        activeRecordingNoteId = null
        activeRecordingWavFile = null
        activeLiveSession = null
        liveStreamingJob = null

        val completed = _boundService.value?.stopAndFinalizeRecording() ?: run {
            val stopIntent = Intent(getApplication(), RecordingService::class.java).apply {
                action = RecordingService.ACTION_STOP
            }
            getApplication<Application>().startService(stopIntent)
            null
        }

        val wavFile = completed?.wavFile ?: expectedWavFile
        val wavDurationMs = when {
            completed != null && completed.durationMs > 0L -> completed.durationMs
            wavFile != null && wavFile.exists() -> WavStreamReader.inspectWav(wavFile)?.durationMs ?: 0L
            else -> 0L
        }

        _durationText.value = "00:00"

        if (liveSession == null && !accountStorage.currentSettings().autoTranscribeAfterRecording) {
            // Запись без авто-расшифровки: сохраняем готовое аудио и не нагружаем CPU
            if (targetNoteId != null) {
                viewModelScope.launch {
                    val existing = noteRepository.getNoteById(targetNoteId) ?: return@launch
                    val keepUserTitle = existing.title.isNotBlank() && existing.title != "Запись идёт..."
                    val finalTitle = if (keepUserTitle) existing.title else "Аудиозапись ${existing.formattedDate()}"
                    noteRepository.upsertNote(
                        existing.copy(
                            title = finalTitle,
                            text = "",
                            audioPath = wavFile?.takeIf { it.exists() }?.absolutePath ?: existing.audioPath,
                            durationMs = if (wavDurationMs > 0L) wavDurationMs else existing.durationMs,
                            modelUsed = null,
                            status = NoteStatus.READY.name,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    val session = accountStorage.currentSession()
                    val settings = accountStorage.currentSettings()
                    if (session.isLoggedIn && settings.autoUploadUntranscribedAudio && wavFile?.exists() == true) {
                        AudioUploadWorker.enqueueNoteAudioUpload(
                            context = getApplication(),
                            noteId = targetNoteId,
                            wifiOnly = settings.audioSyncWifiOnly
                        )
                    }
                }
            }
            return
        }

        // Финализацию расшифровки передаём в Foreground-сервис TranscriptionService
        transcriptionCoordinator.enqueueAndStartService(
            context = getApplication(),
            items = listOf(
                TranscriptionWorkItem.FinalizeRecordingItem(
                    noteId = targetNoteId,
                    liveSession = liveSession,
                    streamingJob = streamingJob,
                    wavFile = wavFile,
                    wavDurationMs = wavDurationMs
                )
            )
        )
    }

    fun onNoteTitleEdited(id: String, newTitle: String) {
        titleAutosaveJob?.cancel()
        titleAutosaveJob = viewModelScope.launch {
            delay(350L)
            noteRepository.updateTitle(id, newTitle)
        }
    }

    fun onNoteTextEdited(id: String, newText: String) {
        textAutosaveJob?.cancel()
        textAutosaveJob = viewModelScope.launch {
            delay(400L)
            noteRepository.updateText(id, newText)
        }
    }

    fun onNoteSummaryEdited(id: String, newSummary: String) {
        summaryAutosaveJob?.cancel()
        summaryAutosaveJob = viewModelScope.launch {
            delay(400L)
            noteRepository.updateSummaryText(id, newSummary)
        }
    }

    fun flushNoteEdits(id: String, title: String, text: String, summary: String? = null) {
        titleAutosaveJob?.cancel()
        textAutosaveJob?.cancel()
        summaryAutosaveJob?.cancel()
        viewModelScope.launch {
            val existing = noteRepository.getNoteById(id) ?: return@launch
            val targetSummary = summary ?: existing.summary
            if (existing.title != title || existing.text != text || existing.summary != targetSummary) {
                noteRepository.upsertNote(
                    existing.copy(
                        title = title,
                        text = text,
                        summary = targetSummary,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun deleteNote(id: String) {
        titleAutosaveJob?.cancel()
        textAutosaveJob?.cancel()
        summaryAutosaveJob?.cancel()
        if (_selectedNoteId.value == id) {
            _selectedNoteId.value = null
        }
        viewModelScope.launch {
            val existing = noteRepository.getNoteById(id)
            audioPlayer.stopIfMatching(existing?.audioPath)
            noteRepository.deleteNote(id)
        }
    }

    override fun onCleared() {
        super.onCleared()
        audioPlayer.release()
        if (isBound) {
            runCatching { getApplication<Application>().unbindService(serviceConnection) }
        }
        serviceJob?.cancel()
    }
}
