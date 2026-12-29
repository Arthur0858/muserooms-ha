package io.github.muserooms.ha

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.util.Log
import android.util.TypedValue
import android.widget.ScrollView
import android.widget.TextView
import io.github.muserooms.BuildConfig
import io.github.muserooms.R
import java.util.Locale

/** Installed app version metadata read from PackageManager. */
data class HaVersionInfo(
    val versionName: String,
    val versionCode: Long,
    val debuggable: Boolean,
)

/** Result of evaluating whether to show a one-time post-upgrade notice. */
data class HaUpgradeDecision(
    val shouldNotify: Boolean,
    val versionToStore: String?,
)

/**
 * In-app "About & what's new" dialog and one-time upgrade notice.
 * Fully offline: reads only local PackageManager metadata and app-private SharedPreferences.
 */
object HaAbout {
    private const val TAG = "HaAbout"
    const val KEY_LAST_SEEN_VERSION = "ha_last_seen_version"

    /**
     * Pure upgrade notice decision:
     * - Blank [currentVersion]: never notify, do not store.
     * - Fresh install ([lastSeenVersion] is null/blank): do not disturb; silently record [currentVersion].
     * - Same version: do not notify, no write needed.
     * - Upgraded to a different version: notify once and record [currentVersion].
     */
    fun evaluateUpgrade(lastSeenVersion: String?, currentVersion: String): HaUpgradeDecision {
        val current = currentVersion.trim()
        if (current.isEmpty()) {
            return HaUpgradeDecision(shouldNotify = false, versionToStore = null)
        }
        val previous = lastSeenVersion?.trim().orEmpty()
        if (previous.isEmpty()) {
            return HaUpgradeDecision(shouldNotify = false, versionToStore = current)
        }
        if (previous == current) {
            return HaUpgradeDecision(shouldNotify = false, versionToStore = null)
        }
        return HaUpgradeDecision(shouldNotify = true, versionToStore = current)
    }

    /** Evaluates upgrade state against [prefs], persisting the new version when needed. */
    fun checkAndRecordUpgrade(prefs: SharedPreferences, currentVersion: String): Boolean {
        val decision = evaluateUpgrade(prefs.getString(KEY_LAST_SEEN_VERSION, null), currentVersion)
        if (decision.versionToStore != null) {
            prefs.edit().putString(KEY_LAST_SEEN_VERSION, decision.versionToStore).apply()
        }
        return decision.shouldNotify
    }

    /** Reads versionName, versionCode, and debuggable flag from PackageManager. */
    fun readVersionInfo(context: Context): HaVersionInfo {
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            val name = pkg.versionName?.trim().orEmpty().ifEmpty { BuildConfig.VERSION_NAME }
            HaVersionInfo(
                versionName = name,
                versionCode = pkg.longVersionCode,
                debuggable = debuggable,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read package info: ${e.javaClass.simpleName}")
            HaVersionInfo(
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE.toLong(),
                debuggable = debuggable,
            )
        }
    }

    /** Returns concise release highlights in English (`"en"`), Traditional Chinese (`"zh-TW"`), or Japanese (`"ja"`). */
    fun highlights(langTag: String): List<String> = when (langTag) {
        HaLocale.ZH_TW -> listOf(
            "WebSocket 即時狀態推送、輪詢備援、離線快取與事件驅動家電提醒",
            "App 內視覺化看板編輯器、引導式設定精靈與區網 mDNS 自動探索",
            "24 小時溫濕度趨勢圖、每日摘要卡、多主題、多語系與空調目標溫度調整",
            "家電本機通知與未取出提醒（「已取出」私密動作）、無障礙大字、省電與防烙印",
            "自動恢復 Watchdog、記憶體保護、桌面小工具（跟隨主題與字體）與鎖屏快捷",
        )
        HaLocale.JA -> listOf(
            "WebSocketリアルタイム更新、ポーリング予備、オフラインキャッシュ、家電完了通知",
            "アプリ内ビジュアル編集、セットアップウィザード、LAN内mDNS自動検出",
            "24時間温湿度トレンド、今日のまとめ、複数テーマ・多言語、エアコン設定温度調整",
            "家電ローカル通知・取り出しリマインダー（「取り出し済み」）、大文字対応、省電力・焼き付き防止",
            "自動復旧Watchdog、メモリ保護、テーマ連動ホームウィジェット、ショートカット",
        )
        else -> listOf(
            "Realtime WebSocket updates, REST fallback polling, offline cache & appliance alerts",
            "In-app visual dashboard editor, guided setup wizard & LAN mDNS auto-discovery",
            "24h climate trends, daily summary card, multi-theme, multi-language & climate target temperature",
            "Local appliance notifications & unemptied reminders (\"Taken out\" action), large text & power save",
            "Auto-recovery watchdog, memory guard, theme-aware home widget & quick-access shortcuts",
        )
    }

    /** Formats the full "About & what's new" body text for [info] and [langTag]. */
    fun formatAboutText(info: HaVersionInfo, langTag: String): String {
        val sb = StringBuilder()
        when (langTag) {
            HaLocale.ZH_TW -> {
                sb.appendLine("版本：${info.versionName} (${info.versionCode})")
                if (info.debuggable) {
                    sb.appendLine("建置類型：Debug（debug 簽章；不同建置環境的簽章可能不同）")
                } else {
                    sb.appendLine("建置類型：Release")
                }
                sb.appendLine()
                sb.appendLine("本版更新重點：")
            }
            HaLocale.JA -> {
                sb.appendLine("バージョン：${info.versionName} (${info.versionCode})")
                if (info.debuggable) {
                    sb.appendLine("ビルド種別：Debug（デバッグ署名。ビルド環境により署名が異なる場合があります）")
                } else {
                    sb.appendLine("ビルド種別：Release")
                }
                sb.appendLine()
                sb.appendLine("このバージョンの主な更新内容：")
            }
            else -> {
                sb.appendLine("Version: ${info.versionName} (${info.versionCode})")
                if (info.debuggable) {
                    sb.appendLine("Build: Debug (debug-signed; keys may differ across build environments)")
                } else {
                    sb.appendLine("Build: Release")
                }
                sb.appendLine()
                sb.appendLine("What's new in this release:")
            }
        }
        for (item in highlights(langTag)) {
            sb.appendLine("• $item")
        }
        return sb.toString().trimEnd()
    }

    /** Formats the one-time post-upgrade dialog message for [info] and [langTag]. */
    fun formatUpgradeMessage(info: HaVersionInfo, langTag: String): String {
        val sb = StringBuilder()
        when (langTag) {
            HaLocale.ZH_TW -> sb.appendLine("MuseRooms HA 已更新至 ${info.versionName}：")
            HaLocale.JA -> sb.appendLine("MuseRooms HA を ${info.versionName} に更新しました：")
            else -> sb.appendLine("MuseRooms HA was updated to ${info.versionName}:")
        }
        sb.appendLine()
        for (item in highlights(langTag)) {
            sb.appendLine("• $item")
        }
        return sb.toString().trimEnd()
    }

    /** Opens the "About & what's new" dialog. */
    fun show(activity: Activity, languageConfig: String = HaLocale.AUTO) {
        if (activity.isFinishing || activity.isDestroyed) return
        val info = readVersionInfo(activity)
        val langTag = HaLocale.pick(languageConfig, Locale.getDefault())
        val uiCtx = HaLocale.createLocalizedContext(activity, languageConfig)
        showScrollDialog(
            activity = activity,
            title = uiCtx.getString(R.string.ha_about_title),
            message = formatAboutText(info, langTag),
        )
    }

    /**
     * Shows a one-time upgrade notice when the user opens the HA panel after upgrading to a new
     * versionName. Fresh installs record the current version silently without showing a dialog.
     */
    fun maybeShowUpgradeNotice(activity: Activity, languageConfig: String = HaLocale.AUTO): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val info = readVersionInfo(activity)
        val prefs = activity.applicationContext.getSharedPreferences(HaConfig.PREFS, Context.MODE_PRIVATE)
        if (!checkAndRecordUpgrade(prefs, info.versionName)) return false
        val langTag = HaLocale.pick(languageConfig, Locale.getDefault())
        val uiCtx = HaLocale.createLocalizedContext(activity, languageConfig)
        showScrollDialog(
            activity = activity,
            title = uiCtx.getString(R.string.ha_upgrade_notice_title, info.versionName),
            message = formatUpgradeMessage(info, langTag),
        )
        return true
    }

    private fun showScrollDialog(activity: Activity, title: String, message: String) {
        val density = activity.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val body = TextView(activity).apply {
            text = message
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val scroll = ScrollView(activity).apply { addView(body) }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
