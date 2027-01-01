package com.toonvank.crate

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.midi.MidiDevice
import android.media.midi.MidiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import fm1.core.DeviceDesc
import fm1.core.SysexLink
import fm1.core.Transport
import fm1.core.TransportKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume

/** BLE MIDI identifiers of the FM-1 standard Android Bluetooth MIDI peripheral (firmware 0.47). */
object BleMidi {
    /** Standard BLE-MIDI service UUID advertised by the FM-1. */
    const val SERVICE_UUID = "03B80E5A-EDE8-4B33-A751-6CE34EC4C700"
    /** Standard BLE-MIDI GATT characteristic UUID (handled internally by MidiManager). */
    const val CHAR_UUID = "7772E5DB-3868-4112-A1A9-F2669D106BF3"
    /** Advertised name prefix; the full name is "FM-1 XXXX". */
    const val NAME_PREFIX = "FM-1"
    const val SCAN_TIMEOUT_MS = 12_000L
    const val OPEN_TIMEOUT_MS = 10_000L
    val SERVICE_PARCEL: ParcelUuid = ParcelUuid(UUID.fromString(SERVICE_UUID))
}

/** One discovered FM-1 over Bluetooth LE. */
data class BleMidiDevice(val name: String, val address: String)

/** Scanner state for the UI: searching flag, de-duplicated results by MAC, honest error text. */
data class BleScanState(
    val scanning: Boolean = false,
    val results: List<BleMidiDevice> = emptyList(),
    val error: String? = null,
)

/** Runtime permissions needed for BLE scan + Bluetooth MIDI connect on API 26..36. */
object BleMidiPermissions {
    fun required(sdk: Int = Build.VERSION.SDK_INT): Array<String> =
        if (sdk >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun missing(context: Context): List<String> =
        required().filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    fun has(context: Context): Boolean = missing(context).isEmpty()

    /** Human-readable Russian names of the missing permissions (so a partial grant names what is lacking). */
    fun describeMissing(missing: Collection<String>): String {
        val names = missing.joinToString(", ") {
            when (it) {
                Manifest.permission.BLUETOOTH_SCAN -> "поиск Bluetooth (BLUETOOTH_SCAN)"
                Manifest.permission.BLUETOOTH_CONNECT -> "подключение Bluetooth (BLUETOOTH_CONNECT)"
                Manifest.permission.ACCESS_FINE_LOCATION -> "геолокация (ACCESS_FINE_LOCATION)"
                else -> it.substringAfterLast('.')
            }
        }
        return "Нужны разрешения Bluetooth: не выдано $names — выдай их в настройках и повтори поиск"
    }
}

/**
 * [Transport] over Android's stock Bluetooth LE MIDI path: [MidiManager.openBluetoothDevice]
 * builds the GATT client (service discovery, MTU, notifications, writes) and hands back an ordinary
 * [MidiDevice], so the existing [MidiLink] carries LCP/notes/CC/clock over BLE unchanged.
 *
 * Scanning filters by the standard BLE-MIDI service UUID or the "FM-1" name prefix, dedupes by MAC
 * and stops on timeout; the last connected FM-1 (MAC + name) is remembered in SharedPreferences.
 */
class BleMidiTransport(private val context: Context, private val prefs: SharedPreferences) : Transport {
    override val kind: TransportKind = TransportKind.BLE_MIDI

    private val mm = context.getSystemService(Context.MIDI_SERVICE) as MidiManager
    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val _scanState = MutableStateFlow(BleScanState())
    val scanState: StateFlow<BleScanState> = _scanState.asStateFlow()
    private val found = LinkedHashMap<String, BleMidiDevice>()
    private var callback: ScanCallback? = null
    private var scanTimeout: Runnable? = null
    /** Current scan generation; bumped on start/stop so late callbacks from a finished scan are ignored. */
    private var scanToken = 0L

    /** Chosen/last FM-1 to open; set from the scan list or restored from prefs. */
    @Volatile private var target: BleMidiDevice? = lastTarget()

    private fun lastTarget(): BleMidiDevice? {
        val mac = prefs.getString(KEY_MAC, null)?.trim().orEmpty()
        if (mac.isBlank()) return null
        val name = prefs.getString(KEY_NAME, null)?.trim().orEmpty().ifBlank { "FM-1" }
        return BleMidiDevice(name, mac)
    }

    fun setTarget(name: String, address: String) {
        val d = BleMidiDevice(name.ifBlank { "FM-1" }, address.trim())
        target = d
        prefs.edit().putString(KEY_MAC, d.address).putString(KEY_NAME, d.name).apply()
    }

    fun target(): BleMidiDevice? = target
    fun savedTarget(): BleMidiDevice? = lastTarget()

    // ---- scanning ----

    /** Starts a 12 s scan; checks adapter/permissions and reports a readable error instead of crashing. */
    fun startScan() {
        stopScan()
        found.clear()
        val missing = BleMidiPermissions.missing(context)
        if (missing.isNotEmpty()) {
            _scanState.value = BleScanState(scanning = false, error = "Нужны разрешения Bluetooth (поиск и подключение) — выдай их и повтори")
            return
        }
        val a = adapter
        if (a == null) {
            _scanState.value = BleScanState(scanning = false, error = "Bluetooth недоступен на этом устройстве")
            return
        }
        if (!a.isEnabled) {
            _scanState.value = BleScanState(scanning = false, error = "Bluetooth выключен — включи Bluetooth и повтори поиск")
            return
        }
        val scanner = runCatching { a.bluetoothLeScanner }.getOrNull()
        if (scanner == null) {
            _scanState.value = BleScanState(scanning = false, error = "Bluetooth-сканер недоступен — включи Bluetooth и повтори поиск")
            return
        }
        val token = ++scanToken
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (token == scanToken) onFound(result, token)
            }
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                if (token == scanToken) for (r in results) onFound(r, token)
            }
            override fun onScanFailed(errorCode: Int) {
                if (token != scanToken) return
                stopScan()
                _scanState.value = _scanState.value.copy(scanning = false, error = "Поиск BLE не удался (код $errorCode)")
            }
        }
        callback = cb
        _scanState.value = BleScanState(scanning = true, results = emptyList(), error = null)
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val started = runCatching { scanner.startScan(null, settings, cb) }
        if (started.isFailure) {
            callback = null
            _scanState.value = BleScanState(scanning = false, error = "Не удалось начать поиск Bluetooth: ${started.exceptionOrNull()?.message?.take(120)}")
            return
        }
        val timeout = Runnable {
            if (callback === cb && token == scanToken) {
                stopScan()
                _scanState.value = _scanState.value.copy(scanning = false)
            }
        }
        scanTimeout = timeout
        main.postDelayed(timeout, BleMidi.SCAN_TIMEOUT_MS)
    }

    fun stopScan() {
        scanToken++
        scanTimeout?.let { runCatching { main.removeCallbacks(it) } }
        scanTimeout = null
        val cb = callback
        callback = null
        if (cb != null) {
            val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull()
            runCatching { scanner?.stopScan(cb) }
        }
        if (_scanState.value.scanning) _scanState.value = _scanState.value.copy(scanning = false)
    }

    private fun onFound(result: ScanResult, token: Long) {
        // A scan result arriving after stop/timeout must neither add devices nor resurrect scanning=true.
        if (token != scanToken || !_scanState.value.scanning) return
        val device = result.device ?: return
        val addr = device.address ?: return
        val recName = runCatching { result.scanRecord?.deviceName }.getOrNull()
        val devName = runCatching { device.name }.getOrNull()
        val name = devName?.takeIf { it.isNotBlank() } ?: recName?.takeIf { it.isNotBlank() }
        val services = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
        val matchesService = services.any { it == BleMidi.SERVICE_PARCEL.uuid }
        val matchesName = name?.startsWith(BleMidi.NAME_PREFIX, ignoreCase = true) == true
        if (!matchesService && !matchesName) return
        // Name may arrive only in the scan response; until then show the address instead of a fake name.
        val shown = name ?: addr
        found[addr] = BleMidiDevice(shown, addr)
        _scanState.value = _scanState.value.copy(scanning = true, results = found.values.toList(), error = null)
    }

    // ---- Transport ----

    private fun foundDescs(): List<DeviceDesc> =
        _scanState.value.results.map { DeviceDesc(it.name, null, null, 0, TransportKind.BLE_MIDI, it.address) }

    override suspend fun list(): List<DeviceDesc> = foundDescs()

    override suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc? = foundDescs().firstOrNull(match)

    override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
        val t = target ?: _scanState.value.results.firstOrNull { match(DeviceDesc(it.name, null, null, 0, TransportKind.BLE_MIDI, it.address)) }
        if (t == null) return null
        val a = adapter ?: return null
        val device: BluetoothDevice = runCatching { a.getRemoteDevice(t.address) }.getOrNull() ?: return null
        val opened = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<MidiDevice?> { c ->
                val listener = MidiManager.OnDeviceOpenedListener { d -> c.resume(d) { _ -> d?.close() } }
                try {
                    mm.openBluetoothDevice(device, listener, main)
                } catch (e: Exception) {
                    c.resume(null)
                }
            }
        }
        if (opened == null) return null
        val inPort = runCatching { opened.openInputPort(0) }.getOrNull()
        val outPort = runCatching { opened.openOutputPort(0) }.getOrNull()
        if (inPort == null || outPort == null) {
            runCatching { inPort?.close(); outPort?.close(); opened.close() }
            return null
        }
        val desc = DeviceDesc(t.name.ifBlank { "FM-1" }, null, null, 0, TransportKind.BLE_MIDI, t.address)
        setTarget(desc.name, t.address)
        return MidiLink(opened, inPort, outPort, desc, TransportKind.BLE_MIDI)
    }

    private companion object {
        const val KEY_MAC = "ble_midi_mac"
        const val KEY_NAME = "ble_midi_name"
    }
}