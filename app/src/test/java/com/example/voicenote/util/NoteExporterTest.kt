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
}
