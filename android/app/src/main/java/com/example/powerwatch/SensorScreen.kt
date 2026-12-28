package com.example.powerwatch

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

internal data class SensorScreenState(
    val monitoringEnabled: Boolean = false,
    val monitoringActive: Boolean = false,
    val power: String = "UNKNOWN",
    val batteryPercent: Int? = null,
    val network: String = "Невідомо",
    val pending: Int? = null,
    val measuredAt: String = "—",
    val acknowledgedAt: String = "—",
    val lastAttemptAt: String = "—",
    val delivery: String = "",
    val sending: Boolean = false,
    val configured: Boolean = false,
    val powerSource: String = "—",
    val batteryOptimization: String = "—",
    val notificationAccess: String = "—",
    val bootStatus: String = "—",
    val monitoringStatus: String? = null,
    val gridSensing: Boolean = true,
    val ecoFlowStatus: String = "Станцію ще не вибрано"
)

/** The form keeps the existing key blank until the owner supplies a replacement or imports one. */
internal class SensorScreen(
    context: Context,
    serverUrl: String,
    private val onSend: () -> Unit,
    private val onMonitor: (Boolean) -> Unit,
    private val onSaveConnection: (String, String) -> Unit,
    private val onImport: () -> Unit,
    private val onBatterySettings: () -> Unit,
    private val onGridSensing: (Boolean) -> Unit = {},
    private val onEcoFlow: () -> Unit = {}
) : FrameLayout(context) {
    private val wideText = resources.configuration.fontScale >= 1.3f
    private val display = resources.getFont(R.font.unbounded_semibold)
    private val displayBold = resources.getFont(R.font.unbounded_bold)
    private val mono = resources.getFont(R.font.jetbrains_mono_medium)
    private val atmosphere = Atmosphere(context)
    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        clipToPadding = false
    }
    private val column = vertical()
    private val monitoring = text("", 11f, mono, MUTED)
    private val title = text("", if (wideText) 23f else 28f, displayBold)
    private val powerMark = PowerMark(context)
    private val sensorFacts = text("", 12f, mono, MUTED)
    private val measurement = text("—", 19f, mono)
    private val acknowledgement = text("—", 19f, mono)
    private val queued = text("—", 17f, mono)
    private val sendStatus = text("", 13f, Typeface.DEFAULT, MUTED).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private val send = button("Надіслати зараз", primary = true) { onSend() }
    private val toggleMonitor = button("Увімкнути моніторинг") { onMonitor(!state.monitoringEnabled) }
    private val diagnostics = vertical()
    private val diagnosticsButton = button("Діагностика   +") {
        setExpanded(diagnostics, this, "Діагностика", diagnostics.visibility != VISIBLE)
    }
    private val diagnosticNetwork = text("—", 12f, mono)
    private val diagnosticPower = text("—", 12f, mono)
    private val powerRole = button("Pixel живиться від резерву") { onGridSensing(!state.gridSensing) }
    private val diagnosticAttempt = text("—", 12f, mono)
    private val diagnosticAutoStart = text("—", 12f, mono)
    private val diagnosticBattery = text("—", 12f, mono)
    private val diagnosticNotifications = text("—", 12f, mono)
    private val connection = vertical()
    private val ecoFlowSummary = text("", 12f, mono, MUTED)
    private val connectionButton = button("Підключення   +") {
        setExpanded(connection, this, "Підключення", connection.visibility != VISIBLE)
    }
    private val serverInput = field("https://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
    private val keyInput = field("Ключ сенсора",
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
    private val savedKeyHint = text("Порожнє поле збереже чинний ключ.", 11f, mono, MUTED)
    private val connectionStatus = text("", 13f, Typeface.DEFAULT, MUTED).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private var state = SensorScreenState()
    private var firstRender = true

    init {
        setBackgroundColor(BACKGROUND)
        addView(atmosphere, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scroll.addView(object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxWidth = dp(460)
                val available = MeasureSpec.getSize(widthMeasureSpec)
                val width = minOf(available, maxWidth)
                column.layoutParams.width = width
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        column.isFocusableInTouchMode = true
        column.requestFocus()
        column.setPadding(dp(18), dp(23), dp(18), dp(24))

        buildHero()
        buildDelivery()
        column.append(button("EcoFlow · Bluetooth") { onEcoFlow() }, 20)
        column.append(ecoFlowSummary, 6)
        buildDiagnostics()
        buildConnection(serverUrl)
        applySafeArea()
        renderView(state)
    }

    fun render(state: SensorScreenState) {
        this.state = state
        if (firstRender) {
            firstRender = false
            setExpanded(connection, connectionButton, "Підключення", !state.configured)
        }
        renderView(state)
    }

    fun showConnection(url: String? = null, token: String? = null, message: String? = null) {
        setExpanded(connection, connectionButton, "Підключення", true)
        url?.let(serverInput::setText)
        token?.let(keyInput::setText)
        message?.let { showConnectionMessage(it) }
        post { scroll.smoothScrollTo(0, column.top + connectionButton.top) }
    }

    fun showConnectionMessage(message: String, saved: Boolean = false) {
        if (saved) keyInput.text.clear()
        connectionStatus.visibleText(message)
    }

    private fun buildHero() {
        val hero = horizontal()
        hero.gravity = Gravity.CENTER_VERTICAL
        val details = vertical()
        details.append(monitoring)
        details.append(title, 11)
        details.append(sensorFacts, 10)
        hero.addView(details, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val dial = dp(if (wideText) 68 else 92)
        hero.addView(powerMark, LinearLayout.LayoutParams(dial, dial).apply { marginStart = dp(8) })
        column.append(hero)
    }

    private fun buildDelivery() {
        column.append(text("Передача даних", 14f, display), 25)
        val metrics = if (wideText) vertical() else horizontal()
        val measured = metricCard("Виміряно", measurement)
        val confirmed = metricCard("Підтвердив сервер", acknowledgement)
        if (wideText) {
            metrics.append(measured)
            metrics.append(confirmed, 8)
        } else {
            metrics.addView(measured, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            metrics.addView(confirmed, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(8) })
        }
        column.append(metrics, 12)
        val pendingRow = horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            background = surface(PANEL, LINE, 14)
            setPadding(dp(13), dp(8), dp(13), dp(8))
        }
        pendingRow.addView(text("У черзі", 13f, mono, MUTED), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        pendingRow.addView(queued, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        column.append(pendingRow, 8)
        column.append(send, 15)
        column.append(sendStatus, 10)
        column.append(toggleMonitor, 6)
    }

    private fun buildDiagnostics() {
        diagnostics.background = surface(PANEL, LINE, 15)
        diagnostics.setPadding(dp(13), dp(6), dp(13), dp(10))
        diagnostics.append(diagnosticRow("Мережа", diagnosticNetwork))
        diagnostics.append(diagnosticRow("Джерело живлення", diagnosticPower))
        diagnostics.append(powerRole, 6)
        diagnostics.append(diagnosticRow("Спроба відправки", diagnosticAttempt))
        diagnostics.append(diagnosticRow("Автозапуск", diagnosticAutoStart))
        diagnostics.append(diagnosticRow("Енергозбереження", diagnosticBattery))
        diagnostics.append(diagnosticRow("Сповіщення", diagnosticNotifications))
        diagnostics.append(button("Відкрити параметри батареї") { onBatterySettings() }, 8)
        diagnostics.visibility = GONE
        setExpanded(diagnostics, diagnosticsButton, "Діагностика", false)
        column.append(diagnosticsButton, 14)
        column.append(diagnostics, 6)
    }

    private fun buildConnection(serverUrl: String) {
        keyInput.imeOptions = EditorInfo.IME_ACTION_DONE
        serverInput.imeOptions = EditorInfo.IME_ACTION_NEXT
        serverInput.setText(serverUrl)
        connection.background = surface(PANEL, LINE, 15)
        connection.setPadding(dp(13), dp(10), dp(13), dp(12))
        connection.append(text("Адреса сервера", 12f, mono, MUTED).apply { labelFor = serverInput.id })
        connection.append(serverInput, 5)
        connection.append(text("Ключ сенсора", 12f, mono, MUTED).apply { labelFor = keyInput.id }, 11)
        connection.append(keyInput, 5)
        connection.append(savedKeyHint, 6)
        connection.append(button("Зберегти й перевірити") {
            val keyboard = context.getSystemService(InputMethodManager::class.java)
            keyboard?.hideSoftInputFromWindow(windowToken, 0)
            onSaveConnection(serverInput.text.toString(), keyInput.text.toString())
        }, 11)
        connection.append(button("Імпортувати файл Sensor") { onImport() }, 6)
        connection.append(connectionStatus, 9)
        connection.visibility = GONE
        column.append(connectionButton, 7)
        column.append(connection, 6)
    }

    private fun renderView(value: SensorScreenState) {
        val accent = when (value.power) {
            "POWER_ON" -> AMBER
            "POWER_OFF" -> ICE
            else -> MUTED
        }
        atmosphere.tint = accent
        powerMark.power = value.power
        monitoring.assign(if (!value.gridSensing) "Сигнал міської мережі призупинено" else value.monitoringStatus ?: when {
            value.monitoringActive -> "Моніторинг працює"
            value.monitoringEnabled -> "Моніторинг не підтверджено"
            else -> "Моніторинг зупинено"
        })
        monitoring.setTextColor(if (value.monitoringActive) accent else MUTED)
        title.assign(if (!value.gridSensing) "Резервне живлення" else when (value.power) {
            "POWER_ON" -> "Живлення є"
            "POWER_OFF" -> "Живлення немає"
            else -> "Стан невідомий"
        })
        title.setTextColor(accent)
        val battery = value.batteryPercent?.let { " · Батарея $it%" }.orEmpty()
        sensorFacts.assign(value.network + battery)
        measurement.assign(value.measuredAt)
        acknowledgement.assign(value.acknowledgedAt)
        queued.assign(value.pending?.toString() ?: "—")
        queued.setTextColor(if ((value.pending ?: 0) > 0) AMBER else INK)
        diagnosticNetwork.assign(value.network)
        diagnosticPower.assign(value.powerSource)
        powerRole.assign(if (value.gridSensing) "Pixel живиться від резерву" else "Pixel живиться від міської лінії")
        ecoFlowSummary.assign(value.ecoFlowStatus)
        diagnosticAttempt.assign(value.lastAttemptAt)
        diagnosticAutoStart.assign(value.bootStatus)
        diagnosticBattery.assign(value.batteryOptimization)
        diagnosticNotifications.assign(value.notificationAccess)
        send.assign(if (value.sending) "Надсилання…" else "Надіслати зараз")
        val canSend = value.gridSensing && !value.sending
        if (send.isEnabled != canSend || send.tag != accent) {
            send.isEnabled = canSend
            send.tag = accent
            send.background = ripple(if (!canSend) PANEL else accent, accent, 15)
            send.setTextColor(if (!canSend) INK else BACKGROUND)
        }
        sendStatus.visibleText(if (value.gridSensing) value.delivery else "Зарядка Pixel не є сигналом міської мережі.")
        toggleMonitor.assign(if (value.monitoringEnabled) "Зупинити моніторинг" else "Увімкнути моніторинг")
        savedKeyHint.visibility = if (value.configured) VISIBLE else GONE
    }

    private fun applySafeArea() {
        setOnApplyWindowInsetsListener { _, insets ->
            val insetLeft: Int
            val insetTop: Int
            val insetRight: Int
            val insetBottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                insetLeft = safe.left
                insetTop = safe.top
                insetRight = safe.right
                insetBottom = safe.bottom
            } else {
                @Suppress("DEPRECATION")
                insetLeft = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                insetTop = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                insetRight = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                insetBottom = insets.systemWindowInsetBottom
            }
            scroll.setPadding(insetLeft, insetTop, insetRight, insetBottom)
            insets
        }
    }

    private fun setExpanded(body: View, control: Button, title: String, expanded: Boolean) {
        body.visibility = if (expanded) VISIBLE else GONE
        control.assign(title + if (expanded) "   −" else "   +")
        control.contentDescription = title
        if (Build.VERSION.SDK_INT >= 30) control.stateDescription = if (expanded) "Розгорнуто" else "Згорнуто"
    }

    private fun metricCard(label: String, value: TextView) = vertical().apply {
        background = surface(PANEL, LINE, 15)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        append(text(label, 11f, mono, MUTED))
        append(value, 7)
    }

    private fun diagnosticRow(label: String, value: TextView): LinearLayout {
        val row = if (wideText) vertical() else horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        row.minimumHeight = dp(39)
        row.setPadding(0, dp(5), 0, dp(5))
        val name = text(label, 12f, Typeface.DEFAULT, MUTED)
        if (wideText) {
            row.append(name)
            row.append(value, 3)
        } else {
            row.addView(name, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, .45f))
            row.addView(value, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, .55f).apply { marginStart = dp(9) })
        }
        return row
    }

    private fun field(hint: String, type: Int) = EditText(context).apply {
        id = View.generateViewId()
        setSingleLine(true)
        inputType = type
        typeface = mono
        this.hint = hint
        setTextColor(INK)
        setHintTextColor(MUTED)
        textSize = 13f
        minimumHeight = dp(48)
        background = surface(BACKGROUND, LINE, 10)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
    }

    private fun button(label: String, primary: Boolean = false, activate: Button.() -> Unit) = Button(context).apply {
        text = label
        typeface = if (primary) this@SensorScreen.display else mono
        textSize = if (primary) 13f else 12f
        setAllCaps(false)
        setTextColor(INK)
        minimumHeight = dp(if (primary) 52 else 48)
        minHeight = minimumHeight
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        stateListAnimator = null
        backgroundTintList = null
        background = ripple(PANEL, LINE, 13)
        setOnClickListener { activate() }
    }

    private fun text(label: String, size: Float, font: Typeface, color: Int = INK) = TextView(context).apply {
        text = label
        typeface = font
        textSize = size
        setTextColor(color)
        includeFontPadding = false
    }

    private fun LinearLayout.append(item: View, margin: Int = 0) {
        addView(item, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(margin)
        })
    }

    private fun TextView.assign(value: String) {
        if (text.toString() != value) text = value
    }

    private fun TextView.visibleText(value: String) {
        visibility = if (value.isBlank()) GONE else VISIBLE
        assign(value)
    }

    private fun vertical() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun horizontal() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun surface(fill: Int, edge: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1), edge)
        cornerRadius = dp(radius).toFloat()
    }

    private fun ripple(fill: Int, edge: Int, radius: Int) =
        RippleDrawable(ColorStateList.valueOf(0x35FFFFFF), surface(fill, edge, radius), null)
}

private val BACKGROUND = Color.rgb(6, 7, 10)
private val INK = Color.rgb(236, 232, 225)
private val MUTED = Color.rgb(165, 172, 181)
private val PANEL = Color.rgb(15, 18, 24)
private val LINE = Color.rgb(43, 47, 56)
private val AMBER = Color.rgb(255, 178, 62)
private val ICE = Color.rgb(111, 211, 255)

private fun faded(color: Int, alpha: Int) =
    Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

/** Subtle static bands inherit the outlet state color, like the Viewer backdrop. */
private class Atmosphere(context: Context) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = RectF()
    var tint: Int = MUTED
        set(value) {
            if (field != value) {
                field = value
                updateGlow()
                invalidate()
            }
        }
    private var glow: Shader? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGlow()
    }

    private fun updateGlow() {
        if (width <= 0) return
        glow = RadialGradient(width * .78f, 0f, width * .75f, faded(tint, 45), faded(tint, 0), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        ink.style = Paint.Style.FILL
        ink.shader = glow
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), ink)
        ink.shader = null
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = resources.displayMetrics.density
        val scale = width.toFloat()
        repeat(6) { index ->
            val shift = scale * .08f * index
            ink.color = faded(tint, 21 - index * 2)
            arc.set(-scale * .44f - shift, -scale * 1.04f - shift,
                scale * 1.63f + shift, scale * .42f + shift)
            canvas.drawArc(arc, 30f, 142f, false, ink)
        }
    }
}

private class PowerMark(context: Context) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val bolt = Path()
    var power: String = "UNKNOWN"
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val unit = minOf(width, height) / 100f
        if (unit == 0f) return
        val color = when (power) {
            "POWER_ON" -> AMBER
            "POWER_OFF" -> ICE
            else -> MUTED
        }
        canvas.save()
        canvas.translate((width - unit * 100f) / 2f, (height - unit * 100f) / 2f)
        canvas.scale(unit, unit)
        ink.style = Paint.Style.FILL
        ink.color = faded(color, 15)
        canvas.drawCircle(50f, 50f, 36f, ink)
        ink.style = Paint.Style.STROKE
        ink.color = faded(color, 80)
        ink.strokeWidth = 1f
        canvas.drawCircle(50f, 50f, 37f, ink)
        canvas.drawCircle(50f, 50f, 46f, ink)
        ink.color = color
        ink.strokeWidth = 2.3f
        bounds.set(4f, 4f, 96f, 96f)
        canvas.drawArc(bounds, -137f, 84f, false, ink)
        ink.strokeWidth = 2.1f
        ink.strokeCap = Paint.Cap.ROUND
        if (power == "UNKNOWN") {
            canvas.drawLine(42f, 50f, 58f, 50f, ink)
        } else {
            bolt.rewind()
            bolt.moveTo(53f, 33f)
            bolt.lineTo(37f, 53f)
            bolt.lineTo(48f, 53f)
            bolt.lineTo(44f, 67f)
            bolt.lineTo(63f, 46f)
            bolt.lineTo(51f, 46f)
            bolt.close()
            ink.style = if (power == "POWER_ON") Paint.Style.FILL else Paint.Style.STROKE
            canvas.drawPath(bolt, ink)
            if (power == "POWER_OFF") canvas.drawLine(35f, 63f, 65f, 36f, ink)
        }
        canvas.restore()
    }
}
