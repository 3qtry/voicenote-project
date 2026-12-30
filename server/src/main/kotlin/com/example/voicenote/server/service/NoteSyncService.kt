package com.example.voicenote.server.service

import com.example.voicenote.server.ApiException
import com.example.voicenote.server.db.NotesTable
import com.example.voicenote.server.db.ServerDatabase
import com.example.voicenote.server.db.TransitAudioTable
import com.example.voicenote.server.db.UsersTable
import com.example.voicenote.server.storage.BlobStore
import com.example.voicenote.shared.ApiErrorCodes
import com.example.voicenote.shared.AuthValidation
import com.example.voicenote.shared.NoteMergePolicy
import com.example.voicenote.shared.NoteSyncItemDto
import com.example.voicenote.shared.NotesDeltaResponse
import com.example.voicenote.shared.NotesSyncPushRequest
import com.example.voicenote.shared.NotesSyncPushResponse
import com.example.voicenote.shared.SyncProtocol
import com.example.voicenote.shared.TransitAudioDto
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update

class NoteSyncService(
    private val db: ServerDatabase,
    private val blobStore: BlobStore,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {

    suspend fun getDelta(userId: String, sinceRevision: Long, limit: Int): NotesDeltaResponse {
        val safeSince = sinceRevision.coerceAtLeast(0L)
        val safeLimit = limit.coerceIn(1, SyncProtocol.MAX_SYNC_BATCH_SIZE)
        val now = nowMs()

        return db.dbQuery {
            val rows = NotesTable.selectAll()
                .where { (NotesTable.userId eq userId) and (NotesTable.revision greater safeSince) }
                .orderBy(NotesTable.revision, SortOrder.ASC)
                .limit(safeLimit + 1)
                .toList()

            val hasMore = rows.size > safeLimit
            val pageRows = if (hasMore) rows.take(safeLimit) else rows
            val noteIds = pageRows.map { it[NotesTable.id] }

            val audioByNoteId = if (noteIds.isEmpty()) {
                emptyMap()
            } else {
                TransitAudioTable.selectAll()
                    .where {
                        (TransitAudioTable.userId eq userId) and
                            (TransitAudioTable.noteId inList noteIds) and
                            (TransitAudioTable.expiresAt greater now)
                    }
                    .associate { row -> row[TransitAudioTable.noteId] to row.toTransitAudioDto() }
            }

            val items = pageRows.map { row ->
                row.toNoteSyncItemDto(audioByNoteId[row[NotesTable.id]])
            }

            val latestRevision = if (hasMore) {
                items.lastOrNull()?.revision ?: safeSince
            } else {
                currentUserRevision(userId)
            }

            NotesDeltaResponse(
                notes = items,
                latestRevision = latestRevision,
                hasMore = hasMore,
                serverTimeMs = now
            )
        }
    }

    suspend fun syncPush(userId: String, request: NotesSyncPushRequest): NotesSyncPushResponse {
        if (request.notes.size > SyncProtocol.MAX_SYNC_BATCH_SIZE) {
            throw ApiException(
                HttpStatusCode.BadRequest,
                ApiErrorCodes.VALIDATION_ERROR,
                "Превышен максимальный размер пакета синхронизации (${SyncProtocol.MAX_SYNC_BATCH_SIZE})"
            )
        }

        request.notes.forEach { note ->
            if (AuthValidation.validateNoteId(note.id) != null) {
                throw ApiException(
                    HttpStatusCode.BadRequest,
                    ApiErrorCodes.VALIDATION_ERROR,
                    "Некорректный идентификатор заметки: ${note.id}"
                )
            }
        }

        val now = nowMs()
        val storageKeysToDelete = mutableListOf<String>()

        val response = db.dbQuery {
            val resultItems = mutableListOf<NoteSyncItemDto>()

            for (incoming in request.notes) {
                val existingRow = NotesTable.selectAll()
                    .where { (NotesTable.userId eq userId) and (NotesTable.id eq incoming.id) }
                    .singleOrNull()

                val activeAudioRow = TransitAudioTable.selectAll()
                    .where { (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq incoming.id) }
                    .singleOrNull()

                val activeAudioDto = activeAudioRow
                    ?.takeIf { it[TransitAudioTable.expiresAt] > now }
                    ?.toTransitAudioDto()

                if (existingRow == null) {
                    val rev = allocateNextRevision(userId)
                    val createdAt = if (incoming.createdAt > 0L) incoming.createdAt else now
                    val inserted = incoming.copy(
                        createdAt = createdAt,
                        revision = rev,
                        transitAudio = null
                    )
                    NotesTable.insert {
                        it[id] = inserted.id
                        it[NotesTable.userId] = userId
                        it[title] = inserted.title
                        it[textContent] = inserted.text
                        it[summary] = inserted.summary
                        it[modelUsed] = inserted.modelUsed
                        it[summaryModelUsed] = inserted.summaryModelUsed
                        it[durationMs] = inserted.durationMs.coerceAtLeast(0L)
                        it[NotesTable.createdAt] = inserted.createdAt
                        it[titleUpdatedAt] = inserted.titleUpdatedAt
                        it[textUpdatedAt] = inserted.textUpdatedAt
                        it[summaryUpdatedAt] = inserted.summaryUpdatedAt
                        it[deletedAt] = inserted.deletedAt
                        it[revision] = rev
                    }
                    resultItems += inserted
                } else {
                    val existingDto = existingRow.toNoteSyncItemDto(activeAudioDto)
                    val mergeResult = NoteMergePolicy.merge(
                        existing = existingDto,
                        incoming = incoming,
                        incomingIsAuthoritativeServer = false
                    )

                    if (mergeResult.changed) {
                        val rev = allocateNextRevision(userId)
                        val updatedNote = mergeResult.merged.copy(
                            revision = rev,
                            transitAudio = if (mergeResult.merged.deletedAt != null) null else activeAudioDto
                        )

                        NotesTable.update({ (NotesTable.userId eq userId) and (NotesTable.id eq incoming.id) }) {
                            it[title] = updatedNote.title
                            it[textContent] = updatedNote.text
                            it[summary] = updatedNote.summary
                            it[modelUsed] = updatedNote.modelUsed
                            it[summaryModelUsed] = updatedNote.summaryModelUsed
                            it[durationMs] = updatedNote.durationMs.coerceAtLeast(0L)
                            it[createdAt] = updatedNote.createdAt
                            it[titleUpdatedAt] = updatedNote.titleUpdatedAt
                            it[textUpdatedAt] = updatedNote.textUpdatedAt
                            it[summaryUpdatedAt] = updatedNote.summaryUpdatedAt
                            it[deletedAt] = updatedNote.deletedAt
                            it[revision] = rev
                        }

                        // Если заметка удалена — освобождаем транзитное аудио сразу
                        if (updatedNote.deletedAt != null && activeAudioRow != null) {
                            storageKeysToDelete += activeAudioRow[TransitAudioTable.storageKey]
                            TransitAudioTable.deleteWhere {
                                (TransitAudioTable.userId eq userId) and (TransitAudioTable.noteId eq incoming.id)
                            }
                        }

                        resultItems += updatedNote
                    } else {
                        resultItems += existingDto
                    }
                }
            }

            NotesSyncPushResponse(
                notes = resultItems,
                latestRevision = currentUserRevision(userId),
                serverTimeMs = now
            )
        }

        storageKeysToDelete.forEach { key ->
            runCatching { blobStore.delete(key) }
        }

        return response
    }
}

internal fun Transaction.allocateNextRevision(userId: String): Long {
    val next = UsersTable.selectAll()
        .where { UsersTable.id eq userId }
        .single()[UsersTable.nextRevision]
    UsersTable.update({ UsersTable.id eq userId }) {
        it[nextRevision] = next + 1L
    }
    return next
}

internal fun Transaction.currentUserRevision(userId: String): Long {
    val next = UsersTable.selectAll()
        .where { UsersTable.id eq userId }
        .singleOrNull()
        ?.get(UsersTable.nextRevision) ?: 1L
    return (next - 1L).coerceAtLeast(0L)
}

internal fun ResultRow.toTransitAudioDto(): TransitAudioDto = TransitAudioDto(
    provider = this[TransitAudioTable.provider],
    storageKey = this[TransitAudioTable.storageKey],
    contentType = this[TransitAudioTable.contentType],
    sizeBytes = this[TransitAudioTable.sizeBytes],
    sha256 = this[TransitAudioTable.sha256],
    uploadedAt = this[TransitAudioTable.uploadedAt],
    expiresAt = this[TransitAudioTable.expiresAt]
)

internal fun ResultRow.toNoteSyncItemDto(transitAudio: TransitAudioDto?): NoteSyncItemDto = NoteSyncItemDto(
    id = this[NotesTable.id],
    title = this[NotesTable.title],
    text = this[NotesTable.textContent],
    summary = this[NotesTable.summary],
    modelUsed = this[NotesTable.modelUsed],
    summaryModelUsed = this[NotesTable.summaryModelUsed],
    durationMs = this[NotesTable.durationMs],
    createdAt = this[NotesTable.createdAt],
    titleUpdatedAt = this[NotesTable.titleUpdatedAt],
    textUpdatedAt = this[NotesTable.textUpdatedAt],
    summaryUpdatedAt = this[NotesTable.summaryUpdatedAt],
    deletedAt = this[NotesTable.deletedAt],
    revision = this[NotesTable.revision],
    transitAudio = transitAudio
)
