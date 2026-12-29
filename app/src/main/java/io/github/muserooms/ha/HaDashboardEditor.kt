package io.github.muserooms.ha

/**
 * Pure in-memory editing model for [HaDashboardConfig], with bounded undo history (up to
 * [MAX_UNDO_STEPS] steps), validation, live preview lines, and unknown-field-preserving JSON export.
 * Has no Android framework dependencies.
 */
class HaDashboardEditor(private val initial: HaDashboardConfig) {
    private var current: HaDashboardConfig = initial
    private val history = ArrayDeque<HaDashboardConfig>()

    val config: HaDashboardConfig get() = current
    val dirty: Boolean get() = current != initial
    val canUndo: Boolean get() = history.isNotEmpty()

    private fun pushAndSet(next: HaDashboardConfig): Boolean {
        if (next == current) return false
        history.addLast(current)
        while (history.size > MAX_UNDO_STEPS) {
            history.removeFirst()
        }
        current = next
        return true
    }

    fun undo(): Boolean {
        if (history.isEmpty()) return false
        current = history.removeLast()
        return true
    }

    // ---- Buttons ----

    fun addButton(b: HaButton): Boolean {
        val label = b.label.trim()
        val entityId = b.entityId.trim()
        val action = b.action.trim().lowercase().ifEmpty { "auto" }
        if (label.isEmpty()) return false
        if (!isValidEntityId(entityId)) return false
        if (action !in HaDashboardConfig.ALLOWED_ACTIONS) return false
        if (current.buttons.any {
                it.entityId.equals(entityId, ignoreCase = true) &&
                    it.action.equals(action, ignoreCase = true)
            }
        ) {
            return false
        }
        val normalized = b.copy(
            label = label,
            entityId = entityId,
            action = action,
            spoken = b.spoken.trim(),
            spokenOff = b.spokenOff.trim(),
            stateEntity = b.stateEntity.trim(),
        )
        return pushAndSet(current.copy(buttons = current.buttons + normalized))
    }

    fun removeButton(index: Int): Boolean {
        if (index !in current.buttons.indices) return false
        val next = current.buttons.toMutableList().apply { removeAt(index) }
        return pushAndSet(current.copy(buttons = next))
    }

    fun moveButton(from: Int, to: Int): Boolean {
        if (from !in current.buttons.indices || to !in current.buttons.indices || from == to) return false
        val next = current.buttons.toMutableList()
        val item = next.removeAt(from)
        next.add(to, item)
        return pushAndSet(current.copy(buttons = next))
    }

    fun updateButton(
        index: Int,
        label: String,
        spoken: String = "",
        spokenOff: String = "",
        action: String = "auto",
        stateEntity: String = "",
    ): Boolean {
        if (index !in current.buttons.indices) return false
        val cleanLabel = label.trim()
        if (cleanLabel.isEmpty()) return false
        val cleanAction = action.trim().lowercase()
        if (cleanAction !in HaDashboardConfig.ALLOWED_ACTIONS) return false
        val existing = current.buttons[index]
        if (current.buttons.indices.any { i ->
                i != index &&
                    current.buttons[i].entityId.equals(existing.entityId, ignoreCase = true) &&
                    current.buttons[i].action.equals(cleanAction, ignoreCase = true)
            }
        ) {
            return false
        }
        val updated = existing.copy(
            label = cleanLabel,
            spoken = spoken.trim(),
            spokenOff = spokenOff.trim(),
            action = cleanAction,
            stateEntity = stateEntity.trim(),
        )
        if (updated == existing) return true
        val next = current.buttons.toMutableList().apply { set(index, updated) }
        return pushAndSet(current.copy(buttons = next))
    }

    // ---- Appliances ----

    fun addAppliance(a: HaAppliance): Boolean {
        val entityId = a.entityId.trim()
        val label = a.label.trim()
        if (label.isEmpty() || !isValidEntityId(entityId)) return false
        if (current.appliances.any { it.entityId.equals(entityId, ignoreCase = true) }) return false
        val normalized = a.copy(entityId = entityId, label = label)
        return pushAndSet(current.copy(appliances = current.appliances + normalized))
    }

    fun removeAppliance(index: Int): Boolean {
        if (index !in current.appliances.indices) return false
        val next = current.appliances.toMutableList().apply { removeAt(index) }
        return pushAndSet(current.copy(appliances = next))
    }

    fun moveAppliance(from: Int, to: Int): Boolean {
        if (from !in current.appliances.indices || to !in current.appliances.indices || from == to) return false
        val next = current.appliances.toMutableList()
        val item = next.removeAt(from)
        next.add(to, item)
        return pushAndSet(current.copy(appliances = next))
    }

    fun updateAppliance(index: Int, label: String, hideWhenIdle: Boolean): Boolean {
        if (index !in current.appliances.indices) return false
        val cleanLabel = label.trim()
        if (cleanLabel.isEmpty()) return false
        val existing = current.appliances[index]
        val updated = existing.copy(label = cleanLabel, hideWhenIdle = hideWhenIdle)
        if (updated == existing) return true
        val next = current.appliances.toMutableList().apply { set(index, updated) }
        return pushAndSet(current.copy(appliances = next))
    }

    // ---- Rooms ----

    fun setRoomAlias(room: String, alias: String): Boolean {
        val key = room.trim().lowercase()
        if (key.isEmpty()) return false
        val cleanAlias = alias.trim()
        val nextAliases = LinkedHashMap<String, String>()
        var existed = false
        for ((k, v) in current.roomAliases) {
            if (k.trim().lowercase() == key) {
                existed = true
            } else {
                nextAliases[k] = v
            }
        }
        if (cleanAlias.isEmpty()) {
            if (!existed) return false
        } else {
            nextAliases[key] = cleanAlias
            if (nextAliases == current.roomAliases) return true
        }
        return pushAndSet(current.copy(roomAliases = nextAliases))
    }

    fun moveRoom(from: Int, to: Int): Boolean {
        if (from !in current.roomOrder.indices || to !in current.roomOrder.indices || from == to) return false
        val next = current.roomOrder.toMutableList()
        val item = next.removeAt(from)
        next.add(to, item)
        return pushAndSet(current.copy(roomOrder = next))
    }

    /** Replaces [HaDashboardConfig.roomOrder] with a deduplicated non-blank list as a single undoable step. */
    fun setRoomOrder(order: List<String>): Boolean {
        val seen = HashSet<String>()
        val cleaned = mutableListOf<String>()
        for (raw in order) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) {
                cleaned += trimmed
            }
        }
        if (cleaned == current.roomOrder) return false
        return pushAndSet(current.copy(roomOrder = cleaned))
    }

    // ---- Theme ----

    fun setTheme(mode: String): Boolean {
        val normalized = mode.trim().lowercase()
        if (!HaTheme.isValid(normalized)) return false
        return pushAndSet(current.copy(theme = normalized))
    }

    // ---- Trends & Daily summary ----

    fun setTrends(enabled: Boolean): Boolean =
        pushAndSet(current.copy(trends = enabled))

    fun setDailySummary(enabled: Boolean, time: String, speak: Boolean): Boolean {
        if (!HaDailySummaryConfig.isValidTime(time)) return false
        val normalized = HaDailySummaryConfig.normalizeTime(time)
        val next = HaDailySummaryConfig(enabled = enabled, time = normalized, speak = speak)
        return pushAndSet(current.copy(dailySummary = next))
    }

    /**
     * Derives the ordered room list by merging [HaDashboardConfig.roomOrder] (first, in order)
     * with rooms discovered from climate sensors in [states] using [HaStatus]'s room naming rules.
     */
    fun roomsFrom(states: List<HaEntity>): List<String> {
        val out = mutableListOf<String>()
        val seen = HashSet<String>()
        for (room in current.roomOrder) {
            val trimmed = room.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) {
                out += trimmed
            }
        }
        val applianceIds = current.appliances.map { it.entityId.lowercase() }.toSet()
        val whitelist = current.climateSensors.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val climate = if (whitelist.isNotEmpty()) {
            states.filter { it.entityId.trim().lowercase() in whitelist }
        } else {
            states.filter { e ->
                e.entityId.lowercase() !in applianceIds &&
                    !HaStatus.isExcluded(e, current.excludeSensors) &&
                    (HaStatus.isTemperature(e) || HaStatus.isHumidity(e))
            }
        }
        for (e in climate) {
            val rawRoom = HaStatus.shortName(e).trim()
            if (rawRoom.isNotEmpty() && seen.add(rawRoom.lowercase())) {
                out += rawRoom
            }
        }
        return out
    }

    // ---- Validation, serialization & preview ----

    /** Returns stable issue codes (empty list when valid). */
    fun validate(): List<String> {
        val issues = LinkedHashSet<String>()
        val seenButtons = HashSet<Pair<String, String>>()
        for (b in current.buttons) {
            if (b.label.isBlank()) issues += ERR_EMPTY_LABEL
            val id = b.entityId.trim()
            val act = b.action.trim().lowercase()
            val validId = isValidEntityId(id)
            if (!validId) {
                issues += ERR_INVALID_ENTITY_ID
            } else {
                val domain = id.substringBefore('.').lowercase()
                if (domain !in HaApi.SUPPORTED_DOMAINS) {
                    issues += ERR_UNKNOWN_ENTITY_DOMAIN
                }
            }
            if (act !in HaDashboardConfig.ALLOWED_ACTIONS) {
                issues += ERR_INVALID_ACTION
            } else if (validId && id.substringBefore('.').lowercase() in HaApi.SUPPORTED_DOMAINS &&
                HaApi.serviceFor(id, act) == null
            ) {
                issues += ERR_INVALID_ACTION
            }
            if (!seenButtons.add(id.lowercase() to act)) {
                issues += ERR_DUPLICATE_BUTTON
            }
            if (b.stateEntity.isNotBlank() && !isValidEntityId(b.stateEntity.trim())) {
                issues += ERR_INVALID_ENTITY_ID
            }
        }
        val seenAppliances = HashSet<String>()
        for (a in current.appliances) {
            if (a.label.isBlank()) issues += ERR_EMPTY_LABEL
            val id = a.entityId.trim()
            if (!isValidEntityId(id)) issues += ERR_INVALID_ENTITY_ID
            if (!seenAppliances.add(id.lowercase())) issues += ERR_DUPLICATE_APPLIANCE
        }
        if (!HaDailySummaryConfig.isValidTime(current.dailySummary.time)) {
            issues += ERR_INVALID_SUMMARY_TIME
        }
        if (!HaTheme.isValid(current.theme)) {
            issues += ERR_INVALID_THEME
        }
        return issues.toList()
    }

    /** Serializes the current config to formatted JSON via [HaConfigTransfer.toJsonObject], preserving unknown keys. */
    fun toJson(existingRaw: String? = null): String =
        HaConfigTransfer.toJsonObject(current, existingRaw).toString(2) + "\n"

    /** One preview line per button: `"label — current state"` (or `"—"` when unavailable). */
    fun previewLines(states: Map<String, HaEntity>): List<String> =
        current.buttons.map { b ->
            val entity = if (b.stateEntity.isNotBlank()) {
                states[b.stateEntity] ?: states[b.entityId]
            } else {
                states[b.entityId]
            }
            val raw = entity?.state?.trim().orEmpty()
            val stateText = if (raw.isEmpty()) "—" else HaStatus.stateLabel(raw, current)
            "${b.label} — $stateText"
        }

    companion object {
        const val MAX_UNDO_STEPS = 20

        const val ERR_DUPLICATE_BUTTON = "duplicate_button"
        const val ERR_EMPTY_LABEL = "empty_label"
        const val ERR_UNKNOWN_ENTITY_DOMAIN = "unknown_entity_domain"
        const val ERR_INVALID_ACTION = "invalid_action"
        const val ERR_INVALID_ENTITY_ID = "invalid_entity_id"
        const val ERR_DUPLICATE_APPLIANCE = "duplicate_appliance"
        const val ERR_INVALID_SUMMARY_TIME = "invalid_summary_time"
        const val ERR_INVALID_THEME = "invalid_theme"

        fun isValidEntityId(id: String): Boolean {
            val dot = id.indexOf('.')
            return dot > 0 && dot < id.length - 1 && !id.any { it.isWhitespace() }
        }

        /** Candidate appliance status sensors: `sensor.*` whose id or friendly name contains `status` or `狀態`. */
        fun applianceCandidates(states: List<HaEntity>, current: List<HaAppliance>): List<HaEntity> {
            val configured = current.map { it.entityId.lowercase() }.toSet()
            val seen = HashSet<String>()
            return states.filter { e ->
                val idLower = e.entityId.lowercase()
                val nameLower = e.name.lowercase()
                idLower.startsWith("sensor.") &&
                    idLower !in configured &&
                    (idLower.contains("status") || nameLower.contains("status") ||
                        e.entityId.contains("狀態") || e.name.contains("狀態")) &&
                    seen.add(idLower)
            }.sortedWith(compareBy({ it.name.lowercase() }, { it.entityId }))
        }
    }
}
