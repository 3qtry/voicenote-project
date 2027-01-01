package com.example.voicenote.ui.models

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.voicenote.R
import com.example.voicenote.asr.AsrModelPresets
import com.example.voicenote.asr.EngineState
import com.example.voicenote.asr.HuggingFacePreset
import com.example.voicenote.asr.InstalledAsrModel
import com.example.voicenote.asr.ModelTransferState
import com.example.voicenote.llm.InstalledLlmModel
import com.example.voicenote.llm.LlmHuggingFacePreset
import com.example.voicenote.llm.LlmModelPresets
import com.example.voicenote.llm.LlmTransferState
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionDto
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.sync.AccountSessionState
import com.example.voicenote.sync.LogoutLocalDataPolicy
import com.example.voicenote.sync.SyncSettings
import com.example.voicenote.sync.SyncState
import com.example.voicenote.ui.components.FocusDismissHost
import com.example.voicenote.ui.components.trackFocusInput
import com.example.voicenote.ui.sync.AccountSyncTabContent
import com.example.voicenote.update.AppReleaseInfo
import com.example.voicenote.update.AppUpdateManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("BatteryLife")
@Composable
fun ModelManagerDialog(
    initialTab: Int = 0,
    isCompact: Boolean = false,
    installedModels: List<InstalledAsrModel>,
    activeModelId: String?,
    modelsWithUpdates: Set<String>,
    isCheckingUpdates: Boolean,
    lastUpdateCheckMs: Long,
    keepScreenOnTranscribing: Boolean,
    engineState: EngineState,
    transferState: ModelTransferState,
    installedLlmModels: List<InstalledLlmModel>,
    activeLlmModelId: String?,
    llmTransferState: LlmTransferState,
    currentAppVersion: String = "",
    availableAppUpdate: AppReleaseInfo? = null,
    onOpenAppUpdate: () -> Unit = {},
    onSelectModel: (String) -> Unit,
    onUpdateInstalledModel: (InstalledAsrModel) -> Unit,
    onDeleteModel: (String) -> Unit,
    onCheckUpdatesNow: () -> Unit,
    onToggleKeepScreenOn: (Boolean) -> Unit,
    onDownloadPreset: (HuggingFacePreset) -> Unit,
    onDownloadCustomRepo: (String) -> Unit,
    onCancelTransfer: () -> Unit,
    onImportZip: (Uri) -> Unit,
    onImportFiles: (List<Uri>) -> Unit,
    onSelectLlmModel: (String) -> Unit,
    onDeleteLlmModel: (String) -> Unit,
    onDownloadLlmPreset: (LlmHuggingFacePreset) -> Unit,
    onDownloadCustomLlmRepo: (String) -> Unit,
    onImportLlmGgufFiles: (List<Uri>) -> Unit,
    onCancelLlmTransfer: () -> Unit,
    accountSession: AccountSessionState = AccountSessionState(),
    syncSettings: SyncSettings = SyncSettings(),
    syncState: SyncState = SyncState.Idle,
    storageUsage: StorageUsageDto? = null,
    serverInfo: ServerInfoResponse? = null,
    accountSessions: List<SessionDto> = emptyList(),
    accountBusy: Boolean = false,
    isLoadingSessions: Boolean = false,
    accountError: String? = null,
    onClearAccountError: () -> Unit = {},
    onCheckSyncServer: (String) -> Unit = {},
    onLoginAccount: (String, String, String) -> Unit = { _, _, _ -> },
    onRegisterAccount: (String, String, String, String?) -> Unit = { _, _, _, _ -> },
    onSyncNow: () -> Unit = {},
    onRefreshAccountSessions: () -> Unit = {},
    onRevokeAccountSession: (String) -> Unit = {},
    onLogoutAccount: (LogoutLocalDataPolicy) -> Unit = {},
    onToggleAutoTranscribe: (Boolean) -> Unit = {},
    onToggleAutoUploadAudio: (Boolean) -> Unit = {},
    onToggleAudioWifiOnly: (Boolean) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    var customRepoInput by remember { mutableStateOf("") }
    var customLlmRepoInput by remember { mutableStateOf("") }
    var ignoringBatteryOpt by remember {
        mutableStateOf(
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.isIgnoringBatteryOptimizations(context.packageName)
            }.getOrDefault(false)
        )
    }

    val batteryOptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        ignoringBatteryOpt = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportZip(uri)
    }

    val multiFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onImportFiles(uris)
    }

    val ggufPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onImportLlmGgufFiles(uris)
    }

    val isAsrBusy = transferState is ModelTransferState.FetchingManifest ||
        transferState is ModelTransferState.Downloading ||
        transferState is ModelTransferState.Importing

    val isLlmBusy = llmTransferState is LlmTransferState.FetchingManifest ||
        llmTransferState is LlmTransferState.Downloading ||
        llmTransferState is LlmTransferState.Importing

    val isAnyBusy = isAsrBusy || isLlmBusy

    Dialog(
        onDismissRequest = { if (!isAnyBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogFocusManager = LocalFocusManager.current
        val dialogKeyboardController = LocalSoftwareKeyboardController.current

        LaunchedEffect(selectedTab) {
            dialogFocusManager.clearFocus(force = true)
            dialogKeyboardController?.hide()
        }

        FocusDismissHost(
            modifier = Modifier
                .fillMaxWidth(if (isCompact) 0.95f else 0.92f)
                .widthIn(max = 760.dp)
                .heightIn(max = 800.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(if (isCompact) 16.dp else 24.dp)
            ) {
                val checkSubtitle = remember(selectedTab, lastUpdateCheckMs, isCheckingUpdates, accountSession.isLoggedIn, accountSession.username) {
                    when (selectedTab) {
                        3 -> "Производительность, экран и параметры записи"
                        2 -> if (accountSession.isLoggedIn) {
                            "Аккаунт @${accountSession.username.orEmpty()} • Синхронизация текстов и транзитное аудио"
                        } else {
                            "Синхронизация между устройствами • Опционально, работает с вашим VPS"
                        }
                        1 -> "Локальные LLM (.gguf) • Загружаются только при создании конспекта"
                        else -> when {
                            isCheckingUpdates -> "Проверка обновлений на Hugging Face..."
                            lastUpdateCheckMs > 0L -> {
                                val sdf = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.forLanguageTag("ru"))
                                "Фоновая автопроверка раз в 3 дня • Проверено: ${sdf.format(Date(lastUpdateCheckMs))}"
                            }
                            else -> "Модели работают офлайн • Автопроверка обновлений раз в 3 дня"
                        }
                    }
                }

                if (isCompact) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Настройки и модели",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onCheckUpdatesNow,
                                    enabled = !isAnyBusy && !isCheckingUpdates,
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_reload),
                                        contentDescription = "Проверить обновления",
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onDismiss,
                                    enabled = !isAnyBusy,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_close),
                                        contentDescription = "Закрыть",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = checkSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Настройки и модели",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = checkSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = onCheckUpdatesNow,
                                enabled = !isAnyBusy && !isCheckingUpdates,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_reload),
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isCheckingUpdates) "Проверка..." else "Проверить",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }

                            TextButton(
                                onClick = onDismiss,
                                enabled = !isAnyBusy
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_close),
                                    contentDescription = "Закрыть",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Закрыть")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (availableAppUpdate != null) {
                    AppUpdateAvailableBanner(
                        release = availableAppUpdate,
                        currentVersion = currentAppVersion,
                        isCompact = isCompact,
                        enabled = !isAnyBusy,
                        onUpdateClick = onOpenAppUpdate
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }

                // Переключатель вкладок: Речь (ASR), Конспект (LLM), Аккаунт и Настройки
                val asrTabLabel = if (isCompact) {
                    "Речь (${installedModels.size})"
                } else {
                    "Речь • ${installedModels.size}"
                }
                val llmTabLabel = if (isCompact) {
                    "LLM (${installedLlmModels.size})"
                } else {
                    "LLM • ${installedLlmModels.size}"
                }
                val accountTabLabel = if (isCompact) {
                    if (accountSession.isLoggedIn) "Аккаунт ✓" else "Аккаунт"
                } else {
                    if (accountSession.isLoggedIn) "@${accountSession.username.orEmpty()}" else "Аккаунт"
                }
                val settingsTabLabel = "Настройки"

                val tabs = listOf(
                    Triple(0, R.drawable.ic_ci_mic, asrTabLabel),
                    Triple(1, R.drawable.ic_ci_book, llmTabLabel),
                    Triple(2, R.drawable.ic_ci_user, accountTabLabel),
                    Triple(3, R.drawable.ic_ci_settings, settingsTabLabel)
                )

                if (isCompact) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tabs.chunked(2).forEach { rowTabs ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowTabs.forEach { (idx, iconRes, label) ->
                                    DialogTabButton(
                                        selected = selectedTab == idx,
                                        iconRes = iconRes,
                                        label = label,
                                        isCompact = true,
                                        onClick = { selectedTab = idx },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        tabs.forEach { (idx, iconRes, label) ->
                            DialogTabButton(
                                selected = selectedTab == idx,
                                iconRes = iconRes,
                                label = label,
                                isCompact = false,
                                onClick = { selectedTab = idx },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (selectedTab == 0) {
                    val showEngineBanner = engineState !is EngineState.NoModel
                    if (showEngineBanner) {
                        EngineStatusBanner(engineState = engineState)
                    }

                    if (transferState !is ModelTransferState.Idle) {
                        if (showEngineBanner) {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        TransferProgressCard(
                            transferState = transferState,
                            onCancel = onCancelTransfer
                        )
                    }

                    if (showEngineBanner || transferState !is ModelTransferState.Idle) {
                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        SectionHeader("Установленные модели речи (${installedModels.size})")
                        if (installedModels.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Пока нет установленных моделей речи. Скачайте GigaAM-v4 ниже или импортируйте заранее скачанные файлы.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        } else {
                            installedModels.forEach { model ->
                                InstalledModelCard(
                                    model = model,
                                    isActive = model.id == activeModelId,
                                    hasUpdate = model.id in modelsWithUpdates,
                                    enabled = !isAsrBusy,
                                    isCompact = isCompact,
                                    onSelect = { onSelectModel(model.id) },
                                    onUpdate = { onUpdateInstalledModel(model) },
                                    onDelete = { onDeleteModel(model.id) }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                        SectionHeader("Офлайн-импорт с устройства")
                        Text(
                            text = "Если вы скачали модель через браузер или скопировали по USB, выберите ZIP-архив либо сразу комплект файлов (.onnx + tokens.txt).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (isCompact) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        zipPickerLauncher.launch(
                                            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")
                                        )
                                    },
                                    enabled = !isAsrBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_archive),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Импорт ZIP-архива", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = {
                                        multiFilePickerLauncher.launch(arrayOf("*/*"))
                                    },
                                    enabled = !isAsrBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_folder),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Выбрать файлы (.onnx + tokens)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        zipPickerLauncher.launch(
                                            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")
                                        )
                                    },
                                    enabled = !isAsrBusy,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_archive),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Импорт ZIP-архива")
                                }
                                OutlinedButton(
                                    onClick = {
                                        multiFilePickerLauncher.launch(arrayOf("*/*"))
                                    },
                                    enabled = !isAsrBusy,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_folder),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Выбрать файлы (.onnx + tokens)")
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                        SectionHeader("Скачать с Hugging Face")
                        AsrModelPresets.presets.forEach { preset ->
                            val isInstalled = installedModels.any { it.id == preset.id }
                            PresetModelCard(
                                preset = preset,
                                isInstalled = isInstalled,
                                hasUpdate = preset.id in modelsWithUpdates,
                                enabled = !isAsrBusy,
                                isCompact = isCompact,
                                onDownload = { onDownloadPreset(preset) }
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Другой совместимый репозиторий Hugging Face (sherpa-onnx):",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (isCompact) {
                                OutlinedTextField(
                                    value = customRepoInput,
                                    onValueChange = { customRepoInput = it },
                                    placeholder = { Text("автор/репозиторий (напр. Altushkins/GigaAM-v4-onnx)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(
                                        onDone = {
                                            dialogFocusManager.clearFocus(force = true)
                                            dialogKeyboardController?.hide()
                                        }
                                    ),
                                    enabled = !isAsrBusy,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .trackFocusInput()
                                )
                                Button(
                                    onClick = {
                                        if (customRepoInput.isNotBlank()) {
                                            dialogFocusManager.clearFocus(force = true)
                                            dialogKeyboardController?.hide()
                                            onDownloadCustomRepo(customRepoInput)
                                        }
                                    },
                                    enabled = !isAsrBusy && customRepoInput.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_download),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Загрузить")
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = customRepoInput,
                                        onValueChange = { customRepoInput = it },
                                        placeholder = { Text("автор/репозиторий (например, Altushkins/GigaAM-v4-onnx)") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(
                                            onDone = {
                                                dialogFocusManager.clearFocus(force = true)
                                                dialogKeyboardController?.hide()
                                            }
                                        ),
                                        enabled = !isAsrBusy,
                                        modifier = Modifier
                                            .weight(1f)
                                            .trackFocusInput()
                                    )
                                    Button(
                                        onClick = {
                                            if (customRepoInput.isNotBlank()) {
                                                dialogFocusManager.clearFocus(force = true)
                                                dialogKeyboardController?.hide()
                                                onDownloadCustomRepo(customRepoInput)
                                            }
                                        },
                                        enabled = !isAsrBusy && customRepoInput.isNotBlank()
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_ci_download),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Загрузить")
                                    }
                                }
                            }
                        }
                    }
                } else if (selectedTab == 1) {
                    val activeLlm = installedLlmModels.firstOrNull { it.id == activeLlmModelId }
                    if (activeLlm != null) {
                        LlmStatusBanner(activeModel = activeLlm)
                    }

                    if (llmTransferState !is LlmTransferState.Idle) {
                        if (activeLlm != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        LlmTransferProgressCard(
                            transferState = llmTransferState,
                            onCancel = onCancelLlmTransfer
                        )
                    }

                    if (activeLlm != null || llmTransferState !is LlmTransferState.Idle) {
                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        SectionHeader("Установленные модели для конспектов (${installedLlmModels.size})")
                        if (installedLlmModels.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Локальная языковая модель (.gguf) пока не установлена. Скачайте один из готовых пресетов ниже или загрузите свой файл .gguf.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        } else {
                            installedLlmModels.forEach { model ->
                                InstalledLlmModelCard(
                                    model = model,
                                    isActive = model.id == activeLlmModelId,
                                    enabled = !isLlmBusy,
                                    isCompact = isCompact,
                                    onSelect = { onSelectLlmModel(model.id) },
                                    onDelete = { onDeleteLlmModel(model.id) }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                        SectionHeader("Офлайн-импорт с устройства")
                        Text(
                            text = "Выберите один файл .gguf (только текст) или сразу пару файлов (.gguf + mmproj*.gguf) для анализа фотографий и формул в LaTeX.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { ggufPickerLauncher.launch(arrayOf("*/*")) },
                            enabled = !isLlmBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_folder),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Выбрать .gguf / .gguf + mmproj)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                        SectionHeader("Скачать с Hugging Face")
                        LlmModelPresets.presets.forEach { preset ->
                            val isInstalled = installedLlmModels.any { it.id == preset.id }
                            LlmPresetCard(
                                preset = preset,
                                isInstalled = isInstalled,
                                enabled = !isLlmBusy,
                                isCompact = isCompact,
                                onDownload = { onDownloadLlmPreset(preset) }
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Другой репозиторий GGUF на Hugging Face (или прямая ссылка на .gguf):",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (isCompact) {
                                OutlinedTextField(
                                    value = customLlmRepoInput,
                                    onValueChange = { customLlmRepoInput = it },
                                    placeholder = { Text("автор/репозиторий (напр. unsloth/Qwen3.5-2B-GGUF)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(
                                        onDone = {
                                            dialogFocusManager.clearFocus(force = true)
                                            dialogKeyboardController?.hide()
                                        }
                                    ),
                                    enabled = !isLlmBusy,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .trackFocusInput()
                                )
                                Button(
                                    onClick = {
                                        if (customLlmRepoInput.isNotBlank()) {
                                            dialogFocusManager.clearFocus(force = true)
                                            dialogKeyboardController?.hide()
                                            onDownloadCustomLlmRepo(customLlmRepoInput)
                                        }
                                    },
                                    enabled = !isLlmBusy && customLlmRepoInput.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_download),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Загрузить")
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = customLlmRepoInput,
                                        onValueChange = { customLlmRepoInput = it },
                                        placeholder = { Text("автор/репозиторий (например, unsloth/Qwen3.5-2B-GGUF)") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(
                                            onDone = {
                                                dialogFocusManager.clearFocus(force = true)
                                                dialogKeyboardController?.hide()
                                            }
                                        ),
                                        enabled = !isLlmBusy,
                                        modifier = Modifier
                                            .weight(1f)
                                            .trackFocusInput()
                                    )
                                    Button(
                                        onClick = {
                                            if (customLlmRepoInput.isNotBlank()) {
                                                dialogFocusManager.clearFocus(force = true)
                                                dialogKeyboardController?.hide()
                                                onDownloadCustomLlmRepo(customLlmRepoInput)
                                            }
                                        },
                                        enabled = !isLlmBusy && customLlmRepoInput.isNotBlank()
                                    ) {
                                        Icon(
                                            painter = painterResource(id = R.drawable.ic_ci_download),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Загрузить")
                                    }
                                }
                            }
                        }
                    }
                } else if (selectedTab == 2) {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AccountSyncTabContent(
                            session = accountSession,
                            syncState = syncState,
                            storageUsage = storageUsage,
                            serverInfo = serverInfo,
                            sessions = accountSessions,
                            isBusy = accountBusy,
                            isLoadingSessions = isLoadingSessions,
                            errorMessage = accountError,
                            isCompact = isCompact,
                            onClearError = onClearAccountError,
                            onCheckServer = onCheckSyncServer,
                            onLogin = onLoginAccount,
                            onRegister = onRegisterAccount,
                            onSyncNow = onSyncNow,
                            onRefreshSessions = onRefreshAccountSessions,
                            onRevokeSession = onRevokeAccountSession,
                            onLogout = onLogoutAccount
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        SectionHeader("Производительность")
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Исключение из оптимизации батареи",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = if (ignoringBatteryOpt) {
                                                "Разрешено: расход заряда не оптимизируется."
                                            } else {
                                                "Снижает замедление CPU в фоне и при выключенном экране."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(if (isCompact) 8.dp else 12.dp))
                                    if (ignoringBatteryOpt) {
                                        Surface(
                                            shape = RoundedCornerShape(20.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                            modifier = Modifier.height(34.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 12.dp)
                                            ) {
                                                Icon(
                                                    painter = painterResource(id = R.drawable.ic_ci_check),
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.secondary,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Spacer(modifier = Modifier.width(5.dp))
                                                Text(
                                                    text = "Включено",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.secondary
                                                )
                                            }
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = {
                                                val intent = Intent(
                                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                    Uri.parse("package:${context.packageName}")
                                                )
                                                runCatching {
                                                    batteryOptLauncher.launch(intent)
                                                }.onFailure {
                                                    runCatching {
                                                        batteryOptLauncher.launch(
                                                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                                        )
                                                    }
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.height(34.dp)
                                        ) {
                                            Text("Разрешить", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

                                SettingsToggleRow(
                                    title = "Не гасить экран при расшифровке и конспекте",
                                    subtitle = "Удерживает приложение в активном режиме.",
                                    checked = keepScreenOnTranscribing,
                                    onCheckedChange = onToggleKeepScreenOn
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                        SectionHeader("Запись и передача аудио")
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                SettingsToggleRow(
                                    title = "Автоматическая расшифровка при записи",
                                    subtitle = "Если выключить, устройство просто запишет аудио без нагрузки на CPU и без ASR-модели — удобно для передачи на планшет или ПК.",
                                    checked = syncSettings.autoTranscribeAfterRecording,
                                    onCheckedChange = onToggleAutoTranscribe
                                )

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

                                SettingsToggleRow(
                                    title = "Авто-отправка нерасшифрованных записей",
                                    subtitle = if (accountSession.isLoggedIn) {
                                        "После записи без расшифровки автоматически сжимать аудио (.m4a) и отправлять в транзитный буфер."
                                    } else {
                                        "Доступно после входа в аккаунт. Автоматически сжимает и отправляет аудио (.m4a) в транзитный буфер."
                                    },
                                    checked = syncSettings.autoUploadUntranscribedAudio,
                                    enabled = accountSession.isLoggedIn,
                                    onCheckedChange = onToggleAutoUploadAudio
                                )

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

                                SettingsToggleRow(
                                    title = "Авто-выгрузка аудио только по Wi-Fi",
                                    subtitle = "Фоновая отправка сжатого аудио ждёт подключения к Wi-Fi, чтобы не тратить мобильный трафик.",
                                    checked = syncSettings.audioSyncWifiOnly,
                                    enabled = accountSession.isLoggedIn,
                                    onCheckedChange = onToggleAudioWifiOnly
                                )
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun AppUpdateAvailableBanner(
    release: AppReleaseInfo,
    currentVersion: String,
    isCompact: Boolean,
    enabled: Boolean,
    onUpdateClick: () -> Unit
) {
    val accent = Color(0xFFE26D4B)
    val versionSummary = buildString {
        if (currentVersion.isNotBlank()) {
            append("v${AppUpdateManager.normalizeVersion(currentVersion)} → ")
        }
        append("v${release.versionName}")
        release.formattedSize()?.let { append(" • $it") }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isCompact) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_warning),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Доступно обновление VoiceNote",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = versionSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = accent
                        )
                    }
                }
                Button(
                    onClick = onUpdateClick,
                    enabled = enabled,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_download),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Обновить", style = MaterialTheme.typography.labelMedium)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_warning),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Доступно обновление приложения VoiceNote",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$versionSummary • Релиз на GitHub",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onUpdateClick,
                    enabled = enabled,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_download),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Обновить", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun EngineStatusBanner(engineState: EngineState) {
    val (bgColor, textColor, label) = when (engineState) {
        is EngineState.Ready -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSurface,
            "Активна и загружена в память: ${engineState.model.displayName} • Silero VAD включён"
        )
        is EngineState.Loading -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onSurface,
            "Инициализация модели ${engineState.modelName}..."
        )
        is EngineState.NoModel -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "Модель не выбрана. Установите или импортируйте модель для начала работы."
        )
        is EngineState.Error -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.error,
            engineState.message
        )
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun LlmStatusBanner(activeModel: InstalledLlmModel?) {
    val bgColor = if (activeModel != null) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val textColor = if (activeModel != null) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val label = if (activeModel != null) {
        if (activeModel.supportsVision) {
            "Выбрана: ${activeModel.displayName} (${activeModel.formattedSize()}) • Поддержка фото и LaTeX. Без прикреплённых фото проектор не загружается."
        } else {
            "Выбрана: ${activeModel.displayName} (${activeModel.formattedSize()}) • Текстовый режим (без проектора для фото)."
        }
    } else {
        "Модель для конспектов не выбрана. Она не занимает ОЗУ в простое и запускается только вручную."
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun TransferProgressCard(
    transferState: ModelTransferState,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            when (transferState) {
                is ModelTransferState.FetchingManifest -> {
                    Text(
                        text = "Получение списка файлов из ${transferState.repoId}...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is ModelTransferState.Downloading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${transferState.modelTitle} (${transferState.fileIndex}/${transferState.totalFiles})",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val dlMb = transferState.downloadedBytes.toDouble() / (1024.0 * 1024.0)
                            val totalMb = transferState.totalBytes.toDouble() / (1024.0 * 1024.0)
                            val sizeInfo = if (transferState.totalBytes > 0L) {
                                String.format(Locale.US, "%s: %.1f / %.1f МБ", transferState.currentFileName, dlMb, totalMb)
                            } else {
                                String.format(Locale.US, "%s: %.1f МБ", transferState.currentFileName, dlMb)
                            }
                            Text(
                                text = sizeInfo,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text("Отмена", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val fraction = transferState.progressFraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is ModelTransferState.Importing -> {
                    Text(
                        text = transferState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is ModelTransferState.Error -> {
                    Text(
                        text = transferState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                ModelTransferState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun LlmTransferProgressCard(
    transferState: LlmTransferState,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            when (transferState) {
                is LlmTransferState.FetchingManifest -> {
                    Text(
                        text = "Поиск файла .gguf в ${transferState.repoId}...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is LlmTransferState.Downloading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val titleLine = if (transferState.totalFiles > 1) {
                                "${transferState.modelTitle} (${transferState.fileIndex}/${transferState.totalFiles})"
                            } else {
                                transferState.modelTitle
                            }
                            Text(
                                text = titleLine,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val dlMb = transferState.downloadedBytes.toDouble() / (1024.0 * 1024.0)
                            val totalMb = transferState.totalBytes.toDouble() / (1024.0 * 1024.0)
                            val sizeInfo = if (transferState.totalBytes > 0L) {
                                String.format(Locale.US, "%s: %.1f / %.1f МБ", transferState.fileName, dlMb, totalMb)
                            } else {
                                String.format(Locale.US, "%s: %.1f МБ", transferState.fileName, dlMb)
                            }
                            Text(
                                text = sizeInfo,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text("Отмена", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val fraction = transferState.progressFraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is LlmTransferState.Importing -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = transferState.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (transferState.copiedBytes > 0L) {
                                val copiedMb = transferState.copiedBytes.toDouble() / (1024.0 * 1024.0)
                                val totalMb = transferState.totalBytes.toDouble() / (1024.0 * 1024.0)
                                val info = if (transferState.totalBytes > 0L) {
                                    String.format(Locale.US, "%.1f / %.1f МБ", copiedMb, totalMb)
                                } else {
                                    String.format(Locale.US, "%.1f МБ", copiedMb)
                                }
                                Text(
                                    text = info,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text("Отмена", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val fraction = transferState.progressFraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is LlmTransferState.Error -> {
                    Text(
                        text = transferState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                LlmTransferState.Idle -> Unit
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledModelCard(
    model: InstalledAsrModel,
    isActive: Boolean,
    hasUpdate: Boolean,
    enabled: Boolean,
    isCompact: Boolean,
    onSelect: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = when {
            hasUpdate -> BorderStroke(1.dp, Color(0xFFE26D4B))
            isActive -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            else -> null
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isCompact) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = model.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (hasUpdate) {
                            UpdateAvailableBadge()
                        }
                    }
                    Text(
                        text = "${model.architecture.label} • ${model.formattedSize()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasUpdate) {
                        Button(
                            onClick = onUpdate,
                            enabled = enabled,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE26D4B),
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_download),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Обновить", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (isActive) {
                        ActiveModelPill()
                    } else {
                        Button(
                            onClick = onSelect,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text("Выбрать", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    OutlinedButton(
                        onClick = onDelete,
                        enabled = enabled,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_trash),
                            contentDescription = "Удалить",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = model.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (hasUpdate) {
                            UpdateAvailableBadge()
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${model.architecture.label} • ${model.formattedSize()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasUpdate) {
                        Button(
                            onClick = onUpdate,
                            enabled = enabled,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE26D4B),
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_download),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Обновить", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (isActive) {
                        ActiveModelPill()
                    } else {
                        Button(
                            onClick = onSelect,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text("Выбрать", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    OutlinedButton(
                        onClick = onDelete,
                        enabled = enabled,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_trash),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Удалить", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateAvailableBadge() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = Color(0xFFE26D4B).copy(alpha = 0.2f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_ci_warning),
                contentDescription = null,
                tint = Color(0xFFE26D4B),
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Есть обновление",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFE26D4B)
            )
        }
    }
}

@Composable
private fun InstalledLlmModelCard(
    model: InstalledLlmModel,
    isActive: Boolean,
    enabled: Boolean,
    isCompact: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    val subtitle = if (model.supportsVision) {
        "GGUF + Vision (фото / LaTeX) • ${model.formattedSize()}"
    } else {
        "GGUF (только текст) • ${model.formattedSize()}"
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = if (isActive) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isCompact) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isActive) {
                        ActiveModelPill()
                    } else {
                        Button(
                            onClick = onSelect,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text("Выбрать", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    OutlinedButton(
                        onClick = onDelete,
                        enabled = enabled,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_trash),
                            contentDescription = "Удалить",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isActive) {
                        ActiveModelPill()
                    } else {
                        Button(
                            onClick = onSelect,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text("Выбрать", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    OutlinedButton(
                        onClick = onDelete,
                        enabled = enabled,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_trash),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Удалить", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveModelPill() {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.height(36.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_ci_check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = "Активна",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetModelCard(
    preset: HuggingFacePreset,
    isInstalled: Boolean,
    hasUpdate: Boolean,
    enabled: Boolean,
    isCompact: Boolean,
    onDownload: () -> Unit
) {
    val actionLabel = when {
        hasUpdate -> "Обновить"
        isInstalled -> "Перекачать"
        else -> "Скачать"
    }
    val buttonColors = if (hasUpdate) {
        ButtonDefaults.buttonColors(
            containerColor = Color(0xFFE26D4B),
            contentColor = Color.White
        )
    } else {
        ButtonDefaults.buttonColors()
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = if (preset.recommended) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isCompact) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = preset.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (preset.recommended) {
                        RecommendedBadge()
                    }
                }
                Text(
                    text = preset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${preset.repoId} • ~${preset.approxSizeMb} МБ",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Button(
                    onClick = onDownload,
                    enabled = enabled,
                    colors = buttonColors,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_download),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = preset.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (preset.recommended) {
                            RecommendedBadge()
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = preset.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Репозиторий: ${preset.repoId} • ~${preset.approxSizeMb} МБ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onDownload,
                    enabled = enabled,
                    colors = buttonColors,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_download),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LlmPresetCard(
    preset: LlmHuggingFacePreset,
    isInstalled: Boolean,
    enabled: Boolean,
    isCompact: Boolean,
    onDownload: () -> Unit
) {
    val actionLabel = if (isInstalled) "Перекачать" else "Скачать"

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = if (preset.recommended) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isCompact) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = preset.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (preset.recommended) {
                        RecommendedBadge()
                    }
                }
                Text(
                    text = preset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${preset.repoId} • ${preset.approxSizeLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Button(
                    onClick = onDownload,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_download),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = preset.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (preset.recommended) {
                            RecommendedBadge()
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = preset.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${preset.repoId} • ${preset.approxSizeLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onDownload,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_download),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun DialogTabButton(
    selected: Boolean,
    iconRes: Int,
    label: String,
    isCompact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tabPadding = PaddingValues(
        horizontal = if (isCompact) 8.dp else 10.dp,
        vertical = 6.dp
    )
    val tabTextStyle = if (isCompact) {
        MaterialTheme.typography.labelSmall
    } else {
        MaterialTheme.typography.labelMedium
    }
    val height = if (isCompact) 34.dp else 36.dp

    if (selected) {
        Button(
            onClick = onClick,
            contentPadding = tabPadding,
            modifier = modifier.height(height)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(if (isCompact) 5.dp else 6.dp))
            Text(
                text = label,
                style = tabTextStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            contentPadding = tabPadding,
            modifier = modifier.height(height)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(if (isCompact) 5.dp else 6.dp))
            Text(
                text = label,
                style = tabTextStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.6f)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun RecommendedBadge() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = "Рекомендуется",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
