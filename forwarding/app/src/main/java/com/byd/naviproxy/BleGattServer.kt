package com.byd.naviproxy

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.UUID

/**
 * BLE peripheral that sends newline-terminated NaviData JSON over GATT notifications.
 * Each notification starts with message ID (2 bytes), fragment index (2 bytes), and
 * fragment count (2 bytes), all unsigned big-endian, followed by the UTF-8 payload.
 */
class BleGattServer(
    private val context: Context,
    private val onStatusChanged: (Status, String?) -> Unit = { _, _ -> },
    private val onClientCountChanged: (Int) -> Unit = {},
    private val onDataSent: () -> Unit = {}
) {
    enum class Status { STOPPED, STARTING, ADVERTISING, CONNECTED, ERROR }

    companion object {
        private const val TAG = "BleGattServer"
        private const val HEADER_SIZE = 6
        private const val MAX_FRAGMENT_COUNT = 0xFFFF

        val SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val DATA_CHARACTERISTIC_UUID: UUID =
            UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        private val CLIENT_CONFIGURATION_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun requiredPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            } else {
                emptyArray()
            }

        fun hasRequiredPermissions(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                requiredPermissions().all {
                    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
                }

        internal fun encodeFrames(payload: ByteArray, mtu: Int, messageId: Int): List<ByteArray> {
            val chunkSize = (mtu - 3 - HEADER_SIZE).coerceAtLeast(1)
            val fragmentCount = ((payload.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
            require(fragmentCount <= MAX_FRAGMENT_COUNT) { "BLE payload requires too many fragments" }

            return (0 until fragmentCount).map { index ->
                val start = index * chunkSize
                val end = minOf(start + chunkSize, payload.size)
                val fragment = ByteArray(HEADER_SIZE + (end - start))
                fragment[0] = (messageId shr 8).toByte()
                fragment[1] = messageId.toByte()
                fragment[2] = (index shr 8).toByte()
                fragment[3] = index.toByte()
                fragment[4] = (fragmentCount shr 8).toByte()
                fragment[5] = fragmentCount.toByte()
                if (end > start) payload.copyInto(fragment, HEADER_SIZE, start, end)
                fragment
            }
        }
    }

    private data class ClientSession(
        var mtu: Int = 23,
        var notificationsEnabled: Boolean = false,
        var activeFrame: List<ByteArray>? = null,
        var activeIndex: Int = 0,
        var sending: Boolean = false,
        val pendingFrames: ArrayDeque<List<ByteArray>> = ArrayDeque()
    )

    private val lock = Any()
    private val clients = LinkedHashMap<BluetoothDevice, ClientSession>()
    @Volatile
    var status: Status = Status.STOPPED
        private set
    private var bluetoothManager: BluetoothManager? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var gattServer: BluetoothGattServer? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var isAdvertising = false
    private var nextMessageId = 0
    @Volatile
    private var lastPayload: ByteArray? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            isAdvertising = true
            Log.i(TAG, "BLE advertising started")
            updateStatus(if (connectedClientCount() > 0) Status.CONNECTED else Status.ADVERTISING)
        }

        override fun onStartFailure(errorCode: Int) {
            fail("BLE 广播启动失败 (错误码 $errorCode)")
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("BLE GATT 服务注册失败 (状态码 $status)")
                return
            }
            startAdvertising()
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "GATT connection state error from ${device.address}: $status")
            }
            synchronized(lock) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    clients.getOrPut(device) { ClientSession() }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    clients.remove(device)
                }
                Unit
            }
            val count = connectedClientCount()
            onClientCountChanged(count)
            updateStatus(if (count > 0) Status.CONNECTED else if (isAdvertising) Status.ADVERTISING else Status.STARTING)
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            synchronized(lock) { clients[device]?.mtu = mtu.coerceAtLeast(23) }
            Log.d(TAG, "Negotiated MTU $mtu for ${device.address}")
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            val result = if (descriptor.uuid != CLIENT_CONFIGURATION_UUID || offset != 0 || preparedWrite) {
                BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
            } else {
                when {
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ->
                        BluetoothGatt.GATT_SUCCESS
                    value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) ->
                        BluetoothGatt.GATT_SUCCESS
                    else -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                }
            }
            if (responseNeeded) {
                try {
                    gattServer?.sendResponse(device, requestId, result, 0, null)
                } catch (e: SecurityException) {
                    fail("缺少蓝牙连接权限: ${e.message}")
                }
            }
            if (result != BluetoothGatt.GATT_SUCCESS) return

            val enabled = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            val session = synchronized(lock) {
                clients[device]?.also { it.notificationsEnabled = enabled }
            }
            if (enabled && session != null) {
                lastPayload?.let { enqueuePayload(device, session, it) }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            val descriptorValue = if (descriptor.uuid == CLIENT_CONFIGURATION_UUID) {
                synchronized(lock) { clients[device]?.notificationsEnabled == true }
                    .let {
                        if (it) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    }
            } else {
                byteArrayOf()
            }
            val result = when {
                descriptor.uuid != CLIENT_CONFIGURATION_UUID -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset < 0 || offset > descriptorValue.size -> BluetoothGatt.GATT_INVALID_OFFSET
                else -> BluetoothGatt.GATT_SUCCESS
            }
            val value = if (result == BluetoothGatt.GATT_SUCCESS) {
                descriptorValue
            } else {
                byteArrayOf()
            }
            try {
                gattServer?.sendResponse(device, requestId, result, offset, value)
            } catch (e: SecurityException) {
                fail("缺少蓝牙连接权限: ${e.message}")
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            var completedFrame = false
            var hasNextFragment = false
            synchronized(lock) {
                val session = clients[device] ?: return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    session.activeFrame = null
                    session.activeIndex = 0
                    session.pendingFrames.clear()
                    session.sending = false
                } else {
                    val frame = session.activeFrame ?: return
                    session.activeIndex++
                    if (session.activeIndex >= frame.size) {
                        completedFrame = true
                        session.activeFrame = session.pendingFrames.pollLast()
                        session.activeIndex = 0
                    }
                    session.sending = session.activeFrame != null
                    hasNextFragment = session.sending
                }
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "BLE notification failed for ${device.address}: $status")
                return
            }
            if (completedFrame) onDataSent()
            if (hasNextFragment) sendCurrentFragment(device)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (status == Status.STARTING || status == Status.ADVERTISING || status == Status.CONNECTED) {
            return true
        }
        updateStatus(Status.STARTING)
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            return fail("设备不支持 BLE")
        }
        if (!hasRequiredPermissions(context)) {
            return fail("缺少蓝牙权限，请授予附近设备权限")
        }

        return try {
            bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter = bluetoothManager?.adapter ?: return fail("设备没有蓝牙适配器")
            if (!adapter.isEnabled) return fail("蓝牙未开启")
            advertiser = adapter.bluetoothLeAdvertiser ?: return fail("设备不支持 BLE 外设广播")
            gattServer = bluetoothManager?.openGattServer(context, gattCallback)
                ?: return fail("无法打开 BLE GATT 服务")

            val dataCharacteristic = BluetoothGattCharacteristic(
                DATA_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            dataCharacteristic.addDescriptor(
                BluetoothGattDescriptor(
                    CLIENT_CONFIGURATION_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
                )
            )
            characteristic = dataCharacteristic
            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
                .apply { addCharacteristic(dataCharacteristic) }
            if (gattServer?.addService(service) != true) {
                fail("BLE GATT 服务添加失败")
            } else {
                true
            }
        } catch (e: SecurityException) {
            fail("缺少蓝牙权限: ${e.message}")
        } catch (e: Exception) {
            fail("BLE 启动失败: ${e.message}")
        }
    }

    fun broadcast(data: NaviData) {
        val payload = data.toJsonString().toByteArray(StandardCharsets.UTF_8)
        lastPayload = payload
        val subscribedClients = synchronized(lock) {
            clients.filterValues { it.notificationsEnabled }.toList()
        }
        subscribedClients.forEach { (device, session) -> enqueuePayload(device, session, payload) }
    }

    fun stop() {
        cleanup()
        updateStatus(Status.STOPPED)
    }

    private fun enqueuePayload(device: BluetoothDevice, session: ClientSession, payload: ByteArray) {
        val frameConfig = synchronized(lock) {
            if (clients[device] !== session || !session.notificationsEnabled) return
            nextMessageId = (nextMessageId + 1) and 0xFFFF
            session.mtu to nextMessageId
        }
        val frames = try {
            encodeFrames(payload, frameConfig.first, frameConfig.second)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Unable to fragment BLE payload: ${e.message}")
            return
        }

        val shouldSend = synchronized(lock) {
            if (clients[device] !== session || !session.notificationsEnabled) return
            if (session.activeFrame == null && !session.sending) {
                session.activeFrame = frames
                session.activeIndex = 0
                session.sending = true
                true
            } else {
                session.pendingFrames.clear()
                session.pendingFrames.addLast(frames)
                false
            }
        }
        if (shouldSend) sendCurrentFragment(device)
    }

    @SuppressLint("MissingPermission")
    private fun sendCurrentFragment(device: BluetoothDevice) {
        val value = synchronized(lock) {
            val session = clients[device] ?: return
            val frame = session.activeFrame ?: return
            frame.getOrNull(session.activeIndex) ?: return
        }
        val server = gattServer ?: return
        val dataCharacteristic = characteristic ?: return
        try {
            val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(device, dataCharacteristic, false, value) ==
                    android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    dataCharacteristic.value = value
                    server.notifyCharacteristicChanged(device, dataCharacteristic, false)
                }
            }
            if (!accepted) resetSessionAfterSendFailure(device)
        } catch (e: SecurityException) {
            resetSessionAfterSendFailure(device)
            fail("缺少蓝牙连接权限: ${e.message}")
        } catch (e: Exception) {
            resetSessionAfterSendFailure(device)
            Log.w(TAG, "Unable to send BLE notification: ${e.message}")
        }
    }

    private fun resetSessionAfterSendFailure(device: BluetoothDevice) {
        synchronized(lock) {
            clients[device]?.apply {
                activeFrame = null
                activeIndex = 0
                pendingFrames.clear()
                sending = false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        val currentAdvertiser = advertiser
        if (currentAdvertiser == null) {
            fail("BLE 广播不可用")
            return
        }
        try {
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .setTimeout(0)
                .build()
            val data = AdvertiseData.Builder()
                .addServiceUuid(ParcelUuid(SERVICE_UUID))
                .setIncludeDeviceName(false)
                .build()
            currentAdvertiser.startAdvertising(settings, data, advertiseCallback)
        } catch (e: SecurityException) {
            fail("缺少蓝牙广播权限: ${e.message}")
        } catch (e: Exception) {
            fail("BLE 广播启动失败: ${e.message}")
        }
    }

    private fun connectedClientCount(): Int = synchronized(lock) { clients.size }

    private fun updateStatus(newStatus: Status, message: String? = null) {
        status = newStatus
        onStatusChanged(newStatus, message)
    }

    private fun fail(message: String): Boolean {
        Log.e(TAG, message)
        cleanup()
        updateStatus(Status.ERROR, message)
        return false
    }

    @SuppressLint("MissingPermission")
    private fun cleanup() {
        try {
            if (isAdvertising) advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {
        }
        isAdvertising = false
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Exception) {
        }
        gattServer = null
        advertiser = null
        bluetoothManager = null
        characteristic = null
        synchronized(lock) { clients.clear() }
        onClientCountChanged(0)
    }
}
