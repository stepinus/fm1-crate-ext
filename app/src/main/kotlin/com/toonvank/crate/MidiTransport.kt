package com.toonvank.crate

import android.content.Context
import android.hardware.usb.UsbDevice
import android.media.midi.*
import android.os.Handler
import android.os.Looper
import fm1.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** [Transport] over android.media.midi (USB-MIDI host). The unit re-enumerates during an update; we re-scan. */
class MidiTransport(context: Context, private val aliases: () -> Set<String> = { emptySet() }) : Transport {
    override val kind: TransportKind = TransportKind.USB_MIDI
    private val mm = context.getSystemService(Context.MIDI_SERVICE) as MidiManager
    private val main = Handler(Looper.getMainLooper())
    val devices = MutableStateFlow<List<Pair<MidiDeviceInfo, DeviceDesc>>>(emptyList())
    private val links = ConcurrentHashMap<Int, MidiLink>()

    init {
        refresh()
        mm.registerDeviceCallback(object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(info: MidiDeviceInfo) = refresh()
            override fun onDeviceRemoved(info: MidiDeviceInfo) { links.remove(info.id)?.markLost(); refresh() }
        }, main)
    }

    @Suppress("DEPRECATION")
    private fun describe(info: MidiDeviceInfo): DeviceDesc {
        val p = info.properties
        val name = p.getString(MidiDeviceInfo.PROPERTY_NAME) ?: p.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: "?"
        val usb = runCatching { p.getParcelable<UsbDevice>(MidiDeviceInfo.PROPERTY_USB_DEVICE) }.getOrNull()
        // Some units enumerate under another name; the user can tell us a device is an FM-1.
        val shown = if (name in aliases()) "FM-1 ($name)" else name
        return DeviceDesc(shown, usb?.vendorId, usb?.productId, info.id)
    }

    @Suppress("DEPRECATION")
    fun refresh() { devices.value = mm.devices.filter { it.inputPortCount > 0 && it.outputPortCount > 0 }.map { it to describe(it) } }

    override suspend fun list(): List<DeviceDesc> = devices.value.map { it.second }

    override suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc? = devices.value.firstOrNull { match(it.second) }?.second

    override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? = withTimeoutOrNull(timeoutMs) {
        var link: SysexLink? = null
        while (link == null) {
            val cand = devices.value.firstOrNull { match(it.second) }
            if (cand != null) link = openInfo(cand.first)
            if (link == null) delay(250)
        }
        link
    }

    /** Null if the device cannot be opened (already gone after a re-enumeration, busy, ...): the caller retries. */
    private suspend fun openInfo(info: MidiDeviceInfo): SysexLink? = try {
        // If we were cancelled while the system was opening it, close the late device instead of leaking it.
        val dev: MidiDevice? = suspendCancellableCoroutine { c -> mm.openDevice(info, { d -> c.resume(d) { _ -> d?.close() } }, main) }
        if (dev == null) null else {
            val inPort = dev.openInputPort(0)
            val outPort = dev.openOutputPort(0)
            if (inPort == null || outPort == null) { runCatching { inPort?.close(); outPort?.close(); dev.close() }; null }
            else MidiLink(dev, inPort, outPort, describe(info)).also { links[info.id] = it }
        }
    } catch (e: CancellationException) { throw e
    } catch (e: Exception) { refresh(); null }

    /** Descriptions of everything attached, for the UI/log. */
    fun describeAll(): List<DeviceDesc> = devices.value.map { it.second }
}

/**
 * Routes [Transport] calls to the USB-MIDI or Bluetooth LE MIDI transport depending on the user's
 * choice, and reports the active [TransportKind] so the assistant controller picks the right LCP
 * profile and gates USB-only operations (restore `.loom8`, sample bank).
 */
class MidiTransportHub(private val usb: Transport, private val ble: Transport) : Transport {
    @Volatile var activeKind: TransportKind = TransportKind.USB_MIDI
    override val kind: TransportKind get() = activeKind
    private fun current(): Transport = if (activeKind == TransportKind.BLE_MIDI) ble else usb
    fun selectUsb() { activeKind = TransportKind.USB_MIDI }
    fun selectBle() { activeKind = TransportKind.BLE_MIDI }
    override suspend fun list(): List<DeviceDesc> = current().list()
    override suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc? = current().present(match)
    override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? = current().open(timeoutMs, match)
}

class MidiLink(private val device: MidiDevice, private val inPort: MidiInputPort, private val outPort: MidiOutputPort, override val desc: DeviceDesc? = null, override val kind: TransportKind = TransportKind.USB_MIDI) : SysexLink {
    private val rx = Channel<ByteArray>(Channel.UNLIMITED)
    /** Non-SysEx messages (channel/system common/real-time), bounded so clock/CC floods cannot grow memory. */
    private val rawRx = Channel<MidiMessage>(RAW_QUEUE)
    private val lostSig = CompletableDeferred<Unit>()
    @Volatile private var lost = false
    private val parser = MidiStreamParser()

    init {
        outPort.connect(object : MidiReceiver() {
            override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                for (m in parser.feed(msg, offset, count)) {
                    // SysEx frames keep the old path (LCP/SR/mirror/restore); everything else goes to rawRx.
                    if (m is MidiMessage.SysEx) rx.trySend(m.bytes) else rawRx.trySend(m)
                }
            }
        })
    }

    fun markLost() { lost = true; lostSig.complete(Unit) }

    override suspend fun send(message: ByteArray) {
        if (lost) throw LinkLost()
        val chunk = minOf(inPort.maxMessageSize, 960).coerceAtLeast(16)
        try {
            withContext(Dispatchers.IO) {
                var o = 0
                while (o < message.size) { val n = minOf(chunk, message.size - o); inPort.send(message, o, n); o += n }
            }
        } catch (e: java.io.IOException) { markLost(); throw LinkLost("USB write failed: ${e.message}") }
    }

    override suspend fun receive(timeoutMs: Long): ByteArray? {
        rx.tryReceive().getOrNull()?.let { return it }
        if (lost) throw LinkLost()
        val got = withTimeoutOrNull(timeoutMs) { select<ByteArray?> { rx.onReceive { it }; lostSig.onAwait { null } } }
        if (got != null) return got
        if (lost) throw LinkLost()
        return null
    }

    override suspend fun receiveMessage(timeoutMs: Long): MidiMessage? {
        rx.tryReceive().getOrNull()?.let { return MidiMessage.SysEx(it) }
        rawRx.tryReceive().getOrNull()?.let { return it }
        if (lost) throw LinkLost()
        val got = withTimeoutOrNull(timeoutMs) {
            select<MidiMessage?> {
                rx.onReceive { MidiMessage.SysEx(it) }
                rawRx.onReceive { it }
                lostSig.onAwait { null }
            }
        }
        if (got != null) return got
        if (lost) throw LinkLost()
        return null
    }

    override fun close() { runCatching { outPort.close(); inPort.close(); device.close() } }

    private companion object {
        /** Buffered incoming non-SysEx messages; older ones are dropped once full. */
        const val RAW_QUEUE = 512
    }
}
