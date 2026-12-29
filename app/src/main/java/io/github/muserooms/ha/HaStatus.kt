package io.github.muserooms.ha

/**
 * Builds the one-line HA status text from the dashboard config: appliance states (localized,
 * optionally hidden while idle), then temperature / humidity sensors (optionally grouped by room).
 */
object HaStatus {
    const val DEFAULT_OFFLINE_LABEL = "offline"
    private val MISSING = setOf("", "unavailable", "unknown", "none")
    private val OFFLINE_STATES = setOf("unavailable", "unknown")

    private fun usable(e: HaEntity) = e.state.trim().lowercase() !in MISSING

    fun isOfflineState(state: String): Boolean = state.trim().lowercase() in OFFLINE_STATES

    private fun isTemperatureSensor(e: HaEntity) = e.entityId.startsWith("sensor.") &&
        (e.deviceClass == "temperature" || (e.deviceClass.isEmpty() && e.unit in setOf("°C", "°F", "℃")))

    private fun isHumiditySensor(e: HaEntity) = e.entityId.startsWith("sensor.") &&
        (e.deviceClass == "humidity" || (e.deviceClass.isEmpty() && e.unit == "%" && e.entityId.contains("humidity")))

    fun isTemperature(e: HaEntity) = usable(e) && isTemperatureSensor(e)

    fun isHumidity(e: HaEntity) = usable(e) && isHumiditySensor(e)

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

    /** Resolves display room name: alias by entity_id first, then alias by raw room name, else [shortName]. */
    fun roomName(e: HaEntity, config: HaDashboardConfig): String =
        roomName(e, normalizeAliases(config.roomAliases))

    private fun normalizeAliases(aliases: Map<String, String>): Map<String, String> {
        if (aliases.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(aliases.size)
        for ((k, v) in aliases) {
            val nk = k.trim().lowercase()
            val nv = v.trim()
            if (nk.isNotEmpty() && nv.isNotEmpty()) out[nk] = nv
        }
        return out
    }

    private fun roomName(e: HaEntity, normalizedAliases: Map<String, String>): String {
        if (normalizedAliases.isEmpty()) return shortName(e)
        normalizedAliases[e.entityId.trim().lowercase()]?.let { return it }
        val raw = shortName(e)
        normalizedAliases[raw.trim().lowercase()]?.let { return it }
        return raw
    }

    private fun buildOrderIndex(roomOrder: List<String>): Map<String, Int> {
        if (roomOrder.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Int>(roomOrder.size)
        roomOrder.forEachIndexed { idx, name ->
            val key = name.trim().lowercase()
            if (key.isNotEmpty() && key !in out) out[key] = idx
        }
        return out
    }

    private fun roomRank(displayName: String, rawNames: Collection<String>, orderIndex: Map<String, Int>): Int {
        if (orderIndex.isEmpty()) return Int.MAX_VALUE
        orderIndex[displayName.trim().lowercase()]?.let { return it }
        for (raw in rawNames) {
            orderIndex[raw.trim().lowercase()]?.let { return it }
        }
        return Int.MAX_VALUE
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

    /** Grouped climate room entry used by trend rows, sparklines, and daily summary. */
    data class ClimateRoom(
        val name: String,
        val tempEntity: HaEntity? = null,
        val humidityEntity: HaEntity? = null,
        val tempText: String? = null,
        val humidityText: String? = null,
        val offline: Boolean = false,
    ) {
        val entityIds: List<String>
            get() = listOfNotNull(tempEntity?.entityId, humidityEntity?.entityId)
    }

    private data class Room(
        val name: String,
        val rawNames: LinkedHashSet<String> = linkedSetOf(),
        var tempEntity: HaEntity? = null,
        var humidityEntity: HaEntity? = null,
        var temp: String? = null,
        var humidity: String? = null,
        var offline: Boolean = false,
    )

    /** Resolves up to [HaDashboardConfig.maxClimateRooms] climate rooms using [HaStatus]'s room grouping and ordering rules. */
    fun climateRooms(
        states: List<HaEntity>,
        config: HaDashboardConfig = HaDashboardConfig.EMPTY,
    ): List<ClimateRoom> {
        val aliases = normalizeAliases(config.roomAliases)
        val orderIndex = buildOrderIndex(config.roomOrder)
        val whitelist = config.climateSensors.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val whitelistMode = whitelist.isNotEmpty()

        val climate = if (whitelistMode) {
            states.filter { e ->
                e.entityId.trim().lowercase() in whitelist && (usable(e) || isOfflineState(e.state))
            }
        } else {
            val applianceIds = config.appliances.map { it.entityId }.toSet()
            states.filter {
                it.entityId !in applianceIds && !isExcluded(it, config.excludeSensors) && (isTemperature(it) || isHumidity(it))
            }
        }.sortedWith(
            compareBy(
                { roomName(it, aliases).lowercase() },
                { if (isTemperatureSensor(it)) 0 else if (isHumiditySensor(it)) 1 else 2 },
                { it.entityId },
            ),
        )

        val rooms = LinkedHashMap<String, Room>()
        for (e in climate) {
            val raw = shortName(e)
            val name = roomName(e, aliases)
            val room = rooms.getOrPut(name.lowercase()) { Room(name) }
            room.rawNames += raw
            if (whitelistMode && isOfflineState(e.state)) {
                room.offline = true
            } else if (isTemperatureSensor(e)) {
                if (room.temp == null) {
                    room.tempEntity = e
                    room.temp = value(e)
                }
            } else if (isHumiditySensor(e)) {
                if (room.humidity == null) {
                    room.humidityEntity = e
                    room.humidity = value(e)
                }
            } else {
                if (room.temp == null) {
                    room.tempEntity = e
                    room.temp = value(e)
                }
            }
        }
        val orderedRooms = if (orderIndex.isEmpty()) {
            rooms.values.toList()
        } else {
            rooms.values.sortedBy { r -> roomRank(r.name, r.rawNames, orderIndex) }
        }
        return orderedRooms.take(config.maxClimateRooms).map { r ->
            ClimateRoom(
                name = r.name,
                tempEntity = r.tempEntity,
                humidityEntity = r.humidityEntity,
                tempText = r.temp,
                humidityText = r.humidity,
                offline = r.offline,
            )
        }
    }

    private fun climateParts(
        states: List<HaEntity>,
        config: HaDashboardConfig,
        offlineLabel: String = DEFAULT_OFFLINE_LABEL,
        history: HaClimateHistory? = null,
        nowMs: Long = 0L,
    ): List<String> {
        val aliases = normalizeAliases(config.roomAliases)
        val orderIndex = buildOrderIndex(config.roomOrder)
        val whitelist = config.climateSensors.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val whitelistMode = whitelist.isNotEmpty()

        val climate = if (whitelistMode) {
            states.filter { e ->
                e.entityId.trim().lowercase() in whitelist && (usable(e) || isOfflineState(e.state))
            }
        } else {
            val applianceIds = config.appliances.map { it.entityId }.toSet()
            states.filter {
                it.entityId !in applianceIds && !isExcluded(it, config.excludeSensors) && (isTemperature(it) || isHumidity(it))
            }
        }.sortedWith(
            compareBy(
                { roomName(it, aliases).lowercase() },
                { if (isTemperatureSensor(it)) 0 else if (isHumiditySensor(it)) 1 else 2 },
                { it.entityId },
            ),
        )

        fun trendToken(entity: HaEntity?): String? {
            if (history == null || entity == null || !config.trends) return null
            val vals = history.series(entity.entityId, nowMs).map { it.value }
            if (vals.size < 2) return null
            val threshold = if (isHumiditySensor(entity)) 1.0 else 0.3
            return HaSparkline.arrow(HaSparkline.trend(vals, threshold))
        }

        if (!config.groupClimateByRoom) {
            val ordered = if (orderIndex.isEmpty()) climate else {
                climate.sortedBy { e -> roomRank(roomName(e, aliases), listOf(shortName(e)), orderIndex) }
            }
            return ordered.take(config.maxClimateRooms).map { e ->
                val label = roomName(e, aliases)
                val shown = if (whitelistMode && isOfflineState(e.state)) offlineLabel else value(e)
                val arrow = if (whitelistMode && isOfflineState(e.state)) null else trendToken(e)
                listOfNotNull(label, shown, arrow).joinToString(" ").trim()
            }
        }

        val rooms = LinkedHashMap<String, Room>()
        for (e in climate) {
            val raw = shortName(e)
            val name = roomName(e, aliases)
            val room = rooms.getOrPut(name.lowercase()) { Room(name) }
            room.rawNames += raw
            if (whitelistMode && isOfflineState(e.state)) {
                room.offline = true
            } else if (isTemperatureSensor(e)) {
                if (room.temp == null) {
                    room.tempEntity = e
                    room.temp = value(e)
                }
            } else if (isHumiditySensor(e)) {
                if (room.humidity == null) {
                    room.humidityEntity = e
                    room.humidity = value(e)
                }
            } else {
                if (room.temp == null) {
                    room.tempEntity = e
                    room.temp = value(e)
                }
            }
        }
        val orderedRooms = if (orderIndex.isEmpty()) {
            rooms.values.toList()
        } else {
            rooms.values.sortedBy { r -> roomRank(r.name, r.rawNames, orderIndex) }
        }
        return orderedRooms.take(config.maxClimateRooms).map { r ->
            val offlineToken = if (r.offline) offlineLabel else null
            val arrow = trendToken(r.tempEntity ?: r.humidityEntity)
            val tempWithArrow = if (r.temp != null && arrow != null && r.tempEntity != null) {
                "${r.temp} $arrow"
            } else {
                r.temp
            }
            val humWithArrow = if (r.humidity != null && arrow != null && r.tempEntity == null) {
                "${r.humidity} $arrow"
            } else {
                r.humidity
            }
            listOfNotNull(r.name, tempWithArrow, humWithArrow, offlineToken).joinToString(" ").trim()
        }
    }

    /** Parts in display order. Empty when nothing is worth showing. */
    fun parts(
        states: List<HaEntity>,
        config: HaDashboardConfig = HaDashboardConfig.EMPTY,
        offlineLabel: String = DEFAULT_OFFLINE_LABEL,
    ): List<String> = applianceParts(states, config) + climateParts(states, config, offlineLabel)

    fun line(
        states: List<HaEntity>,
        config: HaDashboardConfig = HaDashboardConfig.EMPTY,
        offlineLabel: String = DEFAULT_OFFLINE_LABEL,
    ): String = parts(states, config, offlineLabel).joinToString(" ｜ ")

    /** Same as [line], appending trend arrows (`↑`/`→`/`↓`) to climate chips when [config.trends] is enabled. */
    fun lineWithTrends(
        states: List<HaEntity>,
        config: HaDashboardConfig = HaDashboardConfig.EMPTY,
        offlineLabel: String = DEFAULT_OFFLINE_LABEL,
        history: HaClimateHistory? = null,
        nowMs: Long = 0L,
    ): String = (applianceParts(states, config) + climateParts(states, config, offlineLabel, history, nowMs))
        .joinToString(" ｜ ")
}
