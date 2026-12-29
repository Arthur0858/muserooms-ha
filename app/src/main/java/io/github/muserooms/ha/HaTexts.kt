package io.github.muserooms.ha

import android.content.Context
import io.github.muserooms.R

/** Turns HaApi message keys into localized UI text. */
object HaTexts {
    fun message(context: Context, res: HaResult): String = when (res.message) {
        HaApi.MSG_OK -> context.getString(R.string.ha_msg_ok)
        HaApi.MSG_NO_TOKEN -> context.getString(R.string.ha_msg_no_token)
        HaApi.MSG_AUTH -> context.getString(R.string.ha_msg_auth)
        HaApi.MSG_NOT_FOUND -> context.getString(R.string.ha_msg_not_found)
        HaApi.MSG_OFFLINE -> context.getString(R.string.ha_msg_offline)
        HaApi.MSG_TIMEOUT -> context.getString(R.string.ha_msg_timeout)
        HaApi.MSG_HOST_NOT_FOUND -> context.getString(R.string.ha_msg_host_not_found)
        HaApi.MSG_REFUSED -> context.getString(R.string.ha_msg_refused)
        HaApi.MSG_SSL -> context.getString(R.string.ha_msg_ssl)
        HaApi.MSG_CLEARTEXT -> context.getString(R.string.ha_msg_cleartext)
        HaApi.MSG_BAD_URL -> context.getString(R.string.ha_msg_bad_url)
        HaApi.MSG_PROTOCOL -> context.getString(R.string.ha_msg_protocol)
        HaApi.MSG_UNSUPPORTED -> context.getString(R.string.ha_msg_unsupported)
        HaApi.MSG_HTTP -> context.getString(R.string.ha_msg_http, res.code)
        else -> context.getString(R.string.ha_msg_failed)
    }

    fun tokenSummary(context: Context, config: HaConfig): String {
        val t = config.token
        return if (t.isEmpty()) context.getString(R.string.ha_token_unset)
        else context.getString(R.string.ha_token_set, t.length)
    }

    fun sensorOffline(context: Context): String = context.getString(R.string.ha_sensor_offline)
}
