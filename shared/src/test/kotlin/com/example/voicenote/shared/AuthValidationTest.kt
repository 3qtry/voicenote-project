package com.example.voicenote.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthValidationTest {

    @Test
    fun validUsernamesPassAndNormalize() {
        assertNull(AuthValidation.validateUsername("Dexter_01"))
        assertNull(AuthValidation.validateUsername("user.name-2"))
        assertNull(AuthValidation.validateUsername("  abc  "))
        assertEquals("dexter_01", AuthValidation.normalizeUsername("  Dexter_01 "))
    }

    @Test
    fun invalidUsernamesReturnExpectedErrorCodes() {
        assertEquals(ValidationErrorCode.USERNAME_EMPTY, AuthValidation.validateUsername("   "))
        assertEquals(ValidationErrorCode.USERNAME_TOO_SHORT, AuthValidation.validateUsername("ab"))
        assertEquals(ValidationErrorCode.USERNAME_TOO_LONG, AuthValidation.validateUsername("a".repeat(33)))
        assertEquals(ValidationErrorCode.USERNAME_INVALID_CHARS, AuthValidation.validateUsername(".leadingdot"))
        assertEquals(ValidationErrorCode.USERNAME_INVALID_CHARS, AuthValidation.validateUsername("two..dots"))
        assertEquals(ValidationErrorCode.USERNAME_INVALID_CHARS, AuthValidation.validateUsername("user name"))
        assertEquals(ValidationErrorCode.USERNAME_INVALID_CHARS, AuthValidation.validateUsername("иван"))
    }

    @Test
    fun passwordValidationChecksLengthAndBlank() {
        assertNull(AuthValidation.validatePassword("correct horse battery"))
        assertNull(AuthValidation.validatePassword("12345678"))
        assertEquals(ValidationErrorCode.PASSWORD_EMPTY, AuthValidation.validatePassword("        "))
        assertEquals(ValidationErrorCode.PASSWORD_TOO_SHORT, AuthValidation.validatePassword("1234567"))
        assertEquals(ValidationErrorCode.PASSWORD_TOO_LONG, AuthValidation.validatePassword("x".repeat(129)))
    }

    @Test
    fun serverUrlValidationNormalizesTrailingSlashAndRejectsInvalid() {
        assertEquals(
            "https://sync.voicenote.app" to null,
            AuthValidation.validateServerUrl("  https://sync.voicenote.app/// ")
        )
        assertEquals(
            "http://192.168.1.42:8080/vn" to null,
            AuthValidation.validateServerUrl("http://192.168.1.42:8080/vn/")
        )
        assertEquals(
            null to ValidationErrorCode.SERVER_URL_EMPTY,
            AuthValidation.validateServerUrl("  ")
        )
        assertEquals(
            null to ValidationErrorCode.SERVER_URL_INVALID_SCHEME,
            AuthValidation.validateServerUrl("ftp://example.com")
        )
        assertEquals(
            null to ValidationErrorCode.SERVER_URL_INVALID_FORMAT,
            AuthValidation.validateServerUrl("https://user:pass@example.com")
        )
        assertEquals(
            null to ValidationErrorCode.SERVER_URL_INVALID_FORMAT,
            AuthValidation.validateServerUrl("https://example.com?debug=1")
        )
    }

    @Test
    fun sha256AndNoteIdValidation() {
        assertNull(AuthValidation.validateNoteId("550e8400-e29b-41d4-a716-446655440000"))
        assertEquals(ValidationErrorCode.NOTE_ID_INVALID, AuthValidation.validateNoteId("../escape"))
        assertTrue(AuthValidation.isValidSha256Hex("a".repeat(64)))
        assertFalse(AuthValidation.isValidSha256Hex("g".repeat(64)))
        assertFalse(AuthValidation.isValidSha256Hex("abc123"))
    }
}
