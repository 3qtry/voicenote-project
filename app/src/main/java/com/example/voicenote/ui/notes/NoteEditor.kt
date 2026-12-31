package com.example.voicenote.ui.notes

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.voicenote.R
import com.example.voicenote.audio.AudioPlaybackState
import com.example.voicenote.data.NoteStatus
import com.example.voicenote.data.VoiceNote
import com.example.voicenote.llm.ImagePreprocessor
import com.example.voicenote.llm.SummaryStyle
import com.example.voicenote.sync.AudioTransferState
import com.example.voicenote.ui.components.ActionToolbar
import com.example.voicenote.ui.components.AudioPlayerCard
import com.example.voicenote.ui.components.SummaryMarkdownWebView
import com.example.voicenote.ui.components.TransitAudioCard
import com.example.voicenote.util.NoteExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class TimestampParagraph(
    val timestampLabel: String?,
    val startMs: Long?,
    val content: String
)

private enum class EditorViewTab {
    TIMESTAMPS,
    TRANSCRIPT,
    SUMMARY
}

private enum class SummaryDisplayMode {
    PREVIEW,
    EDITOR
}

private val TIMESTAMP_LINE_REGEX = Regex("^\\[(\\d{1,2}:\\d{2}(?::\\d{2})?)]\\s*(.*)$", RegexOption.DOT_MATCHES_ALL)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteEditor(
    note: VoiceNote?,
    isCompactWindow: Boolean,
    isSidebarVisible: Boolean,
    onToggleSidebar: () -> Unit,
    onBackToList: () -> Unit,
    isBusyTranscribing: Boolean,
    isSummarizingThisNote: Boolean,
    summarizingStatusText: String?,
    summarizingProgress: Float?,
    activeLlmModelName: String?,
    activeLlmSupportsVision: Boolean,
    playbackState: AudioPlaybackState,
    onTitleChange: (id: String, newTitle: String) -> Unit,
    onTextChange: (id: String, newText: String) -> Unit,
    onSummaryChange: (id: String, newSummary: String) -> Unit,
    onFlushSave: (id: String, title: String, text: String, summary: String) -> Unit,
    onRetranscribe: (id: String) -> Unit,
    onAttachPhotos: (noteId: String, uris: List<Uri>) -> Unit,
    onRemovePhoto: (noteId: String, photoPath: String) -> Unit,
    onSummarizeNote: (id: String, currentTitle: String, currentText: String, photoPaths: List<String>, style: SummaryStyle) -> Unit,
    onCancelBackgroundWork: () -> Unit,
    onTogglePlayAudio: (audioPath: String) -> Unit,
    onSeekAudioTo: (audioPath: String, targetMs: Long) -> Unit,
    onJumpToTimestamp: (audioPath: String, targetMs: Long) -> Unit,
    onSkipAudioRelative: (audioPath: String, deltaMs: Long) -> Unit,
    onCyclePlaybackSpeed: () -> Unit,
    onImportAudioClick: () -> Unit,
    onDelete: () -> Unit,
    onOpenModelManager: () -> Unit,
    onOpenLlmModelManager: () -> Unit,
    hasInstalledModel: Boolean,
    isAccountLoggedIn: Boolean = false,
    audioTransferState: AudioTransferState? = null,
    onUploadNoteAudio: (String) -> Unit = {},
    onDownloadNoteAudio: (noteId: String, andTranscribe: Boolean) -> Unit = { _, _ -> },
    onDeleteRemoteAudio: (String) -> Unit = {},
    onCancelAudioTransfer: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (note == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            if (!isCompactWindow && !isSidebarVisible) {
                OutlinedButton(
                    onClick = onToggleSidebar,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_sidebar),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Показать список заметок", style = MaterialTheme.typography.labelMedium)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = if (hasInstalledModel) {
                            "Выберите заметку слева, начните запись с микрофона или импортируйте готовый аудиофайл"
                        } else {
                            "Для офлайн-расшифровки голоса скачайте или импортируйте модель GigaAM-v4"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!hasInstalledModel) {
                            Button(onClick = onOpenModelManager) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_settings),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Открыть менеджер моделей")
                            }
                        } else {
                            Button(
                                onClick = onImportAudioClick,
                                enabled = !isBusyTranscribing
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_import),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Импортировать аудиозапись")
                            }
                        }
                    }
                }
            }
        }
    } else {
        val context = LocalContext.current

        var textState by remember(note.id) { mutableStateOf(note.text) }
        var titleState by remember(note.id) { mutableStateOf(note.title) }
        var summaryState by remember(note.id) { mutableStateOf(note.summary) }
        var prevStatus by remember(note.id) { mutableStateOf(note.noteStatus()) }
        var lastSyncedRevision by remember(note.id) { mutableLongStateOf(note.serverRevision) }

        val audioFileExists = remember(note.audioPath, note.status) {
            !note.audioPath.isNullOrBlank() && File(note.audioPath).exists()
        }

        val parsedParagraphs = remember(textState) {
            parseTimestampedParagraphs(textState)
        }
        val hasClickableTimestamps = audioFileExists && parsedParagraphs.any { it.startMs != null }

        var activeTab by remember(note.id) {
            mutableStateOf(
                if (hasClickableTimestamps) EditorViewTab.TIMESTAMPS else EditorViewTab.TRANSCRIPT
            )
        }

        LaunchedEffect(hasClickableTimestamps) {
            if (!hasClickableTimestamps && activeTab == EditorViewTab.TIMESTAMPS) {
                activeTab = EditorViewTab.TRANSCRIPT
            }
        }

        val status = note.noteStatus()
        val isSummarizingNow = isSummarizingThisNote || status == NoteStatus.SUMMARIZING

        LaunchedEffect(isSummarizingNow) {
            if (isSummarizingNow) {
                activeTab = EditorViewTab.SUMMARY
            }
        }

        val currentNote by rememberUpdatedState(note)
        val currentTitle by rememberUpdatedState(titleState)
        val currentText by rememberUpdatedState(textState)
        val currentSummary by rememberUpdatedState(summaryState)
        val currentFlush by rememberUpdatedState(onFlushSave)

        val coroutineScope = rememberCoroutineScope()
        var isSavingPackage by remember(note.id) { mutableStateOf(false) }

        fun runSaveLecturePackage() {
            if (isSavingPackage) return
            isSavingPackage = true
            coroutineScope.launch {
                val res = NoteExporter.saveLecturePackage(
                    context = context,
                    note = currentNote,
                    currentTitle = currentTitle,
                    currentText = currentText,
                    currentSummary = currentSummary
                )
                isSavingPackage = false
                res.fold(
                    onSuccess = { saved ->
                        val msg = if (saved.savedFiles.isEmpty()) {
                            "Нет данных для сохранения в пакет"
                        } else {
                            "Пакет сохранён"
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
            if (NoteExporter.hasExternalPackageStoragePermission(context)) {
                runSaveLecturePackage()
            } else {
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
            if (granted) {
                runSaveLecturePackage()
            } else {
                Toast.makeText(
                    context,
                    "Разрешите доступ к памяти для сохранения пакета в папку VoiceNote",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        DisposableEffect(note.id) {
            onDispose {
                if (prevStatus == NoteStatus.READY) {
                    currentFlush(note.id, currentTitle, currentText, currentSummary)
                }
            }
        }

        LaunchedEffect(note.text, note.summary, status) {
            val wasAsrUpdating = prevStatus == NoteStatus.RECORDING || prevStatus == NoteStatus.TRANSCRIBING
            val isAsrUpdating = status == NoteStatus.RECORDING || status == NoteStatus.TRANSCRIBING
            if (note.text != textState && (isAsrUpdating || wasAsrUpdating)) {
                textState = note.text
            }

            val wasSummarizing = prevStatus == NoteStatus.SUMMARIZING
            val isSummarizing = status == NoteStatus.SUMMARIZING
            if (note.summary != summaryState && (isSummarizing || wasSummarizing)) {
                summaryState = note.summary
            }

            prevStatus = status
        }

        // Подхватываем свежие текст/конспект/заголовок, прилетевшие с сервера в фоне
        LaunchedEffect(note.serverRevision, note.isDirty) {
            if (note.serverRevision > lastSyncedRevision && !note.isDirty && status == NoteStatus.READY) {
                titleState = note.title
                textState = note.text
                summaryState = note.summary
                lastSyncedRevision = note.serverRevision
            }
        }

        LaunchedEffect(note.title, status) {
            if (note.title != titleState && (titleState.isBlank() || titleState == "Запись идёт..." || titleState == "Расшифровка...")) {
                titleState = note.title
            }
        }

        val attachedPhotos = remember(note.photoPaths) {
            note.photoPathList().filter { File(it).exists() }
        }
        var showCreateSummaryDialog by remember(note.id) { mutableStateOf(false) }
        var isAudioPlayerExpanded by remember(note.id) { mutableStateOf(false) }

        val isReadOnlyTranscript = status == NoteStatus.TRANSCRIBING || status == NoteStatus.RECORDING
        val canStartSummarize = !isBusyTranscribing && !isReadOnlyTranscript &&
            (textState.trim().length >= 30 || attachedPhotos.isNotEmpty())

        if (showCreateSummaryDialog) {
            CreateSummaryDialog(
                isCompact = isCompactWindow,
                activeLlmModelName = activeLlmModelName,
                activeLlmSupportsVision = activeLlmSupportsVision,
                attachedPhotos = attachedPhotos,
                hasEnoughTranscript = textState.trim().length >= 30,
                isRegenerate = summaryState.isNotBlank(),
                onAddPhotos = { uris -> onAttachPhotos(note.id, uris) },
                onRemovePhoto = { path -> onRemovePhoto(note.id, path) },
                onOpenLlmManager = {
                    showCreateSummaryDialog = false
                    onOpenLlmModelManager()
                },
                onConfirmStart = { chosenStyle ->
                    showCreateSummaryDialog = false
                    activeTab = EditorViewTab.SUMMARY
                    onSummarizeNote(note.id, titleState, textState, attachedPhotos, chosenStyle)
                },
                onDismiss = { showCreateSummaryDialog = false }
            )
        }

        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompactWindow) 12.dp else 16.dp,
                    vertical = if (isCompactWindow) 8.dp else 12.dp
                )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isCompactWindow) {
                    TextButton(
                        onClick = {
                            if (!isReadOnlyTranscript && !isSummarizingNow) {
                                onFlushSave(note.id, titleState, textState, summaryState)
                            }
                            onBackToList()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_arrow_left),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("К списку заметок", style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    TextButton(
                        onClick = onToggleSidebar,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (isSidebarVisible) R.drawable.ic_ci_expand else R.drawable.ic_ci_sidebar
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isSidebarVisible) "Режим фокуса" else "Показать список",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (status == NoteStatus.RECORDING) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = when (status) {
                            NoteStatus.RECORDING -> if (note.modelUsed != null) {
                                "Живая запись и расшифровка"
                            } else {
                                "Запись аудио"
                            }
                            NoteStatus.TRANSCRIBING -> "Идёт расшифровка..."
                            NoteStatus.SUMMARIZING -> "Создание конспекта..."
                            else -> "Автосохранение"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when (status) {
                            NoteStatus.RECORDING -> MaterialTheme.colorScheme.error
                            NoteStatus.TRANSCRIBING, NoteStatus.SUMMARIZING -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.secondary
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = titleState,
                    onValueChange = { input ->
                        val cleanInput = input.replace("\n", "").replace("\r", "")
                        if (cleanInput.length <= 100) {
                            titleState = cleanInput
                            onTitleChange(note.id, cleanInput)
                        }
                    },
                    singleLine = true,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                    textStyle = MaterialTheme.typography.headlineSmall.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        disabledBorderColor = Color.Transparent,
                        errorBorderColor = Color.Transparent
                    ),
                    placeholder = {
                        Text("Название заметки", style = MaterialTheme.typography.headlineSmall)
                    }
                )

                NoteInfoIconButton(
                    noteId = note.id,
                    formattedDate = note.formattedDate(),
                    formattedDuration = note.formattedDuration(),
                    asrModelUsed = note.modelUsed,
                    hasSummary = summaryState.isNotBlank(),
                    summaryModelUsed = note.summaryModelUsed,
                    attachedPhotosCount = attachedPhotos.size
                )
            }

            val canShowAudioPlayer = audioFileExists && status != NoteStatus.RECORDING && note.audioPath != null
            val isPlayingThisNoteAudio = canShowAudioPlayer &&
                playbackState.audioPath == note.audioPath &&
                playbackState.isPlaying

            if (!isReadOnlyTranscript || canShowAudioPlayer) {
                Spacer(modifier = Modifier.height(4.dp))
                val showQuickCreateSummary = !isReadOnlyTranscript &&
                    activeTab != EditorViewTab.SUMMARY &&
                    summaryState.isBlank() &&
                    canStartSummarize
                val hasLeftControls = canShowAudioPlayer || showQuickCreateSummary

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (hasLeftControls) {
                        Arrangement.SpaceBetween
                    } else {
                        Arrangement.End
                    },
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (hasLeftControls) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (canShowAudioPlayer) {
                                AudioPlayerToggleIconButton(
                                    expanded = isAudioPlayerExpanded,
                                    isPlaying = isPlayingThisNoteAudio,
                                    onClick = { isAudioPlayerExpanded = !isAudioPlayerExpanded }
                                )
                            }
                            if (showQuickCreateSummary) {
                                Button(
                                    onClick = {
                                        if (activeLlmModelName == null) {
                                            onOpenLlmModelManager()
                                        } else {
                                            showCreateSummaryDialog = true
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSurface
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_summary),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Создать конспект", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    if (!isReadOnlyTranscript) {
                        Row(horizontalArrangement = Arrangement.spacedBy(if (isCompactWindow) 4.dp else 6.dp)) {
                            if (hasClickableTimestamps) {
                                EditorModeTabButton(
                                    selected = activeTab == EditorViewTab.TIMESTAMPS,
                                    iconRes = R.drawable.ic_ci_clock,
                                    label = "Таймкоды",
                                    isCompact = isCompactWindow,
                                    onClick = { activeTab = EditorViewTab.TIMESTAMPS }
                                )
                            }
                            EditorModeTabButton(
                                selected = activeTab == EditorViewTab.TRANSCRIPT,
                                iconRes = R.drawable.ic_ci_edit,
                                label = "Редактор",
                                isCompact = isCompactWindow,
                                onClick = { activeTab = EditorViewTab.TRANSCRIPT }
                            )
                            EditorModeTabButton(
                                selected = activeTab == EditorViewTab.SUMMARY,
                                iconRes = R.drawable.ic_ci_summary,
                                label = "Конспект",
                                hasContentDot = summaryState.isNotBlank() && activeTab != EditorViewTab.SUMMARY,
                                isCompact = isCompactWindow,
                                onClick = { activeTab = EditorViewTab.SUMMARY }
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = canShowAudioPlayer && isAudioPlayerExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                val audioPath = note.audioPath
                if (audioPath != null) {
                    Column {
                        Spacer(modifier = Modifier.height(8.dp))
                        AudioPlayerCard(
                            audioPath = audioPath,
                            fallbackDurationMs = note.durationMs,
                            playbackState = playbackState,
                            retranscribeEnabled = !isBusyTranscribing,
                            onTogglePlay = { onTogglePlayAudio(audioPath) },
                            onSeekTo = { targetMs -> onSeekAudioTo(audioPath, targetMs) },
                            onSkipRelative = { deltaMs -> onSkipAudioRelative(audioPath, deltaMs) },
                            onCycleSpeed = onCyclePlaybackSpeed,
                            onRetranscribe = { onRetranscribe(note.id) },
                            isCompact = isCompactWindow
                        )
                    }
                }
            }

            val showTransitAudioCard = status != NoteStatus.RECORDING && (
                audioTransferState != null ||
                    (!canShowAudioPlayer && note.hasActiveRemoteAudio()) ||
                    (canShowAudioPlayer && (isAudioPlayerExpanded || (isAccountLoggedIn && textState.isBlank())))
                )
            if (showTransitAudioCard) {
                Spacer(modifier = Modifier.height(8.dp))
                TransitAudioCard(
                    note = note,
                    hasLocalAudio = canShowAudioPlayer,
                    isLoggedIn = isAccountLoggedIn,
                    isBusyTranscribing = isBusyTranscribing,
                    transferState = audioTransferState,
                    isCompact = isCompactWindow,
                    onUploadAudio = { onUploadNoteAudio(note.id) },
                    onDownloadAudio = { andTranscribe -> onDownloadNoteAudio(note.id, andTranscribe) },
                    onDeleteRemoteAudio = { onDeleteRemoteAudio(note.id) },
                    onCancelTransfer = { onCancelAudioTransfer(note.id) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            when {
                !isReadOnlyTranscript && activeTab == EditorViewTab.SUMMARY -> {
                    SummaryTabContent(
                        noteId = note.id,
                        isCompact = isCompactWindow,
                        summaryText = summaryState,
                        activeLlmModelName = activeLlmModelName,
                        attachedPhotos = attachedPhotos,
                        isSummarizing = isSummarizingNow,
                        summarizingStatusText = summarizingStatusText,
                        summarizingProgress = summarizingProgress,
                        canSummarize = !isBusyTranscribing && !isReadOnlyTranscript,
                        hasEnoughTranscript = textState.trim().length >= 30 || attachedPhotos.isNotEmpty(),
                        onSummaryEdit = { updated ->
                            summaryState = updated
                            onSummaryChange(note.id, updated)
                        },
                        onStartSummarize = {
                            if (activeLlmModelName == null) {
                                onOpenLlmModelManager()
                            } else {
                                showCreateSummaryDialog = true
                            }
                        },
                        onCancelSummarize = onCancelBackgroundWork,
                        onOpenLlmManager = onOpenLlmModelManager,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }

                !isReadOnlyTranscript && activeTab == EditorViewTab.TIMESTAMPS && hasClickableTimestamps && note.audioPath != null -> {
                    val isPlayingThisNote = playbackState.audioPath == note.audioPath
                    val playPosMs = if (isPlayingThisNote) playbackState.positionMs else -1L

                    val activeParagraphIndex = remember(parsedParagraphs, playPosMs, isPlayingThisNote) {
                        if (!isPlayingThisNote || playPosMs < 0L) -1
                        else {
                            var activeIdx = -1
                            for (i in parsedParagraphs.indices) {
                                val start = parsedParagraphs[i].startMs
                                if (start != null && playPosMs >= start) {
                                    activeIdx = i
                                }
                            }
                            activeIdx
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(parsedParagraphs) { idx, item ->
                                val isHighlighted = idx == activeParagraphIndex && playbackState.isPlaying
                                TimestampParagraphRow(
                                    paragraph = item,
                                    isHighlighted = isHighlighted,
                                    onJump = { targetMs -> onJumpToTimestamp(note.audioPath, targetMs) }
                                )
                            }
                        }
                    }
                }

                else -> {
                    if (isReadOnlyTranscript) {
                        StreamingAutoScrollTextBox(
                            noteId = note.id,
                            text = textState,
                            placeholder = "Текст расшифровки или заметки...",
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    } else {
                        OutlinedTextField(
                            value = textState,
                            onValueChange = { updated ->
                                textState = updated
                                onTextChange(note.id, updated)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            placeholder = {
                                Text("Текст расшифровки или заметки...")
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactWindow) 8.dp else 12.dp))

            ActionToolbar(
                hasAudioFile = audioFileExists,
                hasSummary = summaryState.isNotBlank(),
                isSavingPackage = isSavingPackage,
                isCompact = isCompactWindow,
                onShareSummaryMarkdown = {
                    NoteExporter.exportSummaryFile(
                        context = context,
                        note = note,
                        currentTitle = titleState,
                        currentSummary = summaryState,
                        asMarkdown = true
                    )
                },
                onShareSummaryTxt = {
                    NoteExporter.exportSummaryFile(
                        context = context,
                        note = note,
                        currentTitle = titleState,
                        currentSummary = summaryState,
                        asMarkdown = false
                    )
                },
                onShareTranscriptMarkdown = {
                    NoteExporter.exportTranscriptFile(
                        context = context,
                        note = note,
                        currentTitle = titleState,
                        currentText = textState,
                        asMarkdown = true
                    )
                },
                onShareTranscriptTxt = {
                    NoteExporter.exportTranscriptFile(
                        context = context,
                        note = note,
                        currentTitle = titleState,
                        currentText = textState,
                        asMarkdown = false
                    )
                },
                onShareAudio = {
                    NoteExporter.shareAudioFile(context, note, titleState)
                },
                onCopy = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val copySummary = activeTab == EditorViewTab.SUMMARY && summaryState.isNotBlank()
                    val textToCopy = if (copySummary) summaryState else textState
                    val clip = ClipData.newPlainText("VoiceNote", textToCopy)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(
                        context,
                        if (copySummary) "Конспект скопирован" else "Текст скопирован",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onDelete = onDelete,
                onSave = {
                    if (!isReadOnlyTranscript && !isSummarizingNow) {
                        onFlushSave(note.id, titleState, textState, summaryState)
                        if (NoteExporter.hasExternalPackageStoragePermission(context)) {
                            runSaveLecturePackage()
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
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
                                }
                            }
                        } else {
                            legacyStoragePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun EditorModeTabButton(
    selected: Boolean,
    iconRes: Int,
    label: String,
    hasContentDot: Boolean = false,
    isCompact: Boolean = false,
    onClick: () -> Unit
) {
    val padding = PaddingValues(horizontal = if (isCompact) 9.dp else 12.dp, vertical = 4.dp)
    val iconSpacer = if (isCompact) 4.dp else 5.dp

    if (selected) {
        Button(
            onClick = onClick,
            contentPadding = padding,
            modifier = Modifier.height(32.dp)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(iconSpacer))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            contentPadding = padding,
            modifier = Modifier.height(32.dp)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(iconSpacer))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
            if (hasContentDot) {
                Spacer(modifier = Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondary)
                )
            }
        }
    }
}

@Composable
private fun NoteInfoIconButton(
    noteId: String,
    formattedDate: String,
    formattedDuration: String?,
    asrModelUsed: String?,
    hasSummary: Boolean,
    summaryModelUsed: String?,
    attachedPhotosCount: Int
) {
    var expanded by remember(noteId) { mutableStateOf(false) }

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
                .clickable { expanded = !expanded }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_ci_info),
                    contentDescription = "Информация о заметке",
                    tint = if (expanded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(17.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 240.dp, max = 340.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Информация о заметке",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))

                NoteInfoRow(label = "Дата и время", value = formattedDate)

                formattedDuration?.let { duration ->
                    NoteInfoRow(label = "Длительность", value = duration)
                }

                asrModelUsed?.takeIf { it.isNotBlank() }?.let { model ->
                    NoteInfoRow(label = "Модель расшифровки", value = model)
                }

                val summaryInfo = if (!hasSummary) {
                    "Конспект не создан"
                } else {
                    summaryModelUsed?.takeIf { it.isNotBlank() } ?: "Создан"
                }
                NoteInfoRow(label = "Конспект", value = summaryInfo)

                if (attachedPhotosCount > 0) {
                    NoteInfoRow(label = "Прикреплённые фото", value = attachedPhotosCount.toString())
                }
            }
        }
    }
}

@Composable
private fun NoteInfoRow(
    label: String,
    value: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun AudioPlayerToggleIconButton(
    expanded: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val bgColor = when {
        expanded -> MaterialTheme.colorScheme.primary
        isPlaying -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    val borderColor = when {
        expanded -> MaterialTheme.colorScheme.primary
        isPlaying -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outline
    }
    val iconTint = when {
        expanded -> MaterialTheme.colorScheme.onPrimary
        isPlaying -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_ci_headphones),
                contentDescription = if (expanded) "Свернуть аудиоплеер" else "Показать аудиоплеер",
                tint = iconTint,
                modifier = Modifier.size(15.dp)
            )
            if (isPlaying && !expanded) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondary)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryTabContent(
    noteId: String,
    isCompact: Boolean,
    summaryText: String,
    activeLlmModelName: String?,
    attachedPhotos: List<String>,
    isSummarizing: Boolean,
    summarizingStatusText: String?,
    summarizingProgress: Float?,
    canSummarize: Boolean,
    hasEnoughTranscript: Boolean,
    onSummaryEdit: (String) -> Unit,
    onStartSummarize: () -> Unit,
    onCancelSummarize: () -> Unit,
    onOpenLlmManager: () -> Unit,
    modifier: Modifier = Modifier
) {
    var displayMode by remember(noteId) { mutableStateOf(SummaryDisplayMode.PREVIEW) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!isSummarizing && summaryText.isBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.35f),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(if (isCompact) 18.dp else 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.widthIn(max = 420.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_book),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = "Конспект ещё не создан",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Выберите короткий, средний или подробный формат. Локальная модель загружается в память только по нажатию и сразу выгружается после завершения.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )

                        if (activeLlmModelName != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = "Модель: $activeLlmModelName",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onStartSummarize,
                                    enabled = canSummarize
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_summary),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Создать конспект", maxLines = 1)
                                }
                                OutlinedButton(onClick = onOpenLlmManager) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_settings),
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Модели LLM", maxLines = 1)
                                }
                            }

                            if (!hasEnoughTranscript) {
                                Text(
                                    text = "Сначала дождитесь расшифровки, добавьте текст или прикрепите фото доски.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            Button(
                                onClick = onOpenLlmManager,
                                contentPadding = PaddingValues(
                                    horizontal = if (isCompact) 16.dp else 20.dp,
                                    vertical = 10.dp
                                )
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_download),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isCompact) "Установить модель" else "Установить модель для конспектов",
                                    maxLines = 1,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        } else {
            if (isSummarizing) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = summarizingStatusText ?: "Локальная модель формирует конспект...",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onCancelSummarize,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(
                                    text = "Отмена",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (summarizingProgress != null) {
                            LinearProgressIndicator(
                                progress = { summarizingProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SummaryDisplayModeToggle(
                    mode = displayMode,
                    onModeSelected = { displayMode = it }
                )

                if (!isSummarizing) {
                    OutlinedButton(
                        onClick = onStartSummarize,
                        enabled = canSummarize,
                        contentPadding = PaddingValues(
                            horizontal = if (isCompact) 8.dp else 10.dp,
                            vertical = 4.dp
                        ),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_reload),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Пересоздать", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }

            val streamingPlaceholder = "Загрузка локальной модели и обработка текста... Готовый конспект появится здесь по мере генерации."

            when (displayMode) {
                SummaryDisplayMode.PREVIEW -> {
                    SummaryMarkdownWebView(
                        noteId = noteId,
                        markdown = summaryText,
                        attachedPhotoPaths = attachedPhotos,
                        isStreaming = isSummarizing,
                        placeholderText = streamingPlaceholder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }

                SummaryDisplayMode.EDITOR -> {
                    if (isSummarizing) {
                        StreamingAutoScrollTextBox(
                            noteId = noteId,
                            text = summaryText,
                            placeholder = streamingPlaceholder,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    } else {
                        OutlinedTextField(
                            value = summaryText,
                            onValueChange = onSummaryEdit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            placeholder = {
                                Text("Конспект записи...")
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryDisplayModeToggle(
    mode: SummaryDisplayMode,
    onModeSelected: (SummaryDisplayMode) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SummaryModeSegmentButton(
                selected = mode == SummaryDisplayMode.PREVIEW,
                iconRes = R.drawable.ic_ci_eye,
                label = "Превью",
                onClick = { onModeSelected(SummaryDisplayMode.PREVIEW) }
            )
            SummaryModeSegmentButton(
                selected = mode == SummaryDisplayMode.EDITOR,
                iconRes = R.drawable.ic_ci_edit,
                label = "Редактор",
                onClick = { onModeSelected(SummaryDisplayMode.EDITOR) }
            )
        }
    }
}

@Composable
private fun SummaryModeSegmentButton(
    selected: Boolean,
    iconRes: Int,
    label: String,
    onClick: () -> Unit
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bgColor,
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor
            )
        }
    }
}

@Composable
private fun StreamingAutoScrollTextBox(
    noteId: String,
    text: String,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var autoScrollPinned by remember(noteId) { mutableStateOf(true) }
    var lastObservedScroll by remember(noteId) { mutableIntStateOf(0) }
    var isProgrammaticScroll by remember(noteId) { mutableStateOf(false) }

    LaunchedEffect(scrollState, noteId) {
        snapshotFlow { Triple(scrollState.value, scrollState.maxValue, scrollState.isScrollInProgress) }
            .collect { (value, maxVal, inProgress) ->
                val distFromBottom = maxVal - value
                if (inProgress && !isProgrammaticScroll) {
                    if (value < lastObservedScroll - 4 && distFromBottom > 80) {
                        autoScrollPinned = false
                    } else if (distFromBottom <= 48) {
                        autoScrollPinned = true
                    }
                }
                lastObservedScroll = value
            }
    }

    LaunchedEffect(noteId) {
        autoScrollPinned = true
        lastObservedScroll = 0
        isProgrammaticScroll = true
        try {
            scrollState.scrollTo(scrollState.maxValue)
        } finally {
            isProgrammaticScroll = false
        }
    }

    LaunchedEffect(noteId, scrollState.maxValue, autoScrollPinned) {
        if (autoScrollPinned && text.isNotEmpty()) {
            isProgrammaticScroll = true
            try {
                scrollState.scrollTo(scrollState.maxValue)
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
        modifier = modifier
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(14.dp)
            ) {
                if (text.isBlank()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    SelectionContainer {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (!autoScrollPinned && scrollState.maxValue - scrollState.value > 80) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            autoScrollPinned = true
                            scope.launch {
                                isProgrammaticScroll = true
                                try {
                                    scrollState.animateScrollTo(scrollState.maxValue)
                                } finally {
                                    isProgrammaticScroll = false
                                }
                            }
                        }
                ) {
                    Text(
                        text = "↓ Вниз",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CreateSummaryDialog(
    isCompact: Boolean,
    activeLlmModelName: String?,
    activeLlmSupportsVision: Boolean,
    attachedPhotos: List<String>,
    hasEnoughTranscript: Boolean,
    isRegenerate: Boolean,
    onAddPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (String) -> Unit,
    onOpenLlmManager: () -> Unit,
    onConfirmStart: (SummaryStyle) -> Unit,
    onDismiss: () -> Unit
) {
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onAddPhotos(uris)
    }

    var selectedStyle by remember { mutableStateOf<SummaryStyle?>(null) }

    val needsVisionButMissing = attachedPhotos.isNotEmpty() && !activeLlmSupportsVision
    val canStart = activeLlmModelName != null &&
        selectedStyle != null &&
        !needsVisionButMissing &&
        (hasEnoughTranscript || attachedPhotos.isNotEmpty())

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (isCompact) 0.95f else 0.92f)
                .widthIn(max = 580.dp)
                .heightIn(max = 720.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(if (isCompact) 16.dp else 22.dp),
                verticalArrangement = Arrangement.spacedBy(if (isCompact) 12.dp else 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_summary),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isRegenerate) "Пересоздать конспект" else "Создание конспекта",
                            style = if (isCompact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isCompact) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_close),
                                contentDescription = "Закрыть",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        TextButton(onClick = onDismiss) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_close),
                                contentDescription = "Закрыть",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Активная модель LLM
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeLlmModelName ?: "Модель не выбрана",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (activeLlmSupportsVision) {
                                    "Поддержка фото и формул в LaTeX"
                                } else {
                                    "Только текст (без проектора для фото)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onOpenLlmManager,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text("Сменить", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                // Выбор варианта составления конспекта (обязательный выбор одного из трёх)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Формат конспекта",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (selectedStyle == null) {
                            Text(
                                text = "Выберите один вариант",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    SummaryStyle.entries.forEach { style ->
                        val isSelected = selectedStyle == style
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectedStyle = style }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { selectedStyle = style }
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = style.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = style.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Секция прикрепления фото доски / слайдов
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isCompact) {
                            "Фото и слайды (${attachedPhotos.size})"
                        } else {
                            "Фото доски и слайды (${attachedPhotos.size})"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { photoPickerLauncher.launch(arrayOf("image/*")) },
                        contentPadding = PaddingValues(
                            horizontal = if (isCompact) 10.dp else 12.dp,
                            vertical = 4.dp
                        ),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_image),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (isCompact) "Добавить" else "Добавить фото",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                }

                if (attachedPhotos.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Фотографии не прикреплены. Проектор изображений загружаться не будет, конспект сформируется быстрее в чисто текстовом режиме.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(attachedPhotos, key = { it }) { path ->
                            AttachedPhotoThumbnail(
                                photoPath = path,
                                onRemove = { onRemovePhoto(path) }
                            )
                        }
                    }

                    if (needsVisionButMissing) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_warning),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Текущая модель не поддерживает фото. Выберите Qwen3.5-2B или Qwen3.5-4B (с Vision) либо уберите фото.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "Модель переведёт формулы и примеры решений с фото в формат LaTeX и объединит их с расшифровкой. При «Сохранить» фото попадут в папку photo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Отмена")
                    }
                    Button(
                        onClick = {
                            selectedStyle?.let { onConfirmStart(it) }
                        },
                        enabled = canStart
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_summary),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            when {
                                selectedStyle == null -> "Выберите формат"
                                attachedPhotos.isNotEmpty() -> "Создать с фото"
                                else -> "Создать конспект"
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachedPhotoThumbnail(
    photoPath: String,
    onRemove: () -> Unit
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = photoPath) {
        value = withContext(Dispatchers.IO) {
            ImagePreprocessor.decodeThumbnail(File(photoPath), maxSidePx = 220)
        }
    }

    Box(
        modifier = Modifier
            .size(84.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = "Прикреплённое фото",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                painter = painterResource(id = R.drawable.ic_ci_image),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(28.dp)
                    .align(Alignment.Center)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.65f))
                .clickable { onRemove() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_ci_close),
                contentDescription = "Удалить фото",
                tint = Color.White,
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

@Composable
private fun TimestampParagraphRow(
    paragraph: TimestampParagraph,
    isHighlighted: Boolean,
    onJump: (Long) -> Unit
) {
    val bgColor = if (isHighlighted) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .let { base ->
                if (paragraph.startMs != null) {
                    base.clickable { onJump(paragraph.startMs) }
                } else base
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (paragraph.timestampLabel != null && paragraph.startMs != null) {
            val badgeContentColor = if (isHighlighted) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.secondary
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (isHighlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_play),
                        contentDescription = null,
                        tint = badgeContentColor,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = paragraph.timestampLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeContentColor
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
        }

        Text(
            text = paragraph.content,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun parseTimestampedParagraphs(rawText: String): List<TimestampParagraph> {
    if (rawText.isBlank()) return emptyList()
    val blocks = rawText.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
    return blocks.map { block ->
        val match = TIMESTAMP_LINE_REGEX.matchEntire(block)
        if (match != null) {
            val timeStr = match.groupValues[1]
            val body = match.groupValues[2].trim()
            TimestampParagraph(
                timestampLabel = timeStr,
                startMs = parseTimestampToMs(timeStr),
                content = body
            )
        } else {
            TimestampParagraph(
                timestampLabel = null,
                startMs = null,
                content = block
            )
        }
    }
}

private fun parseTimestampToMs(timeStr: String): Long? {
    val parts = timeStr.split(":").mapNotNull { it.toLongOrNull() }
    return when (parts.size) {
        2 -> (parts[0] * 60L + parts[1]) * 1000L
        3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
        else -> null
    }
}
