package com.example.voicenote.shared

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncDtoSerializationTest {

    @Test
    fun notesDeltaRoundTripPreservesAllFields() {
        val original = NotesDeltaResponse(
            notes = listOf(
                NoteSyncItemDto(
                    id = "note-uuid-1",
                    title = "Физика — семинар",
                    text = "[00:00] Закон сохранения импульса",
                    summary = "# Конспект\n$$ p = mv $$",
                    modelUsed = "GigaAM-v4",
                    summaryModelUsed = "Qwen3.5-2B",
                    durationMs = 3_600_000L,
                    createdAt = 1_700_000_000_000L,
                    titleUpdatedAt = 1_700_000_001_000L,
                    textUpdatedAt = 1_700_000_002_000L,
                    summaryUpdatedAt = 1_700_000_003_000L,
                    deletedAt = null,
                    revision = 42L,
                    transitAudio = TransitAudioDto(
                        provider = AudioStorageProviders.TRANSIT,
                        storageKey = "user1/note-uuid-1.m4a",
                        sizeBytes = 14_500_000L,
                        sha256 = "0".repeat(64),
                        uploadedAt = 1_700_000_002_500L,
                        expiresAt = 1_700_604_802_500L
                    )
                )
            ),
            latestRevision = 42L,
            hasMore = false,
            serverTimeMs = 1_700_000_005_000L
        )

        val encoded = VoiceNoteJson.encodeToString(original)
        val decoded = VoiceNoteJson.decodeFromString<NotesDeltaResponse>(encoded)

        assertEquals(original, decoded)
    }

    @Test
    fun voiceNoteJsonIgnoresUnknownFutureFields() {
        val raw = """
            {
              "protocolVersion": 1,
              "serverVersion": "1.0.0",
              "allowRegistration": true,
              "inviteCodeRequired": false,
              "audioTtlHours": 168,
              "maxUserAudioBufferBytes": 314572800,
              "maxSingleAudioBytes": 62914560,
              "futureByosProviders": ["yadisk", "gdrive"]
            }
        """.trimIndent()

        val decoded = VoiceNoteJson.decodeFromString<ServerInfoResponse>(raw)
        assertEquals(1, decoded.protocolVersion)
        assertEquals(168L, decoded.audioTtlHours)
        assertEquals(true, decoded.allowRegistration)
    }
}
