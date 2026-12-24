package me.capcom.smsgateway.helpers

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * The app's own light or dark theme. It is light until someone switches it,
 * whatever the phone's setting, because light is how the app has always looked.
 */
object ThemeHelper {
    private const val PREF_KEY_DARK_THEME = "app.dark_theme"

    fun isDark(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_KEY_DARK_THEME, false)

    /** Call once at start-up, before any screen is shown. */
    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            if (isDark(context)) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    /** Switches theme and redraws the open screens in it. */
    fun toggle(context: Context) {
        val dark = !isDark(context)
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit { putBoolean(PREF_KEY_DARK_THEME, dark) }
        apply(context)
    }
}