package com.example.voicenote.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface VoiceNoteDao {

    @Query("SELECT * FROM voice_notes WHERE deletedAt IS NULL ORDER BY createdAt DESC")
    fun observeAllNotes(): Flow<List<VoiceNote>>

    @Query(
        """
        SELECT * FROM voice_notes
        WHERE deletedAt IS NULL
          AND (
              title LIKE '%' || :query || '%'
              OR text LIKE '%' || :query || '%'
              OR summary LIKE '%' || :query || '%'
          )
        ORDER BY createdAt DESC
        """
    )
    fun searchNotes(query: String): Flow<List<VoiceNote>>

    @Query("SELECT * FROM voice_notes WHERE id = :id LIMIT 1")
    suspend fun getNoteById(id: String): VoiceNote?

    @Query("SELECT * FROM voice_notes WHERE ownerUserId = :userId AND isDirty = 1")
    suspend fun getDirtyNotesForUser(userId: String): List<VoiceNote>

    @Query("SELECT * FROM voice_notes WHERE ownerUserId = :userId")
    suspend fun getAllNotesForUser(userId: String): List<VoiceNote>

    @Query("UPDATE voice_notes SET ownerUserId = :userId, isDirty = 1 WHERE ownerUserId IS NULL AND deletedAt IS NULL")
    suspend fun claimUnownedNotes(userId: String)

    @Query(
        """
        UPDATE voice_notes
        SET ownerUserId = NULL,
            serverRevision = 0,
            isDirty = 1,
            remoteAudioProvider = NULL,
            remoteAudioKey = NULL,
            remoteAudioExpiresAt = NULL,
            remoteAudioSizeBytes = NULL,
            remoteAudioSha256 = NULL
        WHERE ownerUserId = :userId AND deletedAt IS NULL
        """
    )
    suspend fun detachNotesFromUser(userId: String)

    @Query("DELETE FROM voice_notes WHERE ownerUserId = :userId AND deletedAt IS NOT NULL AND isDirty = 0")
    suspend fun purgeSyncedTombstones(userId: String)

    @Query("DELETE FROM voice_notes WHERE ownerUserId = :userId AND deletedAt IS NOT NULL")
    suspend fun purgeAllTombstonesForUser(userId: String)

    @Query("DELETE FROM voice_notes WHERE ownerUserId = :userId")
    suspend fun deleteAllNotesForUser(userId: String)

    @Upsert
    suspend fun upsertNote(note: VoiceNote)

    @Upsert
    suspend fun upsertAll(notes: List<VoiceNote>)

    @Query(
        """
        UPDATE voice_notes
        SET title = :title,
            titleUpdatedAt = :updatedAt,
            updatedAt = :updatedAt,
            isDirty = 1
        WHERE id = :id
        """
    )
    suspend fun updateTitle(id: String, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE voice_notes
        SET text = :text,
            textUpdatedAt = :updatedAt,
            updatedAt = :updatedAt,
            isDirty = 1
        WHERE id = :id
        """
    )
    suspend fun updateText(id: String, text: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE voice_notes
        SET summary = :summary,
            summaryModelUsed = :summaryModelUsed,
            summaryUpdatedAt = :updatedAt,
            updatedAt = :updatedAt,
            isDirty = 1
        WHERE id = :id
        """
    )
    suspend fun updateSummary(
        id: String,
        summary: String,
        summaryModelUsed: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE voice_notes
        SET summary = :summary,
            summaryUpdatedAt = :updatedAt,
            updatedAt = :updatedAt,
            isDirty = 1
        WHERE id = :id
        """
    )
    suspend fun updateSummaryText(id: String, summary: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE voice_notes SET photoPaths = :photoPaths, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePhotoPaths(id: String, photoPaths: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE voice_notes
        SET deletedAt = :deletedAt,
            audioPath = NULL,
            photoPaths = '',
            remoteAudioProvider = NULL,
            remoteAudioKey = NULL,
            remoteAudioExpiresAt = NULL,
            remoteAudioSizeBytes = NULL,
            remoteAudioSha256 = NULL,
            localAudioSha256 = NULL,
            updatedAt = :deletedAt,
            isDirty = 1
        WHERE id = :id
        """
    )
    suspend fun markDeleted(id: String, deletedAt: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE voice_notes
        SET remoteAudioProvider = :provider,
            remoteAudioKey = :storageKey,
            remoteAudioExpiresAt = :expiresAt,
            remoteAudioSizeBytes = :sizeBytes,
            remoteAudioSha256 = :sha256,
            serverRevision = CASE WHEN :noteRevision > serverRevision THEN :noteRevision ELSE serverRevision END
        WHERE id = :id
        """
    )
    suspend fun updateRemoteAudioMetadata(
        id: String,
        provider: String?,
        storageKey: String?,
        expiresAt: Long?,
        sizeBytes: Long?,
        sha256: String?,
        noteRevision: Long
    )

    @Query("UPDATE voice_notes SET audioPath = :audioPath, durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END, localAudioSha256 = :localSha256 WHERE id = :id")
    suspend fun updateLocalAudioFile(
        id: String,
        audioPath: String,
        durationMs: Long,
        localSha256: String?
    )

    @Query("DELETE FROM voice_notes WHERE id = :id")
    suspend fun deleteById(id: String)
}
