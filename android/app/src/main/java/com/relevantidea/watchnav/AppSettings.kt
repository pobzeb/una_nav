package com.relevantidea.watchnav

import android.content.Context
import java.util.Locale

/** The app's settings, kept between launches (the same keys earlier versions used). */
data class AppSettings(
    val deviceAddress: String? = null,
    val apiKey: String = "",
    val profile: Profile = Profile.CYCLE,
    val units: Units = defaultUnits(),
    val sendMap: Boolean = true,
    val openGoogleMaps: Boolean = true,
) {
    /** Enough to navigate: a watch and an API key. */
    val isComplete get() = deviceAddress != null && apiKey.isNotBlank()

    companion object {
        private const val PREFS = "settings"
        private const val KEY_API = "orsKey"
        private const val KEY_DEVICE = "device"
        private const val KEY_PROFILE = "profile"
        private const val KEY_UNITS = "units"
        private const val KEY_SEND_MAP = "sendMap"
        private const val KEY_OPEN_MAPS = "openGoogleMaps"
        private val MILES_COUNTRIES = setOf("US", "LR", "MM", "GB")

        fun defaultUnits(): Units = if (Locale.getDefault().country in MILES_COUNTRIES) Units.IMPERIAL else Units.METRIC

        fun load(context: Context): AppSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return AppSettings(
                deviceAddress = p.getString(KEY_DEVICE, null),
                apiKey = p.getString(KEY_API, "").orEmpty(),
                profile = Profile.entries.firstOrNull { it.name == p.getString(KEY_PROFILE, null) } ?: Profile.CYCLE,
                units = Units.entries.firstOrNull { it.name == p.getString(KEY_UNITS, null) } ?: defaultUnits(),
                sendMap = p.getBoolean(KEY_SEND_MAP, true),
                openGoogleMaps = p.getBoolean(KEY_OPEN_MAPS, true),
            )
        }
    }

    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_DEVICE, deviceAddress)
            .putString(KEY_API, apiKey.trim())
            .putString(KEY_PROFILE, profile.name)
            .putString(KEY_UNITS, units.name)
            .putBoolean(KEY_SEND_MAP, sendMap)
            .putBoolean(KEY_OPEN_MAPS, openGoogleMaps)
            .apply()
    }
}
