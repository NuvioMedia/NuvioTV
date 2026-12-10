package com.nuvio.tv.data.local

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ImagePerformancePreferences @Inject constructor(
    @param:ApplicationContext context: Context
) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedRgb565Enabled: Boolean = preferences.getBoolean(KEY_RGB565_ENABLED, true)

    @Volatile
    private var cachedHardwareBitmapsEnabled: Boolean = preferences.getBoolean(
        KEY_HARDWARE_BITMAPS_ENABLED,
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.R
    )

    val rgb565Enabled: Boolean
        get() = cachedRgb565Enabled

    fun setRgb565Enabled(enabled: Boolean): Boolean {
        val committed = preferences.edit()
            .putBoolean(KEY_RGB565_ENABLED, enabled)
            .commit()
        if (committed) {
            cachedRgb565Enabled = enabled
        }
        return committed
    }

    val hardwareBitmapsEnabled: Boolean
        get() = cachedHardwareBitmapsEnabled

    fun setHardwareBitmapsEnabled(enabled: Boolean): Boolean {
        val committed = preferences.edit()
            .putBoolean(KEY_HARDWARE_BITMAPS_ENABLED, enabled)
            .commit()
        if (committed) {
            cachedHardwareBitmapsEnabled = enabled
        }
        return committed
    }

    private companion object {
        const val PREFERENCES_NAME = "image_performance"
        const val KEY_RGB565_ENABLED = "rgb565_enabled"
        const val KEY_HARDWARE_BITMAPS_ENABLED = "hardware_bitmaps_enabled"
    }
}
