package io.github.muserooms.ha

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.util.TypedValue
import android.widget.ScrollView
import android.widget.TextView
import io.github.muserooms.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Point-in-time dashboard health snapshot (contains no tokens, URLs, or entity states). */
data class HaHealthSnapshot(
    val wsMode: String = HaDashboardConfig.DEFAULT_REALTIME,
    val wsConnected: Boolean = false,
    val wsConnecting: Boolean = false,
    val wsAuthInvalid: Boolean = false,
    val lastEventAtMs: Long = 0L,
    val recoveryCount: Int = 0,
    val recentEvents: List<HaRecoveryEvent> = emptyList(),
    val retainedEntities: Int = 0,
    val historyEntities: Int = 0,
    val trimCount: Int = 0,
    val usedMemoryMb: Long = 0L,
    val maxMemoryMb: Long = 0L,
    val memoryPercent: Int = 0,
)

/** In-process holder updated by [HaOverlay] so the editor can inspect live health status. */
object HaHealthMonitor {
    @Volatile var latestSnapshot: HaHealthSnapshot = HaHealthSnapshot()
    @Volatile var reconnectHandler: (() -> Unit)? = null
}

/**
 * Dashboard health dialog showing WebSocket status, last event time, recovery count/log,
 * retained entity/history counts, trim count, heap usage, and a manual reconnect button.
 */
object HaHealthDialog {
    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    /** Formats a localized health summary containing no tokens, URLs, or entity states. */
    fun formatSummary(
        snapshot: HaHealthSnapshot,
        nowMs: Long,
        langTag: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val wsState = when {
            snapshot.wsMode.trim().equals("off", ignoreCase = true) -> when (langTag) {
                HaLocale.ZH_TW -> "已關閉（僅輪詢）"
                HaLocale.JA -> "オフ（ポーリングのみ）"
                else -> "Off (polling only)"
            }
            snapshot.wsAuthInvalid -> when (langTag) {
                HaLocale.ZH_TW -> "權杖無效（已停止自動重連）"
                HaLocale.JA -> "トークン無効（自動再接続停止）"
                else -> "Auth invalid (auto-retry paused)"
            }
            snapshot.wsConnected -> when (langTag) {
                HaLocale.ZH_TW -> "已連線"
                HaLocale.JA -> "接続中"
                else -> "Connected"
            }
            snapshot.wsConnecting -> when (langTag) {
                HaLocale.ZH_TW -> "連線中…"
                HaLocale.JA -> "接続中…"
                else -> "Connecting…"
            }
            else -> when (langTag) {
                HaLocale.ZH_TW -> "未連線"
                HaLocale.JA -> "未接続"
                else -> "Disconnected"
            }
        }

        val lastEventStr = if (snapshot.lastEventAtMs > 0L) {
            formatTime(snapshot.lastEventAtMs, zone)
        } else {
            when (langTag) {
                HaLocale.ZH_TW -> "尚無"
                HaLocale.JA -> "なし"
                else -> "None"
            }
        }

        val sb = StringBuilder()
        when (langTag) {
            HaLocale.ZH_TW -> {
                sb.appendLine("WebSocket：$wsState")
                sb.appendLine("最近事件：$lastEventStr")
                sb.appendLine("自動恢復次數：${snapshot.recoveryCount}")
                sb.appendLine("保留實體數：${snapshot.retainedEntities}")
                sb.appendLine("歷史實體數：${snapshot.historyEntities}")
                sb.appendLine("記憶體裁剪次數：${snapshot.trimCount}")
                sb.appendLine("記憶體用量：${snapshot.usedMemoryMb} / ${snapshot.maxMemoryMb} MB (${snapshot.memoryPercent}%)")
                sb.appendLine()
                sb.append("最近恢復事件（最多 ${HaWatchdog.MAX_EVENTS} 筆）：")
            }
            HaLocale.JA -> {
                sb.appendLine("WebSocket：$wsState")
                sb.appendLine("最新イベント：$lastEventStr")
                sb.appendLine("自動復旧回数：${snapshot.recoveryCount}")
                sb.appendLine("保持エンティティ数：${snapshot.retainedEntities}")
                sb.appendLine("履歴エンティティ数：${snapshot.historyEntities}")
                sb.appendLine("メモリ削減回数：${snapshot.trimCount}")
                sb.appendLine("メモリ使用量：${snapshot.usedMemoryMb} / ${snapshot.maxMemoryMb} MB (${snapshot.memoryPercent}%)")
                sb.appendLine()
                sb.append("最近の復旧イベント（最大${HaWatchdog.MAX_EVENTS}件）：")
            }
            else -> {
                sb.appendLine("WebSocket: $wsState")
                sb.appendLine("Last event: $lastEventStr")
                sb.appendLine("Recoveries: ${snapshot.recoveryCount}")
                sb.appendLine("Retained entities: ${snapshot.retainedEntities}")
                sb.appendLine("History entities: ${snapshot.historyEntities}")
                sb.appendLine("Memory trims: ${snapshot.trimCount}")
                sb.appendLine("Heap usage: ${snapshot.usedMemoryMb} / ${snapshot.maxMemoryMb} MB (${snapshot.memoryPercent}%)")
                sb.appendLine()
                sb.append("Recent recovery events (max ${HaWatchdog.MAX_EVENTS}):")
            }
        }

        if (snapshot.recentEvents.isEmpty()) {
            sb.appendLine()
            sb.append(
                when (langTag) {
                    HaLocale.ZH_TW -> "（無紀錄）"
                    HaLocale.JA -> "（記録なし）"
                    else -> "(none)"
                },
            )
        } else {
            for (ev in snapshot.recentEvents.asReversed()) {
                sb.appendLine()
                sb.append("• ${formatTime(ev.atMs, zone)}  ${ev.reason}")
            }
        }
        return sb.toString()
    }

    private fun formatTime(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).format(TIME_FMT)

    /** Opens the dashboard health status dialog. */
    fun show(
        activity: Activity,
        snapshot: HaHealthSnapshot,
        languageConfig: String = HaLocale.AUTO,
        onReconnectNow: (() -> Unit)? = null,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val langTag = HaLocale.pick(languageConfig, Locale.getDefault())
        val uiCtx: Context = HaLocale.createLocalizedContext(activity, languageConfig)
        val density = activity.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val body = TextView(activity).apply {
            text = formatSummary(snapshot, System.currentTimeMillis(), langTag)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val scroll = ScrollView(activity).apply { addView(body) }
        val builder = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(uiCtx.getString(R.string.ha_health_title))
            .setView(scroll)
            .setNeutralButton(uiCtx.getString(R.string.ha_about_title)) { _, _ ->
                HaAbout.show(activity, languageConfig)
            }
            .setNegativeButton(android.R.string.ok, null)
        if (onReconnectNow != null) {
            builder.setPositiveButton(uiCtx.getString(R.string.ha_health_reconnect_now)) { _, _ ->
                onReconnectNow()
            }
        }
        builder.show()
    }
}
