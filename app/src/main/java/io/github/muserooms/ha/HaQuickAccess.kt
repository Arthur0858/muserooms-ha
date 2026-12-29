package io.github.muserooms.ha

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import io.github.muserooms.R
import io.github.muserooms.ui.MainActivity
import java.util.Locale

/** Parsed and validated quick-access action from a widget, notification, or launcher shortcut. */
sealed class HaQuickAction {
    object OpenPanel : HaQuickAction()
    data class ConfirmButton(val index: Int, val button: HaButton) : HaQuickAction()
}

/**
 * Lock-screen quick-access notification and dynamic launcher shortcuts.
 * - All quick actions only open the HA panel; button shortcuts always ask for confirmation before running.
 * - Lock-screen public notification never exposes home state or user button names.
 * - Dynamic launcher shortcuts only manage `ha_`-prefixed IDs, preserving any other app shortcuts.
 */
object HaQuickAccess {
    private const val TAG = "HaQuickAccess"

    const val CHANNEL_QUICK_ACCESS = "ha_quick_access"
    const val NOTIFICATION_ID = 30_001
    const val REQ_OPEN_PANEL = 30_100
    const val REQ_BUTTON_BASE = 30_110

    const val EXTRA_ACTION = "io.github.muserooms.ha.EXTRA_QUICK_ACTION"
    const val EXTRA_BUTTON_INDEX = "io.github.muserooms.ha.EXTRA_QUICK_BUTTON_INDEX"

    const val ACTION_OPEN_PANEL = "open_panel"
    const val ACTION_RUN_BUTTON = "run_button"

    const val SHORTCUT_PREFIX = "ha_"
    const val SHORTCUT_OPEN_PANEL = "ha_open_panel"
    const val MAX_SHORTCUT_BUTTONS = 2

    /** Pure action parser & validator against the current [HaDashboardConfig]. */
    fun parseAction(action: String?, buttonIndex: Int, cfg: HaDashboardConfig): HaQuickAction? {
        return when (action?.trim()) {
            ACTION_OPEN_PANEL -> HaQuickAction.OpenPanel
            ACTION_RUN_BUTTON -> {
                if (buttonIndex in cfg.buttons.indices) {
                    HaQuickAction.ConfirmButton(buttonIndex, cfg.buttons[buttonIndex])
                } else {
                    null
                }
            }
            else -> null
        }
    }

    /**
     * Reads and consumes quick-access extras from [intent], removing them immediately so
     * subsequent `onResume()` calls do not re-trigger the action.
     */
    fun consumeIntent(intent: Intent?, cfg: HaDashboardConfig): HaQuickAction? {
        if (intent == null || !intent.hasExtra(EXTRA_ACTION)) return null
        val action = intent.getStringExtra(EXTRA_ACTION)
        val index = intent.getIntExtra(EXTRA_BUTTON_INDEX, -1)
        intent.removeExtra(EXTRA_ACTION)
        intent.removeExtra(EXTRA_BUTTON_INDEX)
        return parseAction(action, index, cfg)
    }

    /** Builds an explicit Intent to open the HA dashboard panel (carries only action type). */
    fun intentOpenPanel(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_ACTION, ACTION_OPEN_PANEL)
        }

    /** Builds an explicit Intent to open the HA panel and prompt confirmation for button [index]. */
    fun intentConfirmButton(context: Context, index: Int): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_ACTION, ACTION_RUN_BUTTON)
            putExtra(EXTRA_BUTTON_INDEX, index)
        }

    /** Pure list of `ha_`-prefixed dynamic shortcut IDs for [buttonCount] configured buttons (max 3). */
    fun desiredShortcutIds(buttonCount: Int): List<String> {
        val out = mutableListOf(SHORTCUT_OPEN_PANEL)
        val count = buttonCount.coerceIn(0, MAX_SHORTCUT_BUTTONS)
        for (i in 0 until count) {
            out += "${SHORTCUT_PREFIX}button_$i"
        }
        return out
    }

    /**
     * Computes which existing dynamic shortcut IDs should be removed when updating our `ha_`-prefixed
     * shortcuts. Never removes shortcuts without [SHORTCUT_PREFIX].
     */
    fun shortcutIdsToRemove(existingIds: List<String>, desiredHaIds: List<String>): List<String> {
        val desiredSet = desiredHaIds.toSet()
        return existingIds.filter { it.startsWith(SHORTCUT_PREFIX) && it !in desiredSet }
    }

    /** Lock-screen public notification body (contains no home state and no button names). */
    fun publicNotificationBody(langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> "點擊開啟家庭控制看板"
        HaLocale.JA -> "タップしてホーム操作パネルを開く"
        else -> "Tap to open Home control"
    }

    fun openPanelLabel(langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> "開啟看板"
        HaLocale.JA -> "パネルを開く"
        else -> "Open dashboard"
    }

    fun channelName(langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> "家庭控制快捷"
        HaLocale.JA -> "ホーム操作ショートカット"
        else -> "Home control quick access"
    }

    /**
     * Posts or cancels the ongoing silent quick-access notification based on [cfg.lockScreenShortcuts].
     * Returns false when enabled but POST_NOTIFICATIONS is missing or posting fails.
     */
    fun syncNotification(context: Context, cfg: HaDashboardConfig): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm == null) {
            Log.w(TAG, "NotificationManager unavailable")
            return false
        }
        if (!cfg.lockScreenShortcuts) {
            try {
                nm.cancel(NOTIFICATION_ID)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cancel quick-access notification: ${e.javaClass.simpleName}")
                return false
            }
            return true
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Skipping quick-access notification: POST_NOTIFICATIONS not granted")
            return false
        }
        if (!nm.areNotificationsEnabled()) {
            Log.w(TAG, "Skipping quick-access notification: notifications disabled")
            return false
        }

        val langTag = HaLocale.pick(cfg.language, Locale.getDefault())
        val channel = NotificationChannel(
            CHANNEL_QUICK_ACCESS,
            channelName(langTag),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)

        val openPi = PendingIntent.getActivity(
            context,
            REQ_OPEN_PANEL,
            intentOpenPanel(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Lock-screen public version: never shows home state or user button names.
        val publicNotification = Notification.Builder(context, CHANNEL_QUICK_ACCESS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(HaNotifier.publicTitle(langTag))
            .setContentText(publicNotificationBody(langTag))
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        val builder = Notification.Builder(context, CHANNEL_QUICK_ACCESS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(HaNotifier.publicTitle(langTag))
            .setContentText(publicNotificationBody(langTag))
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .addAction(
                Notification.Action.Builder(null, openPanelLabel(langTag), openPi).build(),
            )

        cfg.buttons.take(MAX_SHORTCUT_BUTTONS).forEachIndexed { idx, btn ->
            val btnPi = PendingIntent.getActivity(
                context,
                REQ_BUTTON_BASE + idx,
                intentConfirmButton(context, idx),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(null, btn.label, btnPi).build(),
            )
        }

        return try {
            nm.notify(NOTIFICATION_ID, builder.build())
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Failed to post quick-access notification: ${e.javaClass.simpleName}")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post quick-access notification: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * Updates dynamic launcher shortcuts with `ha_` prefix only (open panel + first 2 buttons),
     * preserving all non-`ha_` dynamic shortcuts owned by the rest of the app.
     */
    fun syncLauncherShortcuts(context: Context, cfg: HaDashboardConfig): Boolean {
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return false
        val langTag = HaLocale.pick(cfg.language, Locale.getDefault())
        return try {
            val existingIds = sm.dynamicShortcuts.map { it.id }
            val desiredIds = desiredShortcutIds(cfg.buttons.size)
            val toRemove = shortcutIdsToRemove(existingIds, desiredIds)
            if (toRemove.isNotEmpty()) {
                sm.removeDynamicShortcuts(toRemove)
            }
            val icon = Icon.createWithResource(context, R.drawable.ic_launcher)
            val shortcuts = mutableListOf<ShortcutInfo>()
            shortcuts += ShortcutInfo.Builder(context, SHORTCUT_OPEN_PANEL)
                .setShortLabel(openPanelLabel(langTag))
                .setLongLabel(HaNotifier.publicTitle(langTag))
                .setIcon(icon)
                .setIntent(intentOpenPanel(context))
                .build()
            cfg.buttons.take(MAX_SHORTCUT_BUTTONS).forEachIndexed { idx, btn ->
                shortcuts += ShortcutInfo.Builder(context, "${SHORTCUT_PREFIX}button_$idx")
                    .setShortLabel(btn.label.take(24))
                    .setLongLabel(btn.label.take(40))
                    .setIcon(icon)
                    .setIntent(intentConfirmButton(context, idx))
                    .build()
            }
            sm.addDynamicShortcuts(shortcuts)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to sync dynamic launcher shortcuts: ${e.javaClass.simpleName}")
            false
        }
    }
}
