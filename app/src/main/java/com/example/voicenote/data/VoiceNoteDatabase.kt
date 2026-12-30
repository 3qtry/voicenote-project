package com.example.voicenote.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [VoiceNote::class],
    version = 4,
    exportSchema = false
)
abstract class VoiceNoteDatabase : RoomDatabase() {

    abstract fun voiceNoteDao(): VoiceNoteDao

    companion object {
        @Volatile
        private var INSTANCE: VoiceNoteDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN summary TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN summaryModelUsed TEXT")
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN photoPaths TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN ownerUserId TEXT")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN deletedAt INTEGER")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN serverRevision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN isDirty INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN titleUpdatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN textUpdatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN summaryUpdatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN remoteAudioProvider TEXT")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN remoteAudioKey TEXT")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN remoteAudioExpiresAt INTEGER")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN remoteAudioSizeBytes INTEGER")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN remoteAudioSha256 TEXT")
                db.execSQL("ALTER TABLE voice_notes ADD COLUMN localAudioSha256 TEXT")

                // Инициализируем раздельные временные метки полей из существующего updatedAt
                db.execSQL("UPDATE voice_notes SET titleUpdatedAt = updatedAt, textUpdatedAt = updatedAt")
                db.execSQL("UPDATE voice_notes SET summaryUpdatedAt = CASE WHEN summary != '' THEN updatedAt ELSE 0 END")
            }
        }

        fun getInstance(context: Context): VoiceNoteDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    VoiceNoteDatabase::class.java,
                    "voice_notes.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
