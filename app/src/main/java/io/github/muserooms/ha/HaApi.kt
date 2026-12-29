package io.github.muserooms.ha

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Result of one HA call. [message] is a stable key (see [HaApi.MSG_OK] etc.) that the UI turns into
 * a localized string; it never contains the token.
 */
data class HaResult(val ok: Boolean, val code: Int, val body: String, val message: String)

/** The HA service a button press calls: POST /api/services/[domain]/[service]. */
data class HaServiceCall(val domain: String, val service: String) {
    val path: String get() = "/api/services/" + domain + "/" + service
}

/** Minimal Home Assistant REST client (HttpURLConnection, no extra libraries). Call from a background thread. */
object HaApi {
    const val CONNECT_TIMEOUT_MS = 4000
    const val READ_TIMEOUT_MS = 8000

    const val MSG_OK = "ok"
    const val MSG_NO_TOKEN = "no_token"
    const val MSG_AUTH = "auth"
    const val MSG_NOT_FOUND = "not_found"
    const val MSG_OFFLINE = "offline"
    const val MSG_FAILED = "failed"
    const val MSG_HTTP = "http"
    const val MSG_UNSUPPORTED = "unsupported"
    const val MSG_TIMEOUT = "timeout"
    const val MSG_HOST_NOT_FOUND = "host_not_found"
    const val MSG_REFUSED = "refused"
    const val MSG_SSL = "ssl"
    const val MSG_CLEARTEXT = "cleartext"
    const val MSG_BAD_URL = "bad_url"
    const val MSG_PROTOCOL = "protocol"

    val TOGGLE_DOMAINS = setOf("switch", "light", "input_boolean", "fan")
    val SUPPORTED_DOMAINS = TOGGLE_DOMAINS + setOf("script", "scene", "cover", "media_player", "lock", "vacuum", "climate")

    fun scriptTurnOnUrl(base: String) = base.trimEnd('/') + "/api/services/script/turn_on"
    fun statesUrl(base: String) = base.trimEnd('/') + "/api/states"
    fun entityStateUrl(base: String, entityId: String) = base.trimEnd('/') + "/api/states/" + entityId
    fun apiUrl(base: String) = base.trimEnd('/') + "/api/"
    fun serviceUrl(base: String, call: HaServiceCall) = base.trimEnd('/') + call.path

    fun entityBody(entityId: String): String = JSONObject().put("entity_id", entityId).toString()
    fun scriptBody(entityId: String): String = entityBody(entityId)

    /** Builds the `climate.set_temperature` service call and JSON body for [entityId] and [target]. */
    fun setTemperatureCall(entityId: String, target: Double): Pair<HaServiceCall, String> {
        val call = HaServiceCall("climate", "set_temperature")
        val body = JSONObject()
            .put("entity_id", entityId)
            .put("temperature", target)
            .toString()
        return call to body
    }

    /** Calls `climate.set_temperature` for [entityId] with [target]. */
    fun setTemperature(base: String, token: String, entityId: String, target: Double): HaResult {
        val (call, body) = setTemperatureCall(entityId, target)
        return request("POST", serviceUrl(base, call), token, body)
    }

    /**
     * Adjusts a climate target temperature by `delta * step`, rounding to the nearest [step] and
     * clamping within `[min, max]`. Returns null when [current] is null or non-finite.
     */
    fun adjustTarget(
        current: Double?,
        step: Double,
        delta: Int,
        min: Double = 7.0,
        max: Double = 35.0,
    ): Double? {
        if (current == null || !current.isFinite()) return null
        val effectiveStep = if (step.isFinite() && step > 0.0) step else 1.0
        val raw = current + delta * effectiveStep
        val snapped = kotlin.math.round(raw / effectiveStep) * effectiveStep
        val cleaned = kotlin.math.round(snapped * 1000.0) / 1000.0
        return cleaned.coerceIn(min, max)
    }

    /**
     * Maps a button's entity domain and configured action to the service to call.
     * script.* / scene.* -> turn_on; switch/light/input_boolean/fan -> toggle (or turn_on / turn_off);
     * cover.* -> toggle (or open_cover / close_cover); media_player.* -> media_play_pause (or turn_on / turn_off);
     * lock.* -> lock (or unlock when [currentState] is "locked", or explicit lock / unlock).
     * Null for unsupported domains or actions.
     */
    fun serviceFor(entityId: String, action: String = "auto"): HaServiceCall? =
        serviceFor(entityId, action, currentState = null)

    fun serviceFor(entityId: String, action: String, currentState: String?): HaServiceCall? {
        val domain = entityId.substringBefore('.', "").lowercase()
        val a = action.trim().lowercase().ifEmpty { "auto" }
        return when (domain) {
            "script", "scene" -> if (a in setOf("auto", "turn_on")) HaServiceCall(domain, "turn_on") else null
            in TOGGLE_DOMAINS -> when (a) {
                "auto", "toggle" -> HaServiceCall(domain, "toggle")
                "turn_on", "turn_off" -> HaServiceCall(domain, a)
                else -> null
            }
            "cover" -> when (a) {
                "auto", "toggle" -> HaServiceCall("cover", "toggle")
                "open", "turn_on" -> HaServiceCall("cover", "open_cover")
                "close", "turn_off" -> HaServiceCall("cover", "close_cover")
                else -> null
            }
            "media_player" -> when (a) {
                "auto", "toggle" -> HaServiceCall("media_player", "media_play_pause")
                "turn_on", "turn_off" -> HaServiceCall("media_player", a)
                else -> null
            }
            "lock" -> when (a) {
                "auto", "toggle" -> if (currentState?.trim()?.lowercase() == "locked") {
                    HaServiceCall("lock", "unlock")
                } else {
                    HaServiceCall("lock", "lock")
                }
                "lock" -> HaServiceCall("lock", "lock")
                "unlock" -> HaServiceCall("lock", "unlock")
                else -> null
            }
            "vacuum" -> when (a) {
                "auto", "toggle" -> if (currentState?.trim()?.lowercase() == "cleaning") {
                    HaServiceCall("vacuum", "return_to_base")
                } else {
                    HaServiceCall("vacuum", "start")
                }
                "start" -> HaServiceCall("vacuum", "start")
                "return_to_base", "dock" -> HaServiceCall("vacuum", "return_to_base")
                "pause" -> HaServiceCall("vacuum", "pause")
                "stop" -> HaServiceCall("vacuum", "stop")
                else -> null
            }
            "climate" -> when (a) {
                "auto", "toggle" -> if (currentState?.trim()?.lowercase() == "off") {
                    HaServiceCall("climate", "turn_on")
                } else {
                    HaServiceCall("climate", "turn_off")
                }
                "turn_on" -> HaServiceCall("climate", "turn_on")
                "turn_off" -> HaServiceCall("climate", "turn_off")
                else -> null
            }
            else -> null
        }
    }

    /** True when pressing the button flips a state (so the spoken_off text and highlight apply). */
    fun isToggleable(entityId: String): Boolean {
        val d = entityId.substringBefore('.', "").lowercase()
        return d in TOGGLE_DOMAINS || d == "cover" || d == "media_player" || d == "lock" || d == "vacuum" || d == "climate"
    }

    /** Active = on / open / opening / playing / unlocked / cleaning / active climate modes (highlighted in the panel). */
    fun isActiveState(state: String?): Boolean =
        state?.trim()?.lowercase() in setOf(
            "on", "open", "opening", "playing", "unlocked",
            "cleaning",
            "heat", "cool", "heat_cool", "auto", "dry", "fan_only",
        )

    fun turnOnScript(base: String, token: String, entityId: String): HaResult =
        request("POST", scriptTurnOnUrl(base), token, scriptBody(entityId))

    /** Calls the service for [entityId] with [action]; unsupported combinations fail without a request. */
    fun callButton(base: String, token: String, entityId: String, action: String): HaResult =
        callButton(base, token, entityId, action, currentState = null)

    /** Calls the service for [entityId] with [action] and optional [currentState] (used by lock auto/toggle). */
    fun callButton(
        base: String,
        token: String,
        entityId: String,
        action: String,
        currentState: String?,
    ): HaResult {
        val call = serviceFor(entityId, action, currentState) ?: return HaResult(false, 0, "", MSG_UNSUPPORTED)
        return request("POST", serviceUrl(base, call), token, entityBody(entityId))
    }

    /** Same as [getStates]; name used by the in-app entity picker. */
    fun fetchStates(base: String, token: String): HaResult = getStates(base, token)

    fun getStates(base: String, token: String): HaResult =
        request("GET", statesUrl(base), token, null)

    fun getEntityState(base: String, token: String, entityId: String): HaResult =
        request("GET", entityStateUrl(base, entityId), token, null)

    /** GET /api/ : HA answers {"message": "API running."} when the token is accepted. */
    fun checkApi(base: String, token: String): HaResult =
        request("GET", apiUrl(base), token, null)

    fun request(method: String, url: String, token: String, body: String?): HaResult {
        if (token.isBlank()) return HaResult(false, 0, "", MSG_NO_TOKEN)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer " + token.trim())
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HaResult(code in 200..299, code, text, describe(code))
        } catch (e: IOException) {
            HaResult(false, 0, "", HaErrorClassifier.classify(e))
        } catch (e: Exception) {
            HaResult(false, 0, "", HaErrorClassifier.classify(e))
        } finally {
            conn?.disconnect()
        }
    }

    fun describe(code: Int): String = when (code) {
        in 200..299 -> MSG_OK
        401, 403 -> MSG_AUTH
        404 -> MSG_NOT_FOUND
        0 -> MSG_OFFLINE
        else -> MSG_HTTP
    }

    /** Parses an ISO-8601 timestamp (e.g. HA's last_changed) into epoch milliseconds, or null if invalid. */
    fun parseIsoMillis(s: String?): Long? {
        val raw = s?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseEntityObject(o: JSONObject): HaEntity? {
        val id = o.optString("entity_id").trim()
        if (id.isEmpty()) return null
        val a = o.optJSONObject("attributes") ?: JSONObject()
        val targetTemp = optFiniteDouble(a, "temperature")
        val targetStep = optFiniteDouble(a, "target_temp_step")?.takeIf { it > 0.0 }
        return HaEntity(
            entityId = id,
            state = o.optString("state"),
            name = a.optString("friendly_name").ifEmpty { id.substringAfter('.') },
            unit = a.optString("unit_of_measurement"),
            deviceClass = a.optString("device_class"),
            lastChangedMillis = parseIsoMillis(o.opt("last_changed") as? String),
            targetTemp = targetTemp,
            targetStep = targetStep,
        )
    }

    private fun optFiniteDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key)
        val v = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return v?.takeIf { it.isFinite() }
    }

    /** Parses GET /api/states/{entity_id}; returns null when the body is not a valid entity JSON object. */
    fun parseEntity(body: String): HaEntity? = try {
        parseEntityObject(JSONObject(body))
    } catch (e: Exception) {
        null
    }

    /** Parses GET /api/states; returns an empty list when the body is not a JSON array. */
    fun parseStates(body: String): List<HaEntity> = try {
        val arr = JSONArray(body)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            parseEntityObject(o)
        }
    } catch (e: Exception) {
        emptyList()
    }
}

data class HaEntity(
    val entityId: String,
    val state: String,
    val name: String,
    val unit: String,
    val deviceClass: String,
    val lastChangedMillis: Long? = null,
    val targetTemp: Double? = null,
    val targetStep: Double? = null,
)
