package io.github.muserooms.ha

import org.json.JSONObject

/** Parsed Home Assistant WebSocket API message. */
sealed class HaWsMessage {
    object AuthRequired : HaWsMessage()
    object AuthOk : HaWsMessage()
    data class AuthInvalid(val message: String) : HaWsMessage()
    data class Result(val id: Int, val success: Boolean, val errorMessage: String?) : HaWsMessage()
    data class StateChanged(val entityId: String, val newState: HaEntity?) : HaWsMessage()
    data class Pong(val id: Int) : HaWsMessage()
    data class Other(val type: String) : HaWsMessage()
}

/** Home Assistant WebSocket JSON protocol builder and parser. */
object HaWsProtocol {
    fun authMessage(token: String): String =
        JSONObject()
            .put("type", "auth")
            .put("access_token", token)
            .toString()

    fun subscribeMessage(id: Int): String =
        JSONObject()
            .put("id", id)
            .put("type", "subscribe_events")
            .put("event_type", "state_changed")
            .toString()

    fun pingMessage(id: Int): String =
        JSONObject()
            .put("id", id)
            .put("type", "ping")
            .toString()

    fun parse(text: String): HaWsMessage {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return HaWsMessage.Other("invalid")
        }
        return when (val type = root.optString("type")) {
            "auth_required" -> HaWsMessage.AuthRequired
            "auth_ok" -> HaWsMessage.AuthOk
            "auth_invalid" -> HaWsMessage.AuthInvalid(root.optString("message"))
            "result" -> {
                val id = root.optInt("id", -1)
                val success = root.optBoolean("success", false)
                val errObj = root.optJSONObject("error")
                val errMsg = errObj?.optString("message")?.ifEmpty { errObj.optString("code") }?.ifEmpty { null }
                HaWsMessage.Result(id = id, success = success, errorMessage = errMsg)
            }
            "pong" -> HaWsMessage.Pong(root.optInt("id", -1))
            "event" -> {
                val event = root.optJSONObject("event") ?: return HaWsMessage.Other("event")
                if (event.optString("event_type") != "state_changed") return HaWsMessage.Other("event")
                val data = event.optJSONObject("data") ?: return HaWsMessage.Other("event")
                val entityId = data.optString("entity_id").trim()
                if (entityId.isEmpty()) return HaWsMessage.Other("event")
                val newStateObj = data.optJSONObject("new_state")
                val newState = newStateObj?.let { HaApi.parseEntityObject(it) }
                HaWsMessage.StateChanged(entityId = entityId, newState = newState)
            }
            else -> HaWsMessage.Other(type)
        }
    }
}
