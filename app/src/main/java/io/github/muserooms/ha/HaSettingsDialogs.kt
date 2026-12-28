package io.github.muserooms.ha

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import io.github.muserooms.R
import java.util.concurrent.Executors

/** Input dialogs for the HA rows of MuseRooms' settings screen. The token field is masked. */
object HaSettingsDialogs {
    private val io = Executors.newSingleThreadExecutor()

    fun editUrl(activity: Activity, onSaved: () -> Unit) {
        val config = HaConfig(activity)
        val input = EditText(activity).apply {
            setText(config.url)
            setSelection(text.length)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = HaConfig.DEFAULT_URL
        }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_settings_url)
            .setView(wrap(activity, input))
            .setPositiveButton(R.string.ha_save) { _, _ ->
                val n = HaConfig.normalizeUrl(input.text.toString())
                if (n == null) Toast.makeText(activity, R.string.ha_url_invalid, Toast.LENGTH_SHORT).show()
                else { config.url = n; onSaved() }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    fun editToken(activity: Activity, onSaved: () -> Unit) {
        val config = HaConfig(activity)
        val input = EditText(activity).apply {
            hint = activity.getString(if (config.hasToken) R.string.ha_token_hint_replace else R.string.ha_token_hint_paste)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_settings_token)
            .setView(wrap(activity, input))
            .setPositiveButton(R.string.ha_save) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) { config.token = t; onSaved() }
            }
            .setNeutralButton(R.string.ha_clear) { _, _ -> config.token = ""; onSaved() }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    /**
     * Checks the saved URL and token against HA on a background thread: GET /api/ for the login,
     * then GET /api/states for the entity count. [onResult] runs on the main thread with the text
     * to show inline; the same text is also shown as a toast.
     */
    fun testConnection(activity: Activity, onResult: (String) -> Unit) {
        val config = HaConfig(activity)
        if (!config.hasToken) {
            val msg = activity.getString(R.string.ha_test_no_token)
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
            onResult(msg)
            return
        }
        val base = config.url
        val token = config.token
        onResult(activity.getString(R.string.ha_test_running))
        io.execute {
            val api = HaApi.checkApi(base, token)
            val msg = if (!api.ok) {
                activity.getString(R.string.ha_test_failed, HaTexts.message(activity, api))
            } else {
                val states = HaApi.getStates(base, token)
                if (states.ok) activity.getString(R.string.ha_test_ok, HaApi.parseStates(states.body).size)
                else activity.getString(R.string.ha_test_failed, HaTexts.message(activity, states))
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                onResult(msg)
            }
        }
    }

    private fun wrap(activity: Activity, input: EditText) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18 * activity.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0)
        addView(input)
    }
}
