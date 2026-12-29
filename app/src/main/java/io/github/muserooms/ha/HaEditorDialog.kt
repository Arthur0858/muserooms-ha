package io.github.muserooms.ha

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import io.github.muserooms.R

/**
 * In-app visual dashboard editor built programmatically with [AlertDialog] and [ScrollView].
 * Lets users add, edit, reorder, and remove buttons, appliances, and room order/aliases with
 * live preview, bounded undo, validation, and unknown-field-preserving atomic save.
 */
object HaEditorDialog {
    private const val TAG = "HaEditorDialog"
    private const val TAB_BUTTONS = 0
    private const val TAB_APPLIANCES = 1
    private const val TAB_ROOMS = 2

    fun open(activity: Activity, states: Map<String, HaEntity>, onSaved: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val file = HaDashboardConfig.file(activity)
        val existingRaw = if (file.isFile) {
            try {
                file.readText(Charsets.UTF_8)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read existing dashboard.json: ${e.javaClass.simpleName}")
                null
            }
        } else {
            null
        }
        val initial = if (existingRaw != null) HaDashboardConfig.parse(existingRaw) else HaDashboardConfig.EMPTY
        val editor = HaDashboardEditor(initial)
        var currentTab = TAB_BUTTONS

        fun dp(v: Int): Int =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()

        fun pillBg(color: Int, radiusDp: Float = 8f): GradientDrawable = GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * activity.resources.displayMetrics.density
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(6))
        }

        // Preview header + live preview text
        val previewBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg(0x22FFFFFF, 8f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        previewBox.addView(TextView(activity).apply {
            text = activity.getString(R.string.ha_editor_preview_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFB4C1DF.toInt())
            typeface = Typeface.DEFAULT_BOLD
        })
        val previewText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, 0)
        }
        previewBox.addView(previewText)
        root.addView(previewBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        // Validation error banner (hidden unless validation fails)
        val errorBanner = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(0xFFFFB4A8.toInt())
            background = pillBg(0x44B71C1C, 6f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        root.addView(errorBanner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        // Tab switcher row
        val tabRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val tabLabels = listOf(
            R.string.ha_editor_tab_buttons,
            R.string.ha_editor_tab_appliances,
            R.string.ha_editor_tab_rooms,
        )
        val tabViews = mutableListOf<TextView>()

        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(activity).apply {
            addView(listContainer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        var dialogRef: AlertDialog? = null

        fun refresh() {
            errorBanner.visibility = View.GONE
            val lines = editor.previewLines(states)
            previewText.text = if (lines.isEmpty()) {
                activity.getString(R.string.ha_editor_preview_empty)
            } else {
                lines.joinToString("\n")
            }

            tabViews.forEachIndexed { idx, tv ->
                val active = idx == currentTab
                tv.background = pillBg(if (active) 0xFF1A6EF0.toInt() else 0x22FFFFFF, 8f)
                tv.setTextColor(if (active) Color.WHITE else 0xFFB4C1DF.toInt())
            }

            dialogRef?.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = editor.canUndo

            listContainer.removeAllViews()
            when (currentTab) {
                TAB_BUTTONS -> renderButtonsTab(activity, editor, states, listContainer, ::dp, ::pillBg, ::refresh)
                TAB_APPLIANCES -> renderAppliancesTab(activity, editor, states, listContainer, ::dp, ::pillBg, ::refresh)
                TAB_ROOMS -> renderRoomsTab(activity, editor, states, listContainer, ::dp, ::pillBg, ::refresh)
            }
        }

        tabLabels.forEachIndexed { idx, resId ->
            val tv = TextView(activity).apply {
                text = activity.getString(resId)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    if (currentTab != idx) {
                        currentTab = idx
                        refresh()
                    }
                }
            }
            tabViews += tv
            tabRow.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            })
        }
        root.addView(tabRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, dp(260)))

        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_title)
            .setView(root)
            .setPositiveButton(R.string.ha_save, null)
            .setNeutralButton(R.string.ha_editor_undo, null)
            .setNegativeButton(R.string.ha_cancel, null)
            .setCancelable(false)
            .create()
        dialogRef = dialog
        dialog.show()
        refresh()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val issues = editor.validate()
            if (issues.isNotEmpty()) {
                errorBanner.text = issues.joinToString("\n") { "• " + describeIssue(activity, it) }
                errorBanner.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val json = editor.toJson(existingRaw)
            val saved = HaConfigTransfer.writeImported(file, json)
            if (saved) {
                HaDashboardReload.request()
                Toast.makeText(activity, R.string.ha_editor_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                onSaved()
            } else {
                Toast.makeText(activity, R.string.ha_editor_save_failed, Toast.LENGTH_LONG).show()
            }
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            if (editor.undo()) {
                refresh()
            }
        }

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            if (!editor.dirty) {
                dialog.dismiss()
                return@setOnClickListener
            }
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.ha_editor_discard_title)
                .setMessage(R.string.ha_editor_discard_message)
                .setPositiveButton(R.string.ha_editor_discard_confirm) { _, _ -> dialog.dismiss() }
                .setNegativeButton(R.string.ha_cancel, null)
                .show()
        }
    }

    private fun renderButtonsTab(
        activity: Activity,
        editor: HaDashboardEditor,
        states: Map<String, HaEntity>,
        container: LinearLayout,
        dp: (Int) -> Int,
        pillBg: (Int, Float) -> GradientDrawable,
        onChanged: () -> Unit,
    ) {
        val list = editor.config.buttons
        if (list.isEmpty()) {
            container.addView(emptyHint(activity, R.string.ha_editor_empty_buttons, dp))
        } else {
            list.forEachIndexed { i, b ->
                val sub = if (b.action == "auto") b.entityId else "${b.entityId} (${b.action})"
                container.addView(
                    itemRow(
                        activity = activity,
                        title = b.label,
                        subtitle = sub,
                        canUp = i > 0,
                        canDown = i < list.lastIndex,
                        showDelete = true,
                        dp = dp,
                        pillBg = pillBg,
                        onUp = { if (editor.moveButton(i, i - 1)) onChanged() },
                        onDown = { if (editor.moveButton(i, i + 1)) onChanged() },
                        onEdit = { showEditButtonDialog(activity, editor, i, b, dp, onChanged) },
                        onDelete = { if (editor.removeButton(i)) onChanged() },
                    ),
                )
            }
        }
        container.addView(addRowButton(activity, dp, pillBg) {
            showAddButtonPicker(activity, editor, states, dp, onChanged)
        })
    }

    private fun renderAppliancesTab(
        activity: Activity,
        editor: HaDashboardEditor,
        states: Map<String, HaEntity>,
        container: LinearLayout,
        dp: (Int) -> Int,
        pillBg: (Int, Float) -> GradientDrawable,
        onChanged: () -> Unit,
    ) {
        val list = editor.config.appliances
        if (list.isEmpty()) {
            container.addView(emptyHint(activity, R.string.ha_editor_empty_appliances, dp))
        } else {
            list.forEachIndexed { i, a ->
                val sub = if (a.hideWhenIdle) {
                    "${a.entityId} · ${activity.getString(R.string.ha_editor_hide_idle_tag)}"
                } else {
                    a.entityId
                }
                container.addView(
                    itemRow(
                        activity = activity,
                        title = a.label,
                        subtitle = sub,
                        canUp = i > 0,
                        canDown = i < list.lastIndex,
                        showDelete = true,
                        dp = dp,
                        pillBg = pillBg,
                        onUp = { if (editor.moveAppliance(i, i - 1)) onChanged() },
                        onDown = { if (editor.moveAppliance(i, i + 1)) onChanged() },
                        onEdit = { showEditApplianceDialog(activity, editor, i, a, dp, onChanged) },
                        onDelete = { if (editor.removeAppliance(i)) onChanged() },
                    ),
                )
            }
        }
        container.addView(addRowButton(activity, dp, pillBg) {
            showAddAppliancePicker(activity, editor, states, dp, onChanged)
        })
    }

    private fun renderRoomsTab(
        activity: Activity,
        editor: HaDashboardEditor,
        states: Map<String, HaEntity>,
        container: LinearLayout,
        dp: (Int) -> Int,
        pillBg: (Int, Float) -> GradientDrawable,
        onChanged: () -> Unit,
    ) {
        val rooms = editor.roomsFrom(states.values.toList())
        if (rooms.isEmpty()) {
            container.addView(emptyHint(activity, R.string.ha_editor_empty_rooms, dp))
            return
        }
        rooms.forEachIndexed { i, room ->
            val alias = editor.config.roomAliases.entries
                .firstOrNull { it.key.equals(room, ignoreCase = true) }?.value.orEmpty()
            val title = if (alias.isNotEmpty()) alias else room
            val sub = if (alias.isNotEmpty()) room else ""
            container.addView(
                itemRow(
                    activity = activity,
                    title = title,
                    subtitle = sub,
                    canUp = i > 0,
                    canDown = i < rooms.lastIndex,
                    showDelete = false,
                    dp = dp,
                    pillBg = pillBg,
                    onUp = {
                        val next = rooms.toMutableList()
                        val item = next.removeAt(i)
                        next.add(i - 1, item)
                        if (editor.setRoomOrder(next)) onChanged()
                    },
                    onDown = {
                        val next = rooms.toMutableList()
                        val item = next.removeAt(i)
                        next.add(i + 1, item)
                        if (editor.setRoomOrder(next)) onChanged()
                    },
                    onEdit = { showEditRoomAliasDialog(activity, editor, room, alias, dp, onChanged) },
                    onDelete = {},
                ),
            )
        }
    }

    private fun emptyHint(activity: Activity, resId: Int, dp: (Int) -> Int): TextView =
        TextView(activity).apply {
            text = activity.getString(resId)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0x99FFFFFF.toInt())
            setPadding(dp(6), dp(14), dp(6), dp(14))
        }

    private fun addRowButton(
        activity: Activity,
        dp: (Int) -> Int,
        pillBg: (Int, Float) -> GradientDrawable,
        onClick: () -> Unit,
    ): TextView = TextView(activity).apply {
        text = activity.getString(R.string.ha_editor_add)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = pillBg(0x331A6EF0, 8f)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(8)
        }
        setOnClickListener { onClick() }
    }

    private fun itemRow(
        activity: Activity,
        title: String,
        subtitle: String,
        canUp: Boolean,
        canDown: Boolean,
        showDelete: Boolean,
        dp: (Int) -> Int,
        pillBg: (Int, Float) -> GradientDrawable,
        onUp: () -> Unit,
        onDown: () -> Unit,
        onEdit: () -> Unit,
        onDelete: () -> Unit,
    ): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(4), dp(6))
            background = pillBg(0x14FFFFFF, 6f)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(activity).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle.isNotEmpty()) {
            texts.addView(TextView(activity).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(0xFFB4C1DF.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        fun smallBtn(symbol: String, enabled: Boolean, action: () -> Unit): TextView = TextView(activity).apply {
            text = symbol
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (enabled) Color.WHITE else 0x55FFFFFF)
            gravity = Gravity.CENTER
            background = pillBg(0x22FFFFFF, 6f)
            isEnabled = enabled
            setOnClickListener { action() }
        }

        val btnLp = {
            LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(4) }
        }
        row.addView(smallBtn("↑", canUp, onUp), btnLp())
        row.addView(smallBtn("↓", canDown, onDown), btnLp())
        row.addView(smallBtn("✎", true, onEdit), btnLp())
        if (showDelete) {
            row.addView(smallBtn("✕", true, onDelete), btnLp())
        }
        return row
    }

    private fun showAddButtonPicker(
        activity: Activity,
        editor: HaDashboardEditor,
        states: Map<String, HaEntity>,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val choices = HaButtonPicker.choices(states.values.toList(), editor.config.buttons)
        if (choices.isEmpty()) {
            showManualAddButtonDialog(activity, editor, dp, onChanged)
            return
        }
        val labels = (choices.map { "${it.name}  (${it.entityId})" } +
            activity.getString(R.string.ha_editor_manual_entry)).toTypedArray()
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_add_button_title)
            .setItems(labels) { _, which ->
                if (which == choices.size) {
                    showManualAddButtonDialog(activity, editor, dp, onChanged)
                } else {
                    val chosen = choices[which]
                    val ok = editor.addButton(HaButton(label = chosen.name, entityId = chosen.entityId, action = "auto"))
                    if (ok) onChanged()
                    else Toast.makeText(activity, R.string.ha_editor_duplicate, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun showManualAddButtonDialog(
        activity: Activity,
        editor: HaDashboardEditor,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        val entityInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_entity)
            setSingleLine(true)
        }
        val labelInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_label)
            setSingleLine(true)
        }
        box.addView(entityInput)
        box.addView(labelInput)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_add_button_title)
            .setView(box)
            .setPositiveButton(R.string.ha_save) { _, _ ->
                val id = entityInput.text.toString().trim()
                val lbl = labelInput.text.toString().trim().ifEmpty { id.substringAfter('.', "") }
                if (editor.addButton(HaButton(label = lbl, entityId = id, action = "auto"))) {
                    onChanged()
                } else {
                    Toast.makeText(activity, R.string.ha_editor_invalid_input, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun showEditButtonDialog(
        activity: Activity,
        editor: HaDashboardEditor,
        index: Int,
        button: HaButton,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        val labelInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_label)
            setText(button.label)
            setSingleLine(true)
        }
        val spokenInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_spoken)
            setText(button.spoken)
            setSingleLine(true)
        }
        val spokenOffInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_spoken_off)
            setText(button.spokenOff)
            setSingleLine(true)
        }
        val actions = HaDashboardConfig.ALLOWED_ACTIONS.toList()
        val actionLabel = TextView(activity).apply {
            text = activity.getString(R.string.ha_editor_field_action)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFB4C1DF.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        val actionSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, actions)
            setSelection(actions.indexOf(button.action).coerceAtLeast(0))
        }
        val stateEntityInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_state_entity)
            setText(button.stateEntity)
            setSingleLine(true)
        }
        box.addView(labelInput)
        box.addView(spokenInput)
        box.addView(spokenOffInput)
        box.addView(actionLabel)
        box.addView(actionSpinner)
        box.addView(stateEntityInput)

        val scroll = ScrollView(activity).apply { addView(box) }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_edit_button_title)
            .setView(scroll)
            .setPositiveButton(R.string.ha_save) { _, _ ->
                val selectedAction = actions.getOrElse(actionSpinner.selectedItemPosition) { "auto" }
                val ok = editor.updateButton(
                    index = index,
                    label = labelInput.text.toString(),
                    spoken = spokenInput.text.toString(),
                    spokenOff = spokenOffInput.text.toString(),
                    action = selectedAction,
                    stateEntity = stateEntityInput.text.toString(),
                )
                if (ok) onChanged()
                else Toast.makeText(activity, R.string.ha_editor_invalid_input, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun showAddAppliancePicker(
        activity: Activity,
        editor: HaDashboardEditor,
        states: Map<String, HaEntity>,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val candidates = HaDashboardEditor.applianceCandidates(states.values.toList(), editor.config.appliances)
        if (candidates.isEmpty()) {
            showManualAddApplianceDialog(activity, editor, dp, onChanged)
            return
        }
        val labels = (candidates.map { "${it.name}  (${it.entityId})" } +
            activity.getString(R.string.ha_editor_manual_entry)).toTypedArray()
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_add_appliance_title)
            .setItems(labels) { _, which ->
                if (which == candidates.size) {
                    showManualAddApplianceDialog(activity, editor, dp, onChanged)
                } else {
                    val chosen = candidates[which]
                    val ok = editor.addAppliance(HaAppliance(chosen.entityId, chosen.name, hideWhenIdle = false))
                    if (ok) onChanged()
                    else Toast.makeText(activity, R.string.ha_editor_duplicate, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun showManualAddApplianceDialog(
        activity: Activity,
        editor: HaDashboardEditor,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        val entityInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_appliance_entity)
            setSingleLine(true)
        }
        val labelInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_label)
            setSingleLine(true)
        }
        val hideBox = CheckBox(activity).apply {
            text = activity.getString(R.string.ha_editor_field_hide_when_idle)
        }
        box.addView(entityInput)
        box.addView(labelInput)
        box.addView(hideBox)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_add_appliance_title)
            .setView(box)
            .setPositiveButton(R.string.ha_save) { _, _ ->
                val id = entityInput.text.toString().trim()
                val lbl = labelInput.text.toString().trim().ifEmpty { id.substringAfter('.', "") }
                if (editor.addAppliance(HaAppliance(id, lbl, hideBox.isChecked))) {
                    onChanged()
                } else {
                    Toast.makeText(activity, R.string.ha_editor_invalid_input, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun showEditApplianceDialog(
        activity: Activity,
        editor: HaDashboardEditor,
        index: Int,
        appliance: HaAppliance,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        val labelInput = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_label)
            setText(appliance.label)
            setSingleLine(true)
        }
        val hideBox = CheckBox(activity).apply {
            text = activity.getString(R.string.ha_editor_field_hide_when_idle)
            isChecked = appliance.hideWhenIdle
        }
        box.addView(labelInput)
        box.addView(hideBox)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.ha_editor_edit_appliance_title)
            .setView(box)
            .setPositiveButton(R.string.ha_save) { _, _ ->
                if (editor.updateAppliance(index, labelInput.text.toString(), hideBox.isChecked)) {
                    onChanged()
                } else {
                    Toast.makeText(activity, R.string.ha_editor_invalid_input, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun showEditRoomAliasDialog(
        activity: Activity,
        editor: HaDashboardEditor,
        room: String,
        currentAlias: String,
        dp: (Int) -> Int,
        onChanged: () -> Unit,
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.ha_editor_field_room_alias)
            setText(currentAlias)
            setSelection(text.length)
            setSingleLine(true)
        }
        box.addView(input)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(activity.getString(R.string.ha_editor_edit_room_title) + ": " + room)
            .setView(box)
            .setPositiveButton(R.string.ha_save) { _, _ ->
                if (editor.setRoomAlias(room, input.text.toString())) {
                    onChanged()
                }
            }
            .setNegativeButton(R.string.ha_cancel, null)
            .show()
    }

    private fun describeIssue(activity: Activity, code: String): String = when (code) {
        HaDashboardEditor.ERR_DUPLICATE_BUTTON -> activity.getString(R.string.ha_editor_err_duplicate_button)
        HaDashboardEditor.ERR_EMPTY_LABEL -> activity.getString(R.string.ha_editor_err_empty_label)
        HaDashboardEditor.ERR_UNKNOWN_ENTITY_DOMAIN -> activity.getString(R.string.ha_editor_err_unknown_domain)
        HaDashboardEditor.ERR_INVALID_ACTION -> activity.getString(R.string.ha_editor_err_invalid_action)
        HaDashboardEditor.ERR_INVALID_ENTITY_ID -> activity.getString(R.string.ha_editor_err_invalid_entity_id)
        HaDashboardEditor.ERR_DUPLICATE_APPLIANCE -> activity.getString(R.string.ha_editor_err_duplicate_appliance)
        else -> code
    }
}
