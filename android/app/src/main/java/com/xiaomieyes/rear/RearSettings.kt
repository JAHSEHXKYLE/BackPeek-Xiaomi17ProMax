package com.xiaomieyes.rear

import android.content.Context

/** Persistent user preferences for rear display guard & cover protection. */
object RearSettings {
    private const val PREFS = "rear_eyes_guard_prefs"
    private const val KEY_ALWAYS_ON = "always_on_guard"
    private const val KEY_COVER_PROTECT = "cover_auto_sleep"
    private const val KEY_SUPER_ISLAND = "super_island_enabled"
    private const val KEY_HAPTICS_DONE = "haptics_on_complete"

    fun isAlwaysOnEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ALWAYS_ON, true)

    fun setAlwaysOnEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ALWAYS_ON, enabled).apply()
    }

    fun isCoverProtectEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_COVER_PROTECT, true)

    fun setCoverProtectEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_COVER_PROTECT, enabled).apply()
    }

    fun isSuperIslandEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SUPER_ISLAND, true)

    fun setSuperIslandEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SUPER_ISLAND, enabled).apply()
    }

    fun isHapticsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_HAPTICS_DONE, true)

    fun setHapticsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_HAPTICS_DONE, enabled).apply()
    }
}
