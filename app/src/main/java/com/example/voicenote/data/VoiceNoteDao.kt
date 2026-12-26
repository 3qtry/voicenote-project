package com.example.voicenote.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface VoiceNoteDao {

    @Query("SELECT * FROM voice_notes ORDER BY createdAt DESC")
    fun observeAllNotes(): Flow<List<VoiceNote>>

    @Query(
        """
        SELECT * FROM voice_notes
        WHERE title LIKE '%' || :query || '%'
           OR text LIKE '%' || :query || '%'
           OR summary LIKE '%' || :query || '%'
        ORDER BY createdAt DESC
        """
    )
    fun searchNotes(query: String): Flow<List<VoiceNote>>

    @Query("SELECT * FROM voice_notes WHERE id = :id LIMIT 1")
    suspend fun getNoteById(id: String): VoiceNote?

    @Upsert
    suspend fun upsertNote(note: VoiceNote)

    @Upsert
    suspend fun upsertAll(notes: List<VoiceNote>)

    @Query("UPDATE voice_notes SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE voice_notes SET text = :text, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateText(id: String, text: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE voice_notes SET summary = :summary, summaryModelUsed = :summaryModelUsed, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateSummary(
        id: String,
        summary: String,
        summaryModelUsed: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE voice_notes SET summary = :summary, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateSummaryText(id: String, summary: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE voice_notes SET photoPaths = :photoPaths, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePhotoPaths(id: String, photoPaths: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM voice_notes WHERE id = :id")
    suspend fun deleteById(id: String)
}
