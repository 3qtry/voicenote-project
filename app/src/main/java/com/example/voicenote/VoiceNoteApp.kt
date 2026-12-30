package com.example.voicenote

import android.app.Application
import com.example.voicenote.asr.ModelManager
import com.example.voicenote.asr.SherpaAsrEngine
import com.example.voicenote.audio.AndroidAudioSyncEncoder
import com.example.voicenote.audio.AudioImportConverter
import com.example.voicenote.data.NoteRepository
import com.example.voicenote.llm.LlamaSummaryEngine
import com.example.voicenote.llm.LlmModelManager
import com.example.voicenote.service.TranscriptionCoordinator
import com.example.voicenote.sync.AndroidAccountStorage
import com.example.voicenote.sync.AndroidSyncAudioDecoder
import com.example.voicenote.sync.RoomSyncNoteStore
import com.example.voicenote.sync.RoomTransitAudioNoteStore
import com.example.voicenote.sync.SyncApiClient
import com.example.voicenote.sync.SyncRepository
import com.example.voicenote.sync.TransitAudioManager
import com.example.voicenote.update.AppUpdateManager
import com.example.voicenote.worker.AudioUploadWorker
import com.example.voicenote.worker.ModelUpdateWorker
import com.example.voicenote.worker.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class VoiceNoteApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val noteRepository: NoteRepository by lazy { NoteRepository(this) }
    val modelManager: ModelManager by lazy { ModelManager(this) }
    val asrEngine: SherpaAsrEngine by lazy { SherpaAsrEngine(this) }
    val llmModelManager: LlmModelManager by lazy { LlmModelManager(this) }
    val llamaSummaryEngine: LlamaSummaryEngine by lazy { LlamaSummaryEngine() }
    val audioImporter: AudioImportConverter by lazy { AudioImportConverter(this) }
    val transcriptionCoordinator: TranscriptionCoordinator by lazy { TranscriptionCoordinator() }
    val appUpdateManager: AppUpdateManager by lazy { AppUpdateManager(this) }

    val accountStorage: AndroidAccountStorage by lazy { AndroidAccountStorage(this) }
    val syncApiClient: SyncApiClient by lazy { SyncApiClient() }
    val syncRepository: SyncRepository by lazy {
        SyncRepository(
            accountStore = accountStorage,
            noteStore = RoomSyncNoteStore(noteRepository),
            apiClient = syncApiClient,
            onLoginSucceeded = { SyncWorker.schedulePeriodicSync(this) },
            onLogoutCompleted = {
                SyncWorker.cancelAllSyncWork(this)
                AudioUploadWorker.cancelAll(this)
            }
        )
    }

    val transitAudioManager: TransitAudioManager by lazy {
        TransitAudioManager(
            syncRepository = syncRepository,
            apiClient = syncApiClient,
            noteStore = RoomTransitAudioNoteStore(noteRepository),
            audioEncoder = AndroidAudioSyncEncoder(),
            audioDecoder = AndroidSyncAudioDecoder(audioImporter),
            cacheRootDir = cacheDir
        )
    }

    override fun onCreate() {
        super.onCreate()
        ModelUpdateWorker.schedulePeriodicCheck(this)

        noteRepository.activeOwnerUserIdProvider = { accountStorage.currentSession().userId }
        noteRepository.onSyncableChangeListener = {
            if (accountStorage.currentSession().isLoggedIn) {
                SyncWorker.enqueueImmediateSync(this)
            }
        }

        appScope.launch {
            noteRepository.migrateLegacyNotesIfNeeded()
            if (accountStorage.currentSession().isLoggedIn) {
                SyncWorker.schedulePeriodicSync(this@VoiceNoteApp)
                syncRepository.syncNow()
            }
        }
        appScope.launch {
            val activeModel = modelManager.refreshInstalledModels()
            asrEngine.loadModel(activeModel)
            modelManager.checkForUpdatesIfDue()
        }
        appScope.launch {
            // Только индексируем установленные .gguf на диске; веса LLM в ОЗУ не загружаются до нажатия «Создать конспект»
            llmModelManager.refreshInstalledModels()
        }
        appScope.launch {
            appUpdateManager.checkForAppUpdateIfDue()
        }
    }
}
