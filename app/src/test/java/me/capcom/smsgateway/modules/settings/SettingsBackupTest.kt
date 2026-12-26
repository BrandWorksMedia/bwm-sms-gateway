package me.capcom.smsgateway.modules.settings

import me.capcom.smsgateway.modules.settings.backup.SettingsBackup
import me.capcom.smsgateway.modules.settings.backup.SettingsBackup.BackupException
import me.capcom.smsgateway.modules.settings.backup.SettingsBackup.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SettingsBackupTest {
    private val content = SettingsBackup.Content(
        preferences = mapOf(
            "gateway.ENABLED" to true,
            "gateway.REGISTRATION_INFO" to """{"id":"abc","login":"USER","password":"p\"w<>&"}""",
            "localserver.PORT" to 8080,
            "localserver.JWT_TTL_SECONDS" to 86400L,
            "some.float" to 1.5f,
            "some.set" to setOf("b", "a"),
            "app.dark_theme" to true,
            "ping.interval_seconds" to "30",
            // must stay on the phone they came from
            "gateway.fcm_token" to "push-token",
            "gateway.push_token_type" to "fcm",
            "receiver.state.sms_last_processed_id" to 42L,
            "webhooks.storage.x" to "scratch",
        ),
        webhooks = listOf(
            SettingsBackup.Webhook("w1", "https://example.com/hook", "SmsReceived", "Local"),
        ),
        appVersion = "1.0.2",
        createdAt = "2026-12-26T20:00:00Z",
    )

    private val portable = content.preferences.filterKeys { !SettingsBackup.isDeviceSpecific(it) }

    private fun problemOf(block: () -> Unit): Problem {
        try {
            block()
        } catch (e: BackupException) {
            return e.problem
        }
        fail("expected a BackupException")
        throw IllegalStateException()
    }

    @Test
    fun plainRoundTripKeepsValuesAndTypes() {
        val text = SettingsBackup.encode(content)
        assertFalse(SettingsBackup.isEncrypted(text))

        val back = SettingsBackup.decode(text)
        assertEquals(portable, back.preferences)
        assertEquals(8, back.preferences.size)
        assertTrue(back.preferences["localserver.PORT"] is Int)
        assertTrue(back.preferences["localserver.JWT_TTL_SECONDS"] is Long)
        assertTrue(back.preferences["some.float"] is Float)
        assertTrue(back.preferences["gateway.ENABLED"] is Boolean)
        assertEquals(content.webhooks, back.webhooks)
        assertEquals("1.0.2", back.appVersion)
        assertEquals("2026-12-26T20:00:00Z", back.createdAt)
    }

    @Test
    fun deviceSpecificValuesAreNeverWritten() {
        val text = SettingsBackup.encode(content)
        assertFalse(text.contains("push-token"))
        assertFalse(text.contains("fcm_token"))
        assertFalse(text.contains("receiver.state"))
        assertFalse(text.contains("webhooks.storage"))
    }

    @Test
    fun deviceSpecificValuesInAFileAreIgnored() {
        val text = SettingsBackup.encode(content)
            .replace("\"app.dark_theme\"", "\"gateway.fcm_token\"")
        assertFalse(SettingsBackup.decode(text).preferences.containsKey("gateway.fcm_token"))
    }

    @Test
    fun encryptedRoundTrip() {
        val text = SettingsBackup.encode(content, "correct horse".toCharArray())
        assertTrue(SettingsBackup.isEncrypted(text))
        // nothing readable in the file
        assertFalse(text.contains("REGISTRATION_INFO"))
        assertFalse(text.contains("example.com"))
        assertFalse(text.contains("USER"))

        val back = SettingsBackup.decode(text, "correct horse".toCharArray())
        assertEquals(portable, back.preferences)
        assertEquals(content.webhooks, back.webhooks)
        assertEquals("1.0.2", back.appVersion)
    }

    @Test
    fun encryptedFilesDifferEachTime() {
        val a = SettingsBackup.encode(content, "pw".toCharArray())
        val b = SettingsBackup.encode(content, "pw".toCharArray())
        assertFalse(a == b)
    }

    @Test
    fun wrongOrMissingPassword() {
        val text = SettingsBackup.encode(content, "right".toCharArray())
        assertEquals(Problem.WRONG_PASSWORD, problemOf { SettingsBackup.decode(text, "wrong".toCharArray()) })
        assertEquals(Problem.PASSWORD_REQUIRED, problemOf { SettingsBackup.decode(text) })
        assertEquals(Problem.PASSWORD_REQUIRED, problemOf { SettingsBackup.decode(text, CharArray(0)) })
    }

    @Test
    fun tamperedEncryptedFileIsRejected() {
        val text = SettingsBackup.encode(content, "right".toCharArray())
        val marker = "\"data\": \""
        val at = text.indexOf(marker) + marker.length
        val flipped = if (text[at] == '0') '1' else '0'
        val tampered = text.substring(0, at) + flipped + text.substring(at + 1)
        assertEquals(Problem.WRONG_PASSWORD, problemOf { SettingsBackup.decode(tampered, "right".toCharArray()) })
    }

    @Test
    fun otherFilesAreRejected() {
        assertEquals(Problem.NOT_A_BACKUP, problemOf { SettingsBackup.decode("hello") })
        assertEquals(Problem.NOT_A_BACKUP, problemOf { SettingsBackup.decode("") })
        assertEquals(Problem.NOT_A_BACKUP, problemOf { SettingsBackup.decode("[1,2]") })
        assertEquals(Problem.NOT_A_BACKUP, problemOf { SettingsBackup.decode("""{"format":"other","version":1}""") })
        assertEquals(Problem.NOT_A_BACKUP, problemOf { SettingsBackup.isEncrypted("""{"version":1,"preferences":{}}""") })
        assertEquals(
            Problem.NOT_A_BACKUP,
            problemOf { SettingsBackup.decode("""{"format":"bwm-sms-gateway-settings","version":1}""") })
        assertEquals(
            Problem.NOT_A_BACKUP,
            problemOf { SettingsBackup.decode("""{"format":"bwm-sms-gateway-settings","version":1,"preferences":{"a":5}}""") })
    }

    @Test
    fun newerFormatIsRejected() {
        val text = SettingsBackup.encode(content).replace("\"version\": 1", "\"version\": 2")
        assertEquals(Problem.NEWER_VERSION, problemOf { SettingsBackup.decode(text) })
    }

    @Test
    fun emptySettingsRoundTrip() {
        val back = SettingsBackup.decode(SettingsBackup.encode(SettingsBackup.Content(emptyMap(), emptyList())))
        assertTrue(back.preferences.isEmpty())
        assertTrue(back.webhooks.isEmpty())
    }
}
