package com.example.voicenote.shared

data class NoteMergeResult(
    val merged: NoteSyncItemDto,
    /**
     * `true`, если итоговое содержимое или метаданные заметки отличаются от `existing`
     * (сервер использует этот флаг, чтобы не инкрементировать revision при повторном пуше).
     */
    val changed: Boolean
)

/**
 * Детерминированная логика слияния заметок на уровне полей (per-field LWW)
 * с необратимым tombstone для удалений (`deletedAt`).
 *
 * Гарантия сходимости:
 * - на сервере вызывается с `incomingIsAuthoritativeServer = false` (при равных timestamp побеждает сервер);
 * - на клиенте вызывается с `incomingIsAuthoritativeServer = true` (при равных timestamp принимается версия сервера).
 */
object NoteMergePolicy {

    fun merge(
        existing: NoteSyncItemDto,
        incoming: NoteSyncItemDto,
        incomingIsAuthoritativeServer: Boolean
    ): NoteMergeResult {
        require(existing.id == incoming.id) {
            "Невозможно слить заметки с разными id: ${existing.id} != ${incoming.id}"
        }

        val takeIncomingTitle = shouldTakeIncoming(
            existingTs = existing.titleUpdatedAt,
            incomingTs = incoming.titleUpdatedAt,
            incomingIsAuthoritativeServer = incomingIsAuthoritativeServer
        )
        val mergedTitle = if (takeIncomingTitle) incoming.title else existing.title
        val mergedTitleUpdatedAt = if (takeIncomingTitle) incoming.titleUpdatedAt else existing.titleUpdatedAt

        val takeIncomingText = shouldTakeIncoming(
            existingTs = existing.textUpdatedAt,
            incomingTs = incoming.textUpdatedAt,
            incomingIsAuthoritativeServer = incomingIsAuthoritativeServer
        )
        val mergedText = if (takeIncomingText) incoming.text else existing.text
        val mergedModelUsed = if (takeIncomingText) incoming.modelUsed else existing.modelUsed
        val mergedTextUpdatedAt = if (takeIncomingText) incoming.textUpdatedAt else existing.textUpdatedAt

        val takeIncomingSummary = shouldTakeIncoming(
            existingTs = existing.summaryUpdatedAt,
            incomingTs = incoming.summaryUpdatedAt,
            incomingIsAuthoritativeServer = incomingIsAuthoritativeServer
        )
        val mergedSummary = if (takeIncomingSummary) incoming.summary else existing.summary
        val mergedSummaryModelUsed = if (takeIncomingSummary) {
            incoming.summaryModelUsed
        } else {
            existing.summaryModelUsed
        }
        val mergedSummaryUpdatedAt = if (takeIncomingSummary) {
            incoming.summaryUpdatedAt
        } else {
            existing.summaryUpdatedAt
        }

        val mergedDurationMs = when {
            takeIncomingText && incoming.durationMs > 0L -> incoming.durationMs
            existing.durationMs <= 0L && incoming.durationMs > 0L -> incoming.durationMs
            else -> existing.durationMs
        }

        val mergedCreatedAt = when {
            existing.createdAt <= 0L -> incoming.createdAt
            incoming.createdAt <= 0L -> existing.createdAt
            else -> minOf(existing.createdAt, incoming.createdAt)
        }

        // Tombstone необратим: если хотя бы одна сторона удалила заметку, она остаётся удалённой
        val mergedDeletedAt = listOfNotNull(existing.deletedAt, incoming.deletedAt).minOrNull()

        // Ревизия и метаданные транзитного аудио принадлежат серверу
        val mergedRevision = if (incomingIsAuthoritativeServer) {
            maxOf(existing.revision, incoming.revision)
        } else {
            existing.revision
        }
        val mergedTransitAudio = if (incomingIsAuthoritativeServer) {
            incoming.transitAudio
        } else {
            existing.transitAudio
        }

        val merged = NoteSyncItemDto(
            id = existing.id,
            title = mergedTitle,
            text = mergedText,
            summary = mergedSummary,
            modelUsed = mergedModelUsed,
            summaryModelUsed = mergedSummaryModelUsed,
            durationMs = mergedDurationMs,
            createdAt = mergedCreatedAt,
            titleUpdatedAt = mergedTitleUpdatedAt,
            textUpdatedAt = mergedTextUpdatedAt,
            summaryUpdatedAt = mergedSummaryUpdatedAt,
            deletedAt = mergedDeletedAt,
            revision = mergedRevision,
            transitAudio = mergedTransitAudio
        )

        val changed = merged != existing
        return NoteMergeResult(merged = merged, changed = changed)
    }

    private fun shouldTakeIncoming(
        existingTs: Long,
        incomingTs: Long,
        incomingIsAuthoritativeServer: Boolean
    ): Boolean {
        return if (incomingIsAuthoritativeServer) {
            incomingTs >= existingTs
        } else {
            incomingTs > existingTs
        }
    }
}
