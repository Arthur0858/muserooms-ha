package io.github.muserooms.ha

/** Quiet hours "HH:MM-HH:MM" in device local time; the range may wrap past midnight. */
object HaQuietHours {
    private val FORMAT = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)\\s*-\\s*([01]?\\d|2[0-3]):([0-5]\\d)$")

    /** Start and end as minutes of day, or null when [spec] is blank or malformed. */
    fun parse(spec: String?): Pair<Int, Int>? {
        val m = FORMAT.find(spec?.trim().orEmpty()) ?: return null
        val (h1, m1, h2, m2) = m.destructured
        return (h1.toInt() * 60 + m1.toInt()) to (h2.toInt() * 60 + m2.toInt())
    }

    /** True when [minuteOfDay] is inside [spec]. Start is inclusive, end exclusive. Equal ends = never quiet. */
    fun isQuiet(spec: String?, minuteOfDay: Int): Boolean {
        val (start, end) = parse(spec) ?: return false
        if (start == end) return false
        val t = ((minuteOfDay % 1440) + 1440) % 1440
        return if (start < end) t in start until end else t >= start || t < end
    }
}

/**
 * Watches configured appliance status sensors and decides when to announce that one finished.
 * Pure logic: the caller supplies the states, the settings and the local minute of day.
 */
class HaApplianceAlertTracker {
    private var primed = false
    private val previous = HashMap<String, String>()

    private val missing = setOf("", "unavailable", "unknown")

    /** Forgets history; the next poll only records states (used after the dashboard changes). */
    fun reset() {
        primed = false
        previous.clear()
    }

    /**
     * Returns the announcements to speak for this poll (usually empty).
     * The first poll after start or [reset] only records states and never announces.
     */
    fun onPoll(
        states: List<HaEntity>,
        config: HaDashboardConfig,
        ttsEnabled: Boolean,
        minuteOfDay: Int,
    ): List<String> {
        val byId = states.associateBy { it.entityId }
        val out = mutableListOf<String>()
        val speak = primed && config.announceOnFinish && ttsEnabled &&
            !HaQuietHours.isQuiet(config.quietHours, minuteOfDay)
        for (a in config.appliances) {
            val e = byId[a.entityId] ?: continue
            val now = e.state.trim().lowercase()
            if (now in missing) continue // keep the last real state across a dropout
            val before = previous.put(a.entityId, now)
            if (!speak || before == null) continue
            val wasActive = before !in config.idleStates && before !in config.announceStates
            if (wasActive && now in config.announceStates) {
                out += phrase(a.label, HaStatus.stateLabel(now, config))
            }
        }
        primed = true
        return out
    }

    companion object {
        private fun cjk(c: Char) = c.code in 0x2E80..0x9FFF || c.code in 0xF900..0xFAFF || c.code in 0xFF00..0xFFEF

        /** "滾筒" + "已完成" -> "滾筒已完成"; Latin words get a space: "Washer" + "Finished" -> "Washer Finished". */
        fun phrase(label: String, state: String): String {
            val l = label.trim()
            val s = state.trim()
            if (l.isEmpty()) return s
            if (s.isEmpty()) return l
            return if (cjk(l.last()) || cjk(s.first())) l + s else "$l $s"
        }
    }
}
