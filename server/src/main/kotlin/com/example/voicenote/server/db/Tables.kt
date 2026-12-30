package com.example.voicenote.server.db

import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table

object UsersTable : Table("users") {
    val id = varchar("id", 64)
    val usernameNormalized = varchar("username_normalized", 64).uniqueIndex("idx_users_username_norm")
    val usernameDisplay = varchar("username_display", 64)
    val passwordHash = varchar("password_hash", 128)
    val nextRevision = long("next_revision").default(1L)
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)
}

object SessionsTable : Table("sessions") {
    val id = varchar("id", 64)
    val userId = varchar("user_id", 64)
        .references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
        .index("idx_sessions_user")
    val deviceId = varchar("device_id", 128)
    val deviceName = varchar("device_name", 128)
    val refreshTokenHash = varchar("refresh_token_hash", 64).uniqueIndex("idx_sessions_refresh_hash")
    val createdAt = long("created_at")
    val lastUsedAt = long("last_used_at")
    val expiresAt = long("expires_at").index("idx_sessions_expires")

    override val primaryKey = PrimaryKey(id)
}

object NotesTable : Table("notes") {
    val id = varchar("id", 64)
    val userId = varchar("user_id", 64)
        .references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val title = text("title")
    val textContent = text("text_content")
    val summary = text("summary")
    val modelUsed = varchar("model_used", 256).nullable()
    val summaryModelUsed = varchar("summary_model_used", 256).nullable()
    val durationMs = long("duration_ms").default(0L)
    val createdAt = long("created_at")
    val titleUpdatedAt = long("title_updated_at")
    val textUpdatedAt = long("text_updated_at")
    val summaryUpdatedAt = long("summary_updated_at")
    val deletedAt = long("deleted_at").nullable()
    val revision = long("revision")

    override val primaryKey = PrimaryKey(userId, id)

    init {
        index("idx_notes_user_revision", isUnique = false, userId, revision)
    }
}

object TransitAudioTable : Table("transit_audio") {
    val noteId = varchar("note_id", 64)
    val userId = varchar("user_id", 64)
        .references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val provider = varchar("provider", 32)
    val storageKey = varchar("storage_key", 256)
    val contentType = varchar("content_type", 64)
    val sizeBytes = long("size_bytes")
    val sha256 = varchar("sha256", 64)
    val uploadedAt = long("uploaded_at")
    val expiresAt = long("expires_at").index("idx_transit_audio_expires")

    override val primaryKey = PrimaryKey(userId, noteId)
}
