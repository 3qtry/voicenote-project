package com.example.voicenote.util

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteExporterTest {

    @Test
    fun sanitizeFolderName_preservesReadableCyrillicTitle() {
        assertEquals("ЛК История (14.10)", NoteExporter.sanitizeFolderName("ЛК История (14.10)"))
    }

    @Test
    fun sanitizeFolderName_stripsForbiddenFilesystemChars() {
        assertEquals("Лекция 1 12 30 Тема", NoteExporter.sanitizeFolderName("  Лекция 1: 12/30 *Тема*?  "))
        assertEquals("Лекция", NoteExporter.sanitizeFolderName("...///   "))
    }

    @Test
    fun suggestedFileNames_appendCorrectExtensionsAndSanitize() {
        assertEquals("ЛК_История_конспект.md", NoteExporter.suggestedSummaryFileName("ЛК История", asMarkdown = true))
        assertEquals("ЛК_История_конспект.txt", NoteExporter.suggestedSummaryFileName("ЛК История", asMarkdown = false))
        assertEquals("Без_названия_расшифровка.md", NoteExporter.suggestedTranscriptFileName("   ", asMarkdown = true))
        assertEquals("Лекция_1_аудио.wav", NoteExporter.suggestedAudioFileName("Лекция: 1"))
    }
}
