package com.example.voicenote.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun isRemoteVersionNewer_comparesSemanticVersionsCorrectly() {
        assertTrue(AppUpdateManager.isRemoteVersionNewer("1.4", "1.5"))
        assertTrue(AppUpdateManager.isRemoteVersionNewer("1.4", "v1.4.1"))
        assertTrue(AppUpdateManager.isRemoteVersionNewer("1.9", "1.10"))
        assertTrue(AppUpdateManager.isRemoteVersionNewer("1.4", "V2.0"))

        assertFalse(AppUpdateManager.isRemoteVersionNewer("1.4", "v1.4"))
        assertFalse(AppUpdateManager.isRemoteVersionNewer("1.4", "1.4.0"))
        assertFalse(AppUpdateManager.isRemoteVersionNewer("1.5", "1.4.9"))
        assertFalse(AppUpdateManager.isRemoteVersionNewer("1.4", "invalid"))
    }

    @Test
    fun parseLatestReleaseJson_selectsMatchingAbiApkAndParsesMetadata() {
        val json = """
            {
              "tag_name": "v1.5",
              "name": "VoiceNote v1.5",
              "body": "## Новые возможности\n- **Автообновление** через GitHub",
              "html_url": "https://github.com/3qtry/voicenote-project/releases/tag/v1.5",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-30T10:00:00Z",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/3qtry/voicenote-project/releases/download/v1.5/checksums.txt",
                  "size": 128
                },
                {
                  "name": "VoiceNote-v1.5-x86_64.apk",
                  "browser_download_url": "https://github.com/3qtry/voicenote-project/releases/download/v1.5/VoiceNote-v1.5-x86_64.apk",
                  "size": 52428800
                },
                {
                  "name": "VoiceNote-v1.5-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/3qtry/voicenote-project/releases/download/v1.5/VoiceNote-v1.5-arm64-v8a.apk",
                  "size": 48234496
                }
              ]
            }
        """.trimIndent()

        val armRelease = AppUpdateManager.parseLatestReleaseJson(json, listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(armRelease)
        assertEquals("v1.5", armRelease!!.tagName)
        assertEquals("1.5", armRelease.versionName)
        assertEquals("VoiceNote-v1.5-arm64-v8a.apk", armRelease.apkFileName)
        assertEquals(48234496L, armRelease.apkSizeBytes)

        val x86Release = AppUpdateManager.parseLatestReleaseJson(json, listOf("x86_64"))
        assertEquals("VoiceNote-v1.5-x86_64.apk", x86Release?.apkFileName)
    }

    @Test
    fun parseLatestReleaseJson_ignoresDraftAndPrereleaseAndHandlesNoApk() {
        val draftJson = """{"tag_name": "v1.6", "draft": true, "prerelease": false}"""
        assertNull(AppUpdateManager.parseLatestReleaseJson(draftJson))

        val preJson = """{"tag_name": "v1.6-beta", "draft": false, "prerelease": true}"""
        assertNull(AppUpdateManager.parseLatestReleaseJson(preJson))

        val noApkJson = """
            {
              "tag_name": "v1.5",
              "html_url": "https://github.com/3qtry/voicenote-project/releases/tag/v1.5",
              "draft": false,
              "prerelease": false,
              "assets": []
            }
        """.trimIndent()
        val parsed = AppUpdateManager.parseLatestReleaseJson(noApkJson)
        assertNotNull(parsed)
        assertNull(parsed!!.apkDownloadUrl)
        assertEquals("https://github.com/3qtry/voicenote-project/releases/tag/v1.5", parsed.htmlUrl)
    }

    @Test
    fun formatReleaseNotesForDisplay_cleansMarkdownClutter() {
        val raw = """
            # VoiceNote v1.5
            ---
            ## Что нового
            - **Автопрокрутка** и `KaTeX`
            * Адаптация под смартфоны
        """.trimIndent()

        val formatted = AppUpdateManager.formatReleaseNotesForDisplay(raw)
        assertFalse(formatted.contains("**"))
        assertFalse(formatted.contains("`"))
        assertFalse(formatted.contains("---"))
        assertFalse(formatted.contains("##"))
        assertTrue(formatted.contains("• Автопрокрутка и KaTeX"))
        assertTrue(formatted.contains("• Адаптация под смартфоны"))
    }
}
