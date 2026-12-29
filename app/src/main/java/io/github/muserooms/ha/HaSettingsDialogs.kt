package io.github.muserooms.ha

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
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

    private data class TestOutcome(val ok: Boolean, val code: Int, val message: String)

    private fun runConnectionTest(activity: Activity, base: String, token: String): TestOutcome {
        val api = HaApi.checkApi(base, token)
        if (!api.ok) {
            return TestOutcome(
                ok = false,
                code = api.code,
                message = activity.getString(R.string.ha_test_failed, HaTexts.message(activity, api)),
            )
        }
        val states = HaApi.getStates(base, token)
        return if (states.ok) {
            TestOutcome(
                ok = true,
                code = states.code,
                message = activity.getString(R.string.ha_test_ok, HaApi.parseStates(states.body).size),
            )
        } else {
            TestOutcome(
                ok = false,
                code = states.code,
                message = activity.getString(R.string.ha_test_failed, HaTexts.message(activity, states)),
            )
        }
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
            val outcome = runConnectionTest(activity, base, token)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                Toast.makeText(activity, outcome.message, Toast.LENGTH_LONG).show()
                onResult(outcome.message)
            }
        }
    }

    /**
     * Guided first-time setup wizard (URL -> token -> connection test -> button picker -> checklist).
     * Every step offers "Skip" to mark [HaConfig.setupWizardDismissed] and exit.
     */
    fun startSetupWizard(activity: Activity, onDone: () -> Unit) {
        runWizardStep(activity, HaSetupStep.URL, lastTestOk = null, onDone = onDone)
    }

    private fun dismissWizard(activity: Activity, onDone: () -> Unit) {
        HaConfig(activity).setupWizardDismissed = true
        onDone()
    }

    private fun runWizardStep(
        activity: Activity,
        step: HaSetupStep,
        lastTestOk: Boolean?,
        onDone: () -> Unit,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val config = HaConfig(activity)
        when (step) {
            HaSetupStep.URL -> {
                val input = EditText(activity).apply {
                    setText(config.url)
                    setSelection(text.length)
                    setSingleLine(true)
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    hint = HaConfig.DEFAULT_URL
                }
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.ha_wizard_step_url)
                    .setView(wrap(activity, input))
                    .setPositiveButton(R.string.ha_wizard_next) { _, _ ->
                        val n = HaConfig.normalizeUrl(input.text.toString())
                        if (n == null) {
                            Toast.makeText(activity, R.string.ha_url_invalid, Toast.LENGTH_SHORT).show()
                            runWizardStep(activity, HaSetupStep.URL, lastTestOk, onDone)
                        } else {
                            config.url = n
                            runWizardStep(activity, HaSetupWizard.next(HaSetupStep.URL), lastTestOk, onDone)
                        }
                    }
                    .setNeutralButton(R.string.ha_wizard_skip) { _, _ -> dismissWizard(activity, onDone) }
                    .setNegativeButton(R.string.ha_cancel) { _, _ -> onDone() }
                    .show()
            }
            HaSetupStep.TOKEN -> {
                val input = EditText(activity).apply {
                    hint = activity.getString(
                        if (config.hasToken) R.string.ha_token_hint_replace else R.string.ha_token_hint_paste,
                    )
                    setSingleLine(true)
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE or
                        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.ha_wizard_step_token)
                    .setView(wrap(activity, input))
                    .setPositiveButton(R.string.ha_wizard_next) { _, _ ->
                        val t = input.text.toString().trim()
                        if (t.isNotEmpty()) config.token = t
                        if (!config.hasToken) {
                            Toast.makeText(activity, R.string.ha_test_no_token, Toast.LENGTH_SHORT).show()
                            runWizardStep(activity, HaSetupStep.TOKEN, lastTestOk, onDone)
                        } else {
                            runWizardStep(activity, HaSetupWizard.next(HaSetupStep.TOKEN), lastTestOk, onDone)
                        }
                    }
                    .setNeutralButton(R.string.ha_wizard_skip) { _, _ -> dismissWizard(activity, onDone) }
                    .setNegativeButton(R.string.ha_cancel) { _, _ -> onDone() }
                    .show()
            }
            HaSetupStep.TEST -> {
                if (!config.hasToken) {
                    val back = HaSetupWizard.next(HaSetupStep.TEST, testOk = false, testHttpCode = 401)
                    runWizardStep(activity, back, false, onDone)
                    return
                }
                val base = config.url
                val token = config.token
                Toast.makeText(activity, R.string.ha_test_running, Toast.LENGTH_SHORT).show()
                io.execute {
                    val outcome = runConnectionTest(activity, base, token)
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        val nextStep = HaSetupWizard.next(HaSetupStep.TEST, outcome.ok, outcome.code)
                        val positiveLabel = if (outcome.ok) R.string.ha_wizard_next else R.string.ha_wizard_fix
                        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(R.string.ha_wizard_step_test)
                            .setMessage(outcome.message)
                            .setPositiveButton(positiveLabel) { _, _ ->
                                runWizardStep(activity, nextStep, outcome.ok, onDone)
                            }
                            .setNeutralButton(R.string.ha_wizard_skip) { _, _ -> dismissWizard(activity, onDone) }
                            .setNegativeButton(R.string.ha_cancel) { _, _ -> onDone() }
                            .show()
                    }
                }
            }
            HaSetupStep.BUTTONS -> {
                if (!config.hasToken) {
                    runWizardStep(activity, HaSetupWizard.next(HaSetupStep.BUTTONS), lastTestOk, onDone)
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
                            Toast.makeText(
                                activity,
                                activity.getString(R.string.ha_test_failed, HaTexts.message(activity, res)),
                                Toast.LENGTH_LONG,
                            ).show()
                            runWizardStep(activity, HaSetupWizard.next(HaSetupStep.BUTTONS), lastTestOk, onDone)
                            return@runOnUiThread
                        }
                        val current = HaDashboardConfig.load(activity)
                        val choices = HaButtonPicker.choices(HaApi.parseStates(res.body), current.buttons)
                        if (choices.isEmpty()) {
                            Toast.makeText(activity, R.string.ha_picker_empty, Toast.LENGTH_LONG).show()
                            runWizardStep(activity, HaSetupWizard.next(HaSetupStep.BUTTONS), lastTestOk, onDone)
                            return@runOnUiThread
                        }
                        showPicker(
                            activity = activity,
                            current = current,
                            choices = choices,
                            onSaved = {
                                runWizardStep(activity, HaSetupWizard.next(HaSetupStep.BUTTONS), lastTestOk, onDone)
                            },
                            onSkip = { dismissWizard(activity, onDone) },
                            onCancel = onDone,
                        )
                    }
                }
            }
            HaSetupStep.DONE -> {
                val dash = HaDashboardConfig.load(activity)
                val items = HaSetupWizard.checklist(
                    urlIsDefault = config.url == HaConfig.DEFAULT_URL,
                    hasToken = config.hasToken,
                    lastTestOk = lastTestOk,
                    buttonCount = dash.buttons.size,
                )
                val summary = items.joinToString("\n") { item ->
                    val mark = if (item.ok) "✓ " else "✗ "
                    mark + wizardCheckLabel(activity, item.key)
                }
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.ha_wizard_done_title)
                    .setMessage(summary)
                    .setPositiveButton(android.R.string.ok) { _, _ -> onDone() }
                    .setNeutralButton(R.string.ha_wizard_skip) { _, _ -> dismissWizard(activity, onDone) }
                    .show()
            }
        }
    }

    private fun wizardCheckLabel(activity: Activity, key: String): String = when (key) {
        "url" -> activity.getString(R.string.ha_wizard_check_url)
        "token" -> activity.getString(R.string.ha_wizard_check_token)
        "connection" -> activity.getString(R.string.ha_wizard_check_connection)
        "buttons" -> activity.getString(R.string.ha_wizard_check_buttons)
        else -> key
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
        onSkip: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null,
    ) {
        val checked = BooleanArray(choices.size) { choices[it].checked }
        val items = choices.map { it.name + "  (" + it.entityId + ")" }.toTypedArray()
        val builder = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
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
            .setNegativeButton(R.string.ha_cancel) { _, _ -> onCancel?.invoke() }
        if (onSkip != null) {
            builder.setNeutralButton(R.string.ha_wizard_skip) { _, _ -> onSkip() }
        }
        builder.show()
    }

    const val REQ_EXPORT_DASHBOARD = 0x4841
    const val REQ_IMPORT_DASHBOARD = 0x4842

    /** Opens the system document creator to export dashboard.json (never includes the HA token). */
    fun startExportDashboard(activity: Activity) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, HaConfigTransfer.EXPORT_FILENAME)
        }
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQ_EXPORT_DASHBOARD)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.ha_file_picker_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens the system document picker to import and validate a dashboard.json file. */
    fun startImportDashboard(activity: Activity) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQ_IMPORT_DASHBOARD)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.ha_file_picker_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    /** Handles SAF results for dashboard export/import. Returns true when [requestCode] was ours. */
    fun handleTransferResult(
        activity: Activity,
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
        onImported: () -> Unit,
    ): Boolean {
        if (requestCode != REQ_EXPORT_DASHBOARD && requestCode != REQ_IMPORT_DASHBOARD) return false
        val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
        if (uri == null) return true
        if (requestCode == REQ_EXPORT_DASHBOARD) {
            io.execute {
                val ok = runCatching {
                    val json = HaConfigTransfer.exportFromFile(HaDashboardConfig.file(activity))
                    activity.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                        true
                    } ?: false
                }.getOrDefault(false)
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val msg = if (ok) R.string.ha_export_ok else R.string.ha_export_failed
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            }
            return true
        }
        io.execute {
            val raw = runCatching {
                activity.contentResolver.openInputStream(uri)?.use { input ->
                    val limit = HaConfigTransfer.MAX_IMPORT_BYTES + 1
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val n = input.read(chunk)
                        if (n <= 0) break
                        buf.write(chunk, 0, n)
                        total += n
                        if (total > limit) break
                    }
                    buf.toString(Charsets.UTF_8.name())
                }
            }.getOrNull()
            if (raw == null) {
                showImportError(activity, activity.getString(R.string.ha_import_err_read))
                return@execute
            }
            val result = HaConfigTransfer.validateAndSanitize(raw)
            if (!result.ok) {
                showImportError(activity, formatImportError(activity, result))
                return@execute
            }
            val saved = HaConfigTransfer.writeImported(HaDashboardConfig.file(activity), result.sanitizedJson)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (!saved) {
                    showImportErrorDialog(activity, activity.getString(R.string.ha_import_err_save))
                    return@runOnUiThread
                }
                HaDashboardReload.request()
                onImported()
                Toast.makeText(
                    activity,
                    activity.getString(R.string.ha_import_ok, result.config.buttons.size, result.config.appliances.size),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        return true
    }

    private fun formatImportError(activity: Activity, result: HaConfigImportResult): String = when (result.error) {
        HaImportError.EMPTY -> activity.getString(R.string.ha_import_err_empty)
        HaImportError.TOO_LARGE -> activity.getString(R.string.ha_import_err_too_large)
        HaImportError.NOT_OBJECT -> activity.getString(R.string.ha_import_err_not_object)
        HaImportError.UNKNOWN_CONFIG -> activity.getString(R.string.ha_import_err_unknown)
        HaImportError.INVALID_SCHEMA -> activity.getString(R.string.ha_import_err_schema, result.detail)
        HaImportError.INVALID_JSON -> activity.getString(R.string.ha_import_err_invalid_json, result.detail)
        HaImportError.NONE -> ""
    }

    private fun showImportError(activity: Activity, message: String) {
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            showImportErrorDialog(activity, message)
        }
    }

    private fun showImportErrorDialog(activity: Activity, message: String) {
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_import_failed_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun wrap(activity: Activity, input: EditText) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18 * activity.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0)
        addView(input)
    }
}
