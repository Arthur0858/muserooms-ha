package io.github.muserooms.ha

/**
 * Pure button active-state logic for HA panel highlighting.
 * - When [HaButton.stateEntity] is non-empty, highlights based on that entity's state
 *   (so script/scene buttons can reflect a TV, plug, or sensor).
 * - Otherwise preserves the default rule: only toggleable entities whose own state is active.
 */
object HaButtonState {
    private val EXTRA_ACTIVE_STATES = setOf("playing", "home")

    /** True when [state] represents an active/on state (on, open, opening, playing, home). */
    fun isActiveState(state: String?): Boolean {
        val s = state?.trim()?.lowercase() ?: return false
        return HaApi.isActiveState(s) || s in EXTRA_ACTIVE_STATES
    }

    /** Entity ID whose state drives highlight for [button]. */
    fun trackedEntityId(button: HaButton): String =
        button.stateEntity.trim().ifEmpty { button.entityId.trim() }

    /** Returns true when [button] should be highlighted as active given [statesById]. */
    fun isActive(button: HaButton, statesById: Map<String, HaEntity>): Boolean {
        val override = button.stateEntity.trim()
        if (override.isNotEmpty()) {
            return isActiveState(statesById[override]?.state)
        }
        return HaApi.isToggleable(button.entityId) && isActiveState(statesById[button.entityId]?.state)
    }

    /**
     * Whether pressing [button] should ask for confirmation first.
     * Uses [HaButton.confirm] when explicitly set; otherwise defaults to true for lock.* and false for others.
     */
    fun needsConfirm(button: HaButton): Boolean =
        button.confirm ?: (button.domain.lowercase() == "lock")
}
