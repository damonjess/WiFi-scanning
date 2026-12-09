package com.damon.wifiaudit.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

class LightGattManager(private val context: Context, private val device: BluetoothDevice) {

    sealed class State {
        object Disconnected : State()
        object Connecting : State()
        object Discovering : State()
        data class Ready(val services: List<BleService>) : State()
        data class Error(val msg: String) : State()
    }

    data class BleService(
        val uuid: UUID,
        val name: String?,
        val characteristics: List<BleCharacteristic>
    )

    data class BleDescriptor(
        val uuid: UUID,
        val name: String?,
        val value: ByteArray? = null,
        val lastError: String? = null
    )

    data class BleCharacteristic(
        val uuid: UUID,
        val name: String?,
        val properties: Int,
        val serviceUuid: UUID,
        val value: ByteArray? = null,        // last read/notify value
        val decodedValue: String? = null,
        val descriptors: List<BleDescriptor> = emptyList(),
        val securityFlags: List<BleGattDecoder.SecurityFlag> = emptyList(),
        val isNotifying: Boolean = false,
        val lastError: String? = null
    )

    private val _state = MutableStateFlow<State>(State.Disconnected)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var gatt: BluetoothGatt? = null
    private val operationQueue = ConcurrentLinkedQueue<GattOperation>()
    private var pendingOperation: GattOperation? = null
    private var timeoutJob: Job? = null
    private var connectTimeoutJob: Job? = null
    private val connectionTimeoutMs = 15_000L

    // Auto-probing Heart Rate notifications must not cancel a notification the
    // user just enabled. A generation token makes manual toggles win.
    private val autoNotifyJobs = ConcurrentHashMap<Pair<UUID, UUID>, Job>()
    private val autoNotifyGeneration = ConcurrentHashMap<Pair<UUID, UUID>, Int>()
    private val autoNotifyLock = Any()

    private sealed class GattOperation {
        data class Read(val charUuid: UUID, val serviceUuid: UUID) : GattOperation()
        data class Write(
            val charUuid: UUID,
            val serviceUuid: UUID,
            val data: ByteArray,
            val type: Int,
            val completion: CompletableDeferred<Unit>? = null
        ) : GattOperation()
        data class EnableNotify(val charUuid: UUID, val serviceUuid: UUID, val enable: Boolean) : GattOperation()
    }

    @SuppressLint("MissingPermission")
    fun connect() {
        if (_state.value is State.Connecting || _state.value is State.Discovering) return
        _state.value = State.Connecting

        connectTimeoutJob?.cancel()
        connectTimeoutJob = scope.launch {
            delay(connectionTimeoutMs)
            if (_state.value is State.Connecting || _state.value is State.Discovering) {
                failConnection(
                    "Connection timed out. The device may be out of range, " +
                        "non-connectable, or no longer advertising."
                )
            }
        }

        gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            failConnection("Connection failed (GATT status $status).")
                            return
                        }
                        _state.value = State.Discovering
                        // MTU is only a throughput optimisation. Discovery must
                        // not depend on its callback: some stacks reject the
                        // request without ever calling onMtuChanged.
                        runCatching { g.requestMtu(517) }
                        if (!runCatching { g.discoverServices() }.getOrDefault(false)) {
                            failConnection("Android could not start GATT service discovery.")
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        connectTimeoutJob?.cancel()
                        cancelAutoNotifyJobs()
                        when (_state.value) {
                            is State.Ready -> _state.value = State.Disconnected
                            is State.Disconnected, is State.Error -> Unit
                            else -> _state.value = State.Error(disconnectMessage(status))
                        }
                        runCatching { g.close() }
                        if (gatt === g) gatt = null
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                // Service discovery was already started on connect.
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                connectTimeoutJob?.cancel()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    _state.value = State.Error("Service discovery failed: $status")
                    return
                }
                val svcs = g.services.map { svc ->
                    BleService(
                        uuid = svc.uuid,
                        name = GattUuidResolver.serviceFallbackName(svc.uuid),
                        characteristics = svc.characteristics.map { c ->
                            val descs = c.descriptors.map { d ->
                                BleDescriptor(
                                    uuid = d.uuid,
                                    name = BleUuidResolver.descriptorName(d.uuid)
                                )
                            }
                            val flags = BleGattDecoder.assessSecurity(c.uuid, svc.uuid, c.properties)
                            BleCharacteristic(
                                uuid = c.uuid,
                                name = GattUuidResolver.characteristicFallbackName(c.uuid),
                                properties = c.properties,
                                serviceUuid = svc.uuid,
                                descriptors = descs,
                                securityFlags = flags
                            )
                        }
                    )
                }
                _state.value = State.Ready(svcs)

                val autoReadUuids = mutableSetOf(
                    "2A01", "2A19", "2A24", "2A25", "2A26", "2A27", "2A28", "2A29", "2A2A",
                    "2A23", "2A07", "2A1C", "2A6E", "2A6F", "2A76", "2A04", "2A0F"
                )
                if (g.device.name.isNullOrBlank()) {
                    autoReadUuids.add("2A00")
                }

                svcs.forEach { svc ->
                    val serviceShort = BleUuidResolver.shortUuid(svc.uuid)
                    svc.characteristics.forEach { c ->
                        val short = BleUuidResolver.shortUuid(c.uuid)
                        val isReadable = (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0)

                        when {
                            serviceShort == "180D" && short == "2A37" -> {
                                startAutoHeartRateNotify(svc.uuid, c.uuid)
                            }
                            serviceShort == "1812" && short == "2A4B" && isReadable -> {
                                // HID Report Map
                                readCharacteristic(svc.uuid, c.uuid)
                            }
                            serviceShort == "1808" && short == "2A18" && isReadable -> {
                                // Glucose
                                readCharacteristic(svc.uuid, c.uuid)
                            }
                            short in autoReadUuids && isReadable -> {
                                readCharacteristic(svc.uuid, c.uuid)
                            }
                        }
                    }
                }
            }

            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                val pending = pendingOperation as? GattOperation.Read ?: return
                if (pending.charUuid != characteristic.uuid || pending.serviceUuid != characteristic.service.uuid) return
                updateCharacteristic(characteristic, value, status, "read")
                completeOperation()
            }

            // Android 12L and older call the deprecated three-argument form.
            @Deprecated("Deprecated in Java")
            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val pending = pendingOperation as? GattOperation.Read ?: return
                if (pending.charUuid != characteristic.uuid || pending.serviceUuid != characteristic.service.uuid) return
                updateCharacteristic(characteristic, characteristic.value ?: ByteArray(0), status, "read")
                completeOperation()
            }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                val pending = pendingOperation as? GattOperation.Write ?: return
                if (pending.charUuid != characteristic.uuid || pending.serviceUuid != characteristic.service.uuid) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    updateCharacteristic(characteristic, characteristic.value, status, "write")
                } else {
                    markError(characteristic, "Write failed: $status")
                }
                completeOperation()
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                updateCharacteristic(characteristic, value, BluetoothGatt.GATT_SUCCESS, "notify")
            }

            // Android 12L and older call the deprecated two-argument form.
            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val value = characteristic.value ?: return
                updateCharacteristic(characteristic, value, BluetoothGatt.GATT_SUCCESS, "notify")
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                val pending = pendingOperation as? GattOperation.EnableNotify ?: return
                val char = descriptor.characteristic
                if (pending.charUuid != char.uuid || pending.serviceUuid != char.service.uuid) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val isEnabling = descriptor.value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                            descriptor.value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                    updateNotifyState(char, isEnabling)
                }
                completeOperation()
            }
        }, BluetoothDevice.TRANSPORT_LE)
        if (gatt == null) {
            failConnection("Could not open a GATT connection to this device.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun failConnection(message: String) {
        connectTimeoutJob?.cancel()
        cancelAutoNotifyJobs()
        finishPendingWrite()
        pendingOperation = null
        _state.value = State.Error(message)
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    private fun disconnectMessage(status: Int): String = when (status) {
        BluetoothGatt.GATT_SUCCESS ->
            "Device disconnected. Move closer and make sure it is still advertising."
        133 -> "Connection failed (status 133). The device may be non-connectable, " +
            "out of range, or using a rotating address."
        137 -> "Connection failed (status 137). The device may require pairing or " +
            "is no longer available."
        else -> "Device disconnected (GATT status $status)."
    }

    @SuppressLint("MissingPermission")
    fun readCharacteristic(serviceUuid: UUID, charUuid: UUID) {
        enqueue(GattOperation.Read(charUuid, serviceUuid))
    }

    @SuppressLint("MissingPermission")
    fun writeCharacteristic(serviceUuid: UUID, charUuid: UUID, data: ByteArray, type: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
        enqueue(GattOperation.Write(charUuid, serviceUuid, data, type))
    }

    /**
     * Writes a value and suspends until the GATT callback or the operation
     * timeout completes it. Used by one-shot rule actions so their temporary
     * connection can be released safely afterwards.
     */
    @SuppressLint("MissingPermission")
    suspend fun writeCharacteristicAndWait(
        serviceUuid: UUID,
        charUuid: UUID,
        data: ByteArray,
        type: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
        timeoutMs: Long = 5_000L
    ): Boolean {
        val completion = CompletableDeferred<Unit>()
        enqueue(GattOperation.Write(charUuid, serviceUuid, data, type, completion))
        return withTimeoutOrNull(timeoutMs) {
            completion.await()
            true
        } ?: false
    }

    @SuppressLint("MissingPermission")
    fun setNotify(serviceUuid: UUID, charUuid: UUID, enable: Boolean) {
        val key = serviceUuid to charUuid
        synchronized(autoNotifyLock) {
            // A user toggle supersedes the automatic five-second HR probe.
            autoNotifyGeneration.merge(key, 1) { old, _ -> old + 1 }
            autoNotifyJobs.remove(key)?.cancel()
            enqueue(GattOperation.EnableNotify(charUuid, serviceUuid, enable))
        }
    }

    private fun startAutoHeartRateNotify(serviceUuid: UUID, charUuid: UUID) {
        val key = serviceUuid to charUuid
        synchronized(autoNotifyLock) {
            val generation = autoNotifyGeneration.merge(key, 1) { old, _ -> old + 1 } ?: 1
            autoNotifyJobs.remove(key)?.cancel()
            enqueue(GattOperation.EnableNotify(charUuid, serviceUuid, true))
            autoNotifyJobs[key] = scope.launch {
                delay(5_000)
                synchronized(autoNotifyLock) {
                    // The check and disable enqueue must be atomic with a
                    // manual toggle, otherwise a late disable could land
                    // behind the user's enable.
                    if (autoNotifyGeneration[key] == generation) {
                        autoNotifyJobs.remove(key)
                        enqueue(GattOperation.EnableNotify(charUuid, serviceUuid, false))
                    }
                }
            }
        }
    }

    private fun cancelAutoNotifyJobs() {
        synchronized(autoNotifyLock) {
            autoNotifyJobs.values.forEach { it.cancel() }
            autoNotifyJobs.clear()
            autoNotifyGeneration.clear()
        }
    }

    @SuppressLint("MissingPermission")
    private fun enqueue(op: GattOperation) {
        operationQueue.add(op)
        if (pendingOperation == null) doNextOperation()
    }

    @SuppressLint("MissingPermission")
    private fun doNextOperation() {
        if (pendingOperation != null) return
        val op = operationQueue.poll() ?: return
        pendingOperation = op
        
        timeoutJob = scope.launch {
            delay(3000)
            if (pendingOperation == op) {
                val g = gatt ?: return@launch
                val charUuid = when (op) {
                    is GattOperation.Read -> op.charUuid
                    is GattOperation.Write -> op.charUuid
                    is GattOperation.EnableNotify -> op.charUuid
                }
                val svcUuid = when (op) {
                    is GattOperation.Read -> op.serviceUuid
                    is GattOperation.Write -> op.serviceUuid
                    is GattOperation.EnableNotify -> op.serviceUuid
                }
                val char = findChar(g, svcUuid, charUuid)
                if (char != null) {
                    markError(char, "Operation timeout")
                }
                completeOperation()
            }
        }

        val g = gatt ?: run { completeOperation(); return }

        when (op) {
            is GattOperation.Read -> {
                val char = findChar(g, op.serviceUuid, op.charUuid) ?: run {
                    completeOperation(); return
                }
                if (!g.readCharacteristic(char)) {
                    markError(char, "Read not permitted")
                    completeOperation()
                }
            }
            is GattOperation.Write -> {
                val char = findChar(g, op.serviceUuid, op.charUuid) ?: run {
                    completeOperation(); return
                }
                char.writeType = op.type
                char.value = op.data
                if (!g.writeCharacteristic(char)) {
                    markError(char, "Write not permitted")
                    completeOperation()
                }
            }
            is GattOperation.EnableNotify -> {
                val char = findChar(g, op.serviceUuid, op.charUuid) ?: run {
                    completeOperation(); return
                }
                g.setCharacteristicNotification(char, op.enable)
                val descriptor = char.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                if (descriptor != null) {
                    descriptor.value = if (op.enable) {
                        if (char.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0)
                            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        else
                            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    } else {
                        BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    }
                    g.writeDescriptor(descriptor)
                } else {
                    updateNotifyState(char, op.enable)
                    completeOperation()
                }
            }
        }
    }

    private fun completeOperation() {
        timeoutJob?.cancel()
        finishPendingWrite()
        pendingOperation = null
        doNextOperation()
    }

    private fun finishPendingWrite() {
        (pendingOperation as? GattOperation.Write)?.completion?.complete(Unit)
    }

    private fun findChar(g: BluetoothGatt, svcUuid: UUID, charUuid: UUID): BluetoothGattCharacteristic? {
        return g.getService(svcUuid)?.getCharacteristic(charUuid)
    }

    private fun updateCharacteristic(
        btChar: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int,
        source: String
    ) {
        val current = (_state.value as? State.Ready)?.services ?: return
        val updated = current.map { svc ->
            if (svc.uuid != btChar.service.uuid) return@map svc
            val newChars = svc.characteristics.map { c ->
                if (c.uuid != btChar.uuid) return@map c
                val valBytes = value.copyOf()
                c.copy(
                    value = valBytes,
                    decodedValue = BleGattDecoder.decodeValue(c.uuid, valBytes),
                    lastError = if (status == BluetoothGatt.GATT_SUCCESS) null else "$source error $status"
                )
            }
            svc.copy(characteristics = newChars)
        }
        _state.value = State.Ready(updated)
    }

    private fun updateNotifyState(btChar: BluetoothGattCharacteristic, isNotifying: Boolean) {
        val current = (_state.value as? State.Ready)?.services ?: return
        val updated = current.map { svc ->
            if (svc.uuid != btChar.service.uuid) return@map svc
            val newChars = svc.characteristics.map { c ->
                if (c.uuid != btChar.uuid) return@map c
                c.copy(isNotifying = isNotifying)
            }
            svc.copy(characteristics = newChars)
        }
        _state.value = State.Ready(updated)
    }

    private fun markError(btChar: BluetoothGattCharacteristic, error: String) {
        val current = (_state.value as? State.Ready)?.services ?: return
        val updated = current.map { svc ->
            if (svc.uuid != btChar.service.uuid) return@map svc
            val newChars = svc.characteristics.map { c ->
                if (c.uuid != btChar.uuid) return@map c
                c.copy(lastError = error)
            }
            svc.copy(characteristics = newChars)
        }
        _state.value = State.Ready(updated)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        connectTimeoutJob?.cancel()
        cancelAutoNotifyJobs()
        operationQueue.clear()
        timeoutJob?.cancel()
        finishPendingWrite()
        pendingOperation = null
        val active = gatt
        if (active == null) {
            _state.value = State.Disconnected
        } else {
            active.disconnect()
        }
    }

    @SuppressLint("MissingPermission")
    fun release() {
        disconnect()
        gatt?.close()
        gatt = null
        scope.cancel()
    }
}
