package com.example.powerwatch

import android.app.AlertDialog
import android.content.pm.PackageManager
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

internal class EcoFlowSetup(
    private val activity: MainActivity,
    private val onChange: () -> Unit
) {
    private val prefs = Settings.prefs(activity)
    private val ble = EcoFlowBle(activity)
    private val view = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (20 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding / 2, padding, 0)
    }
    private val message = TextView(activity).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val confirm = action("Зчитати заряд") { start(once = true) }
    private val toggle = action("") { toggleMonitoring() }
    private val candidates = LinkedHashMap<String, EcoFlowBle.Candidate>()
    private var picker: AlertDialog? = null
    private var dialog: AlertDialog? = null
    private var scanning = false

    fun show() {
        view.addView(message)
        view.addView(action("Знайти станцію") { withPermission(::scan) })
        view.addView(confirm)
        view.addView(toggle)
        view.addView(action("Ключ телеметрії Power Watch") { configureRelay() })
        dialog = AlertDialog.Builder(activity)
            .setTitle("EcoFlow · Bluetooth")
            .setView(ScrollView(activity).apply { addView(view) })
            .setPositiveButton("Закрити", null)
            .create().apply {
                setOnDismissListener {
                    ble.cancel()
                    picker?.dismiss()
                    onChange()
                }
                show()
            }
        render()
    }

    fun refresh() {
        if (dialog?.isShowing == true && !scanning && picker?.isShowing != true) render()
    }

    private fun render() {
        val label = prefs.getString(EcoFlowMonitorService.LABEL, "Станцію ще не вибрано")
        val status = activity.ecoFlowSummary().takeIf { it != label }
        val delivery = prefs.getString(EcoFlowMonitorService.DELIVERY,null)
        val hasStation = prefs.contains(EcoFlowMonitorService.ADDRESS)
        val enabled = prefs.getBoolean(EcoFlowMonitorService.ENABLED,false)
        val details = listOfNotNull(label, status, delivery).joinToString("\n")
        if (message.text.toString() != details) message.text = details
        confirm.isEnabled = hasStation
        toggle.isEnabled = hasStation
        toggle.text = if (enabled) "Зупинити фоновий збір" else "Увімкнути фоновий збір"
    }

    private fun action(label: String, onClick: () -> Unit) = Button(activity).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private fun withPermission(action: () -> Unit) {
        activity.withEcoFlowPermission {
            if (dialog?.isShowing == true) action()
        }
    }

    private fun scan() {
        if (scanning) return
        scanning = true
        candidates.clear()
        message.text = "Шукаємо EcoFlow поруч…"
        ble.scan(onCandidate = { candidates[it.address] = it }) { failure ->
            scanning = false
            if (dialog?.isShowing != true) return@scan
            if (failure != null || candidates.isEmpty()) {
                message.text = failure?.let(::ecoFlowFailureText) ?: "Станцію не знайдено. Перевір, чи вона ввімкнена й поруч."
                prefs.edit().putString(EcoFlowMonitorService.STATUS, message.text.toString()).apply()
                return@scan
            }
            val options = candidates.values.toList()
            picker = AlertDialog.Builder(activity).setTitle("Вибери свою EcoFlow")
                .setItems(options.mapIndexed { index, option -> "${index + 1}. ${option.name}" }.toTypedArray()) { _, index ->
                    val choice = options[index]
                    val sameDevice = choice.address == prefs.getString(EcoFlowMonitorService.ADDRESS,null)
                    if (!sameDevice) EcoFlowMonitorService.stop(activity)
                    val edit = prefs.edit().putString(EcoFlowMonitorService.LABEL, choice.name)
                        .putString(EcoFlowMonitorService.ADDRESS, choice.address)
                        .putString(EcoFlowMonitorService.STATUS, "Станцію вибрано")
                    if (!sameDevice) {
                        edit.putLong(EcoFlowMonitorService.SELECTION, EcoFlowRelay.selectionRevision(activity) + 1)
                            .putBoolean(EcoFlowMonitorService.ENABLED, false)
                            .remove(EcoFlowMonitorService.PERCENT).remove(EcoFlowMonitorService.OBSERVED)
                            .putString(EcoFlowMonitorService.DELIVERY, "Для надсилання підтвердь джерело й ключ станції.")
                    }
                    edit.apply()
                    render()
                    start(once = true)
                    onChange()
                }.setNegativeButton("Скасувати",null).show()
        }
    }

    private fun start(once: Boolean) = withPermission {
        EcoFlowUploadJob.resume(activity)
        if (!EcoFlowMonitorService.start(activity, once)) {
            if (!once) prefs.edit().putBoolean(EcoFlowMonitorService.ENABLED,false).apply()
        }
        render()
        onChange()
    }

    private fun toggleMonitoring() {
        if (prefs.getBoolean(EcoFlowMonitorService.ENABLED,false)) {
            prefs.edit().putBoolean(EcoFlowMonitorService.ENABLED,false)
                .putString(EcoFlowMonitorService.STATUS,"Фоновий збір зупинено").apply()
            EcoFlowMonitorService.stop(activity)
            render()
            onChange()
        } else withPermission {
            prefs.edit().putBoolean(EcoFlowMonitorService.ENABLED,true).apply()
            start(once = false)
        }
    }

    private fun configureRelay() {
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val source = EditText(activity).apply { hint = "Джерело"; setSingleLine(); setText(EcoFlowRelay.source(activity)) }
        val token = EditText(activity).apply {
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            hint = "Ключ телеметрії"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
        }
        fields.addView(source)
        fields.addView(token)
        AlertDialog.Builder(activity).setTitle("Передача в Power Watch").setView(fields)
            .setNegativeButton("Скасувати", null)
            .setPositiveButton("Зберегти") { _, _ ->
                activity.saveEcoFlowRelay(source.text.toString().trim(), token.text.toString().trim())
                token.text.clear()
            }.show()
    }
}
