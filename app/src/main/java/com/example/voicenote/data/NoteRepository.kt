package com.example.voicenote.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

class NoteRepository(context: Context) {

    private val appContext = context.applicationContext
    private val dao = VoiceNoteDatabase.getInstance(appContext).voiceNoteDao()
    private val legacyPrefs = appContext.getSharedPreferences("voice_notes_prefs", Context.MODE_PRIVATE)

    fun observeNotes(searchQuery: String): Flow<List<VoiceNote>> {
        val trimmed = searchQuery.trim()
        return if (trimmed.isEmpty()) {
            dao.observeAllNotes()
        } else {
            dao.searchNotes(trimmed)
        }
    }

    suspend fun migrateLegacyNotesIfNeeded() = withContext(Dispatchers.IO) {
        if (legacyPrefs.getBoolean("migrated_to_room_v1", false)) return@withContext
        val rawJson = legacyPrefs.getString("notes_list", null)
        if (!rawJson.isNullOrBlank()) {
            runCatching {
                val array: JsonArray = JsonParser.parseString(rawJson).asJsonArray
                val migrated = array.mapNotNull { elem ->
                    val obj = elem.asJsonObject
                    val id = obj.get("id")?.takeIf { !it.isJsonNull }?.asString
                        ?: UUID.randomUUID().toString()
                    val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString ?: ""
                    val text = obj.get("text")?.takeIf { !it.isJsonNull }?.asString ?: ""
                    val createdAt = obj.get("createdAt")?.takeIf { !it.isJsonNull }?.asLong
                        ?: System.currentTimeMillis()
                    val updatedAt = obj.get("updatedAt")?.takeIf { !it.isJsonNull }?.asLong
                        ?: createdAt
                    VoiceNote(
                        id = id,
                        title = title,
                        text = text,
                        status = NoteStatus.READY.name,
                        createdAt = createdAt,
                        updatedAt = updatedAt
                    )
                }
                if (migrated.isNotEmpty()) {
                    dao.upsertAll(migrated)
                }
            }.onFailure { err ->
                Log.e("NoteRepository", "Failed to migrate legacy notes", err)
            }
        }
        legacyPrefs.edit().putBoolean("migrated_to_room_v1", true).apply()
    }

    suspend fun getNoteById(id: String): VoiceNote? = withContext(Dispatchers.IO) {
        dao.getNoteById(id)
    }

    suspend fun upsertNote(note: VoiceNote) = withContext(Dispatchers.IO) {
        dao.upsertNote(note)
    }

    suspend fun updateTitle(id: String, title: String) = withContext(Dispatchers.IO) {
        dao.updateTitle(id, title, System.currentTimeMillis())
    }

    suspend fun updateText(id: String, text: String) = withContext(Dispatchers.IO) {
        dao.updateText(id, text, System.currentTimeMillis())
    }

    suspend fun updateSummary(id: String, summary: String, summaryModelUsed: String?) = withContext(Dispatchers.IO) {
        dao.updateSummary(id, summary, summaryModelUsed, System.currentTimeMillis())
    }

    suspend fun updateSummaryText(id: String, summary: String) = withContext(Dispatchers.IO) {
        dao.updateSummaryText(id, summary, System.currentTimeMillis())
    }

    suspend fun addPhotosToNote(noteId: String, uris: List<Uri>): List<String> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext dao.getNoteById(noteId)?.photoPathList().orEmpty()
        val existingNote = dao.getNoteById(noteId) ?: return@withContext emptyList()
        val currentPaths = existingNote.photoPathList().filter { File(it).exists() }.toMutableList()

        val photosDir = File(File(appContext.filesDir, "photos"), noteId).apply { mkdirs() }
        val resolver = appContext.contentResolver

        uris.forEachIndexed { idx, uri ->
            runCatching {
                val rawName = queryDisplayName(uri)
                val mime = resolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
                val ext = when {
                    rawName != null && rawName.contains('.') -> {
                        rawName.substringAfterLast('.').lowercase(Locale.ROOT)
                            .takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
                    }
                    mime.contains("png") -> "png"
                    mime.contains("webp") -> "webp"
                    else -> "jpg"
                }
                val fileName = "photo_${System.currentTimeMillis()}_${idx + 1}.$ext"
                val destFile = File(photosDir, fileName)
                resolver.openInputStream(uri)?.use { src ->
                    FileOutputStream(destFile).use { dst ->
                        src.copyTo(dst, bufferSize = 64 * 1024)
                    }
                }
                if (destFile.exists() && destFile.length() > 0L) {
                    currentPaths += destFile.absolutePath
                } else {
                    destFile.delete()
                }
            }.onFailure { err ->
                Log.w("NoteRepository", "Failed to copy attached photo $uri", err)
            }
        }

        dao.updatePhotoPaths(noteId, currentPaths.joinToString("\n"), System.currentTimeMillis())
        currentPaths
    }

    suspend fun removePhotoFromNote(noteId: String, photoPath: String): List<String> = withContext(Dispatchers.IO) {
        val existingNote = dao.getNoteById(noteId) ?: return@withContext emptyList()
        val updated = existingNote.photoPathList().filter { it != photoPath }
        runCatching {
            val file = File(photoPath)
            if (file.exists() && file.canonicalPath.startsWith(appContext.filesDir.canonicalPath)) {
                file.delete()
            }
        }
        dao.updatePhotoPaths(noteId, updated.joinToString("\n"), System.currentTimeMillis())
        updated
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    suspend fun deleteNote(id: String) = withContext(Dispatchers.IO) {
        val existing = dao.getNoteById(id)
        existing?.audioPath?.let { path ->
            runCatching {
                val file = File(path)
                if (file.exists() && file.canonicalPath.startsWith(appContext.filesDir.canonicalPath)) {
                    file.delete()
                }
            }
        }
        runCatching {
            val photosDir = File(File(appContext.filesDir, "photos"), id)
            if (photosDir.exists() && photosDir.canonicalPath.startsWith(appContext.filesDir.canonicalPath)) {
                photosDir.deleteRecursively()
            }
        }
        dao.deleteById(id)
    }
}
