package io.github.muserooms.ha

/** Pure logic for the in-app "pick buttons from HA" checklist. */
object HaButtonPicker {
    val DOMAINS = listOf("light", "switch", "cover", "fan", "climate", "vacuum", "input_boolean", "media_player", "lock", "scene", "script")

    data class Choice(val entityId: String, val name: String, val domain: String, val checked: Boolean)

    /**
     * Controllable entities from HA, sorted by domain then friendly name. Buttons already configured
     * whose entity HA did not return are listed too (checked), so saving never drops them silently.
     */
    fun choices(states: List<HaEntity>, current: List<HaButton>): List<Choice> {
        val configured = current.map { it.entityId }.toSet()
        val seen = HashSet<String>()
        val out = mutableListOf<Choice>()
        for (e in states) {
            val d = e.entityId.substringBefore('.', "").lowercase()
            if (d !in HaApi.SUPPORTED_DOMAINS || !seen.add(e.entityId)) continue
            out += Choice(e.entityId, e.name.ifBlank { e.entityId.substringAfter('.') }, d, e.entityId in configured)
        }
        for (b in current) {
            if (seen.add(b.entityId)) out += Choice(b.entityId, b.label, b.domain.lowercase(), true)
        }
        return out.sortedWith(compareBy({ DOMAINS.indexOf(it.domain).let { i -> if (i < 0) DOMAINS.size else i } },
            { it.name.lowercase() }, { it.entityId }))
    }

    /**
     * Builds the new button list: kept buttons stay in their configured order with their custom
     * label / action / spoken texts; newly checked entities are appended with their friendly name
     * and the default "auto" action. Unchecked entities are removed.
     */
    fun merge(current: List<HaButton>, choices: List<Choice>, checked: Set<String>): List<HaButton> {
        val kept = current.filter { it.entityId in checked }
        val keptIds = kept.map { it.entityId }.toSet()
        val added = choices.filter { it.entityId in checked && it.entityId !in keptIds }
            .distinctBy { it.entityId }
            .map { HaButton(label = it.name, entityId = it.entityId, action = "auto") }
        return kept + added
    }
}
