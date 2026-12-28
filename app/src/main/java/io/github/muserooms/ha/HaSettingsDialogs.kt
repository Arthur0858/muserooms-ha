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

    /**
     * "Manage buttons / pick from HA": loads /api/states, lists controllable entities with the
     * currently configured button entities pre-checked, and on save merges the selection into
     * files/ha/dashboard.json (custom label / action / spoken texts of kept buttons are preserved),
     * then asks the running screen to reload.
     */
    fun pickButtons(activity: Activity, onSaved: () -> Unit) {
        val config = HaConfig(activity)
        if (!config.hasToken) {
            Toast.makeText(activity, R.string.ha_test_no_token, Toast.LENGTH_SHORT).show()
            onSaved()
            return
        }
        val base = config.url
        val token = config.token
        Toast.makeText(activity, R.string.ha_picker_loading, Toast.LENGTH_SHORT).show()
        io.execute {
            val res = HaApi.fetchStates(base, token)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (!res.ok) {
                    Toast.makeText(activity, activity.getString(R.string.ha_test_failed, HaTexts.message(activity, res)), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val current = HaDashboardConfig.load(activity)
                val choices = HaButtonPicker.choices(HaApi.parseStates(res.body), current.buttons)
                if (choices.isEmpty()) {
                    Toast.makeText(activity, R.string.ha_picker_empty, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                showPicker(activity, current, choices, onSaved)
            }
        }
    }

    private fun showPicker(
        activity: Activity,
        current: HaDashboardConfig,
        choices: List<HaButtonPicker.Choice>,
        onSaved: () -> Unit,
    ) {
        val checked = BooleanArray(choices.size) { choices[it].checked }
        val items = choices.map { it.name + "  (" + it.entityId + ")" }.toTypedArray()
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_picker_title)
            .setMultiChoiceItems(items, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.ha_save) { _, _ ->
                val selected = choices.filterIndexed { i, _ -> checked[i] }.map { it.entityId }.toSet()
                val buttons = HaButtonPicker.merge(current.buttons, choices, selected)
                // Re-read so edits pushed meanwhile are not overwritten by a stale copy.
                val latest = HaDashboardConfig.load(activity)
                val merged = HaButtonPicker.merge(latest.buttons, choices, selected).let { fromLatest ->
                    if (latest.buttons == current.buttons) buttons else fromLatest
                }
                io.execute {
                    val ok = HaDashboardConfig.save(activity, latest.withButtons(merged))
                    activity.runOnUiThread {
                        if (ok) HaDashboardReload.request()
                        val msg = if (ok) activity.getString(R.string.ha_picker_saved, merged.size)
                        else activity.getString(R.string.ha_picker_save_failed)
                        if (!activity.isFinishing && !activity.isDestroyed) Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        onSaved()
                    }
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun wrap(activity: Activity, input: EditText) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18 * activity.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0)
        addView(input)
    }
}
