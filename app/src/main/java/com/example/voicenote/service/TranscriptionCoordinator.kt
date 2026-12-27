package com.example.voicenote.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import com.example.voicenote.asr.SherpaAsrEngine
import com.example.voicenote.llm.SummaryStyle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

sealed interface TranscriptionWorkItem {
    data class ImportUriItem(
        val uri: Uri,
        val batchIndex: Int,
        val batchTotal: Int
    ) : TranscriptionWorkItem

    data class TranscribeWavItem(
        val noteId: String,
        val wavFile: File,
        val durationMs: Long,
        val labelName: String,
        val isRetranscribe: Boolean
    ) : TranscriptionWorkItem

    data class FinalizeRecordingItem(
        val noteId: String?,
        val liveSession: SherpaAsrEngine.LiveVadSession?,
        val streamingJob: Job?,
        val wavFile: File?,
        val wavDurationMs: Long
    ) : TranscriptionWorkItem

    data class SummarizeNoteItem(
        val noteId: String,
        val noteTitle: String,
        val sourceText: String,
        val photoPaths: List<String> = emptyList(),
        val style: SummaryStyle = SummaryStyle.MEDIUM
    ) : TranscriptionWorkItem
}

class TranscriptionCoordinator {

    private val queueLock = Any()
    private val workQueue = ArrayDeque<TranscriptionWorkItem>()
    private var cancelHandler: (() -> Unit)? = null

    private val _isTranscribing = MutableStateFlow(false)
    val isTranscribing: StateFlow<Boolean> = _isTranscribing.asStateFlow()

    private val _statusText = MutableStateFlow<String?>(null)
    val statusText: StateFlow<String?> = _statusText.asStateFlow()

    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    private val _createdNoteEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val createdNoteEvents: SharedFlow<String> = _createdNoteEvents.asSharedFlow()

    private val _summarizingNoteId = MutableStateFlow<String?>(null)
    val summarizingNoteId: StateFlow<String?> = _summarizingNoteId.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    fun enqueueAndStartService(context: Context, items: List<TranscriptionWorkItem>) {
        if (items.isEmpty()) return
        synchronized(queueLock) {
            items.forEach { workQueue.addLast(it) }
            _isTranscribing.value = true
        }
        val intent = Intent(context.applicationContext, TranscriptionService::class.java).apply {
            action = TranscriptionService.ACTION_PROCESS_QUEUE
        }
        ContextCompat.startForegroundService(context.applicationContext, intent)
    }

    fun pollNextWorkItem(): TranscriptionWorkItem? {
        synchronized(queueLock) {
            return workQueue.removeFirstOrNull()
        }
    }

    fun clearPendingQueue() {
        synchronized(queueLock) {
            workQueue.clear()
        }
    }

    fun hasPendingItems(): Boolean {
        synchronized(queueLock) {
            return workQueue.isNotEmpty()
        }
    }

    fun registerCancelHandler(handler: (() -> Unit)?) {
        synchronized(queueLock) {
            cancelHandler = handler
        }
    }

    fun requestCancelAll() {
        val handler: (() -> Unit)?
        synchronized(queueLock) {
            workQueue.clear()
            handler = cancelHandler
        }
        handler?.invoke()
    }

    internal fun updateProgressState(
        transcribing: Boolean,
        status: String?,
        progressFraction: Float?
    ) {
        _isTranscribing.value = transcribing
        _statusText.value = status
        _progress.value = progressFraction
    }

    internal fun notifyNoteCreated(noteId: String) {
        _createdNoteEvents.tryEmit(noteId)
    }

    internal fun setSummarizingNoteId(noteId: String?) {
        _summarizingNoteId.value = noteId
    }

    internal fun emitUiMessage(message: String) {
        _uiMessages.tryEmit(message)
    }
}
