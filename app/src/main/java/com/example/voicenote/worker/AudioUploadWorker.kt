package com.example.voicenote.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.voicenote.VoiceNoteApp
import com.example.voicenote.sync.SyncApiException
import java.util.concurrent.TimeUnit

/**
 * Фоновый воркер для автоматической выгрузки сжатого аудио нерасшифрованных записей
 * в транзитный буфер сервера (с учётом настройки «Только по Wi-Fi»).
 */
class AudioUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VoiceNoteApp ?: return Result.success()
        val noteId = inputData.getString(KEY_NOTE_ID)?.takeIf { it.isNotBlank() } ?: return Result.success()

        if (!app.accountStorage.currentSession().isLoggedIn) {
            return Result.success()
        }

        val outcome = app.transitAudioManager.uploadNoteAudio(
            noteId = noteId,
            skipIfAlreadySyncedSameHash = true
        )
        return outcome.fold(
            onSuccess = { Result.success() },
            onFailure = { err ->
                val retryable = (err as? SyncApiException)?.let { it.isNetworkError || it.httpCode >= 500 } == true
                if (retryable && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.success()
                }
            }
        )
    }

    companion object {
        private const val KEY_NOTE_ID = "note_id"
        private const val WORK_TAG = "voicenote_audio_upload"
        private const val MAX_RETRY_ATTEMPTS = 3

        fun enqueueNoteAudioUpload(context: Context, noteId: String, wifiOnly: Boolean) {
            val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .build()

            val data = Data.Builder()
                .putString(KEY_NOTE_ID, noteId)
                .build()

            val request = OneTimeWorkRequestBuilder<AudioUploadWorker>()
                .setConstraints(constraints)
                .setInputData(data)
                .addTag(WORK_TAG)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "voicenote_audio_upload_$noteId",
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun cancelAll(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelAllWorkByTag(WORK_TAG)
        }
    }
}
