package io.github.muserooms.ha

import java.util.Locale

/** One emitted reminder for an appliance that stayed finished beyond [HaApplianceReminder.afterMinutes]. */
data class HaApplianceReminderEvent(
    val entityId: String,
    val label: String,
    val elapsedMinutes: Int,
    val message: String,
)

/**
 * Pure reminder tracker for appliances that remain in [HaDashboardConfig.announceStates] longer
 * than [afterMinutes]. Fires once per finished cycle, resets when the appliance leaves the
 * finished state, and defers reminders during [HaDashboardConfig.quietHours] until quiet hours end.
 */
class HaApplianceReminder(val afterMinutes: Int) {
    private val finishedSinceMs = HashMap<String, Long>()
    private val reminded = HashSet<String>()
    private val missing = setOf("", "unavailable", "unknown")

    /** Clears all tracked completion timestamps and reminded flags. */
    fun reset() {
        finishedSinceMs.clear()
        reminded.clear()
    }

    /**
     * Evaluates current [states] and returns localized reminder messages to display/notify/speak.
     * Disabled when [afterMinutes] <= 0.
     */
    fun onStates(
        states: List<HaEntity>,
        cfg: HaDashboardConfig,
        nowMs: Long,
        minuteOfDay: Int,
        locale: Locale = Locale.getDefault(),
    ): List<String> = onStateEvents(states, cfg, nowMs, minuteOfDay, locale).map { it.message }

    /** Structured variant of [onStates] returning label and elapsed minutes alongside the message. */
    fun onStateEvents(
        states: List<HaEntity>,
        cfg: HaDashboardConfig,
        nowMs: Long,
        minuteOfDay: Int,
        locale: Locale = Locale.getDefault(),
    ): List<HaApplianceReminderEvent> {
        if (afterMinutes <= 0) return emptyList()
        val byId = states.associateBy { it.entityId }
        val configuredIds = cfg.appliances.map { it.entityId }.toSet()
        finishedSinceMs.keys.retainAll(configuredIds)
        reminded.retainAll(configuredIds)

        val quiet = HaQuietHours.isQuiet(cfg.quietHours, minuteOfDay)
        val langTag = HaLocale.pick(cfg.language, locale)
        val thresholdMs = afterMinutes.toLong() * 60_000L
        val out = mutableListOf<HaApplianceReminderEvent>()

        for (a in cfg.appliances) {
            val e = byId[a.entityId] ?: continue
            val raw = e.state.trim().lowercase(Locale.US)
            if (raw in missing) continue
            if (raw in cfg.announceStates) {
                val startedAt = finishedSinceMs.getOrPut(a.entityId) { nowMs }
                val elapsedMs = (nowMs - startedAt).coerceAtLeast(0L)
                if (elapsedMs >= thresholdMs && a.entityId !in reminded && !quiet) {
                    val elapsedMinutes = (elapsedMs / 60_000L).toInt().coerceAtLeast(afterMinutes)
                    reminded += a.entityId
                    out += HaApplianceReminderEvent(
                        entityId = a.entityId,
                        label = a.label,
                        elapsedMinutes = elapsedMinutes,
                        message = formatMessage(a.label, elapsedMinutes, langTag),
                    )
                }
            } else {
                finishedSinceMs.remove(a.entityId)
                reminded.remove(a.entityId)
            }
        }
        return out
    }

    companion object {
        const val MIN_MINUTES = 0
        const val MAX_MINUTES = 240

        /** True when [label] appears to be a dishwasher (suggests opening the door to air dry). */
        fun isDishwasher(label: String): Boolean {
            val trimmed = label.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.contains("碗") ||
                trimmed.contains("食洗") ||
                trimmed.lowercase(Locale.US).contains("dish")
        }

        /** Formats a localized unemptied reminder for [label] finished [minutes] ago. */
        fun formatMessage(label: String, minutes: Int, langTag: String): String {
            val clean = label.trim().ifEmpty {
                when (langTag) {
                    HaLocale.ZH_TW -> "家電"
                    HaLocale.JA -> "家電"
                    else -> "Appliance"
                }
            }
            val dishwasher = isDishwasher(clean)
            return when (langTag) {
                HaLocale.ZH_TW -> if (dishwasher) {
                    "${clean}已完成 $minutes 分鐘，記得開門晾乾"
                } else {
                    "${clean}已完成 $minutes 分鐘，記得取出"
                }
                HaLocale.JA -> if (dishwasher) {
                    "${clean}が完了して${minutes}分経ちました。ドアを開けて乾かしてください"
                } else {
                    "${clean}が完了して${minutes}分経ちました。取り出してください"
                }
                else -> if (dishwasher) {
                    "$clean finished $minutes min ago, remember to open the door to air dry"
                } else {
                    "$clean finished $minutes min ago, remember to unload"
                }
            }
        }
    }
}
