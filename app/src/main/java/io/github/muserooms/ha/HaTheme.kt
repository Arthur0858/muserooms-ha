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

    val ALLOWED_THEMES: Set<String> = linkedSetOf(AUTO, DARK_MODE, LIGHT_MODE, HIGH_CONTRAST_MODE)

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

    /** Normalizes a configured theme name; unknown or blank values fall back to `"auto"`. */
    fun normalize(mode: String?): String {
        val m = mode?.trim()?.lowercase(Locale.US).orEmpty()
        return if (m in ALLOWED_THEMES) m else AUTO
    }

    /** True when [mode] is one of `"auto"`, `"dark"`, `"light"`, or `"high_contrast"`. */
    fun isValid(mode: String?): Boolean =
        mode?.trim()?.lowercase(Locale.US) in ALLOWED_THEMES

    /** Resolves a theme mode string and system night flag to the active [HaPalette]. */
    fun resolve(mode: String, systemNight: Boolean): HaPalette = when (mode.trim().lowercase(Locale.US)) {
        DARK_MODE -> DARK
        LIGHT_MODE -> LIGHT
        HIGH_CONTRAST_MODE -> HIGH_CONTRAST
        else -> if (systemNight) DARK else LIGHT
    }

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
