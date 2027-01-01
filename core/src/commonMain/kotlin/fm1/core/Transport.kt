package fm1.core

/**
 * Which physical/simulated link a [Transport]/[SysexLink]/[AssistantDevice] talks over.
 * Used to pick a safe LCP profile and to gate USB-only operations (restore `.loom8`, sample bank).
 */
enum class TransportKind(val id: String) {
    USB_MIDI("usb"),
    BLE_MIDI("ble"),
    WEB("web"),
    FAKE("fake");

    companion object {
        fun parse(raw: String?): TransportKind =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: USB_MIDI
    }
}

/** One open MIDI connection exchanging complete messages (SysEx frames and raw channel/real-time messages). */
interface SysexLink : AutoCloseable {
    /** Link kind; BLE links carry LCP/notes but not the USB-only restore/bank traffic. */
    val kind: TransportKind get() = TransportKind.USB_MIDI
    /** Which device this link is open to (null if the transport cannot say). */
    val desc: DeviceDesc? get() = null
    suspend fun send(message: ByteArray)
    /** Next complete SysEx message, or null on timeout. Throws [LinkLost] if the device disappeared. */
    suspend fun receive(timeoutMs: Long): ByteArray?

    /**
     * Next complete MIDI message of any kind from the device: a SysEx frame or a raw non-SysEx
     * message (channel/system common/real-time), whichever arrives first; null on timeout. The
     * default wraps [receive] so links that only carry SysEx keep working.
     */
    suspend fun receiveMessage(timeoutMs: Long): MidiMessage? =
        receive(timeoutMs)?.let { MidiMessage.SysEx(it) }

    /** Sends raw MIDI bytes as one message (note/CC/real-time/SysEx). Default: [send]. */
    suspend fun sendRaw(bytes: ByteArray) = send(bytes)
}

class LinkLost(msg: String = "device disconnected") : Exception(msg)

data class DeviceDesc(
    val name: String,
    val vendorId: Int? = null,
    val productId: Int? = null,
    val id: Int = 0,
    /** How the device is attached (USB-MIDI or Bluetooth LE MIDI). */
    val kind: TransportKind = TransportKind.USB_MIDI,
    /** Bluetooth MAC address for BLE devices; null for USB. */
    val address: String? = null,
) {
    /** The update loader enumerates under a different name/ids ("ota-FM-1_015", 4D4A:4155, ...). */
    val isLoader: Boolean get() = name.startsWith("ota-") || name.contains("Update", ignoreCase = true) ||
        (vendorId == 0x4D4A && productId == 0x4155) || (vendorId == 0x1209 && productId == 0x0002)
    val isBle: Boolean get() = kind == TransportKind.BLE_MIDI
}

object TransportLcpProfile {
    /** Caps negotiated over USB-MIDI (firmware default 0x9F). */
    const val USB_CAPS: Int = Lcp.DEFAULT_CAPS
    /** BLE profile: STATE|DRUM_HITS|AUTO_SNAP|PATSONG|MENU (0x9D) — no METERS stream, no MIRROR pixels. */
    const val BLE_CAPS: Int = Lcp.DEFAULT_CAPS and Lcp.CAP_METERS.inv() and Lcp.CAP_MIRROR.inv()
    /** USB meter stream cadence (firmware default 67 ms). */
    const val USB_METER_MS: Int = 67
    /** BLE: 7-bit maximum, and METERS is not requested at all so no meter stream is emitted. */
    const val BLE_METER_MS: Int = 127
    /** Read-loop wait/poll window: 250 ms on USB (unchanged), 500 ms on BLE to spare the 96-byte TX queue. */
    const val USB_POLL_MS: Long = 250L
    const val BLE_POLL_MS: Long = 500L

    fun lcpCaps(kind: TransportKind): Int = if (kind == TransportKind.BLE_MIDI) BLE_CAPS else USB_CAPS
    fun lcpMeterMs(kind: TransportKind): Int = if (kind == TransportKind.BLE_MIDI) BLE_METER_MS else USB_METER_MS
    fun pollIntervalMs(kind: TransportKind): Long = if (kind == TransportKind.BLE_MIDI) BLE_POLL_MS else USB_POLL_MS
    /** Screen-mirror streams are far too heavy for the BLE 96-byte TX queue; never start them over BLE. */
    fun mirrorAllowed(kind: TransportKind): Boolean = kind != TransportKind.BLE_MIDI
    /** Sample bank and `.loom8` restore are USB-MIDI only (firmware drops them on BLE). */
    fun usbOnlyTransport(kind: TransportKind): Boolean = kind == TransportKind.BLE_MIDI
}

interface Transport {
    /** How this transport attaches its devices (USB-MIDI by default). */
    val kind: TransportKind get() = TransportKind.USB_MIDI
    /** Everything currently attached. */
    suspend fun list(): List<DeviceDesc>
    /** Currently attached devices matching [match]. */
    suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc?
    /** Wait up to [timeoutMs] for a matching device to appear, then open it. Null on timeout. */
    suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink?
}
