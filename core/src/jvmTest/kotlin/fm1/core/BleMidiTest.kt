package fm1.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BLE MIDI MVP: transport kind, reduced LCP profile for BLE, and capability gating of USB-only
 * operations (restore `.loom8`, sample bank) with a fake AssistantDevice of kind BLE_MIDI.
 */
class BleMidiTest {
    private class FakeBleDevice : AssistantDevice {
        val restoreCalls = ArrayList<Int>()
        val bankCalls = ArrayList<Pair<Int, List<Int>>>()
        val lcpCalls = ArrayList<Int>()
        val notes = ArrayList<String>()
        override val kind: TransportKind = TransportKind.BLE_MIDI
        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "FM-1 BLE", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, name = "FM-1 BLE", firmware = Fm1Firmware.LOOM8.id)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = true
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
        override suspend fun master(value: Int): Boolean = true
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}
        override suspend fun restoreLoom8(data: ByteArray, timeoutMs: Long): RestoreResult {
            restoreCalls += data.size
            return RestoreResult(ok = true, stage = "awaiting_sel", awaitingSel = true, bytesSent = data.size)
        }
        override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply {
            bankCalls += cmd to args.toList()
            return BankReply(ok = true, data = listOf(1))
        }
        override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
            lcpCalls += cmd
            return LcpCommandResult(ok = true, ack = LcpReply.Ack(1, cmd, Lcp.ERR_OK, 1))
        }
        override suspend fun lcpState(): LcpState = LcpState(available = true, hello = LcpReply.HelloReply(1, 1, 0, 47, 0x9D, 8, 8, 0, 1, 0, 1))
        override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
            this.notes += notes.joinToString(",") { "${it.note}:${it.velocity}" } + (if (on) ":on" else ":off")
            return DeviceResult(true)
        }
        override suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult = DeviceResult(true)
    }

    private class UsbFakeDevice : AssistantDevice {
        var restoreCalls = 0
        var bankCalls = 0
        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = true, firmware = Fm1Firmware.LOOM8.id)
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, firmware = Fm1Firmware.LOOM8.id)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean = false
        override suspend fun setFirmware(fw: Fm1Firmware) {}
        override suspend fun restoreLoom8(data: ByteArray, timeoutMs: Long): RestoreResult {
            restoreCalls++
            return RestoreResult(ok = true, stage = "awaiting_sel", awaitingSel = true, bytesSent = data.size)
        }
        override suspend fun bankRequest(cmd: Int, args: IntArray, timeoutMs: Long): BankReply {
            bankCalls++
            return BankReply(ok = true, data = listOf(2, 1))
        }
    }

    @Test fun transportKindAndDeviceDescCarryKindAndAddress() {
        assertEquals(TransportKind.USB_MIDI, TransportKind.parse("usb"))
        assertEquals(TransportKind.BLE_MIDI, TransportKind.parse("ble"))
        assertEquals(TransportKind.WEB, TransportKind.parse("WEB"))
        assertEquals(TransportKind.USB_MIDI, TransportKind.parse(null))
        assertEquals(TransportKind.USB_MIDI, TransportKind.parse("garbage"))
        assertEquals(4, TransportKind.entries.size)
        val usb = DeviceDesc("FM-1")
        assertFalse(usb.isBle)
        assertEquals(TransportKind.USB_MIDI, usb.kind)
        assertNull(usb.address)
        val ble = DeviceDesc("FM-1 A1B2", kind = TransportKind.BLE_MIDI, address = "AA:BB:CC:DD:EE:01")
        assertTrue(ble.isBle)
        assertEquals("AA:BB:CC:DD:EE:01", ble.address)
        // Defaults on the interfaces keep existing transports/links USB-MIDI.
        val t = object : Transport {
            override suspend fun list(): List<DeviceDesc> = emptyList()
            override suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc? = null
            override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? = null
        }
        assertEquals(TransportKind.USB_MIDI, t.kind)
        val link = object : SysexLink {
            override suspend fun send(message: ByteArray) {}
            override suspend fun receive(timeoutMs: Long): ByteArray? = null
            override fun close() {}
        }
        assertEquals(TransportKind.USB_MIDI, link.kind)
    }

    @Test fun bleLcpProfileDropsMetersAndMirrorAndWidensPoll() {
        assertEquals(Lcp.DEFAULT_CAPS, TransportLcpProfile.lcpCaps(TransportKind.USB_MIDI))
        assertEquals(0x9F, TransportLcpProfile.lcpCaps(TransportKind.USB_MIDI))
        assertEquals(0x9D, TransportLcpProfile.lcpCaps(TransportKind.BLE_MIDI))
        assertEquals(0, TransportLcpProfile.lcpCaps(TransportKind.BLE_MIDI) and Lcp.CAP_METERS, "BLE caps must not request METERS")
        assertEquals(0, TransportLcpProfile.lcpCaps(TransportKind.BLE_MIDI) and Lcp.CAP_MIRROR, "BLE caps must not request MIRROR")
        assertTrue(TransportLcpProfile.lcpCaps(TransportKind.BLE_MIDI) and Lcp.CAP_STATE != 0)
        assertTrue(TransportLcpProfile.lcpCaps(TransportKind.BLE_MIDI) and Lcp.CAP_DRUM_HITS != 0)
        assertEquals(67, TransportLcpProfile.lcpMeterMs(TransportKind.USB_MIDI))
        assertEquals(127, TransportLcpProfile.lcpMeterMs(TransportKind.BLE_MIDI))
        assertEquals(250L, TransportLcpProfile.pollIntervalMs(TransportKind.USB_MIDI))
        assertEquals(500L, TransportLcpProfile.pollIntervalMs(TransportKind.BLE_MIDI))
        assertTrue(TransportLcpProfile.mirrorAllowed(TransportKind.USB_MIDI))
        assertFalse(TransportLcpProfile.mirrorAllowed(TransportKind.BLE_MIDI))
        assertFalse(TransportLcpProfile.usbOnlyTransport(TransportKind.USB_MIDI))
        assertTrue(TransportLcpProfile.usbOnlyTransport(TransportKind.BLE_MIDI))
        // The BLE HELLO arg list is 7-bit and carries the reduced caps.
        val hello = LcpCmd.hello(caps = TransportLcpProfile.lcpCaps(TransportKind.BLE_MIDI), meterMs = TransportLcpProfile.lcpMeterMs(TransportKind.BLE_MIDI))
        assertEquals(0x9D, hello[0] or (hello[1] shl 7))
        assertEquals(127, hello[2])
        val frame = Lcp.encode(Lcp.CMD_HELLO, 1, hello)
        assertTrue(Lcp.isLcpFrame(frame))
        assertTrue(frame.all { it.toInt() and 0x80 == 0 || it == 0xF0.toByte() || it == 0xF7.toByte() })
    }

    @Test fun bleFakeDeviceBlocksRestoreAndBankWithoutSendingAndAllowsLcpNotesPatterns() = runBlocking {
        val fake = FakeBleDevice()
        val guarded = UsbOnlyGuard(fake)
        assertEquals(TransportKind.BLE_MIDI, guarded.kind)

        val restore = guarded.restoreLoom8(ByteArray(64) { 1 })
        assertFalse(restore.ok)
        assertEquals("unsupported", restore.stage)
        assertTrue(restore.error!!.contains("Bluetooth MIDI") && restore.error!!.contains("USB"), restore.error)
        assertTrue(fake.restoreCalls.isEmpty(), "restore must fail before any frame is sent over BLE")

        val bank = guarded.bankRequest(Bank.CMD_INFO, intArrayOf(), 1000)
        assertFalse(bank.ok)
        assertTrue(bank.error!!.contains("Bluetooth MIDI") && bank.error!!.contains("USB"), bank.error)
        assertEquals(BLE_BANK_UNAVAILABLE, bank.error)
        assertTrue(fake.bankCalls.isEmpty(), "no bank frame may be sent over BLE")

        // LCP (patterns/transport/etc.) works over BLE.
        val lcp = guarded.lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(1), 500)
        assertTrue(lcp.ok)
        assertEquals(listOf(Lcp.CMD_TRANSPORT_SET), fake.lcpCalls)
        val state = guarded.lcpState()
        assertTrue(state.available)
        assertEquals(0x9D, state.hello!!.caps)
        // Notes / CC / step record (raw MIDI) are not blocked.
        assertTrue(guarded.midiNote(listOf(MidiNoteSpec(60, 100)), 13, on = true).ok)
        assertTrue(guarded.midiCc(13, 74, 64).ok)
        assertEquals(1, fake.notes.size)
        assertEquals("60:100:on", fake.notes.first())
    }

    @Test fun usbDeviceStillAllowsRestoreAndBankThroughTheGuard() = runBlocking {
        val fake = UsbFakeDevice()
        val guarded = UsbOnlyGuard(fake)
        assertEquals(TransportKind.USB_MIDI, guarded.kind)
        assertTrue(guarded.restoreLoom8(ByteArray(16)).ok)
        assertTrue(guarded.bankRequest(Bank.CMD_INFO, intArrayOf(), 1000).ok)
        assertEquals(1, fake.restoreCalls)
        assertEquals(1, fake.bankCalls)
    }

    @Test fun bleErrorsMentionUsbAndAreDistinctFromGenericUnavailable() = runBlocking {
        assertTrue(BLE_RESTORE_UNAVAILABLE.contains("USB") && BLE_RESTORE_UNAVAILABLE != RESTORE_UNAVAILABLE)
        assertTrue(BLE_BANK_UNAVAILABLE.contains("USB") && BLE_BANK_UNAVAILABLE != BANK_UNAVAILABLE)
        assertEquals(BLE_RESTORE_UNAVAILABLE, UsbOnlyGuard(FakeBleDevice()).restoreLoom8(ByteArray(1)).error)
    }
}