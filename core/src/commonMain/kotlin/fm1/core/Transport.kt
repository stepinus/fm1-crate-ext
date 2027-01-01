package fm1.core

/** One open MIDI connection exchanging complete messages (SysEx frames and raw channel/real-time messages). */
interface SysexLink : AutoCloseable {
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

data class DeviceDesc(val name: String, val vendorId: Int? = null, val productId: Int? = null, val id: Int = 0) {
    /** The update loader enumerates under a different name/ids ("ota-FM-1_015", 4D4A:4155, ...). */
    val isLoader: Boolean get() = name.startsWith("ota-") || name.contains("Update", ignoreCase = true) ||
        (vendorId == 0x4D4A && productId == 0x4155) || (vendorId == 0x1209 && productId == 0x0002)
}

interface Transport {
    /** Everything currently attached. */
    suspend fun list(): List<DeviceDesc>
    /** Currently attached devices matching [match]. */
    suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc?
    /** Wait up to [timeoutMs] for a matching device to appear, then open it. Null on timeout. */
    suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink?
}
