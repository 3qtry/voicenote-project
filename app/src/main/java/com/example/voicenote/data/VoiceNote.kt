package com.example.voicenote.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class NoteStatus {
    READY,
    RECORDING,
    TRANSCRIBING,
    SUMMARIZING,
    ERROR
}

@Entity(tableName = "voice_notes")
data class VoiceNote(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val text: String = "",
    val audioPath: String? = null,
    val durationMs: Long = 0L,
    val status: String = NoteStatus.READY.name,
    val modelUsed: String? = null,
    val summary: String = "",
    val summaryModelUsed: String? = null,
    val photoPaths: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    // Метаданные синхронизации (v4)
    val ownerUserId: String? = null,
    val deletedAt: Long? = null,
    val serverRevision: Long = 0L,
    val isDirty: Boolean = true,
    val titleUpdatedAt: Long = updatedAt,
    val textUpdatedAt: Long = updatedAt,
    val summaryUpdatedAt: Long = if (summary.isNotEmpty()) updatedAt else 0L,
    // Метаданные транзитного аудио и задел под BYOS (v4)
    val remoteAudioProvider: String? = null,
    val remoteAudioKey: String? = null,
    val remoteAudioExpiresAt: Long? = null,
    val remoteAudioSizeBytes: Long? = null,
    val remoteAudioSha256: String? = null,
    val localAudioSha256: String? = null
) {
    fun photoPathList(): List<String> {
        if (photoPaths.isBlank()) return emptyList()
        return photoPaths.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    fun noteStatus(): NoteStatus {
        return runCatching { NoteStatus.valueOf(status) }.getOrDefault(NoteStatus.READY)
    }

    fun isSyncEligibleStatus(): Boolean {
        return when (noteStatus()) {
            NoteStatus.READY, NoteStatus.ERROR -> true
            NoteStatus.RECORDING, NoteStatus.TRANSCRIBING, NoteStatus.SUMMARIZING -> false
        }
    }

    fun hasActiveRemoteAudio(nowMs: Long = System.currentTimeMillis()): Boolean {
        val expires = remoteAudioExpiresAt ?: return false
        return !remoteAudioKey.isNullOrBlank() && expires > nowMs
    }

    fun formattedDate(): String {
        val sdf = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.forLanguageTag("ru"))
        return sdf.format(Date(createdAt))
    }

    fun formattedDateOnly(): String {
        val sdf = SimpleDateFormat("dd.MM.yyyy", Locale.forLanguageTag("ru"))
        return sdf.format(Date(createdAt))
    }

    fun formattedDuration(): String? {
        if (durationMs <= 0L) return null
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}
