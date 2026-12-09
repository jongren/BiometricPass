package com.biometricpass.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.biometricpass.app.util.AppLog
import com.biometricpass.app.util.AppSettings
import com.biometricpass.app.util.HidKeyMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

data class PairedHostInfo(
    val name: String,
    val address: String,
    val isConnected: Boolean,
    val isComputerClass: Boolean
)

data class BluetoothHidState(
    val isSupported: Boolean = true,
    val hasPermission: Boolean = false,
    val isBluetoothEnabled: Boolean = false,
    val isHidRegistered: Boolean = false,
    val connectedHostName: String? = null,
    val connectedHostAddress: String? = null,
    val pairedHosts: List<PairedHostInfo> = emptyList(),
    val isTyping: Boolean = false
) {
    val isConnectedToHost: Boolean
        get() = connectedHostAddress != null
}

/**
 * Offline Bluetooth HID Keyboard emulator (`BluetoothProfile.HID_DEVICE`).
 *
 * Security & privacy guarantees:
 * - Zero network permission (`INTERNET` is never used).
 * - Strictly dormant by default: NEVER touches `BluetoothManager` or `bondedDevices` unless the user
 *   explicitly enables "Bluetooth Keyboard Input to Computer" in Settings -> Advanced Settings.
 * - Never retains plaintext passwords after [typeTextToConnectedHost] finishes.
 */
object BluetoothHidKeyboardManager {

    private const val REPORT_ID_DEFAULT = 0
    private const val KEY_DOWN_HOLD_MS = 18L
    private const val INTER_KEY_GAP_MS = 22L

    private val lifecycleLock = Any()
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val typingMutex = Mutex()

    private val _state = MutableStateFlow(BluetoothHidState())
    val state: StateFlow<BluetoothHidState> = _state.asStateFlow()

    @Volatile
    private var bluetoothAdapter: BluetoothAdapter? = null

    @Volatile
    private var hidDevice: BluetoothHidDevice? = null

    @Volatile
    private var connectedDevice: BluetoothDevice? = null

    @Volatile
    private var isRequestingProxy = false

    @Volatile
    private var isRegisteringApp = false

    @Volatile
    private var pendingConnectAddress: String? = null

    fun requiredRuntimePermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            emptyArray()
        }
    }

    fun hasConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * Strictly dormant when disabled: never touches `BluetoothManager` or `bondedDevices` when
     * [AppSettings.isBluetoothKeyboardEnabled] is `false`.
     */
    fun ensureStartedIfEnabled(context: Context) {
        val appCtx = context.applicationContext
        if (!AppSettings.isBluetoothKeyboardEnabled(appCtx)) {
            if (hidDevice != null || bluetoothAdapter != null || _state.value != BluetoothHidState()) {
                stopAndUnregister(appCtx)
            }
            return
        }
        startHidProfile(appCtx)
    }

    @SuppressLint("MissingPermission")
    fun startHidProfile(context: Context) {
        val appCtx = context.applicationContext
        val btManager = appCtx.getSystemService(BluetoothManager::class.java)
        val adapter = btManager?.adapter

        if (adapter == null) {
            synchronized(lifecycleLock) {
                bluetoothAdapter = null
                isRequestingProxy = false
                isRegisteringApp = false
            }
            _state.update { it.copy(isSupported = false, hasPermission = false) }
            return
        }

        val permitted = hasConnectPermission(appCtx)
        val btEnabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        synchronized(lifecycleLock) {
            bluetoothAdapter = adapter
        }

        if (!permitted || !btEnabled) {
            synchronized(lifecycleLock) {
                if (!btEnabled) {
                    hidDevice = null
                    connectedDevice = null
                    isRequestingProxy = false
                    isRegisteringApp = false
                }
            }
            _state.update {
                it.copy(
                    isSupported = true,
                    hasPermission = permitted,
                    isBluetoothEnabled = btEnabled,
                    isHidRegistered = if (btEnabled) it.isHidRegistered else false,
                    connectedHostName = if (btEnabled) it.connectedHostName else null,
                    connectedHostAddress = if (btEnabled) it.connectedHostAddress else null
                )
            }
            return
        }

        _state.update {
            it.copy(
                isSupported = true,
                hasPermission = true,
                isBluetoothEnabled = true
            )
        }
        refreshPairedHostsInternal(appCtx)

        val existingProxy: BluetoothHidDevice?
        val shouldRequestProxy: Boolean
        synchronized(lifecycleLock) {
            existingProxy = hidDevice
            shouldRequestProxy = existingProxy == null && !isRequestingProxy
            if (shouldRequestProxy) {
                isRequestingProxy = true
            }
        }

        if (existingProxy != null) {
            registerHidAppInternal(appCtx, existingProxy)
            return
        }
        if (!shouldRequestProxy) return

        val ok = runCatching {
            adapter.getProfileProxy(appCtx, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile != BluetoothProfile.HID_DEVICE || proxy !is BluetoothHidDevice) return
                    var staleProxyToClose: BluetoothHidDevice? = null
                    var shouldRegister = false
                    synchronized(lifecycleLock) {
                        isRequestingProxy = false
                        val stillEnabled = AppSettings.isBluetoothKeyboardEnabled(appCtx) &&
                            hasConnectPermission(appCtx)
                        if (!stillEnabled) {
                            staleProxyToClose = proxy
                        } else {
                            if (hidDevice != null && hidDevice !== proxy) {
                                staleProxyToClose = hidDevice
                            }
                            hidDevice = proxy
                            shouldRegister = true
                        }
                    }
                    staleProxyToClose?.let { old ->
                        runCatching { adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, old) }
                    }
                    if (shouldRegister) {
                        registerHidAppInternal(appCtx, proxy)
                    }
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        synchronized(lifecycleLock) {
                            isRequestingProxy = false
                            isRegisteringApp = false
                            hidDevice = null
                            connectedDevice = null
                        }
                        _state.update {
                            it.copy(
                                isHidRegistered = false,
                                connectedHostName = null,
                                connectedHostAddress = null
                            )
                        }
                    }
                }
            }, BluetoothProfile.HID_DEVICE)
        }.getOrDefault(false)

        if (!ok) {
            synchronized(lifecycleLock) {
                isRequestingProxy = false
            }
            _state.update { it.copy(isSupported = false) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerHidAppInternal(context: Context, proxy: BluetoothHidDevice) {
        synchronized(lifecycleLock) {
            if (_state.value.isHidRegistered || isRegisteringApp) return
            isRegisteringApp = true
        }

        val sdp = BluetoothHidDeviceAppSdpSettings(
            "BiometricPass Keyboard",
            "Offline Biometric Password Keyboard",
            "BiometricPass",
            BluetoothHidDevice.SUBCLASS1_KEYBOARD,
            HidKeyMapper.REPORT_DESCRIPTOR
        )
        val outQos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            800,
            9,
            0,
            11250,
            BluetoothHidDeviceAppQosSettings.MAX
        )

        val accepted = runCatching {
            proxy.registerApp(
                sdp,
                null,
                outQos,
                callbackExecutor,
                object : BluetoothHidDevice.Callback() {
                    override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                        val queuedAddress: String?
                        synchronized(lifecycleLock) {
                            isRegisteringApp = false
                            if (!registered) {
                                connectedDevice = null
                            }
                            queuedAddress = if (registered) pendingConnectAddress else null
                            pendingConnectAddress = null
                        }
                        _state.update {
                            it.copy(
                                isHidRegistered = registered,
                                connectedHostName = if (registered) it.connectedHostName else null,
                                connectedHostAddress = if (registered) it.connectedHostAddress else null
                            )
                        }
                        refreshPairedHostsInternal(context)
                        if (registered && connectedDevice == null) {
                            val targetDevice = queuedAddress?.let { addr ->
                                runCatching { bluetoothAdapter?.getRemoteDevice(addr) }.getOrNull()
                            } ?: pluggedDevice
                            if (targetDevice != null) {
                                runCatching { proxy.connect(targetDevice) }
                            }
                        }
                    }

                    override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                        when (state) {
                            BluetoothProfile.STATE_CONNECTED -> {
                                connectedDevice = device
                                val hostName = safeDeviceName(device)
                                _state.update {
                                    it.copy(
                                        connectedHostName = hostName,
                                        connectedHostAddress = device?.address
                                    )
                                }
                            }
                            BluetoothProfile.STATE_DISCONNECTED -> {
                                if (connectedDevice?.address == device?.address) {
                                    connectedDevice = null
                                    _state.update {
                                        it.copy(
                                            connectedHostName = null,
                                            connectedHostAddress = null
                                        )
                                    }
                                }
                            }
                        }
                        refreshPairedHostsInternal(context)
                    }

                    override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
                        if (device == null) return
                        when (type) {
                            BluetoothHidDevice.REPORT_TYPE_INPUT -> {
                                runCatching { proxy.replyReport(device, type, id, HidKeyMapper.KEY_UP_REPORT) }
                            }
                            BluetoothHidDevice.REPORT_TYPE_OUTPUT -> {
                                runCatching { proxy.replyReport(device, type, id, ByteArray(1)) }
                            }
                            else -> {
                                runCatching {
                                    proxy.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
                                }
                            }
                        }
                    }
                }
            )
        }.onFailure { e ->
            AppLog.w("BluetoothHid", "Failed to register HID keyboard app", e)
        }.getOrDefault(false)

        if (!accepted) {
            synchronized(lifecycleLock) {
                isRegisteringApp = false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshPairedHostsInternal(context: Context) {
        if (!hasConnectPermission(context)) return
        val adapter = bluetoothAdapter ?: return
        val activeAddr = connectedDevice?.address
        val proxy = hidDevice
        val proxyConnected = runCatching {
            proxy?.connectedDevices.orEmpty().firstOrNull()
        }.getOrNull()
        if (connectedDevice == null && proxyConnected != null) {
            connectedDevice = proxyConnected
        }
        val effectiveConnected = connectedDevice

        val hosts = runCatching {
            adapter.bondedDevices.orEmpty()
                .filter { dev ->
                    val major = dev.bluetoothClass?.majorDeviceClass
                    major != BluetoothClass.Device.Major.AUDIO_VIDEO &&
                        major != BluetoothClass.Device.Major.WEARABLE &&
                        major != BluetoothClass.Device.Major.HEALTH &&
                        major != BluetoothClass.Device.Major.TOY
                }
                .map { dev ->
                    val major = dev.bluetoothClass?.majorDeviceClass
                    val isComputer = major == BluetoothClass.Device.Major.COMPUTER
                    val isConn = (effectiveConnected?.address ?: activeAddr) == dev.address
                    PairedHostInfo(
                        name = safeDeviceName(dev),
                        address = dev.address,
                        isConnected = isConn,
                        isComputerClass = isComputer
                    )
                }
                .sortedWith(
                    compareByDescending<PairedHostInfo> { it.isConnected }
                        .thenByDescending { it.isComputerClass }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )
        }.getOrDefault(emptyList())

        _state.update {
            it.copy(
                connectedHostName = effectiveConnected?.let(::safeDeviceName),
                connectedHostAddress = effectiveConnected?.address,
                pairedHosts = hosts
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToHost(context: Context, address: String): Boolean {
        val appCtx = context.applicationContext
        if (!hasConnectPermission(appCtx)) return false
        val adapter = bluetoothAdapter ?: appCtx.getSystemService(BluetoothManager::class.java)?.adapter ?: return false
        val proxy = hidDevice
        if (proxy == null || !_state.value.isHidRegistered) {
            synchronized(lifecycleLock) {
                pendingConnectAddress = address
            }
            startHidProfile(appCtx)
            return true
        }
        val target = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: return false
        connectedDevice?.takeIf { it.address != address }?.let { prev ->
            runCatching { proxy.disconnect(prev) }
        }
        return runCatching { proxy.connect(target) }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun disconnectCurrentHost(context: Context) {
        if (!hasConnectPermission(context)) return
        val proxy = hidDevice ?: return
        val dev = connectedDevice ?: return
        runCatching { proxy.disconnect(dev) }
    }

    @SuppressLint("MissingPermission")
    fun stopAndUnregister(context: Context) {
        val appCtx = context.applicationContext
        val proxy: BluetoothHidDevice?
        val adapter: BluetoothAdapter?
        val activeDev: BluetoothDevice?
        synchronized(lifecycleLock) {
            proxy = hidDevice
            adapter = bluetoothAdapter
            activeDev = connectedDevice
            hidDevice = null
            bluetoothAdapter = null
            connectedDevice = null
            pendingConnectAddress = null
            isRequestingProxy = false
            isRegisteringApp = false
        }
        if (proxy != null && hasConnectPermission(appCtx)) {
            activeDev?.let { dev -> runCatching { proxy.disconnect(dev) } }
            runCatching { proxy.unregisterApp() }
            runCatching { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy) }
        }
        _state.value = BluetoothHidState()
    }

    @SuppressLint("MissingPermission")
    suspend fun sendMacKeyboardIdentifyKey(
        context: Context,
        isRightShiftLeftSlash: Boolean = false
    ): Result<Unit> {
        val stroke = if (isRightShiftLeftSlash) {
            HidKeyMapper.MAC_ANSI_IDENTIFY_SLASH
        } else {
            HidKeyMapper.MAC_ANSI_IDENTIFY_Z
        }
        return sendStrokesInternal(context, listOf(stroke))
    }

    @SuppressLint("MissingPermission")
    suspend fun typeTextToConnectedHost(
        context: Context,
        text: String,
        appendEnter: Boolean = false
    ): Result<Unit> {
        val strokes = HidKeyMapper.mapText(text, appendEnter = appendEnter)
            ?: return Result.failure(IllegalArgumentException("UNSUPPORTED_NON_ASCII"))
        return sendStrokesInternal(context, strokes)
    }

    @SuppressLint("MissingPermission")
    private suspend fun sendStrokesInternal(
        context: Context,
        strokes: List<HidKeyMapper.HidKeyStroke>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!hasConnectPermission(context)) {
            return@withContext Result.failure(SecurityException("NO_BLUETOOTH_PERMISSION"))
        }
        val proxy = hidDevice ?: return@withContext Result.failure(IllegalStateException("HID_NOT_READY"))
        val target = connectedDevice ?: return@withContext Result.failure(IllegalStateException("HOST_NOT_CONNECTED"))

        typingMutex.withLock {
            _state.update { it.copy(isTyping = true) }
            try {
                proxy.sendReport(target, REPORT_ID_DEFAULT, HidKeyMapper.KEY_UP_REPORT)
                delay(INTER_KEY_GAP_MS)

                for (stroke in strokes) {
                    val sentDown = proxy.sendReport(
                        target,
                        REPORT_ID_DEFAULT,
                        HidKeyMapper.buildInputReport(stroke)
                    )
                    if (!sentDown) {
                        return@withLock Result.failure(IllegalStateException("REPORT_SEND_FAILED"))
                    }
                    delay(KEY_DOWN_HOLD_MS)
                    proxy.sendReport(target, REPORT_ID_DEFAULT, HidKeyMapper.KEY_UP_REPORT)
                    delay(INTER_KEY_GAP_MS)
                }
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AppLog.w("BluetoothHid", "Error sending HID keystrokes", e)
                Result.failure(e)
            } finally {
                runCatching { proxy.sendReport(target, REPORT_ID_DEFAULT, HidKeyMapper.KEY_UP_REPORT) }
                _state.update { it.copy(isTyping = false) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice?): String {
        if (device == null) return ""
        return runCatching { device.name?.takeIf { it.isNotBlank() } }.getOrNull() ?: device.address
    }
}
