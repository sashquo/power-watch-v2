package com.example.powerwatch

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.time.Instant
import java.util.UUID

/**
 * A user-selected station can be queried through the Bluetooth SIG Battery Service
 * when its firmware exposes it. Only the standard Battery Level is read.
 * Call the public methods on the main thread, where all results are delivered.
 */
@SuppressLint("MissingPermission")
class EcoFlowBle(context: Context) {
    data class Candidate(val name: String, val address: String)

    sealed interface BatteryResult {
        data class Level(val percent: Int, val observedAt: Instant) : BatteryResult
        data class Unavailable(val reason: Failure) : BatteryResult
    }

    enum class Failure {
        UNSUPPORTED,
        PERMISSION,
        BLUETOOTH_OFF,
        SCAN_FAILED,
        INVALID_DEVICE,
        CONNECT_FAILED,
        BATTERY_SERVICE_MISSING,
        ACCESS_DENIED,
        READ_FAILED,
        INVALID_VALUE,
        TIMEOUT,
    }

    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var scan: ScanSession? = null
    private var read: ReadSession? = null

    fun scan(onCandidate: (Candidate) -> Unit, onComplete: (Failure?) -> Unit) {
        cancel()
        val adapter = adapter(onComplete) ?: return
        if (!requiredPermissions().all(::hasPermission)) {
            onComplete(Failure.PERMISSION)
            return
        }
        try {
            val scanner = adapter.bluetoothLeScanner
            if (scanner == null) {
                onComplete(Failure.SCAN_FAILED)
                return
            }
            val session = ScanSession(scanner, onCandidate, onComplete)
            scan = session
            scanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                session.callback,
            )
            handler.postDelayed(session.timeout, SCAN_TIMEOUT_MS)
        } catch (_: SecurityException) {
            if (!cancelScan(Failure.PERMISSION, notify = true)) onComplete(Failure.PERMISSION)
        } catch (_: IllegalStateException) {
            if (!cancelScan(Failure.SCAN_FAILED, notify = true)) onComplete(Failure.SCAN_FAILED)
        }
    }

    fun readBattery(address: String, onComplete: (BatteryResult) -> Unit) {
        cancel()
        val adapter = adapter { onComplete(BatteryResult.Unavailable(it)) } ?: return
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            onComplete(BatteryResult.Unavailable(Failure.INVALID_DEVICE))
            return
        }
        val session = ReadSession(onComplete)
        read = session
        try {
            session.gatt = adapter.getRemoteDevice(address)
                .connectGatt(context, false, session.callback, BluetoothDevice.TRANSPORT_LE)
            if (session.gatt == null) {
                finishRead(session, BatteryResult.Unavailable(Failure.CONNECT_FAILED))
                return
            }
            handler.postDelayed(session.timeout, READ_TIMEOUT_MS)
        } catch (_: SecurityException) {
            finishRead(session, BatteryResult.Unavailable(Failure.PERMISSION))
        } catch (_: IllegalArgumentException) {
            finishRead(session, BatteryResult.Unavailable(Failure.INVALID_DEVICE))
        } catch (_: IllegalStateException) {
            finishRead(session, BatteryResult.Unavailable(Failure.CONNECT_FAILED))
        }
    }

    fun cancel() {
        cancelScan(null, notify = false)
        val session = read ?: return
        read = null
        closeRead(session)
    }

    private fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun adapter(onFailure: (Failure) -> Unit): BluetoothAdapter? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            onFailure(Failure.PERMISSION)
            return null
        }
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            onFailure(Failure.UNSUPPORTED)
            return null
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            onFailure(Failure.UNSUPPORTED)
            return null
        }
        try {
            if (adapter.isEnabled) return adapter
            onFailure(Failure.BLUETOOTH_OFF)
        } catch (_: SecurityException) {
            onFailure(Failure.PERMISSION)
        }
        return null
    }

    private inner class ScanSession(
        val scanner: BluetoothLeScanner,
        val onCandidate: (Candidate) -> Unit,
        val onComplete: (Failure?) -> Unit,
    ) {
        val seen = mutableSetOf<String>()
        val timeout = Runnable {
            if (scan === this) cancelScan(null, notify = true)
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                offer(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach(::offer)
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (scan === this@ScanSession) cancelScan(Failure.SCAN_FAILED, notify = true)
                }
            }
        }

        private fun offer(result: ScanResult) {
            if (!result.isConnectable) return
            val advertised = result.scanRecord?.deviceName?.trim().orEmpty()
            if (advertised.isNotEmpty() && !isEcoFlowAdvertisedName(advertised)) return
            handler.post {
                if (scan !== this || seen.size >= MAX_CANDIDATES) return@post
                val candidate = try {
                    val name = advertised.ifEmpty { result.device.name?.trim().orEmpty() }
                    if (!isEcoFlowAdvertisedName(name)) return@post
                    val address = result.device.address
                    Candidate(ecoFlowDisplayName(name), address)
                } catch (_: SecurityException) {
                    cancelScan(Failure.PERMISSION, notify = true)
                    return@post
                }
                if (seen.add(candidate.address)) onCandidate(candidate)
            }
        }
    }

    private fun cancelScan(failure: Failure?, notify: Boolean): Boolean {
        val session = scan ?: return false
        scan = null
        handler.removeCallbacks(session.timeout)
        try {
            session.scanner.stopScan(session.callback)
        } catch (_: SecurityException) {
            // Permission can be revoked while discovery is active.
        } catch (_: IllegalStateException) {
            // Toggling the adapter can stop discovery before our timeout.
        }
        if (notify) session.onComplete(failure)
        return true
    }

    private enum class ReadStage { CONNECTING, DISCOVERING, READING }

    private inner class ReadSession(val onComplete: (BatteryResult) -> Unit) {
        var gatt: BluetoothGatt? = null
        var stage = ReadStage.CONNECTING
        val timeout = Runnable { fail(Failure.TIMEOUT) }
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                handler.post {
                    if (read !== this@ReadSession || this@ReadSession.gatt !== gatt) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail(failureForStatus(status, Failure.CONNECT_FAILED))
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        fail(Failure.CONNECT_FAILED)
                    } else if (newState == BluetoothProfile.STATE_CONNECTED &&
                        stage == ReadStage.CONNECTING
                    ) {
                        stage = ReadStage.DISCOVERING
                        enqueue(Failure.CONNECT_FAILED) { gatt.discoverServices() }
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                handler.post {
                    if (read !== this@ReadSession || this@ReadSession.gatt !== gatt ||
                        stage != ReadStage.DISCOVERING
                    ) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail(failureForStatus(status, Failure.READ_FAILED))
                        return@post
                    }
                    val level = gatt.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)
                    if (level == null) {
                        fail(Failure.BATTERY_SERVICE_MISSING)
                    } else if (level.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) {
                        fail(Failure.ACCESS_DENIED)
                    } else {
                        stage = ReadStage.READING
                        enqueue(Failure.READ_FAILED) { gatt.readCharacteristic(level) }
                    }
                }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int,
            ) {
                completeLevel(gatt, characteristic, value, status)
            }

            @Deprecated("Handled on Android 13 and newer by the callback that supplies a value")
            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    completeLevel(gatt, characteristic, characteristic.value, status)
                }
            }
        }

        private fun completeLevel(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray?,
            status: Int,
        ) {
            if (characteristic.uuid != BATTERY_LEVEL || characteristic.service?.uuid != BATTERY_SERVICE) return
            val observedAt = Instant.now()
            val percent = decodeBleBatteryLevel(value)
            handler.post {
                if (read !== this || this.gatt !== gatt || stage != ReadStage.READING) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail(failureForStatus(status, Failure.READ_FAILED))
                } else if (percent == null) {
                    fail(Failure.INVALID_VALUE)
                } else {
                    finishRead(this, BatteryResult.Level(percent, observedAt))
                }
            }
        }

        private fun enqueue(onRejected: Failure, request: () -> Boolean) {
            try {
                if (!request()) fail(onRejected)
            } catch (_: SecurityException) {
                fail(Failure.PERMISSION)
            } catch (_: IllegalStateException) {
                fail(onRejected)
            }
        }

        private fun fail(reason: Failure) = finishRead(this, BatteryResult.Unavailable(reason))
    }

    private fun finishRead(session: ReadSession, result: BatteryResult) {
        if (read !== session) return
        read = null
        closeRead(session)
        session.onComplete(result)
    }

    private fun closeRead(session: ReadSession) {
        handler.removeCallbacks(session.timeout)
        try {
            session.gatt?.close()
        } catch (_: SecurityException) {
            // Permission can be revoked while a read is in flight.
        }
    }

    companion object {
        private val BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        private val BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        private const val SCAN_TIMEOUT_MS = 12_000L
        private const val READ_TIMEOUT_MS = 15_000L
        private const val MAX_CANDIDATES = 12

        fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        }

        private fun failureForStatus(status: Int, fallback: Failure): Failure = when (status) {
            BluetoothGatt.GATT_READ_NOT_PERMITTED,
            BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION,
            BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION,
            BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION -> Failure.ACCESS_DENIED
            else -> fallback
        }
    }
}

internal fun decodeBleBatteryLevel(bytes: ByteArray?): Int? =
    bytes?.singleOrNull()?.toInt()?.and(0xff)?.takeIf { it <= 100 }

internal fun isEcoFlowAdvertisedName(name: String): Boolean =
    name.startsWith("EcoFlow", ignoreCase = true) ||
        name.startsWith("DELTA 3", ignoreCase = true) ||
        name.startsWith("EF-", ignoreCase = true) ||
        name.startsWith("D3M1", ignoreCase = true)

internal fun ecoFlowDisplayName(name: String): String =
    if (name.startsWith("D3M1", ignoreCase = true)) "EcoFlow DELTA 3 Max Plus" else name
