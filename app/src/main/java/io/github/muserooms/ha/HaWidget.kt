package io.github.muserooms.ha

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.github.muserooms.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Home screen widget configuration inside dashboard.json (`widget`). */
data class HaWidgetConfig(
    val enabled: Boolean = true,
    val privacy: Boolean = true,
    val followDisplay: Boolean = true,
)

/**
 * Minimal display-only snapshot persisted to `files/ha/widget-snapshot.json`.
 * Never stores tokens, URLs, or entity IDs.
 */
data class HaWidgetSnapshot(
    val connected: Boolean = false,
    val appliances: List<String> = emptyList(),
    val climateSummary: String = "",
    val updatedAtMs: Long = 0L,
    val privacy: Boolean = true,
    val enabled: Boolean = true,
    val themeMode: String = HaTheme.DARK_MODE,
    val textScale: String = HaTheme.TEXT_SCALE_NORMAL,
    val followDisplay: Boolean = true,
) {
    /** True when the snapshot is older than [STALE_MS] (30 minutes). */
    fun isStale(nowMs: Long): Boolean =
        updatedAtMs > 0L && (nowMs - updatedAtMs) >= STALE_MS

    /** Compares visible content and style fields (ignoring timestamp) to skip redundant widget redraws. */
    fun contentEquals(other: HaWidgetSnapshot?): Boolean {
        if (other == null) return false
        return connected == other.connected &&
            appliances == other.appliances &&
            climateSummary == other.climateSummary &&
            privacy == other.privacy &&
            enabled == other.enabled &&
            themeMode == other.themeMode &&
            textScale == other.textScale &&
            followDisplay == other.followDisplay
    }

    /** Serializes this snapshot to JSON (version 1). Contains no tokens, URLs, or entity IDs. */
    fun toJson(): String {
        val appArr = JSONArray()
        for (a in appliances.take(MAX_APPLIANCES)) {
            appArr.put(a)
        }
        return JSONObject()
            .put("version", VERSION)
            .put("connected", connected)
            .put("appliances", appArr)
            .put("climate_summary", climateSummary)
            .put("updated_at_ms", updatedAtMs)
            .put("privacy", privacy)
            .put("enabled", enabled)
            .put("theme_mode", HaWidgetStyle.normalizeConcreteTheme(themeMode))
            .put("text_scale", HaTheme.normalizeTextScale(textScale))
            .put("follow_display", followDisplay)
            .toString()
    }

    /** Formats this snapshot into localized widget text fields, applying [style] line limits if given. */
    fun toDisplay(
        nowMs: Long,
        langTag: String,
        zone: ZoneId = ZoneId.systemDefault(),
        style: HaWidgetStyle? = null,
    ): HaWidgetDisplay {
        val effectiveStyle = style ?: HaWidgetStyle.forConcrete(themeMode, textScale, followDisplay)
        val title = when (langTag) {
            HaLocale.ZH_TW -> "家庭控制"
            HaLocale.JA -> "ホーム操作"
            else -> "Home control"
        }
        if (!enabled) {
            val disabled = when (langTag) {
                HaLocale.ZH_TW -> "小工具已停用"
                HaLocale.JA -> "ウィジェットは無効です"
                else -> "Widget disabled"
            }
            return HaWidgetDisplay(
                title = title,
                statusLine = disabled,
                appliancesText = "",
                climateText = "",
                showClimate = false,
                updatedText = "",
            )
        }
        if (privacy) {
            val tapHint = when (langTag) {
                HaLocale.ZH_TW -> "點擊開啟看板"
                HaLocale.JA -> "タップしてパネルを開く"
                else -> "Tap to open dashboard"
            }
            return HaWidgetDisplay(
                title = title,
                statusLine = tapHint,
                appliancesText = "",
                climateText = "",
                showClimate = false,
                updatedText = "",
            )
        }

        val stale = isStale(nowMs)
        val statusBase = if (connected) {
            when (langTag) {
                HaLocale.ZH_TW -> "● 已連線"
                HaLocale.JA -> "● 接続中"
                else -> "● Connected"
            }
        } else {
            when (langTag) {
                HaLocale.ZH_TW -> "○ 離線"
                HaLocale.JA -> "○ オフライン"
                else -> "○ Offline"
            }
        }
        val staleTag = if (stale) {
            when (langTag) {
                HaLocale.ZH_TW -> "（資料可能過時）"
                HaLocale.JA -> "（データが古い可能性があります）"
                else -> " (may be stale)"
            }
        } else {
            ""
        }

        val timeText = if (updatedAtMs > 0L) {
            val hm = Instant.ofEpochMilli(updatedAtMs).atZone(zone).format(HM_FMT)
            when (langTag) {
                HaLocale.ZH_TW -> "更新 $hm"
                HaLocale.JA -> "更新 $hm"
                else -> "Updated $hm"
            }
        } else {
            ""
        }

        val maxApps = effectiveStyle.maxAppliances.coerceIn(1, MAX_APPLIANCES)
        val appText = appliances.take(maxApps).joinToString(" · ")

        val climateParts = climateSummary
            .split(" · ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(effectiveStyle.maxClimateRooms.coerceAtLeast(1))
        val cleanClimate = climateParts.joinToString(" · ")
        val showClimate = cleanClimate.isNotEmpty() &&
            !(effectiveStyle.hideClimateWhenAppliancesShown && appText.isNotEmpty())
        return HaWidgetDisplay(
            title = title,
            statusLine = statusBase + staleTag,
            appliancesText = appText,
            climateText = if (showClimate) cleanClimate else "",
            showClimate = showClimate,
            updatedText = timeText,
        )
    }

    companion object {
        private const val TAG = "HaWidgetSnapshot"
        const val RELATIVE_PATH = "ha/widget-snapshot.json"
        const val VERSION = 1
        const val MAX_APPLIANCES = 3
        const val STALE_MS = 30L * 60_000L
        const val MIN_UPDATE_INTERVAL_MS = 60_000L
        private val HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        fun file(context: Context): File = File(context.filesDir, RELATIVE_PATH)

        /**
         * Builds a widget snapshot from current [states] and [cfg].
         * When `widget.privacy` is true or `widget.enabled` is false, omits all home state while
         * still recording the non-sensitive display style so style changes trigger redraws.
         */
        fun build(
            states: List<HaEntity>,
            cfg: HaDashboardConfig,
            connected: Boolean,
            nowMs: Long,
            offlineLabel: String = HaStatus.DEFAULT_OFFLINE_LABEL,
            minuteOfDay: Int = 12 * 60,
            systemNight: Boolean = true,
        ): HaWidgetSnapshot {
            val wc = cfg.widget
            val style = HaWidgetStyle.resolve(cfg, minuteOfDay, systemNight)
            if (!wc.enabled || wc.privacy) {
                return HaWidgetSnapshot(
                    connected = false,
                    appliances = emptyList(),
                    climateSummary = "",
                    updatedAtMs = 0L,
                    privacy = wc.privacy,
                    enabled = wc.enabled,
                    themeMode = style.themeMode,
                    textScale = style.textScale,
                    followDisplay = style.followDisplay,
                )
            }
            val byId = states.associateBy { it.entityId }
            val applianceLines = mutableListOf<String>()
            for (a in cfg.appliances) {
                val e = byId[a.entityId] ?: continue
                val raw = e.state.trim().lowercase(Locale.US)
                if (raw.isEmpty() || raw in setOf("unavailable", "unknown", "none")) continue
                if (a.hideWhenIdle && HaStatus.isIdle(e.state, cfg)) continue
                applianceLines += "${a.label} ${HaStatus.stateLabel(e.state, cfg)}".trim()
                if (applianceLines.size >= MAX_APPLIANCES) break
            }
            if (applianceLines.isEmpty() && cfg.appliances.isNotEmpty() && cfg.allIdleLabel.isNotBlank()) {
                val anyPresent = cfg.appliances.any { byId[it.entityId] != null }
                if (anyPresent) applianceLines += cfg.allIdleLabel
            }

            val rooms = HaStatus.climateRooms(states, cfg)
            val climateParts = rooms.take(3).mapNotNull { r ->
                val offlineToken = if (r.offline) offlineLabel else null
                val text = listOfNotNull(r.name, r.tempText, r.humidityText, offlineToken).joinToString(" ").trim()
                text.takeIf { it.isNotEmpty() }
            }
            return HaWidgetSnapshot(
                connected = connected,
                appliances = applianceLines.take(MAX_APPLIANCES),
                climateSummary = climateParts.joinToString(" · "),
                updatedAtMs = nowMs,
                privacy = false,
                enabled = true,
                themeMode = style.themeMode,
                textScale = style.textScale,
                followDisplay = style.followDisplay,
            )
        }

        /** Parses JSON produced by [toJson]; returns null on malformed input. Old snapshots without style fields use defaults. */
        fun fromJson(text: String): HaWidgetSnapshot? {
            val root = try {
                JSONObject(text.removePrefix("\uFEFF"))
            } catch (_: Exception) {
                return null
            }
            if (root.optInt("version", -1) != VERSION) return null
            val appArr = root.optJSONArray("appliances")
            val apps = mutableListOf<String>()
            if (appArr != null) {
                for (i in 0 until minOf(appArr.length(), MAX_APPLIANCES)) {
                    val s = (appArr.opt(i) as? String)?.trim().orEmpty()
                    if (s.isNotEmpty()) apps += s
                }
            }
            val updatedAt = (root.opt("updated_at_ms") as? Number)?.toLong() ?: 0L
            return HaWidgetSnapshot(
                connected = (root.opt("connected") as? Boolean) ?: false,
                appliances = apps,
                climateSummary = root.optString("climate_summary").trim(),
                updatedAtMs = updatedAt,
                privacy = (root.opt("privacy") as? Boolean) ?: true,
                enabled = (root.opt("enabled") as? Boolean) ?: true,
                themeMode = HaWidgetStyle.normalizeConcreteTheme(root.opt("theme_mode") as? String),
                textScale = HaTheme.normalizeTextScale(root.opt("text_scale") as? String),
                followDisplay = (root.opt("follow_display") as? Boolean) ?: true,
            )
        }

        fun load(file: File): HaWidgetSnapshot? {
            if (!file.isFile) return null
            val text = try {
                file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                return null
            }
            return fromJson(text)
        }

        /** Atomically writes [snapshot] to [file] via a temporary sibling file. */
        fun save(file: File, snapshot: HaWidgetSnapshot): Boolean = try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(snapshot.toJson(), Charsets.UTF_8)
            if (file.exists() && !file.delete()) false else tmp.renameTo(file)
        } catch (_: Exception) {
            false
        }

        /** Deletes any existing snapshot file (used when privacy=true or enabled=false). */
        fun delete(file: File): Boolean = try {
            !file.exists() || file.delete()
        } catch (_: Exception) {
            false
        }

        /** Throttles widget updates: skips unchanged content and limits non-urgent updates to once per 60s. */
        fun shouldPushUpdate(
            lastSnapshot: HaWidgetSnapshot?,
            nextSnapshot: HaWidgetSnapshot,
            lastPushAtMs: Long,
            nowMs: Long,
            urgent: Boolean = false,
        ): Boolean {
            if (lastSnapshot != null && nextSnapshot.contentEquals(lastSnapshot)) return false
            if (urgent) return true
            if (lastPushAtMs <= 0L) return true
            return (nowMs - lastPushAtMs) >= MIN_UPDATE_INTERVAL_MS
        }
    }
}

/** Localized text fields rendered into the AppWidget RemoteViews. */
data class HaWidgetDisplay(
    val title: String,
    val statusLine: String,
    val appliancesText: String,
    val climateText: String,
    val showClimate: Boolean,
    val updatedText: String,
)

/**
 * Home screen AppWidget showing connection state, up to 3 appliances, climate summary, and
 * update timestamp, with privacy mode enabled by default.
 */
class HaDashboardWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        private const val TAG = "HaDashboardWidget"

        /** Requests the launcher to pin [HaDashboardWidget]; returns false when pinning is unsupported. */
        fun requestPin(context: Context): Boolean {
            val mgr = AppWidgetManager.getInstance(context) ?: return false
            if (!mgr.isRequestPinAppWidgetSupported) return false
            val provider = ComponentName(context, HaDashboardWidget::class.java)
            return try {
                mgr.requestPinAppWidget(provider, null, null)
            } catch (e: Exception) {
                Log.w(TAG, "requestPinAppWidget failed: ${e.javaClass.simpleName}")
                false
            }
        }

        /** Updates all active instances of [HaDashboardWidget], if any are placed on the home screen. */
        fun pushUpdate(context: Context) {
            val mgr = AppWidgetManager.getInstance(context) ?: return
            val ids = try {
                mgr.getAppWidgetIds(ComponentName(context, HaDashboardWidget::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "getAppWidgetIds failed: ${e.javaClass.simpleName}")
                return
            }
            if (ids.isEmpty()) return
            updateWidgets(context, mgr, ids)
        }

        private fun updateWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
        ) {
            val cfg = HaDashboardConfig.load(context)
            val langTag = HaLocale.pick(cfg.language, Locale.getDefault())
            val nowTime = LocalTime.now()
            val minuteOfDay = nowTime.hour * 60 + nowTime.minute
            val systemNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val style = HaWidgetStyle.resolve(cfg, minuteOfDay, systemNight)
            val snapshot = if (!cfg.widget.enabled || cfg.widget.privacy) {
                HaWidgetSnapshot(
                    privacy = cfg.widget.privacy,
                    enabled = cfg.widget.enabled,
                    themeMode = style.themeMode,
                    textScale = style.textScale,
                    followDisplay = style.followDisplay,
                )
            } else {
                HaWidgetSnapshot.load(HaWidgetSnapshot.file(context))
                    ?: HaWidgetSnapshot(
                        privacy = false,
                        enabled = true,
                        themeMode = style.themeMode,
                        textScale = style.textScale,
                        followDisplay = style.followDisplay,
                    )
            }
            val display = snapshot.toDisplay(System.currentTimeMillis(), langTag, style = style)
            val bgRes = HaWidgetStyle.backgroundDrawableRes(style.themeMode)
            val openIntent = HaQuickAccess.intentOpenPanel(context)
            val pendingOpen = PendingIntent.getActivity(
                context,
                HaQuickAccess.REQ_OPEN_PANEL,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            for (appWidgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.ha_dashboard_widget).apply {
                    setInt(R.id.ha_widget_root, "setBackgroundResource", bgRes)

                    setTextColor(R.id.ha_widget_title, style.primaryTextColor)
                    setTextColor(R.id.ha_widget_status, style.secondaryTextColor)
                    setTextColor(R.id.ha_widget_appliances, style.primaryTextColor)
                    setTextColor(R.id.ha_widget_climate, style.accentTextColor)
                    setTextColor(R.id.ha_widget_updated, style.secondaryTextColor)

                    setTextViewTextSize(R.id.ha_widget_title, TypedValue.COMPLEX_UNIT_SP, style.titleSp)
                    setTextViewTextSize(R.id.ha_widget_status, TypedValue.COMPLEX_UNIT_SP, style.statusSp)
                    setTextViewTextSize(R.id.ha_widget_appliances, TypedValue.COMPLEX_UNIT_SP, style.appliancesSp)
                    setTextViewTextSize(R.id.ha_widget_climate, TypedValue.COMPLEX_UNIT_SP, style.climateSp)
                    setTextViewTextSize(R.id.ha_widget_updated, TypedValue.COMPLEX_UNIT_SP, style.updatedSp)

                    setInt(R.id.ha_widget_appliances, "setMaxLines", style.appliancesMaxLines)
                    setInt(R.id.ha_widget_climate, "setMaxLines", style.climateMaxLines)

                    setTextViewText(R.id.ha_widget_title, display.title)
                    setTextViewText(R.id.ha_widget_status, display.statusLine)

                    if (display.appliancesText.isNotEmpty()) {
                        setTextViewText(R.id.ha_widget_appliances, display.appliancesText)
                        setViewVisibility(R.id.ha_widget_appliances, View.VISIBLE)
                    } else {
                        setViewVisibility(R.id.ha_widget_appliances, View.GONE)
                    }

                    if (display.showClimate) {
                        setTextViewText(R.id.ha_widget_climate, display.climateText)
                        setViewVisibility(R.id.ha_widget_climate, View.VISIBLE)
                    } else {
                        setViewVisibility(R.id.ha_widget_climate, View.GONE)
                    }

                    if (display.updatedText.isNotEmpty()) {
                        setTextViewText(R.id.ha_widget_updated, display.updatedText)
                        setViewVisibility(R.id.ha_widget_updated, View.VISIBLE)
                    } else {
                        setViewVisibility(R.id.ha_widget_updated, View.GONE)
                    }

                    setOnClickPendingIntent(R.id.ha_widget_root, pendingOpen)
                }
                try {
                    appWidgetManager.updateAppWidget(appWidgetId, views)
                } catch (e: Exception) {
                    Log.w(TAG, "updateAppWidget($appWidgetId) failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}
