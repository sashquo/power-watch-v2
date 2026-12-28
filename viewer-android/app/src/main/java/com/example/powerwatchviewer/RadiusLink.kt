package com.example.powerwatchviewer

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import com.garmin.monkeybrains.serialization.Serializer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale

internal fun isRadiusWatch(name: String?): Boolean {
    if (name == null) return false
    val normalized = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
    return Regex("\\bfenix\\s*8\\b").containsMatchIn(normalized.lowercase(Locale.ROOT))
}

internal data class RadiusLinkResult(val status: String, val accepted: RadiusUpdate? = null)

private const val RADIUS_APP_ID = "f38317848c2541e5a22c2c48fd4cfa51"
private const val MAX_MESSAGE_BYTES = 16_384

internal suspend fun sendRadiusUpdate(
    context: Context,
    update: RadiusUpdate,
    authorize: (Int?, () -> Unit) -> Boolean
): RadiusLinkResult {
    val candidate = if (Serializer.serialize(update.payload).size <= MAX_MESSAGE_BYTES) update
        else update.readingOnly() ?: return RadiusLinkResult("Графік завеликий для Garmin")
    return withContext(Dispatchers.Main.immediate) {
        val handler = Handler(Looper.getMainLooper())
        val done = CompletableDeferred<RadiusLinkResult>()
        val sdk = ConnectIQ.getInstance(context, ConnectIQ.IQConnectType.WIRELESS)

        fun finish(status: String, accepted: RadiusUpdate? = null) {
            done.complete(RadiusLinkResult(status, accepted))
        }

        fun onMain(action: () -> Unit) {
            handler.post { if (done.isActive) action() }
        }

        fun findRadius(device: IQDevice) {
            sdk.getApplicationInfo(RADIUS_APP_ID, device, object : ConnectIQ.IQApplicationInfoListener {
                override fun onApplicationNotInstalled(applicationId: String?) {
                    finish("Radius не знайдено")
                }

                override fun onApplicationInfoReceived(app: IQApp?) = onMain {
                    if (app?.status != IQApp.IQAppStatus.INSTALLED ||
                        !RADIUS_APP_ID.equals(app.applicationId?.replace("-", ""), ignoreCase = true)
                    ) {
                        finish("Radius недоступний")
                        return@onMain
                    }
                    try {
                        val allowed = authorize(app.version().takeIf { it > 0 }) {
                            val fresh = candidate.current(java.time.Instant.now())
                            if (fresh == null) {
                                finish("Дані застаріли. Онови Viewer")
                            } else sdk.sendMessage(device, app, fresh.payload) { _, _, status ->
                                if (status == ConnectIQ.IQMessageStatus.SUCCESS) finish("", fresh)
                                else finish("Garmin Connect не прийняв дані")
                            }
                        }
                        if (!allowed) finish("Передавання вже неактуальне")
                    } catch (_: Exception) {
                        finish("Не вдалося передати дані")
                    }
                }
            })
        }

        try {
            sdk.initialize(context, false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() = onMain {
                    try {
                        val watches = sdk.connectedDevices.orEmpty().filter { isRadiusWatch(it.friendlyName) }
                        when (watches.size) {
                            0 -> finish("Немає під’єднаного fēnix 8")
                            1 -> findRadius(watches.single())
                            else -> finish("Під’єднано кілька fēnix 8")
                        }
                    } catch (_: Exception) {
                        finish("Немає зв’язку з Garmin Connect")
                    }
                }

                override fun onInitializeError(reason: ConnectIQ.IQSdkErrorStatus?) {
                    finish("Перевір Garmin Connect")
                }

                override fun onSdkShutDown() {
                    finish("Зв’язок із Garmin завершено")
                }
            })
            withTimeoutOrNull(20_000) { done.await() } ?: RadiusLinkResult("Garmin Connect не відповів")
        } finally {
            done.cancel()
            runCatching { sdk.shutdown(context) }
        }
    }
}
