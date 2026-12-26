package me.capcom.smsgateway.modules.settings.backup

import android.content.SharedPreferences
import me.capcom.smsgateway.BuildConfig
import me.capcom.smsgateway.domain.EntitySource
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.modules.webhooks.db.WebHook
import me.capcom.smsgateway.modules.webhooks.db.WebHooksDao
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Export and import of the app's settings, for moving the gateway to another
 * phone or keeping a copy. Covers every stored preference and the webhooks.
 * Messages, logs and the end-to-end keys held by the phone's keystore are not
 * part of it. Call from a background thread: it reads and writes the database.
 */
class SettingsBackupService(
    private val preferences: SharedPreferences,
    private val webHooksDao: WebHooksDao,
    private val settingsHelper: SettingsHelper,
) {
    fun export(password: CharArray?): String {
        val values = preferences.all
            .filterKeys { !SettingsBackup.isDeviceSpecific(it) }
            .mapNotNull { (key, value) -> value?.let { key to it } }
            .toMap()

        val webhooks = webHooksDao.select().map {
            SettingsBackup.Webhook(it.id, it.url, it.event.name, it.source.name)
        }

        val createdAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())

        return SettingsBackup.encode(
            SettingsBackup.Content(values, webhooks, BuildConfig.VERSION_NAME, createdAt),
            password,
        )
    }

    /**
     * Replaces this phone's settings and webhooks with [content]. Values that
     * belong to this phone alone are kept as they are. Stop the gateway first.
     */
    fun apply(content: SettingsBackup.Content) {
        val webhooks = content.webhooks.mapNotNull {
            try {
                WebHook(it.id, it.url, WebHookEvent.valueOf(it.event), EntitySource.valueOf(it.source))
            } catch (e: IllegalArgumentException) {
                // an event or source this version does not know
                null
            }
        }
        EntitySource.values().forEach { webHooksDao.deleteBySource(it) }
        webHooksDao.upsertAll(webhooks)

        val editor = preferences.edit()
        preferences.all.keys
            .filterNot { SettingsBackup.isDeviceSpecific(it) }
            .forEach { editor.remove(it) }
        content.preferences.forEach { (key, value) ->
            if (SettingsBackup.isDeviceSpecific(key)) return@forEach
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        if (!editor.commit()) {
            throw IOException("Can't save settings")
        }

        // "Start on boot" is also a switched-on system component, not only a stored value
        settingsHelper.autostart = settingsHelper.autostart
    }
}
