package io.github.muserooms.ha

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Centralized locale resolution for the Home Assistant panel.
 * Supports `"auto"` (follows system locale), `"en"`, `"zh-TW"`, and `"ja"`.
 */
object HaLocale {
    const val AUTO = "auto"
    const val EN = "en"
    const val ZH_TW = "zh-TW"
    const val JA = "ja"

    val SUPPORTED_LANGUAGES: Set<String> = linkedSetOf(EN, ZH_TW, JA)

    /** Normalizes a dashboard `language` setting to `"auto"`, `"en"`, `"zh-TW"`, or `"ja"`. */
    fun normalizeConfig(raw: String?): String = when (raw?.trim()?.lowercase(Locale.US)) {
        "en" -> EN
        "zh-tw" -> ZH_TW
        "ja" -> JA
        else -> AUTO
    }

    /**
     * Picks the effective HA panel language tag (`"en"`, `"zh-TW"`, or `"ja"`).
     * Explicit values are accepted only for `"en"`, `"zh-TW"`, and `"ja"`; `"auto"` or unknown
     * values fall back to [system]: `zh-TW`/`zh-Hant`/`zh-HK` -> `"zh-TW"`, `ja` -> `"ja"`, else `"en"`.
     */
    fun pick(configLanguage: String, system: Locale): String {
        when (configLanguage.trim().lowercase(Locale.US)) {
            "en" -> return EN
            "zh-tw" -> return ZH_TW
            "ja" -> return JA
        }
        val lang = system.language.lowercase(Locale.US)
        if (lang == "ja") return JA
        if (lang == "zh") {
            val country = system.country.uppercase(Locale.US)
            val script = system.script
            if (country == "TW" || country == "HK" || script.equals("Hant", ignoreCase = true)) {
                return ZH_TW
            }
        }
        return EN
    }

    /** True when [tag] represents a Chinese locale tag (e.g. `"zh-TW"`, `"zh"`, `"zh-Hant"`). */
    fun isChinese(tag: String): Boolean {
        val t = tag.trim().lowercase(Locale.US)
        return t == "zh" || t.startsWith("zh-") || t.startsWith("zh_")
    }

    /** Maps a picked tag (`"en"`, `"zh-TW"`, `"ja"`) to a [Locale]. */
    fun localeFor(tag: String): Locale = when (tag) {
        ZH_TW -> Locale.TAIWAN
        JA -> Locale.JAPANESE
        else -> Locale.ENGLISH
    }

    /**
     * Returns a [Context] whose resources resolve strings in the HA panel's effective locale,
     * leaving the rest of the host app untouched.
     */
    fun createLocalizedContext(
        base: Context,
        configLanguage: String,
        system: Locale = Locale.getDefault(),
    ): Context {
        val tag = pick(configLanguage, system)
        val conf = Configuration(base.resources.configuration)
        conf.setLocale(localeFor(tag))
        return base.createConfigurationContext(conf)
    }
}
