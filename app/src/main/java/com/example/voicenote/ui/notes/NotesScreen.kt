package com.example.voicenote.ui.notes

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.voicenote.R
import com.example.voicenote.asr.EngineState
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.sync.AccountSessionState
import com.example.voicenote.sync.SyncState
import com.example.voicenote.ui.components.AudioWaveform
import com.example.voicenote.ui.components.DeleteNoteConfirmDialog
import com.example.voicenote.ui.components.FocusDismissHost
import com.example.voicenote.ui.components.NoteActionType
import com.example.voicenote.ui.components.NoteInfoModalDialog
import com.example.voicenote.ui.components.NoteSingleFileExportKind
import com.example.voicenote.ui.components.SaveNoteAsDialog
import com.example.voicenote.ui.components.ShareNoteModalDialog
import com.example.voicenote.ui.components.trackFocusInput
import com.example.voicenote.ui.models.ModelManagerDialog
import com.example.voicenote.ui.settings.SettingsDialog
import com.example.voicenote.ui.sync.AccountDialog
import com.example.voicenote.ui.update.AppUpdateDialog
import com.example.voicenote.update.AppUpdateDownloadState
import com.example.voicenote.util.NoteExporter
import com.example.voicenote.viewmodel.ActiveMenuDialog
import com.example.voicenote.viewmodel.VoiceNoteViewModel
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun NotesScreen(
    viewModel: VoiceNoteViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val notes by viewModel.notes.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val selectedNoteId by viewModel.selectedNoteId.collectAsState()
    val isRecording by viewModel.isRecording.collectAsState()
    val isPaused by viewModel.isPaused.collectAsState()
    val audioLevel by viewModel.audioLevel.collectAsState()
    val isTranscribing by viewModel.isTranscribing.collectAsState()
    val durationText by viewModel.durationText.collectAsState()
    val transcriptionStatusText by viewModel.transcriptionStatusText.collectAsState()
    val transcriptionProgress by viewModel.transcriptionProgress.collectAsState()
    val summarizingNoteId by viewModel.summarizingNoteId.collectAsState()
    val playbackState by viewModel.playbackState.collectAsState()

    val installedModels by viewModel.installedModels.collectAsState()
    val activeModelId by viewModel.activeModelId.collectAsState()
    val engineState by viewModel.engineState.collectAsState()
    val modelTransferState by viewModel.modelTransferState.collectAsState()
    val modelsWithUpdates by viewModel.modelsWithUpdates.collectAsState()
    val isCheckingModelUpdates by viewModel.isCheckingModelUpdates.collectAsState()
    val lastModelUpdateCheckMs by viewModel.lastModelUpdateCheckMs.collectAsState()
    val keepScreenOnTranscribing by viewModel.keepScreenOnTranscribing.collectAsState()
    val activeMenuDialog by viewModel.activeMenuDialog.collectAsState()
    val modelManagerInitialTab by viewModel.modelManagerInitialTab.collectAsState()

    val installedLlmModels by viewModel.installedLlmModels.collectAsState()
    val activeLlmModelId by viewModel.activeLlmModelId.collectAsState()
    val llmTransferState by viewModel.llmTransferState.collectAsState()
    val activeLlmModel = installedLlmModels.firstOrNull { it.id == activeLlmModelId }
    val activeLlmModelName = activeLlmModel?.displayName
    val activeLlmSupportsVision = activeLlmModel?.supportsVision == true

    val availableAppUpdate by viewModel.availableAppUpdate.collectAsState()
    val dismissedAppUpdateTag by viewModel.dismissedAppUpdateTag.collectAsState()
    val isCheckingAppUpdate by viewModel.isCheckingAppUpdate.collectAsState()
    val appUpdateDownloadState by viewModel.appUpdateDownloadState.collectAsState()
    val forceShowAppUpdateDialog by viewModel.forceShowAppUpdateDialog.collectAsState()
    var pendingInstallApk by remember { mutableStateOf<File?>(null) }

    val accountSession by viewModel.accountSession.collectAsState()
    val syncSettings by viewModel.syncSettings.collectAsState()
    val syncState by viewModel.syncState.collectAsState()
    val storageUsage by viewModel.storageUsage.collectAsState()
    val serverInfo by viewModel.serverInfo.collectAsState()
    val serverCheckStatus by viewModel.serverCheckStatus.collectAsState()
    val accountSessions by viewModel.accountSessions.collectAsState()
    val accountBusy by viewModel.accountBusy.collectAsState()
    val isLoadingSessions by viewModel.isLoadingSessions.collectAsState()
    val accountError by viewModel.accountError.collectAsState()
    val audioTransferStates by viewModel.audioTransferStates.collectAsState()

    var isSidebarExpanded by rememberSaveable { mutableStateOf(true) }
    var askedNotificationPermOnce by rememberSaveable { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    var activeActionNote by remember { mutableStateOf<VoiceNote?>(null) }
    var activeActionDialog by remember { mutableStateOf<NoteActionType?>(null) }
    var isSavingPackage by remember { mutableStateOf(false) }
    var pendingPackageNote by remember { mutableStateOf<VoiceNote?>(null) }
    var pendingSingleFileExport by remember { mutableStateOf<Pair<VoiceNote, NoteSingleFileExportKind>?>(null) }

    fun runSaveLecturePackage(target: VoiceNote) {
        if (isSavingPackage) return
        isSavingPackage = true
        coroutineScope.launch {
            val res = NoteExporter.saveLecturePackage(
                context = context,
                note = target,
                currentTitle = target.title,
                currentText = target.text,
                currentSummary = target.summary
            )
            isSavingPackage = false
            res.fold(
                onSuccess = { saved ->
                    val msg = if (saved.savedFiles.isEmpty()) {
                        "Нет данных для сохранения в пакет"
                    } else {
                        "Пакет сохранён в папку VoiceNote"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                onFailure = { err ->
                    Toast.makeText(
                        context,
                        "Не удалось сохранить пакет: ${err.localizedMessage ?: "ошибка доступа"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    val allFilesAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val target = pendingPackageNote
        pendingPackageNote = null
        if (target != null && NoteExporter.hasExternalPackageStoragePermission(context)) {
            runSaveLecturePackage(target)
        } else if (target != null) {
            Toast.makeText(
                context,
                "Нет доступа к памяти: включите «Доступ ко всем файлам» для сохранения в папку VoiceNote",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val legacyStoragePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val target = pendingPackageNote
        pendingPackageNote = null
        if (granted && target != null) {
            runSaveLecturePackage(target)
        } else if (target != null) {
            Toast.makeText(
                context,
                "Разрешите доступ к памяти для сохранения пакета в папку VoiceNote",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val pending = pendingSingleFileExport
        pendingSingleFileExport = null
        val targetUri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && targetUri != null && pending != null) {
            val (noteToSave, kind) = pending
            coroutineScope.launch {
                val saveResult = when (kind) {
                    NoteSingleFileExportKind.SUMMARY_MD -> NoteExporter.saveSummaryToUri(
                        context = context,
                        targetUri = targetUri,
                        note = noteToSave,
                        currentTitle = noteToSave.title,
                        currentSummary = noteToSave.summary,
                        asMarkdown = true
                    )
                    NoteSingleFileExportKind.SUMMARY_TXT -> NoteExporter.saveSummaryToUri(
                        context = context,
                        targetUri = targetUri,
                        note = noteToSave,
                        currentTitle = noteToSave.title,
                        currentSummary = noteToSave.summary,
                        asMarkdown = false
                    )
                    NoteSingleFileExportKind.TRANSCRIPT_MD -> NoteExporter.saveTranscriptToUri(
                        context = context,
                        targetUri = targetUri,
                        note = noteToSave,
                        currentTitle = noteToSave.title,
                        currentText = noteToSave.text,
                        asMarkdown = true
                    )
                    NoteSingleFileExportKind.TRANSCRIPT_TXT -> NoteExporter.saveTranscriptToUri(
                        context = context,
                        targetUri = targetUri,
                        note = noteToSave,
                        currentTitle = noteToSave.title,
                        currentText = noteToSave.text,
                        asMarkdown = false
                    )
                    NoteSingleFileExportKind.AUDIO_WAV -> NoteExporter.saveAudioToUri(
                        context = context,
                        targetUri = targetUri,
                        note = noteToSave
                    )
                }
                saveResult.fold(
                    onSuccess = {
                        Toast.makeText(context, "Файл сохранён", Toast.LENGTH_SHORT).show()
                    },
                    onFailure = { err ->
                        Toast.makeText(
                            context,
                            "Не удалось сохранить файл: ${err.localizedMessage ?: "ошибка записи"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                )
            }
        }
    }

    fun requestSaveLecturePackage(target: VoiceNote) {
        if (NoteExporter.hasExternalPackageStoragePermission(context)) {
            runSaveLecturePackage(target)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingPackageNote = target
            Toast.makeText(
                context,
                "Разрешите доступ к файлам для сохранения пакета в папку VoiceNote",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            runCatching {
                allFilesAccessLauncher.launch(intent)
            }.onFailure {
                runCatching {
                    allFilesAccessLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    )
                }.onFailure {
                    pendingPackageNote = null
                }
            }
        } else {
            pendingPackageNote = target
            legacyStoragePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    fun requestSaveSingleFile(target: VoiceNote, kind: NoteSingleFileExportKind) {
        val suggestedName = when (kind) {
            NoteSingleFileExportKind.SUMMARY_MD -> NoteExporter.suggestedSummaryFileName(target.title, asMarkdown = true)
            NoteSingleFileExportKind.SUMMARY_TXT -> NoteExporter.suggestedSummaryFileName(target.title, asMarkdown = false)
            NoteSingleFileExportKind.TRANSCRIPT_MD -> NoteExporter.suggestedTranscriptFileName(target.title, asMarkdown = true)
            NoteSingleFileExportKind.TRANSCRIPT_TXT -> NoteExporter.suggestedTranscriptFileName(target.title, asMarkdown = false)
            NoteSingleFileExportKind.AUDIO_WAV -> NoteExporter.suggestedAudioFileName(target.title)
        }
        pendingSingleFileExport = target to kind
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = kind.mimeType
            putExtra(Intent.EXTRA_TITLE, suggestedName)
        }
        runCatching {
            createDocumentLauncher.launch(intent)
        }.onFailure { err ->
            pendingSingleFileExport = null
            Toast.makeText(
                context,
                "Не удалось открыть выбор папки: ${err.localizedMessage ?: "ошибка"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val openNoteAction: (VoiceNote, NoteActionType) -> Unit = { targetNote, action ->
        activeActionNote = targetNote
        activeActionDialog = action
    }

    // При включённой опции удерживает экран активным на время пакетной расшифровки,
    // чтобы HarmonyOS не сбрасывала процесс с производительных ядер на энергоэффективные
    DisposableEffect(isTranscribing, keepScreenOnTranscribing) {
        val window = (context as? Activity)?.window
        if (isTranscribing && keepScreenOnTranscribing) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val selectedNote = notes.find { it.id == selectedNoteId }
    val isEngineReady = engineState is EngineState.Ready
    val canRecordNow = isEngineReady || !syncSettings.autoTranscribeAfterRecording
    val hasModelUpdates = modelsWithUpdates.isNotEmpty()
    val hasAppUpdate = availableAppUpdate != null

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val apkToInstall = pendingInstallApk
        pendingInstallApk = null
        if (apkToInstall != null && apkToInstall.exists()) {
            if (context.packageManager.canRequestPackageInstalls()) {
                launchApkInstaller(context, apkToInstall)
                viewModel.clearAppUpdateDownloadState()
            } else {
                Toast.makeText(
                    context,
                    "Разрешите установку из неизвестных источников для VoiceNote, чтобы обновить приложение",
                    Toast.LENGTH_LONG
                ).show()
                viewModel.clearAppUpdateDownloadState()
            }
        }
    }

    LaunchedEffect(appUpdateDownloadState) {
        val ready = appUpdateDownloadState as? AppUpdateDownloadState.ReadyToInstall ?: return@LaunchedEffect
        val apkFile = ready.apkFile
        if (!apkFile.exists()) {
            viewModel.clearAppUpdateDownloadState()
            return@LaunchedEffect
        }
        if (context.packageManager.canRequestPackageInstalls()) {
            launchApkInstaller(context, apkFile)
            viewModel.clearAppUpdateDownloadState()
        } else {
            pendingInstallApk = apkFile
            Toast.makeText(
                context,
                "Разрешите установку приложений для VoiceNote, чтобы установить обновление",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
            runCatching {
                unknownSourcesLauncher.launch(intent)
            }.onFailure {
                pendingInstallApk = null
                viewModel.clearAppUpdateDownloadState()
                availableAppUpdate?.htmlUrl?.let { openUrlInBrowser(context, it) }
            }
        }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    // На Android 13+ запрашиваем разрешение на уведомления для прогресс-бара и сигнала готовности расшифровки
    LaunchedEffect(Unit) {
        if (!askedNotificationPermOnce && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askedNotificationPermOnce = true
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.uiMessages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grantResults ->
        val micGranted = grantResults[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            viewModel.startRecording()
        } else {
            Toast.makeText(context, "Для записи необходим доступ к микрофону", Toast.LENGTH_SHORT).show()
        }
    }

    val audioImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importAudioFiles(uris)
        }
    }

    val launchAudioPicker = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        audioImportLauncher.launch(arrayOf("audio/*"))
    }

    val requestStartOrStopRecording = {
        if (isRecording) {
            viewModel.stopRecording()
        } else if (!canRecordNow) {
            viewModel.openModelManager()
        } else {
            val needed = mutableListOf<String>()
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                needed += Manifest.permission.RECORD_AUDIO
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                needed += Manifest.permission.POST_NOTIFICATIONS
            }

            if (needed.isEmpty()) {
                viewModel.startRecording()
            } else {
                permissionsLauncher.launch(needed.toTypedArray())
            }
        }
    }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(activeMenuDialog, selectedNoteId) {
        if (activeMenuDialog != ActiveMenuDialog.NONE) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize()
    ) { paddingValues ->
        FocusDismissHost(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize()
            ) {
            val isCompactWindow = maxWidth < 640.dp
            val sidebarWidth: Dp = if (maxWidth >= 900.dp) 350.dp else 305.dp

            when (activeMenuDialog) {
                ActiveMenuDialog.MODELS -> {
                    ModelManagerDialog(
                        initialTab = modelManagerInitialTab,
                        isCompact = isCompactWindow,
                        installedModels = installedModels,
                        activeModelId = activeModelId,
                        modelsWithUpdates = modelsWithUpdates,
                        isCheckingUpdates = isCheckingModelUpdates || isCheckingAppUpdate,
                        lastUpdateCheckMs = lastModelUpdateCheckMs,
                        engineState = engineState,
                        transferState = modelTransferState,
                        installedLlmModels = installedLlmModels,
                        activeLlmModelId = activeLlmModelId,
                        llmTransferState = llmTransferState,
                        onSelectModel = { viewModel.activateModel(it) },
                        onUpdateInstalledModel = { viewModel.updateInstalledModel(it) },
                        onDeleteModel = { viewModel.deleteInstalledModel(it) },
                        onCheckUpdatesNow = { viewModel.checkModelUpdatesNow() },
                        onDownloadPreset = { viewModel.downloadPresetModel(it) },
                        onDownloadCustomRepo = { viewModel.downloadCustomRepoModel(it) },
                        onCancelTransfer = { viewModel.cancelModelDownload() },
                        onImportZip = { viewModel.importModelFromZip(it) },
                        onImportFiles = { viewModel.importModelFromFiles(it) },
                        onSelectLlmModel = { viewModel.selectLlmModel(it) },
                        onDeleteLlmModel = { viewModel.deleteInstalledLlmModel(it) },
                        onDownloadLlmPreset = { viewModel.downloadLlmPreset(it) },
                        onDownloadCustomLlmRepo = { viewModel.downloadCustomLlmRepo(it) },
                        onImportLlmGgufFiles = { viewModel.importLlmGgufFiles(it) },
                        onCancelLlmTransfer = { viewModel.cancelLlmDownload() },
                        onDismiss = { viewModel.closeMenuDialog() }
                    )
                }

                ActiveMenuDialog.ACCOUNT -> {
                    AccountDialog(
                        isCompact = isCompactWindow,
                        session = accountSession,
                        syncState = syncState,
                        storageUsage = storageUsage,
                        serverInfo = serverInfo,
                        serverCheckStatus = serverCheckStatus,
                        sessions = accountSessions,
                        isBusy = accountBusy,
                        isLoadingSessions = isLoadingSessions,
                        errorMessage = accountError,
                        onClearError = { viewModel.clearAccountError() },
                        onResetServerCheckStatus = { viewModel.resetServerCheckStatus() },
                        onCheckServer = { viewModel.checkSyncServer(it) },
                        onLogin = { url, user, pass -> viewModel.loginAccount(url, user, pass) },
                        onRegister = { url, user, pass, invite ->
                            viewModel.registerAccount(url, user, pass, invite)
                        },
                        onSyncNow = { viewModel.syncNow() },
                        onRefreshSessions = { viewModel.refreshAccountSessions() },
                        onRevokeSession = { viewModel.revokeAccountSession(it) },
                        onLogout = { viewModel.logoutAccount(it) },
                        onDismiss = { viewModel.closeMenuDialog() }
                    )
                }

                ActiveMenuDialog.SETTINGS -> {
                    SettingsDialog(
                        isCompact = isCompactWindow,
                        keepScreenOnTranscribing = keepScreenOnTranscribing,
                        syncSettings = syncSettings,
                        isAccountLoggedIn = accountSession.isLoggedIn,
                        currentAppVersion = viewModel.currentAppVersion,
                        availableAppUpdate = availableAppUpdate,
                        isCheckingAppUpdate = isCheckingAppUpdate,
                        onToggleKeepScreenOn = { viewModel.setKeepScreenOnTranscribing(it) },
                        onToggleAutoTranscribe = { viewModel.setAutoTranscribeAfterRecording(it) },
                        onToggleAutoUploadAudio = { viewModel.setAutoUploadUntranscribedAudio(it) },
                        onToggleAudioWifiOnly = { viewModel.setAudioSyncWifiOnly(it) },
                        onCheckAppUpdateNow = { viewModel.checkAppUpdateNow() },
                        onOpenAppUpdate = { viewModel.openAppUpdateDialog() },
                        onDismiss = { viewModel.closeMenuDialog() }
                    )
                }

                ActiveMenuDialog.NONE -> Unit
            }

            val updateRelease = availableAppUpdate
            if (updateRelease != null &&
                activeMenuDialog == ActiveMenuDialog.NONE &&
                (forceShowAppUpdateDialog || (!isRecording && dismissedAppUpdateTag != updateRelease.tagName))
            ) {
                AppUpdateDialog(
                    release = updateRelease,
                    currentVersion = viewModel.currentAppVersion,
                    downloadState = appUpdateDownloadState,
                    isCompact = isCompactWindow,
                    onUpdateClick = {
                        if (!updateRelease.apkDownloadUrl.isNullOrBlank()) {
                            viewModel.startAppUpdateDownload()
                        } else {
                            openUrlInBrowser(context, updateRelease.htmlUrl)
                        }
                    },
                    onOpenInBrowser = {
                        openUrlInBrowser(context, updateRelease.htmlUrl)
                    },
                    onCancelDownload = {
                        viewModel.cancelAppUpdateDownload()
                    },
                    onDismiss = {
                        viewModel.dismissAppUpdateDialog()
                    }
                )
            }

            val dialogNote = activeActionNote
            val dialogType = activeActionDialog
            if (dialogNote != null && dialogType != null) {
                val closeActionDialog = {
                    activeActionDialog = null
                    activeActionNote = null
                }
                when (dialogType) {
                    NoteActionType.INFO -> {
                        NoteInfoModalDialog(
                            note = dialogNote,
                            isCompact = isCompactWindow,
                            onDismiss = closeActionDialog
                        )
                    }
                    NoteActionType.SAVE_AS -> {
                        SaveNoteAsDialog(
                            note = dialogNote,
                            isCompact = isCompactWindow,
                            isSavingPackage = isSavingPackage,
                            onSavePackageToVoiceNote = {
                                closeActionDialog()
                                requestSaveLecturePackage(dialogNote)
                            },
                            onSaveSingleFile = { kind ->
                                closeActionDialog()
                                requestSaveSingleFile(dialogNote, kind)
                            },
                            onDismiss = closeActionDialog
                        )
                    }
                    NoteActionType.SHARE -> {
                        ShareNoteModalDialog(
                            note = dialogNote,
                            isCompact = isCompactWindow,
                            onShareOption = { kind ->
                                closeActionDialog()
                                when (kind) {
                                    NoteSingleFileExportKind.SUMMARY_MD -> NoteExporter.exportSummaryFile(
                                        context = context,
                                        note = dialogNote,
                                        currentTitle = dialogNote.title,
                                        currentSummary = dialogNote.summary,
                                        asMarkdown = true
                                    )
                                    NoteSingleFileExportKind.SUMMARY_TXT -> NoteExporter.exportSummaryFile(
                                        context = context,
                                        note = dialogNote,
                                        currentTitle = dialogNote.title,
                                        currentSummary = dialogNote.summary,
                                        asMarkdown = false
                                    )
                                    NoteSingleFileExportKind.TRANSCRIPT_MD -> NoteExporter.exportTranscriptFile(
                                        context = context,
                                        note = dialogNote,
                                        currentTitle = dialogNote.title,
                                        currentText = dialogNote.text,
                                        asMarkdown = true
                                    )
                                    NoteSingleFileExportKind.TRANSCRIPT_TXT -> NoteExporter.exportTranscriptFile(
                                        context = context,
                                        note = dialogNote,
                                        currentTitle = dialogNote.title,
                                        currentText = dialogNote.text,
                                        asMarkdown = false
                                    )
                                    NoteSingleFileExportKind.AUDIO_WAV -> NoteExporter.shareAudioFile(
                                        context = context,
                                        note = dialogNote,
                                        currentTitle = dialogNote.title
                                    )
                                }
                            },
                            onDismiss = closeActionDialog
                        )
                    }
                    NoteActionType.DELETE -> {
                        DeleteNoteConfirmDialog(
                            note = dialogNote,
                            onConfirmDelete = {
                                closeActionDialog()
                                viewModel.deleteNote(dialogNote.id)
                            },
                            onDismiss = closeActionDialog
                        )
                    }
                }
            }

            BackHandler(enabled = isCompactWindow && selectedNote != null) {
                viewModel.selectNote(null)
            }

            if (isCompactWindow) {
                if (selectedNote == null) {
                    NotesSidebarPane(
                        notes = notes,
                        selectedNoteId = selectedNoteId,
                        searchQuery = searchQuery,
                        engineState = engineState,
                        hasModelUpdates = hasModelUpdates,
                        hasAppUpdate = hasAppUpdate,
                        canRecordNow = canRecordNow,
                        accountSession = accountSession,
                        syncState = syncState,
                        isRecording = isRecording,
                        isPaused = isPaused,
                        audioLevel = audioLevel,
                        isTranscribing = isTranscribing,
                        durationText = durationText,
                        transcriptionStatusText = transcriptionStatusText,
                        transcriptionProgress = transcriptionProgress,
                        onSearchQueryChange = { viewModel.setSearchQuery(it) },
                        onSelectNote = { viewModel.selectNote(it) },
                        onNoteAction = openNoteAction,
                        onCreateEmptyNote = { viewModel.createEmptyNote() },
                        onImportAudio = launchAudioPicker,
                        onOpenModelManager = { viewModel.openModelManager(initialTab = 0) },
                        onOpenAccountDialog = { viewModel.openAccountDialog() },
                        onOpenSettingsDialog = { viewModel.openSettingsDialog() },
                        onSyncNow = { viewModel.syncNow() },
                        onStartOrStopRecording = requestStartOrStopRecording,
                        onTogglePauseRecording = { viewModel.togglePauseRecording() },
                        onCancelTranscription = { viewModel.cancelTranscription() },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (isRecording) {
                            CompactLiveRecordingStrip(
                                isPaused = isPaused,
                                audioLevel = audioLevel,
                                durationText = durationText,
                                onTogglePause = { viewModel.togglePauseRecording() },
                                onStop = { viewModel.stopRecording() }
                            )
                        }
                        NoteEditor(
                            note = selectedNote,
                            isCompactWindow = true,
                            isSidebarVisible = false,
                            onToggleSidebar = {},
                            onBackToList = { viewModel.selectNote(null) },
                            isBusyTranscribing = isTranscribing,
                            isSummarizingThisNote = summarizingNoteId == selectedNote.id,
                            summarizingStatusText = transcriptionStatusText,
                            summarizingProgress = transcriptionProgress,
                            activeLlmModelName = activeLlmModelName,
                            activeLlmSupportsVision = activeLlmSupportsVision,
                            playbackState = playbackState,
                            onTitleChange = { id, newTitle -> viewModel.onNoteTitleEdited(id, newTitle) },
                            onTextChange = { id, newText -> viewModel.onNoteTextEdited(id, newText) },
                            onSummaryChange = { id, newSummary -> viewModel.onNoteSummaryEdited(id, newSummary) },
                            onFlushSave = { id, title, text, summary -> viewModel.flushNoteEdits(id, title, text, summary) },
                            onRetranscribe = { id -> viewModel.retranscribeNote(id) },
                            onAttachPhotos = { noteId, uris -> viewModel.attachPhotosToNote(noteId, uris) },
                            onRemovePhoto = { noteId, path -> viewModel.removePhotoFromNote(noteId, path) },
                            onSummarizeNote = { id, curTitle, curText, photos, style ->
                                viewModel.summarizeNote(id, curTitle, curText, photos, style)
                            },
                            onCancelBackgroundWork = { viewModel.cancelTranscription() },
                            onTogglePlayAudio = { path -> viewModel.togglePlayAudio(path) },
                            onSeekAudioTo = { path, ms -> viewModel.seekAudioTo(path, ms) },
                            onJumpToTimestamp = { path, ms -> viewModel.playAudioFromTimestamp(path, ms) },
                            onSkipAudioRelative = { path, delta -> viewModel.skipAudioRelative(path, delta) },
                            onCyclePlaybackSpeed = { viewModel.cyclePlaybackSpeed() },
                            onImportAudioClick = launchAudioPicker,
                            onNoteAction = openNoteAction,
                            onOpenModelManager = { viewModel.openModelManager(initialTab = 0) },
                            onOpenLlmModelManager = { viewModel.openModelManager(initialTab = 1) },
                            hasInstalledModel = isEngineReady,
                            isAccountLoggedIn = accountSession.isLoggedIn,
                            audioTransferState = audioTransferStates[selectedNote.id],
                            onUploadNoteAudio = { id -> viewModel.uploadNoteAudio(id) },
                            onDownloadNoteAudio = { id, andTranscribe -> viewModel.downloadNoteAudio(id, andTranscribe) },
                            onDeleteRemoteAudio = { id -> viewModel.deleteRemoteAudio(id) },
                            onCancelAudioTransfer = { id -> viewModel.cancelAudioTransfer(id) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            } else {
                Row(modifier = Modifier.fillMaxSize()) {
                    AnimatedVisibility(visible = isSidebarExpanded) {
                        Row(modifier = Modifier.fillMaxHeight()) {
                            NotesSidebarPane(
                                notes = notes,
                                selectedNoteId = selectedNoteId,
                                searchQuery = searchQuery,
                                engineState = engineState,
                                hasModelUpdates = hasModelUpdates,
                                hasAppUpdate = hasAppUpdate,
                                canRecordNow = canRecordNow,
                                accountSession = accountSession,
                                syncState = syncState,
                                isRecording = isRecording,
                                isPaused = isPaused,
                                audioLevel = audioLevel,
                                isTranscribing = isTranscribing,
                                durationText = durationText,
                                transcriptionStatusText = transcriptionStatusText,
                                transcriptionProgress = transcriptionProgress,
                                onSearchQueryChange = { viewModel.setSearchQuery(it) },
                                onSelectNote = { viewModel.selectNote(it) },
                                onNoteAction = openNoteAction,
                                onCreateEmptyNote = { viewModel.createEmptyNote() },
                                onImportAudio = launchAudioPicker,
                                onOpenModelManager = { viewModel.openModelManager(initialTab = 0) },
                                onOpenAccountDialog = { viewModel.openAccountDialog() },
                                onOpenSettingsDialog = { viewModel.openSettingsDialog() },
                                onSyncNow = { viewModel.syncNow() },
                                onStartOrStopRecording = requestStartOrStopRecording,
                                onTogglePauseRecording = { viewModel.togglePauseRecording() },
                                onCancelTranscription = { viewModel.cancelTranscription() },
                                modifier = Modifier
                                    .width(sidebarWidth)
                                    .fillMaxHeight()
                            )
                            VerticalDivider(color = MaterialTheme.colorScheme.outline)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        if (isRecording && !isSidebarExpanded) {
                            CompactLiveRecordingStrip(
                                isPaused = isPaused,
                                audioLevel = audioLevel,
                                durationText = durationText,
                                onTogglePause = { viewModel.togglePauseRecording() },
                                onStop = { viewModel.stopRecording() }
                            )
                        }

                        NoteEditor(
                            note = selectedNote,
                            isCompactWindow = false,
                            isSidebarVisible = isSidebarExpanded,
                            onToggleSidebar = { isSidebarExpanded = !isSidebarExpanded },
                            onBackToList = {},
                            isBusyTranscribing = isTranscribing,
                            isSummarizingThisNote = selectedNote != null && summarizingNoteId == selectedNote.id,
                            summarizingStatusText = transcriptionStatusText,
                            summarizingProgress = transcriptionProgress,
                            activeLlmModelName = activeLlmModelName,
                            activeLlmSupportsVision = activeLlmSupportsVision,
                            playbackState = playbackState,
                            onTitleChange = { id, newTitle -> viewModel.onNoteTitleEdited(id, newTitle) },
                            onTextChange = { id, newText -> viewModel.onNoteTextEdited(id, newText) },
                            onSummaryChange = { id, newSummary -> viewModel.onNoteSummaryEdited(id, newSummary) },
                            onFlushSave = { id, title, text, summary -> viewModel.flushNoteEdits(id, title, text, summary) },
                            onRetranscribe = { id -> viewModel.retranscribeNote(id) },
                            onAttachPhotos = { noteId, uris -> viewModel.attachPhotosToNote(noteId, uris) },
                            onRemovePhoto = { noteId, path -> viewModel.removePhotoFromNote(noteId, path) },
                            onSummarizeNote = { id, curTitle, curText, photos, style ->
                                viewModel.summarizeNote(id, curTitle, curText, photos, style)
                            },
                            onCancelBackgroundWork = { viewModel.cancelTranscription() },
                            onTogglePlayAudio = { path -> viewModel.togglePlayAudio(path) },
                            onSeekAudioTo = { path, ms -> viewModel.seekAudioTo(path, ms) },
                            onJumpToTimestamp = { path, ms -> viewModel.playAudioFromTimestamp(path, ms) },
                            onSkipAudioRelative = { path, delta -> viewModel.skipAudioRelative(path, delta) },
                            onCyclePlaybackSpeed = { viewModel.cyclePlaybackSpeed() },
                            onImportAudioClick = launchAudioPicker,
                            onNoteAction = openNoteAction,
                            onOpenModelManager = { viewModel.openModelManager(initialTab = 0) },
                            onOpenLlmModelManager = { viewModel.openModelManager(initialTab = 1) },
                            hasInstalledModel = isEngineReady,
                            isAccountLoggedIn = accountSession.isLoggedIn,
                            audioTransferState = selectedNote?.let { audioTransferStates[it.id] },
                            onUploadNoteAudio = { id -> viewModel.uploadNoteAudio(id) },
                            onDownloadNoteAudio = { id, andTranscribe -> viewModel.downloadNoteAudio(id, andTranscribe) },
                            onDeleteRemoteAudio = { id -> viewModel.deleteRemoteAudio(id) },
                            onCancelAudioTransfer = { id -> viewModel.cancelAudioTransfer(id) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun NotesSidebarPane(
    notes: List<VoiceNote>,
    selectedNoteId: String?,
    searchQuery: String,
    engineState: EngineState,
    hasModelUpdates: Boolean,
    hasAppUpdate: Boolean,
    canRecordNow: Boolean,
    accountSession: AccountSessionState,
    syncState: SyncState,
    isRecording: Boolean,
    isPaused: Boolean,
    audioLevel: Float,
    isTranscribing: Boolean,
    durationText: String,
    transcriptionStatusText: String?,
    transcriptionProgress: Float?,
    onSearchQueryChange: (String) -> Unit,
    onSelectNote: (String) -> Unit,
    onNoteAction: (VoiceNote, NoteActionType) -> Unit,
    onCreateEmptyNote: () -> Unit,
    onImportAudio: () -> Unit,
    onOpenModelManager: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenSettingsDialog: () -> Unit,
    onSyncNow: () -> Unit,
    onStartOrStopRecording: () -> Unit,
    onTogglePauseRecording: () -> Unit,
    onCancelTranscription: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isSearchExpanded by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }
    var isAddExpanded by rememberSaveable { mutableStateOf(false) }
    var accountMenuExpanded by remember { mutableStateOf(false) }
    val sidebarFocusManager = LocalFocusManager.current
    val sidebarKeyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(isRecording) {
        if (isRecording) {
            isAddExpanded = false
        }
    }

    Column(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "VoiceNote",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SidebarHeaderIconButton(
                        iconRes = R.drawable.ic_ci_search,
                        contentDescription = if (isSearchExpanded) "Скрыть поиск" else "Поиск по заметкам",
                        isActive = isSearchExpanded,
                        hasAccentIndicator = !isSearchExpanded && searchQuery.isNotBlank(),
                        onClick = {
                            if (isSearchExpanded) {
                                isSearchExpanded = false
                                sidebarFocusManager.clearFocus(force = true)
                                sidebarKeyboardController?.hide()
                            } else {
                                isSearchExpanded = true
                                isAddExpanded = false
                            }
                        }
                    )

                    SidebarHeaderIconButton(
                        iconRes = R.drawable.ic_ci_add,
                        contentDescription = if (isAddExpanded) "Скрыть добавление" else "Импорт или новая заметка",
                        isActive = isAddExpanded,
                        onClick = {
                            if (isAddExpanded) {
                                isAddExpanded = false
                            } else {
                                isAddExpanded = true
                                if (isSearchExpanded) {
                                    isSearchExpanded = false
                                    sidebarFocusManager.clearFocus(force = true)
                                    sidebarKeyboardController?.hide()
                                }
                            }
                        }
                    )

                    SidebarAccountMenuButton(
                        expanded = accountMenuExpanded,
                        engineState = engineState,
                        hasModelUpdates = hasModelUpdates,
                        hasAppUpdate = hasAppUpdate,
                        accountSession = accountSession,
                        syncState = syncState,
                        onToggleMenu = {
                            sidebarFocusManager.clearFocus(force = true)
                            sidebarKeyboardController?.hide()
                            accountMenuExpanded = !accountMenuExpanded
                        },
                        onDismissMenu = { accountMenuExpanded = false },
                        onOpenAccountDialog = onOpenAccountDialog,
                        onOpenModelManager = onOpenModelManager,
                        onOpenSettingsDialog = onOpenSettingsDialog,
                        onSyncNow = onSyncNow
                    )
                }
            }

            AnimatedVisibility(
                visible = isSearchExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = { Text("Поиск по заметкам...") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                sidebarFocusManager.clearFocus(force = true)
                                sidebarKeyboardController?.hide()
                            }
                        ),
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_search),
                                contentDescription = "Поиск",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchQueryChange("") }) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_close),
                                        contentDescription = "Очистить поиск",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .trackFocusInput()
                    )
                }
            }

            AnimatedVisibility(
                visible = isAddExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                isAddExpanded = false
                                onImportAudio()
                            },
                            enabled = !isRecording,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_import),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Импорт аудио",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = {
                                isAddExpanded = false
                                onCreateEmptyNote()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_add),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Новая заметка",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        Box(modifier = Modifier.weight(1f)) {
            NoteList(
                notes = notes,
                selectedNoteId = selectedNoteId,
                onNoteClick = onSelectNote,
                onNoteAction = onNoteAction
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isTranscribing) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = transcriptionStatusText ?: "Расшифровка в фоне...",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        onClick = onCancelTranscription,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = "Отмена",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (transcriptionProgress != null) {
                    LinearProgressIndicator(
                        progress = { transcriptionProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            } else {
                if (isRecording) {
                    AudioWaveform(
                        isRecording = true,
                        isPaused = isPaused,
                        audioLevel = audioLevel,
                        barCount = 26
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onStartOrStopRecording,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when {
                                isRecording -> MaterialTheme.colorScheme.error
                                canRecordNow -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = when {
                                isRecording -> Color.White
                                canRecordNow -> MaterialTheme.colorScheme.onPrimary
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (isRecording) R.drawable.ic_ci_stop else R.drawable.ic_ci_mic
                            ),
                            contentDescription = "Record Status",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                isRecording -> "Стоп"
                                canRecordNow -> "Запись"
                                engineState is EngineState.Loading -> "Загрузка..."
                                else -> "Модель..."
                            }
                        )
                    }

                    if (isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onTogglePauseRecording,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                painter = painterResource(
                                    id = if (isPaused) R.drawable.ic_ci_play else R.drawable.ic_ci_pause
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(if (isPaused) "Дальше" else "Пауза")
                        }
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    if (isRecording || durationText != "00:00") {
                        Text(
                            text = if (isPaused) "Пауза $durationText" else durationText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = if (isPaused) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactLiveRecordingStrip(
    isPaused: Boolean,
    audioLevel: Float,
    durationText: String,
    onTogglePause: () -> Unit,
    onStop: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isPaused) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_pause),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(14.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (isPaused) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                )
            }

            AudioWaveform(
                isRecording = true,
                isPaused = isPaused,
                audioLevel = audioLevel,
                barCount = 16,
                modifier = Modifier.weight(1f)
            )

            OutlinedButton(
                onClick = onTogglePause,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(
                    painter = painterResource(
                        id = if (isPaused) R.drawable.ic_ci_play else R.drawable.ic_ci_pause
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(if (isPaused) "Дальше" else "Пауза", style = MaterialTheme.typography.labelSmall)
            }

            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_stop),
                    contentDescription = null,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text("Стоп", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun SidebarHeaderIconButton(
    iconRes: Int,
    contentDescription: String,
    isActive: Boolean,
    hasAccentIndicator: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        isActive -> MaterialTheme.colorScheme.primary
        hasAccentIndicator -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    }
    val borderColor = when {
        isActive -> MaterialTheme.colorScheme.primary
        hasAccentIndicator -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outline
    }
    val iconTint = when {
        isActive -> MaterialTheme.colorScheme.onPrimary
        hasAccentIndicator -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = bgColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = contentDescription,
                    tint = iconTint,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
        if (hasAccentIndicator) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondary)
                    .border(1.2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            )
        }
    }
}

@Composable
private fun SidebarAccountMenuButton(
    expanded: Boolean,
    engineState: EngineState,
    hasModelUpdates: Boolean,
    hasAppUpdate: Boolean,
    accountSession: AccountSessionState,
    syncState: SyncState,
    onToggleMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenModelManager: () -> Unit,
    onOpenSettingsDialog: () -> Unit,
    onSyncNow: () -> Unit
) {
    val hasAnyUpdates = hasModelUpdates || hasAppUpdate
    val (accountDotColor, accountSubtitle) = when {
        accountSession.requiresReauth -> MaterialTheme.colorScheme.error to "Требуется повторный вход"
        !accountSession.isLoggedIn -> MaterialTheme.colorScheme.outline to "Офлайн • Подключить"
        syncState is SyncState.Syncing -> MaterialTheme.colorScheme.primary to "@${accountSession.username.orEmpty()} • Синк..."
        syncState is SyncState.Error -> MaterialTheme.colorScheme.error to "@${accountSession.username.orEmpty()} • Ошибка"
        else -> Color(0xFF5DBE7E) to "@${accountSession.username.orEmpty()} • Синхронизировано"
    }

    val (modelDotColor, modelSubtitle) = when (engineState) {
        is EngineState.Ready -> Color(0xFF5DBE7E) to engineState.model.displayName
        is EngineState.Loading -> Color(0xFFE0B458) to "Загрузка: ${engineState.modelName}..."
        is EngineState.NoModel -> Color(0xFFE08C58) to "Модель не установлена"
        is EngineState.Error -> MaterialTheme.colorScheme.error to "Ошибка модели"
    }

    val buttonStatusDot: Color? = when {
        accountSession.requiresReauth || syncState is SyncState.Error || engineState is EngineState.Error ->
            MaterialTheme.colorScheme.error
        syncState is SyncState.Syncing -> MaterialTheme.colorScheme.primary
        accountSession.isLoggedIn -> Color(0xFF5DBE7E)
        engineState is EngineState.NoModel -> Color(0xFFE08C58)
        else -> null
    }

    Box {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (expanded) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleMenu)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_user),
                    contentDescription = "Аккаунт, модели и настройки",
                    tint = if (expanded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (buttonStatusDot != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(buttonStatusDot)
                    .border(1.4.dp, MaterialTheme.colorScheme.surface, CircleShape)
            )
        }

        if (hasAnyUpdates) {
            UpdateAlertBadge(
                borderColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 3.dp, y = (-3).dp)
                    .size(14.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissMenu,
            offset = DpOffset(0.dp, 4.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.widthIn(min = 232.dp, max = 276.dp)
        ) {
            DropdownMenuItem(
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Аккаунт",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(accountDotColor)
                            )
                            Text(
                                text = accountSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_user),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    onDismissMenu()
                    onOpenAccountDialog()
                }
            )

            DropdownMenuItem(
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Модели",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(modelDotColor)
                            )
                            Text(
                                text = modelSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_mic),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = if (hasModelUpdates) {
                    {
                        UpdateAlertBadge(
                            borderColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else null,
                onClick = {
                    onDismissMenu()
                    onOpenModelManager()
                }
            )

            DropdownMenuItem(
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Настройки",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (hasAppUpdate) "Доступно обновление приложения" else "Производительность и запись",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasAppUpdate) Color(0xFFE26D4B) else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_settings),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = if (hasAppUpdate) {
                    {
                        UpdateAlertBadge(
                            borderColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else null,
                onClick = {
                    onDismissMenu()
                    onOpenSettingsDialog()
                }
            )

            if (accountSession.isLoggedIn) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                    modifier = Modifier.padding(vertical = 2.dp)
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (syncState is SyncState.Syncing) "Синхронизация..." else "Синхронизировать",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_reload),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    enabled = syncState !is SyncState.Syncing,
                    onClick = {
                        onDismissMenu()
                        onSyncNow()
                    }
                )
            }
        }
    }
}

@Composable
private fun UpdateAlertBadge(
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFFE26D4B))
            .border(1.2.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            drawLine(
                color = Color.White,
                start = Offset(cx, size.height * 0.24f),
                end = Offset(cx, size.height * 0.56f),
                strokeWidth = size.width * 0.16f,
                cap = StrokeCap.Round
            )
            drawCircle(
                color = Color.White,
                radius = size.width * 0.085f,
                center = Offset(cx, size.height * 0.76f)
            )
        }
    }
}

private fun launchApkInstaller(context: Context, apkFile: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }.onFailure { err ->
        Toast.makeText(
            context,
            "Не удалось открыть установщик: ${err.localizedMessage ?: "ошибка"}",
            Toast.LENGTH_LONG
        ).show()
    }
}

private fun openUrlInBrowser(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure { err ->
        Toast.makeText(
            context,
            "Не удалось открыть ссылку: ${err.localizedMessage ?: "нет браузера"}",
            Toast.LENGTH_SHORT
        ).show()
    }
}
