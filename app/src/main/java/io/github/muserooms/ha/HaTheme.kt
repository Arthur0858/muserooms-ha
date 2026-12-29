package io.github.muserooms.ha

import java.util.Locale
import kotlin.math.pow

/** Color palette for the HA overlay panel, sparklines, and visual dashboard editor. */
data class HaPalette(
    val panelBg: Int,
    val text: Int,
    val textMuted: Int,
    val idle: Int,
    val active: Int,
    val activeStroke: Int,
    val ok: Int,
    val error: Int,
    val chipBg: Int,
    val sparkTemp: Int,
    val sparkHum: Int,
)

/** Theme resolution and WCAG 2.1 contrast helpers. Pure Kotlin (no Android framework dependencies). */
object HaTheme {
    const val AUTO = "auto"
    const val DARK_MODE = "dark"
    const val LIGHT_MODE = "light"
    const val HIGH_CONTRAST_MODE = "high_contrast"
    const val NIGHT_AMBER_MODE = "night_amber"
    const val NIGHT_THEME_OFF = "off"

    const val TEXT_SCALE_NORMAL = "normal"
    const val TEXT_SCALE_LARGE = "large"
    const val TEXT_SCALE_EXTRA_LARGE = "extra_large"

    val ALLOWED_THEMES: Set<String> = linkedSetOf(
        AUTO,
        DARK_MODE,
        LIGHT_MODE,
        HIGH_CONTRAST_MODE,
        NIGHT_AMBER_MODE,
    )

    val ALLOWED_NIGHT_THEMES: Set<String> = linkedSetOf(
        NIGHT_THEME_OFF,
        AUTO,
        DARK_MODE,
        LIGHT_MODE,
        HIGH_CONTRAST_MODE,
        NIGHT_AMBER_MODE,
    )

    val ALLOWED_TEXT_SCALES: Set<String> = linkedSetOf(
        TEXT_SCALE_NORMAL,
        TEXT_SCALE_LARGE,
        TEXT_SCALE_EXTRA_LARGE,
    )

    /** Default dark palette, preserving the original HA panel colors. */
    val DARK = HaPalette(
        panelBg = 0xFF0E1428.toInt(),
        text = 0xFFFFFFFF.toInt(),
        textMuted = 0xFFB4C1DF.toInt(),
        idle = 0xFF1E2A4A.toInt(),
        active = 0xFF2F6DB5.toInt(),
        activeStroke = 0xFF9CC7FF.toInt(),
        ok = 0xFF1F5A3A.toInt(),
        error = 0xFF5A2330.toInt(),
        chipBg = 0x9910172E.toInt(),
        sparkTemp = 0xFF7CC4FF.toInt(),
        sparkHum = 0x6666E0B8.toInt(),
    )

    /** Daytime light palette with high text contrast (>= 4.5:1). */
    val LIGHT = HaPalette(
        panelBg = 0xFFF4F6FA.toInt(),
        text = 0xFF111827.toInt(),
        textMuted = 0xFF4B5563.toInt(),
        idle = 0xFFE2E8F0.toInt(),
        active = 0xFFDBEAFE.toInt(),
        activeStroke = 0xFF1D4ED8.toInt(),
        ok = 0xFFBBF7D0.toInt(),
        error = 0xFFFECACA.toInt(),
        chipBg = 0xE6FFFFFF.toInt(),
        sparkTemp = 0xFF1D4ED8.toInt(),
        sparkHum = 0x990D9488.toInt(),
    )

    /** High-contrast palette: pure black background, pure white text (>= 7:1), vivid yellow active. */
    val HIGH_CONTRAST = HaPalette(
        panelBg = 0xFF000000.toInt(),
        text = 0xFFFFFFFF.toInt(),
        textMuted = 0xFFE0E0E0.toInt(),
        idle = 0xFF1A1A1A.toInt(),
        active = 0xFFFFD600.toInt(),
        activeStroke = 0xFFFFFFFF.toInt(),
        ok = 0xFF005C2B.toInt(),
        error = 0xFF8B0000.toInt(),
        chipBg = 0xFF000000.toInt(),
        sparkTemp = 0xFFFFD600.toInt(),
        sparkHum = 0xFF00E5FF.toInt(),
    )

    /** Low-blue-light night amber palette: pure black background, warm amber text (>= 4.5:1). */
    val NIGHT_AMBER = HaPalette(
        panelBg = 0xFF000000.toInt(),
        text = 0xFFD98A1A.toInt(),
        textMuted = 0xFFB57214.toInt(),
        idle = 0xFF1A1100.toInt(),
        active = 0xFF4A2B00.toInt(),
        activeStroke = 0xFFFFB03B.toInt(),
        ok = 0xFF1B3A1B.toInt(),
        error = 0xFF4A1414.toInt(),
        chipBg = 0xE6000000.toInt(),
        sparkTemp = 0xFFFFA726.toInt(),
        sparkHum = 0x88CC7A14.toInt(),
    )

    /** Normalizes a configured theme name; unknown or blank values fall back to `"auto"`. */
    fun normalize(mode: String?): String {
        val m = mode?.trim()?.lowercase(Locale.US).orEmpty()
        return if (m in ALLOWED_THEMES) m else AUTO
    }

    /** True when [mode] is a supported theme name. */
    fun isValid(mode: String?): Boolean =
        mode?.trim()?.lowercase(Locale.US) in ALLOWED_THEMES

    /** Normalizes `night_theme`; unknown or blank values fall back to `"off"`. */
    fun normalizeNightTheme(mode: String?): String {
        val m = mode?.trim()?.lowercase(Locale.US).orEmpty()
        return if (m in ALLOWED_NIGHT_THEMES) m else NIGHT_THEME_OFF
    }

    /** True when [mode] is `"off"` or a valid theme mode. */
    fun isValidNightTheme(mode: String?): Boolean =
        mode?.trim()?.lowercase(Locale.US) in ALLOWED_NIGHT_THEMES

    /** Normalizes `text_scale`; unknown or blank values fall back to `"normal"`. */
    fun normalizeTextScale(scale: String?): String {
        val s = scale?.trim()?.lowercase(Locale.US).orEmpty()
        return if (s in ALLOWED_TEXT_SCALES) s else TEXT_SCALE_NORMAL
    }

    /** True when [scale] is `"normal"`, `"large"`, or `"extra_large"`. */
    fun isValidTextScale(scale: String?): Boolean =
        scale?.trim()?.lowercase(Locale.US) in ALLOWED_TEXT_SCALES

    /** Font size multiplier for [scale]: 1.0 (normal), 1.3 (large), or 1.6 (extra_large). */
    fun textScaleMultiplier(scale: String?): Float = when (normalizeTextScale(scale)) {
        TEXT_SCALE_LARGE -> 1.3f
        TEXT_SCALE_EXTRA_LARGE -> 1.6f
        else -> 1.0f
    }

    /** Minimum touch target height in dp for panel buttons: 48dp normal, 64dp large, 80dp extra_large. */
    fun minButtonHeightDp(scale: String?): Int = when (normalizeTextScale(scale)) {
        TEXT_SCALE_LARGE -> 64
        TEXT_SCALE_EXTRA_LARGE -> 80
        else -> 48
    }

    /** Number of button columns given [buttonCount] and [textScale]; large text reduces columns. */
    fun buttonColumns(buttonCount: Int, textScale: String?): Int = when (normalizeTextScale(textScale)) {
        TEXT_SCALE_EXTRA_LARGE -> 1
        TEXT_SCALE_LARGE -> if (buttonCount <= 4) 1 else 2
        else -> when {
            buttonCount <= 3 -> 1
            buttonCount <= 8 -> 2
            else -> 3
        }
    }

    /** True when accessibility enhancements (large text or high contrast) are active. */
    fun isAccessibleMode(effectiveThemeMode: String?, textScale: String?): Boolean =
        normalizeTextScale(textScale) != TEXT_SCALE_NORMAL ||
            normalize(effectiveThemeMode) == HIGH_CONTRAST_MODE

    /** Builds a screen-reader contentDescription combining button [label] and current [stateText]. */
    fun buttonContentDescription(label: String, stateText: String): String {
        val l = label.trim()
        val s = stateText.trim()
        if (s.isEmpty()) return l
        if (l.isEmpty()) return s
        return "$l, $s"
    }

    /**
     * Resolves the active theme mode string, automatically switching to [nightTheme] during
     * [quietHours] when [nightTheme] is not `"off"`, and restoring [theme] outside quiet hours.
     */
    fun effectiveMode(
        theme: String,
        nightTheme: String,
        quietHours: String,
        minuteOfDay: Int,
    ): String {
        val nt = normalizeNightTheme(nightTheme)
        return if (nt != NIGHT_THEME_OFF && HaQuietHours.isQuiet(quietHours, minuteOfDay)) {
            nt
        } else {
            normalize(theme)
        }
    }

    /** Resolves a theme mode string and system night flag to the active [HaPalette]. */
    fun resolve(mode: String, systemNight: Boolean): HaPalette = when (mode.trim().lowercase(Locale.US)) {
        DARK_MODE -> DARK
        LIGHT_MODE -> LIGHT
        HIGH_CONTRAST_MODE -> HIGH_CONTRAST
        NIGHT_AMBER_MODE -> NIGHT_AMBER
        else -> if (systemNight) DARK else LIGHT
    }

    /** Resolves the effective [HaPalette] accounting for `night_theme` during `quiet_hours`. */
    fun resolveEffective(
        theme: String,
        nightTheme: String,
        quietHours: String,
        minuteOfDay: Int,
        systemNight: Boolean,
    ): HaPalette = resolve(effectiveMode(theme, nightTheme, quietHours, minuteOfDay), systemNight)

    /** Resolves an `"auto"` theme mode into concrete `"dark"` or `"light"` for burn-in policy. */
    fun concreteMode(mode: String, systemNight: Boolean): String = when (normalize(mode)) {
        AUTO -> if (systemNight) DARK_MODE else LIGHT_MODE
        else -> normalize(mode)
    }

    /** Resolves the effective concrete theme mode (`"dark"`, `"light"`, `"high_contrast"`, or `"night_amber"`). */
    fun concreteEffectiveMode(
        theme: String,
        nightTheme: String,
        quietHours: String,
        minuteOfDay: Int,
        systemNight: Boolean,
    ): String = concreteMode(effectiveMode(theme, nightTheme, quietHours, minuteOfDay), systemNight)

    /** Returns [color] with its alpha channel replaced by [alpha] (0..255). */
    fun withAlpha(color: Int, alpha: Int): Int =
        ((alpha.coerceIn(0, 255)) shl 24) or (color and 0x00FFFFFF)

    /**
     * Picks a readable foreground text color on [bg]: uses [palette.text] when it already achieves
     * at least 4.5:1 contrast against [bg], otherwise picks pure black or white whichever contrasts more.
     */
    fun textOn(bg: Int, palette: HaPalette): Int {
        if (contrastRatio(palette.text, bg) >= 4.5) return palette.text
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        return if (contrastRatio(black, bg) >= contrastRatio(white, bg)) black else white
    }

    /** WCAG 2.1 contrast ratio between two opaque RGB colors (1.0 .. 21.0). */
    fun contrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun relativeLuminance(argb: Int): Double {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126 * channelLuminance(r) + 0.7152 * channelLuminance(g) + 0.0722 * channelLuminance(b)
    }

    private fun channelLuminance(channel8: Int): Double {
        val s = channel8 / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}
