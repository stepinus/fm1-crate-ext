package fm1.core

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Firmware detection on a physical FM-1: LOOM-8 SR HELLO first, USB name heuristic as fallback. */
class FirmwareDetectTest {
    private fun hex(b: ByteArray): List<Int> = b.map { it.toInt() and 0xFF }

    private class FakeLink(
        override val desc: DeviceDesc? = null,
        inbox: List<ByteArray> = emptyList(),
    ) : SysexLink {
        val sent = ArrayList<ByteArray>()
        val queue = ArrayDeque(inbox)
        override suspend fun send(message: ByteArray) { sent += message.copyOf() }
        override suspend fun receive(timeoutMs: Long): ByteArray? = queue.removeFirstOrNull()
        override fun close() {}
    }

    private fun frame(vararg body: Int): ByteArray {
        val out = ByteArray(body.size + 2)
        out[0] = 0xF0.toByte()
        for (i in body.indices) out[1 + i] = body[i].toByte()
        out[out.lastIndex] = 0xF7.toByte()
        return out
    }

    private fun helloFrame(ver: Int = 1, name: String, words: String = "https://example.com/sr") =
        frame(*intArrayOf(0x7D, 0x53, 0x52, Loom8SysEx.SR_HELLO, ver), *name.map { it.code }.toIntArray(), 0, *words.map { it.code }.toIntArray())

    private fun sayFrame(flags: Int = 1, text: String = "Arrange page 1 of 9: Playing") =
        frame(*intArrayOf(0x7D, 0x53, 0x52, Loom8SysEx.SR_SAY, flags), *text.map { it.code }.toIntArray())

    @Test fun srHelloIdentifiesOfficialLoom8EvenWithPlainFm1UsbName() = runTest {
        // Official LOOM-8 v0.46 enumerates as a plain FM-1 (4c4a:c755) but answers SR HELLO.
        val link = FakeLink(DeviceDesc("FM-1", 0x4C4A, 0xC755), listOf(helloFrame(name = "FM-1")))
        val d = Fm1FirmwareDetector.detect(link, link.desc, 100)
        assertEquals(Fm1Firmware.LOOM8, d.firmware)
        assertEquals(FirmwareDetectSource.SR, d.source)
        assertTrue(d.conclusive)
        assertEquals("SR v1", d.version)
        assertEquals("FM-1", d.deviceName)
        // Exactly the SR HELLO + WHERE probe (then BYE) was sent; no LC frames touch the unit.
        assertEquals(hex(Loom8SysEx.srHello()), hex(link.sent[0]))
        assertEquals(hex(Loom8SysEx.srWhere()), hex(link.sent[1]))
        assertEquals(hex(Loom8SysEx.srBye()), hex(link.sent.last()))
        assertTrue(link.sent.none { it.size > 3 && (it[2].toInt() and 0xFF) == 0x4C && (it[3].toInt() and 0xFF) == 0x43 })
    }

    @Test fun srHelloNameCarriesVersionWhenReported() = runTest {
        val d = Fm1FirmwareDetector.detect(FakeLink(inbox = listOf(helloFrame(name = "LOOM-8 v0.46"))), timeoutMs = 100)
        assertEquals(Fm1Firmware.LOOM8, d.firmware)
        assertEquals("v0.46", d.version)
        assertEquals("LOOM-8 v0.46", d.deviceName)
    }

    @Test fun srSayOnlyAlsoIdentifiesLoom8() = runTest {
        val d = Fm1FirmwareDetector.detect(FakeLink(inbox = listOf(sayFrame())), timeoutMs = 100)
        assertEquals(Fm1Firmware.LOOM8, d.firmware)
        assertEquals(FirmwareDetectSource.SR, d.source)
        assertTrue(d.conclusive)
    }

    @Test fun usbNameLoom8HeuristicWhenSrSilent() = runTest {
        val link = FakeLink(DeviceDesc("LOOM-8 v0.46", 0x4C4A, 0xC755))
        val d = Fm1FirmwareDetector.detect(link, link.desc, 100)
        assertEquals(Fm1Firmware.LOOM8, d.firmware)
        assertEquals("v0.46", d.version)
        assertEquals(FirmwareDetectSource.USB_NAME, d.source)
        assertFalse(d.conclusive)
        assertTrue("USB" in d.describe(Fm1Firmware.LOOM8))
    }

    @Test fun usbNameX0xHeuristicWhenSrSilent() = runTest {
        val d = Fm1FirmwareDetector.detect(FakeLink(DeviceDesc("x0x FM-1", 0x4C4A, 0xC755)), timeoutMs = 100)
        assertEquals(Fm1Firmware.X0X, d.firmware)
        assertEquals(FirmwareDetectSource.USB_NAME, d.source)
    }

    @Test fun plainFm1WithoutSrIsInconclusiveAndHintsTheSelector() = runTest {
        val d = Fm1FirmwareDetector.detect(FakeLink(DeviceDesc("FM-1", 0x4C4A, 0xC755)), timeoutMs = 100)
        assertNull(d.firmware)
        assertEquals(FirmwareDetectSource.NONE, d.source)
        assertFalse(d.conclusive)
        val hint = d.describe(Fm1Firmware.X0X)
        assertTrue("не определена" in hint)
        assertTrue("LOOM-8" in hint)
        assertTrue("по умолчанию" in hint)
        assertTrue("FM-1" in hint)
    }

    @Test fun detectorHelpersClassifyNamesWithoutIo() {
        assertEquals(Fm1Firmware.LOOM8, Fm1FirmwareDetector.fromUsbName(DeviceDesc("LOOM-8 v0.46", 0x4C4A, 0xC755)).firmware)
        assertEquals(Fm1Firmware.LOOM8, Fm1FirmwareDetector.fromUsbName(DeviceDesc("fm1-loom", 0x4C4A, 0xC755)).firmware)
        assertEquals(Fm1Firmware.X0X, Fm1FirmwareDetector.fromUsbName(DeviceDesc("X0X-RMX", 0x4C4A, 0xC755)).firmware)
        assertNull(Fm1FirmwareDetector.fromUsbName(DeviceDesc("FM-1", 0x4C4A, 0xC755)).firmware)
        assertNotNull(Fm1FirmwareDetector.fromUsbName(DeviceDesc("LOOM-8", 0x4C4A, 0xC755)).firmware)
    }
}