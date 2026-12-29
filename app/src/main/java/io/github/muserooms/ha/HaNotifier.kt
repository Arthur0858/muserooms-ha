package io.github.muserooms.ha

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Local system notifications for appliance completion and unemptied reminders.
 * Uses two channels ("ha_appliance" and silent "ha_appliance_quiet"), VISIBILITY_PRIVATE with a
 * detail-free publicVersion for lock-screen privacy, and Android 13+ POST_NOTIFICATIONS checks.
 */
object HaNotifier {
    private const val TAG = "HaNotifier"
    const val CHANNEL_DEFAULT = "ha_appliance"
    const val CHANNEL_QUIET = "ha_appliance_quiet"
    const val REQUEST_CODE_NOTIFICATIONS = 4107

    private const val PREFS_NAME = "ha_notifier_prefs"
    private const val KEY_ASKED_ONCE = "asked_post_notifications"
    private const val FINISHED_ID_BASE = 10_000
    private const val REMINDER_ID_BASE = 20_000
    private const val ID_SPAN = 9_999

    /** Pure channel selection: quiet hours use the low-importance silent channel. */
    fun channelId(quiet: Boolean): String = if (quiet) CHANNEL_QUIET else CHANNEL_DEFAULT

    /** Stable positive notification ID for an appliance completion event, derived from [label]. */
    fun finishedNotificationId(label: String): Int =
        FINISHED_ID_BASE + (stableHash(label.trim().lowercase(Locale.US)) % ID_SPAN)

    /** Stable positive notification ID for an appliance reminder, guaranteed distinct from finished IDs. */
    fun reminderNotificationId(label: String): Int =
        REMINDER_ID_BASE + (stableHash(label.trim().lowercase(Locale.US)) % ID_SPAN)

    private fun stableHash(input: String): Int {
        var h = 0x811C9DC5.toInt()
        for (ch in input) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return h and 0x7FFFFFFF
    }

    /** Localized notification title when an appliance finishes. */
    fun finishedTitle(label: String, langTag: String): String {
        val clean = label.trim()
        return when (langTag) {
            HaLocale.ZH_TW -> if (clean.isEmpty()) "家電已完成" else "${clean}已完成"
            HaLocale.JA -> if (clean.isEmpty()) "家電が完了しました" else "${clean}が完了しました"
            else -> if (clean.isEmpty()) "Appliance finished" else "$clean finished"
        }
    }

    /** Localized notification body when an appliance finishes at [atMs]. */
    fun finishedBody(
        label: String,
        atMs: Long,
        langTag: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val t = Instant.ofEpochMilli(atMs).atZone(zone).toLocalTime()
        val hm = String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
        val clean = label.trim()
        return when (langTag) {
            HaLocale.ZH_TW -> if (clean.isEmpty()) "於 $hm 完成" else "${clean}於 $hm 完成"
            HaLocale.JA -> if (clean.isEmpty()) "${hm}に完了しました" else "${clean}が${hm}に完了しました"
            else -> if (clean.isEmpty()) "Completed at $hm" else "$clean completed at $hm"
        }
    }

    /** Localized notification title for an unemptied appliance reminder. */
    fun reminderTitle(label: String, langTag: String): String {
        val clean = label.trim()
        return when (langTag) {
            HaLocale.ZH_TW -> if (clean.isEmpty()) "家電未取出提醒" else "${clean}未取出提醒"
            HaLocale.JA -> if (clean.isEmpty()) "取り出しリマインダー" else "${clean}の取り出しリマインダー"
            else -> if (clean.isEmpty()) "Appliance reminder" else "$clean reminder"
        }
    }

    /** Lock-screen public title containing no appliance details. */
    fun publicTitle(langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> "家庭控制"
        HaLocale.JA -> "ホーム操作"
        else -> "Home control"
    }

    /** Lock-screen public body containing no appliance details. */
    fun publicBody(langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> "家庭狀態有新通知"
        HaLocale.JA -> "ホームの状態が更新されました"
        else -> "Home status update"
    }

    /** Localized channel display name for [quiet] mode. */
    fun channelName(quiet: Boolean, langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> if (quiet) "家電通知（靜音）" else "家電完成通知"
        HaLocale.JA -> if (quiet) "家電通知（サイレント）" else "家電完了通知"
        else -> if (quiet) "Appliance alerts (quiet)" else "Appliance alerts"
    }

    /** Localized action button label for marking an appliance as taken out. */
    fun takenOutActionLabel(langTag: String): String = when (langTag) {
        HaLocale.ZH_TW -> "已取出"
        HaLocale.JA -> "取り出し済み"
        else -> "Taken out"
    }

    /** Cancels both the finished and reminder notifications for [label] only. */
    fun cancelApplianceNotifications(context: Context, label: String): Boolean {
        val clean = label.trim()
        if (clean.isEmpty()) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm == null) {
            Log.w(TAG, "Cannot cancel appliance notifications: NotificationManager unavailable")
            return false
        }
        return try {
            nm.cancel(finishedNotificationId(clean))
            nm.cancel(reminderNotificationId(clean))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel appliance notifications: ${e.javaClass.simpleName}")
            false
        }
    }

    /** True when the app currently has permission to post notifications. */
    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return false
            }
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return nm.areNotificationsEnabled()
    }

    /**
     * Requests POST_NOTIFICATIONS on Android 13+ when appropriate, or opens the system notification
     * settings page when the permission prompt will no longer be shown (or on Android 11–12).
     * Returns true if notifications are already enabled, false if a request or settings screen was launched.
     */
    fun requestOrOpenSettings(activity: Activity): Boolean {
        if (hasPermission(activity)) return true
        if (Build.VERSION.SDK_INT >= 33) {
            val perm = Manifest.permission.POST_NOTIFICATIONS
            val granted = activity.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val askedBefore = prefs.getBoolean(KEY_ASKED_ONCE, false)
                val canAskAgain = !askedBefore || activity.shouldShowRequestPermissionRationale(perm)
                if (canAskAgain) {
                    prefs.edit().putBoolean(KEY_ASKED_ONCE, true).apply()
                    activity.requestPermissions(arrayOf(perm), REQUEST_CODE_NOTIFICATIONS)
                    return false
                }
            }
        }
        openNotificationSettings(activity)
        return false
    }

    /** Opens the system notification settings screen for this app. */
    fun openNotificationSettings(activity: Activity): Boolean {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        }
        return try {
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "ACTION_APP_NOTIFICATION_SETTINGS failed: ${e.javaClass.simpleName}")
            try {
                val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", activity.packageName, null)
                }
                activity.startActivity(fallback)
                true
            } catch (e2: Exception) {
                Log.w(TAG, "ACTION_APPLICATION_DETAILS_SETTINGS failed: ${e2.javaClass.simpleName}")
                false
            }
        }
    }

    /** Ensures both notification channels exist. */
    fun ensureChannels(context: Context, langTag: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val defaultChannel = NotificationChannel(
            CHANNEL_DEFAULT,
            channelName(quiet = false, langTag = langTag),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        val quietChannel = NotificationChannel(
            CHANNEL_QUIET,
            channelName(quiet = true, langTag = langTag),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(defaultChannel)
        nm.createNotificationChannel(quietChannel)
    }

    /**
     * Posts a local appliance completion notification.
     * Returns false (and logs a warning) if POST_NOTIFICATIONS is missing on Android 13+ or posting fails.
     */
    fun notifyFinished(
        context: Context,
        label: String,
        atMs: Long,
        quiet: Boolean,
        language: String = HaLocale.AUTO,
        entityId: String = "",
        cycleAtMs: Long = atMs,
    ): Boolean {
        val langTag = HaLocale.pick(language, Locale.getDefault())
        return postNotification(
            context = context,
            notificationId = finishedNotificationId(label),
            title = finishedTitle(label, langTag),
            body = finishedBody(label, atMs, langTag),
            atMs = atMs,
            quiet = quiet,
            langTag = langTag,
            entityId = entityId,
            label = label,
            cycleAtMs = cycleAtMs,
        )
    }

    /**
     * Posts a local reminder notification when an appliance remains unemptied after completion.
     * Returns false (and logs a warning) if POST_NOTIFICATIONS is missing on Android 13+ or posting fails.
     */
    fun notifyReminder(
        context: Context,
        label: String,
        message: String,
        atMs: Long,
        quiet: Boolean,
        language: String = HaLocale.AUTO,
        entityId: String = "",
        cycleAtMs: Long = atMs,
    ): Boolean {
        val langTag = HaLocale.pick(language, Locale.getDefault())
        return postNotification(
            context = context,
            notificationId = reminderNotificationId(label),
            title = reminderTitle(label, langTag),
            body = message,
            atMs = atMs,
            quiet = quiet,
            langTag = langTag,
            entityId = entityId,
            label = label,
            cycleAtMs = cycleAtMs,
        )
    }

    private fun postNotification(
        context: Context,
        notificationId: Int,
        title: String,
        body: String,
        atMs: Long,
        quiet: Boolean,
        langTag: String,
        entityId: String,
        label: String,
        cycleAtMs: Long,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Skipping HA appliance notification: POST_NOTIFICATIONS not granted")
            return false
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm == null) {
            Log.w(TAG, "Skipping HA appliance notification: NotificationManager unavailable")
            return false
        }
        ensureChannels(context, langTag)
        val chId = channelId(quiet)

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            PendingIntent.getActivity(
                context,
                notificationId,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        // Lock-screen public notification: detail-free and intentionally has NO action buttons.
        val publicNotification = Notification.Builder(context, chId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(publicTitle(langTag))
            .setContentText(publicBody(langTag))
            .setWhen(atMs)
            .setShowWhen(true)
            .build()

        val builder = Notification.Builder(context, chId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setWhen(atMs)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }
        if (entityId.isNotBlank() && cycleAtMs > 0L) {
            val takenOutPi = HaApplianceActionReceiver.buildPendingIntent(context, entityId, label, cycleAtMs)
            builder.addAction(
                Notification.Action.Builder(null, takenOutActionLabel(langTag), takenOutPi).build(),
            )
        }

        return try {
            nm.notify(notificationId, builder.build())
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Failed to post HA appliance notification: ${e.javaClass.simpleName}")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post HA appliance notification: ${e.javaClass.simpleName}")
            false
        }
    }
}
