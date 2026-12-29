package io.github.muserooms.ha

import android.content.Context
import android.content.SharedPreferences

/**
 * Local Home Assistant settings, kept in this app's private preferences.
 * The long-lived token is never written to logs or shown in full.
 */
class HaConfig(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
    )

    var url: String
        get() = normalizeUrl(prefs.getString(KEY_URL, null)) ?: DEFAULT_URL
        set(value) {
            prefs.edit().putString(KEY_URL, normalizeUrl(value) ?: DEFAULT_URL).apply()
        }

    var token: String
        get() = prefs.getString(KEY_TOKEN, "").orEmpty().trim()
        set(value) {
            prefs.edit().putString(KEY_TOKEN, value.trim()).apply()
        }

    var ttsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TTS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TTS, value).apply()
        }

    var setupWizardDismissed: Boolean
        get() = prefs.getBoolean(KEY_WIZARD_DISMISSED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIZARD_DISMISSED, value).apply()
        }

    val hasToken: Boolean get() = token.isNotEmpty()

    fun registerListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(l)

    /** Short, non-secret description for the settings row. */
    fun tokenSummary(): String {
        val t = token
        return if (t.isEmpty()) "unset" else "set (" + t.length + " chars)"
    }

    companion object {
        const val PREFS = "ha_local"
        const val KEY_URL = "ha_url"
        const val KEY_TOKEN = "ha_token"
        const val KEY_TTS = "ha_tts_enabled"
        const val KEY_WIZARD_DISMISSED = "ha_wizard_dismissed"
        const val DEFAULT_URL = "http://homeassistant.local:8123"

        /** Trims, adds http:// when no scheme is given, drops trailing slashes. Null when unusable. */
        fun normalizeUrl(raw: String?): String? {
            var s = raw?.trim().orEmpty()
            if (s.isEmpty()) return null
            if (!s.contains("://")) s = "http://$s"
            val lower = s.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
            val rest = s.substringAfter("://").trimEnd('/')
            s = s.substringBefore("://") + "://" + rest
            if (rest.isEmpty() || rest.startsWith("/") || rest.any { it.isWhitespace() }) return null
            return s
        }
    }
}
