package io.github.muserooms.ha

import java.util.Locale

/** Pure formatter for the long-press button detail dialog. */
object HaButtonDetails {
    /**
     * Formats multi-line details for [button] using [statesById] and [nowMillis].
     * Includes label, entity ID, current state, optional state_entity ID & state,
     * and relative last-changed time (omitted when unavailable).
     */
    fun format(
        button: HaButton,
        statesById: Map<String, HaEntity>,
        nowMillis: Long,
        zh: Boolean,
    ): String {
        val unknown = if (zh) "未知" else "unknown"
        val primary = statesById[button.entityId]
        val primaryState = primary?.state?.takeIf { it.isNotBlank() } ?: unknown
        val stateEntityId = button.stateEntity.trim()
        val stateEntity = if (stateEntityId.isNotEmpty()) statesById[stateEntityId] else null

        val lines = mutableListOf<String>()
        lines += if (zh) "名稱：${button.label}" else "Name: ${button.label}"
        lines += if (zh) "實體：${button.entityId}" else "Entity: ${button.entityId}"
        lines += if (zh) "狀態：$primaryState" else "State: $primaryState"

        if (button.domain.equals("climate", ignoreCase = true) && primary?.targetTemp != null) {
            val formatted = formatTargetTemp(primary.targetTemp, primary.unit.ifBlank { "°C" })
            lines += if (zh) "目標溫度：$formatted" else "Target temperature: $formatted"
        }

        if (stateEntityId.isNotEmpty()) {
            val seState = stateEntity?.state?.takeIf { it.isNotBlank() } ?: unknown
            lines += if (zh) "狀態來源：$stateEntityId（$seState）" else "State entity: $stateEntityId ($seState)"
        }

        val lastChanged = primary?.lastChangedMillis ?: stateEntity?.lastChangedMillis
        if (lastChanged != null) {
            val rel = formatRelativeTime(lastChanged, nowMillis, zh)
            lines += if (zh) "最後變更：$rel" else "Last changed: $rel"
        }

        return lines.joinToString("\n")
    }

    /** Returns the button's entity ID, plus [HaButton.stateEntity] if non-blank and distinct. */
    fun entityIdsFor(b: HaButton): List<String> =
        listOf(b.entityId.trim(), b.stateEntity.trim())
            .filter { it.isNotEmpty() }
            .distinct()

    /** Text placed on the clipboard when copying a button's entity ID(s). */
    fun copyText(b: HaButton): String = entityIdsFor(b).joinToString("\n")

    /** Formats a climate target temperature such as `24°C` or `24.5°C`. */
    fun formatTargetTemp(temp: Double?, unit: String = "°C"): String {
        if (temp == null || !temp.isFinite()) return "--"
        val u = unit.ifBlank { "°C" }
        val num = if (temp % 1.0 == 0.0) temp.toInt().toString() else String.format(Locale.US, "%.1f", temp)
        return num + u
    }

    /** Relative description of [lastChangedMillis] against [nowMillis]. */
    fun formatRelativeTime(lastChangedMillis: Long, nowMillis: Long, zh: Boolean): String {
        val diffMs = (nowMillis - lastChangedMillis).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        return when {
            minutes < 1L -> if (zh) "剛剛" else "just now"
            minutes < 60L -> if (zh) "$minutes 分鐘前" else "$minutes min ago"
            else -> {
                val hours = minutes / 60L
                if (zh) "$hours 小時前" else "$hours h ago"
            }
        }
    }
}
