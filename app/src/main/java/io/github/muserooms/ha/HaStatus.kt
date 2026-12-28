package io.github.muserooms.ha

/**
 * Builds the one-line HA status text from the dashboard config: appliance states (localized,
 * optionally hidden while idle), then temperature / humidity sensors (optionally grouped by room).
 */
object HaStatus {
    private val MISSING = setOf("", "unavailable", "unknown", "none")

    private fun usable(e: HaEntity) = e.state.trim().lowercase() !in MISSING

    fun isTemperature(e: HaEntity) = e.entityId.startsWith("sensor.") && usable(e) &&
        (e.deviceClass == "temperature" || (e.deviceClass.isEmpty() && e.unit in setOf("°C", "°F", "℃")))

    fun isHumidity(e: HaEntity) = e.entityId.startsWith("sensor.") && usable(e) &&
        (e.deviceClass == "humidity" || (e.deviceClass.isEmpty() && e.unit == "%" && e.entityId.contains("humidity")))

    /** True when the entity id or friendly name contains one of the excluded substrings (case-insensitive). */
    fun isExcluded(e: HaEntity, exclude: List<String>): Boolean {
        if (exclude.isEmpty()) return false
        val id = e.entityId.lowercase()
        val name = e.name.lowercase()
        return exclude.any { x -> x.isNotEmpty() && (id.contains(x) || name.contains(x)) }
    }

    private val ROOM_WORDS = listOf("temperature", "humidity", "temp", "溫度", "温度", "濕度", "湿度")

    /** Friendly name without the temperature / humidity words, used as the room name. */
    fun shortName(e: HaEntity): String {
        var s = e.name
        for (w in ROOM_WORDS) s = s.replace(w, "", ignoreCase = true)
        s = s.replace(Regex("[\\s_\\-:：]+$"), "").replace(Regex("^[\\s_\\-:：]+"), "")
        return s.replace(Regex("\\s{2,}"), " ").trim().ifEmpty { e.name.trim() }
    }

    private fun value(e: HaEntity): String {
        val s = e.state.trim()
        val n = s.toDoubleOrNull()
        val shown = if (n != null) {
            val r = Math.round(n * 10) / 10.0
            if (r == Math.floor(r)) r.toLong().toString() else r.toString()
        } else s
        return shown + e.unit
    }

    fun isIdle(rawState: String, config: HaDashboardConfig): Boolean =
        rawState.trim().lowercase() in config.idleStates

    /** Display text for a raw state: the configured label, otherwise the raw state itself. */
    fun stateLabel(rawState: String, config: HaDashboardConfig): String =
        config.stateLabels[rawState.trim().lowercase()] ?: rawState.trim()

    private fun applianceParts(states: List<HaEntity>, config: HaDashboardConfig): List<String> {
        if (config.appliances.isEmpty()) return emptyList()
        val byId = states.associateBy { it.entityId }
        val present = config.appliances.mapNotNull { a ->
            val e = byId[a.entityId] ?: return@mapNotNull null
            if (!usable(e)) return@mapNotNull null
            Triple(a, e, isIdle(e.state, config))
        }
        if (present.isEmpty()) return emptyList()
        val allIdle = present.all { it.third }
        if (allIdle && config.allIdleLabel.isNotBlank() && present.any { it.first.hideWhenIdle }) {
            return listOf(config.allIdleLabel)
        }
        return present.filterNot { (a, _, idle) -> idle && a.hideWhenIdle }
            .map { (a, e, _) -> (a.label + " " + stateLabel(e.state, config)).trim() }
    }

    private data class Room(val name: String, var temp: String? = null, var humidity: String? = null)

    private fun climateParts(states: List<HaEntity>, config: HaDashboardConfig): List<String> {
        val applianceIds = config.appliances.map { it.entityId }.toSet()
        val climate = states.filter {
            it.entityId !in applianceIds && !isExcluded(it, config.excludeSensors) && (isTemperature(it) || isHumidity(it))
        }.sortedWith(compareBy({ shortName(it).lowercase() }, { if (isTemperature(it)) 0 else 1 }, { it.entityId }))
        if (!config.groupClimateByRoom) {
            return climate.take(config.maxClimateRooms).map { (shortName(it) + " " + value(it)).trim() }
        }
        val rooms = LinkedHashMap<String, Room>()
        for (e in climate) {
            val name = shortName(e)
            val room = rooms.getOrPut(name.lowercase()) { Room(name) }
            if (isTemperature(e)) { if (room.temp == null) room.temp = value(e) }
            else if (room.humidity == null) room.humidity = value(e)
        }
        return rooms.values.take(config.maxClimateRooms).map { r ->
            listOfNotNull(r.name, r.temp, r.humidity).joinToString(" ").trim()
        }
    }

    /** Parts in display order. Empty when nothing is worth showing. */
    fun parts(states: List<HaEntity>, config: HaDashboardConfig = HaDashboardConfig.EMPTY): List<String> =
        applianceParts(states, config) + climateParts(states, config)

    fun line(states: List<HaEntity>, config: HaDashboardConfig = HaDashboardConfig.EMPTY): String =
        parts(states, config).joinToString(" ｜ ")
}
