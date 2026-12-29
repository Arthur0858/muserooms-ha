package io.github.muserooms.ha

import io.github.muserooms.R

/**
 * Resolved visual style for the home screen [HaDashboardWidget]: colors, scaled text sizes,
 * and reduced line/item caps for large text modes so content stays within widget bounds.
 * Pure Kotlin for all resolution logic; [backgroundDrawableRes] maps the concrete theme to
 * a RemoteViews-safe pre-built drawable resource.
 */
data class HaWidgetStyle(
    val themeMode: String = HaTheme.DARK_MODE,
    val textScale: String = HaTheme.TEXT_SCALE_NORMAL,
    val followDisplay: Boolean = true,
    val bgColor: Int = DEFAULT_BG_COLOR,
    val primaryTextColor: Int = DEFAULT_PRIMARY_TEXT,
    val secondaryTextColor: Int = DEFAULT_SECONDARY_TEXT,
    val accentTextColor: Int = DEFAULT_ACCENT_TEXT,
    val titleSp: Float = BASE_TITLE_SP,
    val statusSp: Float = BASE_STATUS_SP,
    val appliancesSp: Float = BASE_APPLIANCES_SP,
    val climateSp: Float = BASE_CLIMATE_SP,
    val updatedSp: Float = BASE_UPDATED_SP,
    val maxAppliances: Int = HaWidgetSnapshot.MAX_APPLIANCES,
    val maxClimateRooms: Int = 3,
    val appliancesMaxLines: Int = 2,
    val climateMaxLines: Int = 2,
    val hideClimateWhenAppliancesShown: Boolean = false,
) {
    companion object {
        const val BASE_TITLE_SP = 14f
        const val BASE_STATUS_SP = 12f
        const val BASE_APPLIANCES_SP = 12f
        const val BASE_CLIMATE_SP = 12f
        const val BASE_UPDATED_SP = 11f

        // Original fixed dark widget appearance (also used when follow_display = false).
        val DEFAULT_BG_COLOR = 0xFF10172E.toInt()
        val DEFAULT_PRIMARY_TEXT = 0xFFFFFFFF.toInt()
        val DEFAULT_SECONDARY_TEXT = 0xFFB4C1DF.toInt()
        val DEFAULT_ACCENT_TEXT = 0xFF9CC7FF.toInt()

        val FIXED_DEFAULT = HaWidgetStyle(
            themeMode = HaTheme.DARK_MODE,
            textScale = HaTheme.TEXT_SCALE_NORMAL,
            followDisplay = false,
            bgColor = DEFAULT_BG_COLOR,
            primaryTextColor = DEFAULT_PRIMARY_TEXT,
            secondaryTextColor = DEFAULT_SECONDARY_TEXT,
            accentTextColor = DEFAULT_ACCENT_TEXT,
            titleSp = BASE_TITLE_SP,
            statusSp = BASE_STATUS_SP,
            appliancesSp = BASE_APPLIANCES_SP,
            climateSp = BASE_CLIMATE_SP,
            updatedSp = BASE_UPDATED_SP,
            maxAppliances = HaWidgetSnapshot.MAX_APPLIANCES,
            maxClimateRooms = 3,
            appliancesMaxLines = 2,
            climateMaxLines = 2,
            hideClimateWhenAppliancesShown = false,
        )

        /**
         * Resolves the active widget style from [cfg], [minuteOfDay] (for `night_theme` during
         * `quiet_hours`), and [systemNight] (when the effective theme is `"auto"`).
         * Returns [FIXED_DEFAULT] when `widget.follow_display` is false.
         */
        fun resolve(
            cfg: HaDashboardConfig,
            minuteOfDay: Int,
            systemNight: Boolean,
        ): HaWidgetStyle {
            if (!cfg.widget.followDisplay) return FIXED_DEFAULT
            val concreteTheme = HaTheme.concreteEffectiveMode(
                theme = cfg.theme,
                nightTheme = cfg.nightTheme,
                quietHours = cfg.quietHours,
                minuteOfDay = minuteOfDay,
                systemNight = systemNight,
            )
            val scale = HaTheme.normalizeTextScale(cfg.textScale)
            return forConcrete(concreteTheme, scale, followDisplay = true)
        }

        /** Normalizes a stored concrete theme mode (falling back to `"dark"`). */
        fun normalizeConcreteTheme(mode: String?): String = when (mode?.trim()?.lowercase()) {
            HaTheme.LIGHT_MODE -> HaTheme.LIGHT_MODE
            HaTheme.HIGH_CONTRAST_MODE -> HaTheme.HIGH_CONTRAST_MODE
            HaTheme.NIGHT_AMBER_MODE -> HaTheme.NIGHT_AMBER_MODE
            else -> HaTheme.DARK_MODE
        }

        /** Builds a [HaWidgetStyle] for an already-concrete theme mode and text scale. */
        fun forConcrete(
            concreteTheme: String,
            textScale: String,
            followDisplay: Boolean = true,
        ): HaWidgetStyle {
            if (!followDisplay) return FIXED_DEFAULT
            val theme = normalizeConcreteTheme(concreteTheme)
            val scale = HaTheme.normalizeTextScale(textScale)
            val mult = HaTheme.textScaleMultiplier(scale)

            val bgColor: Int
            val primary: Int
            val secondary: Int
            val accent: Int
            when (theme) {
                HaTheme.LIGHT_MODE -> {
                    bgColor = HaTheme.LIGHT.panelBg
                    primary = HaTheme.LIGHT.text
                    secondary = HaTheme.LIGHT.textMuted
                    accent = HaTheme.LIGHT.activeStroke
                }
                HaTheme.HIGH_CONTRAST_MODE -> {
                    bgColor = HaTheme.HIGH_CONTRAST.panelBg
                    primary = HaTheme.HIGH_CONTRAST.text
                    secondary = HaTheme.HIGH_CONTRAST.textMuted
                    accent = HaTheme.HIGH_CONTRAST.active
                }
                HaTheme.NIGHT_AMBER_MODE -> {
                    bgColor = HaTheme.NIGHT_AMBER.panelBg
                    primary = HaTheme.NIGHT_AMBER.text
                    secondary = HaTheme.NIGHT_AMBER.textMuted
                    accent = HaTheme.NIGHT_AMBER.activeStroke
                }
                else -> {
                    bgColor = DEFAULT_BG_COLOR
                    primary = DEFAULT_PRIMARY_TEXT
                    secondary = DEFAULT_SECONDARY_TEXT
                    accent = DEFAULT_ACCENT_TEXT
                }
            }

            val maxApps: Int
            val maxClimate: Int
            val appLines: Int
            val climateLines: Int
            val hideClimateWithApps: Boolean
            when (scale) {
                HaTheme.TEXT_SCALE_EXTRA_LARGE -> {
                    maxApps = 1
                    maxClimate = 1
                    appLines = 1
                    climateLines = 1
                    hideClimateWithApps = true
                }
                HaTheme.TEXT_SCALE_LARGE -> {
                    maxApps = 2
                    maxClimate = 2
                    appLines = 1
                    climateLines = 1
                    hideClimateWithApps = false
                }
                else -> {
                    maxApps = HaWidgetSnapshot.MAX_APPLIANCES
                    maxClimate = 3
                    appLines = 2
                    climateLines = 2
                    hideClimateWithApps = false
                }
            }

            return HaWidgetStyle(
                themeMode = theme,
                textScale = scale,
                followDisplay = true,
                bgColor = bgColor,
                primaryTextColor = primary,
                secondaryTextColor = secondary,
                accentTextColor = accent,
                titleSp = BASE_TITLE_SP * mult,
                statusSp = BASE_STATUS_SP * mult,
                appliancesSp = BASE_APPLIANCES_SP * mult,
                climateSp = BASE_CLIMATE_SP * mult,
                updatedSp = BASE_UPDATED_SP * mult,
                maxAppliances = maxApps,
                maxClimateRooms = maxClimate,
                appliancesMaxLines = appLines,
                climateMaxLines = climateLines,
                hideClimateWhenAppliancesShown = hideClimateWithApps,
            )
        }

        /** Maps a concrete widget theme mode to its pre-built RemoteViews-safe background drawable. */
        fun backgroundDrawableRes(themeMode: String): Int = when (normalizeConcreteTheme(themeMode)) {
            HaTheme.LIGHT_MODE -> R.drawable.ha_dashboard_widget_bg_light
            HaTheme.HIGH_CONTRAST_MODE -> R.drawable.ha_dashboard_widget_bg_high_contrast
            HaTheme.NIGHT_AMBER_MODE -> R.drawable.ha_dashboard_widget_bg_night_amber
            else -> R.drawable.ha_dashboard_widget_bg
        }
    }
}
