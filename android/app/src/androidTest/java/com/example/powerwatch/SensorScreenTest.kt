package com.example.powerwatch

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class SensorScreenTest {
    @Test fun showsDistinctTimesAndAllowsManualSendWithoutInternet() = onMain { context ->
        var sends = 0
        val screen = fixture(context, send = { sends++ })
        val offline = SensorScreenState(
            monitoringEnabled = true,
            monitoringActive = true,
            power = "POWER_OFF",
            batteryPercent = 67,
            pending = 3,
            network = "Немає мережі",
            measuredAt = "21:04",
            acknowledgedAt = "20:59",
            configured = true
        )
        screen.render(offline)
        val labels = screen.textLabels()
        assertTrue(labels.containsAll(listOf("Живлення немає", "Виміряно", "21:04", "Підтвердив сервер", "20:59", "У черзі", "3")))
        val send = screen.buttonByText("Надіслати зараз")
        assertTrue(send.isEnabled)
        send.performClick()
        assertEquals(1, sends)

        screen.render(offline.copy(sending = true, delivery = "Перевіряємо доставку"))
        assertFalse(screen.buttonByText("Надсилання…").isEnabled)
        screen.render(offline.copy(delivery = "Збережено в черзі. Надішлемо, коли з’явиться мережа."))
        assertTrue(screen.buttonByText("Надіслати зараз").isEnabled)
        assertTrue(screen.textLabels().any { it.startsWith("Збережено в черзі") })
    }

    @Test fun connectionAndDiagnosticsDoNotExposeTheStoredKey() = onMain { context ->
        val width = (320 * context.resources.displayMetrics.density).roundToInt()
        var saved: Pair<String, String>? = null
        val screen = fixture(context, save = { url, key -> saved = url to key })
        screen.render(SensorScreenState(
            configured = true,
            network = "Wi-Fi · немає підтвердження інтернету",
            powerSource = "USB",
            bootStatus = "Автозапуск увімкнено"
        ))
        val connection = screen.views().filterIsInstance<Button>().single { it.contentDescription == "Підключення" }
        val diagnostics = screen.views().filterIsInstance<Button>().single { it.contentDescription == "Діагностика" }
        val key = screen.views().filterIsInstance<EditText>().single { it.hint == "Ключ сенсора" }
        assertFalse(key.visibleIn(screen))
        diagnostics.performClick()
        assertTrue(screen.textLabels().containsAll(listOf("Мережа", "Wi-Fi · немає підтвердження інтернету", "USB", "Автозапуск увімкнено")))
        assertFalse(key.visibleIn(screen))

        connection.performClick()
        screen.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(width * 2, View.MeasureSpec.EXACTLY))
        screen.layout(0, 0, width, width * 2)
        assertTrue(key.visibleIn(screen))
        assertTrue(key.width in 1..width)
        assertTrue(key.text.isEmpty())
        screen.buttonByText("Зберегти й перевірити").performClick()
        assertEquals("https://example.invalid" to "", saved)

        screen.showConnection("https://new.example.invalid", "imported-demo-key")
        assertEquals("imported-demo-key", key.text.toString())
        screen.showConnectionMessage("З’єднання підтверджено", saved = true)
        assertTrue(key.text.isEmpty())
    }

    private fun fixture(
        context: Context,
        send: () -> Unit = {},
        save: (String, String) -> Unit = { _, _ -> }
    ) = SensorScreen(context, "https://example.invalid", send, {}, save, {}, {})

    private fun onMain(action: (Context) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { action(instrumentation.targetContext) }
    }

    private fun View.views(): Sequence<View> = sequence {
        yield(this@views)
        if (this@views is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).views())
    }

    private fun View.textLabels(): List<String> =
        views().filterIsInstance<TextView>().filter { it.visibleIn(this) }.map { it.text.toString() }.toList()

    private fun View.visibleIn(root: View): Boolean {
        var target = this
        while (target.visibility == View.VISIBLE) {
            if (target == root) return true
            target = target.parent as? View ?: return false
        }
        return false
    }

    private fun View.buttonByText(text: String): Button =
        views().filterIsInstance<Button>().single { it.text.toString() == text }
}
