package me.capcom.smsgateway.ui.health

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * What the gateway needs from the phone in order to keep running.
 * Shared by the Quick Fix screen and by Kuby, who warns when something is missing.
 */
object GatewayHealth {

    fun missingPermissions(context: Context): List<String> {
        return listOfNotNull(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.READ_PHONE_NUMBERS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
        ).filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    fun isBatteryUnrestricted(context: Context): Boolean {
        // Before Android 6 there is nothing to restrict.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun areNotificationsAllowed(context: Context): Boolean {
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /** How many phone settings stand in the gateway's way right now. */
    fun setupIssues(context: Context): Int {
        return listOf(
            missingPermissions(context).isEmpty(),
            isBatteryUnrestricted(context),
            areNotificationsAllowed(context),
        ).count { !it }
    }

    // Failed messages: Dash records the running count, Quick Fix marks it as seen.
    private const val PREFS = "bwm_health"
    private const val KEY_FAILED_NOW = "failed_now"
    private const val KEY_FAILED_SEEN = "failed_seen"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun recordFailedCount(context: Context, failed: Long) {
        val prefs = prefs(context)
        val editor = prefs.edit().putLong(KEY_FAILED_NOW, failed)
        // The first count is the starting point, not news.
        if (!prefs.contains(KEY_FAILED_SEEN)) editor.putLong(KEY_FAILED_SEEN, failed)
        editor.apply()
    }

    fun newFailures(context: Context): Long {
        val prefs = prefs(context)
        val seen = prefs.getLong(KEY_FAILED_SEEN, 0L)
        return (prefs.getLong(KEY_FAILED_NOW, seen) - seen).coerceAtLeast(0L)
    }

    fun markFailuresSeen(context: Context) {
        val prefs = prefs(context)
        prefs.edit().putLong(KEY_FAILED_SEEN, prefs.getLong(KEY_FAILED_NOW, 0L)).apply()
    }
}
