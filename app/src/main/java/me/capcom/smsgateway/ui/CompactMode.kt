package me.capcom.smsgateway.ui

import android.content.Context

/**
 * The compact view, for windows that are short and squarish: the cover screen
 * of a flip phone (about 480 x 400dp on a razr), or a phone held sideways.
 *
 * A small upright phone is short too, but much taller than it is wide,
 * so it keeps the full view.
 */
object CompactMode {
    private const val MAX_HEIGHT_DP = 600
    private const val MAX_HEIGHT_TO_WIDTH = 1.35f

    fun isCompact(context: Context): Boolean {
        val config = context.resources.configuration
        return config.screenHeightDp < MAX_HEIGHT_DP
                && config.screenHeightDp < config.screenWidthDp * MAX_HEIGHT_TO_WIDTH
    }
}
