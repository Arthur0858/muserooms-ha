package io.github.muserooms.ha

/**
 * Pure button active-state logic for HA panel highlighting.
 * - When [HaButton.stateEntity] is non-empty, highlights based on that entity's state
 *   (so script/scene buttons can reflect a TV, plug, or sensor).
 * - Otherwise preserves the default rule: only toggleable entities whose own state is active.
 */
object HaButtonState {
    private val EXTRA_ACTIVE_STATES = setOf("playing", "home")
    private val CLIMATE_INACTIVE_STATES = setOf("", "off", "unavailable", "unknown")

    /** True when [state] represents an active/on state. */
    fun isActiveState(state: String?): Boolean {
        val s = state?.trim()?.lowercase() ?: return false
        return HaApi.isActiveState(s) || s in EXTRA_ACTIVE_STATES
    }

    /** Domain-aware active state check (climate.* is active for any state other than off/unavailable/unknown). */
    fun isActiveState(entityId: String, state: String?): Boolean {
        val s = state?.trim()?.lowercase() ?: return false
        val domain = entityId.substringBefore('.', "").lowercase()
        return when (domain) {
            "climate" -> s !in CLIMATE_INACTIVE_STATES
            "vacuum" -> s == "cleaning"
            else -> isActiveState(s)
        }
    }

    /** Entity ID whose state drives highlight for [button]. */
    fun trackedEntityId(button: HaButton): String =
        button.stateEntity.trim().ifEmpty { button.entityId.trim() }

    /** Returns true when [button] should be highlighted as active given [statesById]. */
    fun isActive(button: HaButton, statesById: Map<String, HaEntity>): Boolean {
        val override = button.stateEntity.trim()
        if (override.isNotEmpty()) {
            return isActiveState(override, statesById[override]?.state)
        }
        return HaApi.isToggleable(button.entityId) && isActiveState(button.entityId, statesById[button.entityId]?.state)
    }

    /**
     * Whether pressing [button] should ask for confirmation first.
     * Uses [HaButton.confirm] when explicitly set; otherwise defaults to true for lock.* and false for others.
     */
    fun needsConfirm(button: HaButton): Boolean =
        button.confirm ?: (button.domain.lowercase() == "lock")
}
