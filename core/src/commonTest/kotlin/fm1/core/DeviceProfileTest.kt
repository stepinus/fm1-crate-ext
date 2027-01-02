package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure tests of the firmware × transport matching and capability gating.
 * Real matching over USB or BLE against a physical FM-1 has NOT been verified on hardware;
 * these cover only the rules (LOOM-8+USB, LOOM-8+BLE, unknown/stock on USB/BLE, offline).
 */
class DeviceProfileTest {
    private fun loom(transport: DeviceTransport, lcp: Boolean = true, usbName: String = "LOOM-8 v0.46") = FirmwareObservation(
        connected = true, transport = transport, srAnswered = usbName.isNotBlank(), usbName = usbName, version = "v0.46",
        lcpAvailable = lcp, lcpVersion = "0.46",
    )

    @Test fun offlineNeverNeedsAUnit() {
        val o = FirmwareObservation()
        val c = DeviceMatcher.capabilities(o)
        assertFalse(c.connected)
        assertFalse(c.firmware.supported)
        assertEquals(FirmwareFamily.UNKNOWN, c.firmware.family)
        assertEquals("Не подключён", c.statusLine)
        assertEquals(DeviceMatcher.NOT_CONNECTED, c.reason)
        assertEquals(DeviceMatcher.NOT_CONNECTED, c.usbReason)
        // Offline work stays available without a unit.
        assertTrue(c.canPrepareSamples)
        assertTrue(c.canDraftBank)
        assertFalse(c.canWriteBank)
        assertFalse(c.canWriteKit)
        assertFalse(c.canRestoreLoom8)
        assertFalse(c.canWriteFm1)
        assertFalse(c.canScreenMirror)
        assertFalse(c.canUseAssistantOnDevice)
        assertFalse(c.canUseLcp)
    }

    @Test fun loom8OverUsbGetsFullSet() {
        val o = loom(DeviceTransport.USB)
        val p = DeviceMatcher.match(o)
        assertEquals(FirmwareFamily.LOOM8, p.family)
        assertEquals("v0.46", p.version)
        assertEquals("sr", p.source)
        assertTrue(p.supported)
        val c = DeviceMatcher.capabilities(o)
        assertEquals(DeviceTransport.USB, c.transport)
        assertEquals("Подключён · USB · LOOM-8 v0.46", c.statusLine)
        assertNull(c.reason)
        assertNull(c.usbReason)
        assertTrue(c.canPrepareSamples && c.canDraftBank)
        assertTrue(c.canWriteBank && c.canWriteKit && c.canRestoreLoom8 && c.canWriteFm1)
        assertTrue(c.canScreenMirror && c.canUseAssistantOnDevice && c.canUseLcp)
    }

    @Test fun loom8OverBleKeepsOnlyLcpAndAssistantButRefusesUsbOnlyWork() {
        val o = loom(DeviceTransport.BLE)
        val p = DeviceMatcher.match(o)
        assertEquals(FirmwareFamily.LOOM8, p.family)
        val c = DeviceMatcher.capabilities(o)
        assertEquals(DeviceTransport.BLE, c.transport)
        assertEquals("Подключён · BLE MIDI · LOOM-8 v0.46", c.statusLine)
        // A BLE LOOM-8 is still a supported unit for its own features.
        assertNull(c.reason)
        assertTrue(c.canPrepareSamples && c.canDraftBank)
        assertTrue(c.canUseAssistantOnDevice)
        assertTrue(c.canUseLcp)
        // USB-only: bank/kit writes, .loom8 restore, firmware writes, screen mirror.
        assertFalse(c.canWriteBank)
        assertFalse(c.canWriteKit)
        assertFalse(c.canRestoreLoom8)
        assertFalse(c.canWriteFm1)
        assertFalse(c.canScreenMirror)
        assertEquals(DeviceMatcher.NEED_USB, c.usbReason)
    }

    @Test fun bleWithoutLcpHelloDoesNotEnableLcp() {
        val o = FirmwareObservation(connected = true, transport = DeviceTransport.BLE, usbName = "LOOM-8", lcpAvailable = false)
        val c = DeviceMatcher.capabilities(o)
        assertTrue(c.canUseAssistantOnDevice)
        assertFalse(c.canUseLcp)
        assertEquals(DeviceMatcher.NEED_USB, c.usbReason)
        assertFalse(c.canWriteBank)
    }

    @Test fun usbNameMatchesLoom8AndVersionIsParsed() {
        val o = FirmwareObservation(connected = true, transport = DeviceTransport.USB, usbName = "LOOM-8 v0.47.1-beta")
        val p = DeviceMatcher.match(o)
        assertEquals(FirmwareFamily.LOOM8, p.family)
        assertEquals("usb-name", p.source)
        assertEquals("v0.47.1-beta", p.version)
        assertTrue(DeviceMatcher.capabilities(o).canWriteBank)
    }

    @Test fun unknownStockAndOtherFirmwaresAreGatedOverBothTransports() {
        for (t in listOf(DeviceTransport.USB, DeviceTransport.BLE)) {
            val stock = FirmwareObservation(connected = true, transport = t, identity = "FM-1_015")
            assertEquals(FirmwareFamily.STOCK, DeviceMatcher.match(stock).family)
            val sc = DeviceMatcher.capabilities(stock)
            assertFalse(sc.firmware.supported)
            assertEquals(DeviceMatcher.NEED_LOOM8, sc.reason)
            assertEquals(DeviceMatcher.NEED_LOOM8, sc.usbReason)
            assertFalse(sc.canWriteFm1 || sc.canWriteBank || sc.canUseLcp || sc.canScreenMirror || sc.canUseAssistantOnDevice)
            assertTrue(sc.canPrepareSamples)
            assertEquals("Подключён · ${t.label} · Stock (не поддерживается)", sc.statusLine)

            val x0x = FirmwareObservation(connected = true, transport = t, usbName = "x0x", identity = "x0x-1.2")
            assertEquals(FirmwareFamily.OTHER, DeviceMatcher.match(x0x).family)
            assertEquals(DeviceMatcher.NEED_LOOM8, DeviceMatcher.capabilities(x0x).reason)
            assertFalse(DeviceMatcher.capabilities(x0x).canWriteKit)
            assertFalse(DeviceMatcher.capabilities(x0x).canUseLcp)

            // Stage 4 (beta.11): a port that names itself SHRUB is the SHRUB MIDI profile — never LOOM-8,
            // and only SHRUB MIDI features (no bank/LCP/assistant-on-device) are allowed.
            val shrub = FirmwareObservation(connected = true, transport = t, usbName = "SHRUB-1")
            assertEquals(FirmwareFamily.SHRUB, DeviceMatcher.match(shrub).family)
            assertFalse(DeviceMatcher.match(shrub).supported)
            assertFalse(DeviceMatcher.capabilities(shrub).canWriteBank)
            assertTrue(DeviceMatcher.capabilities(shrub).canUseShrub)
            assertFalse(DeviceMatcher.capabilities(shrub).canUseLcp)
            assertTrue(DeviceMatcher.capabilities(shrub).statusLine.startsWith("Подключён · ${t.label} · SHRUB"), "SHRUB status line, not «не поддерживается»")
            // LOOM-8 never gets the SHRUB profile by accident.
            val loom = FirmwareObservation(connected = true, transport = t, usbName = "LOOM-8 v0.46")
            assertFalse(DeviceMatcher.capabilities(loom).canUseShrub)
            assertFalse(DeviceMatcher.capabilities(x0x).canUseShrub)

            val unknown = FirmwareObservation(connected = true, transport = t, usbName = "FM-1")
            assertEquals(FirmwareFamily.UNKNOWN, DeviceMatcher.match(unknown).family)
            assertEquals("Подключён · ${t.label} · прошивка не распознана", DeviceMatcher.capabilities(unknown).statusLine)
            assertFalse(DeviceMatcher.capabilities(unknown).canWriteBank)
            assertEquals(DeviceMatcher.NEED_LOOM8, DeviceMatcher.capabilities(unknown).usbReason)
            assertTrue(DeviceMatcher.capabilities(unknown).canPrepareSamples)
        }
    }

    @Test fun loaderInUpdateModeIsOtherAndNotLoom8() {
        for (t in listOf(DeviceTransport.USB, DeviceTransport.BLE)) {
            val loader = FirmwareObservation(connected = true, transport = t, identity = "ota-0001", inUpdateMode = true)
            val p = DeviceMatcher.match(loader)
            assertEquals(FirmwareFamily.OTHER, p.family)
            assertNull(p.version)
            assertFalse(p.supported)
        }
    }

    @Test fun connectedWithoutTransportOffersNoDeviceFeature() {
        val o = FirmwareObservation(connected = true, transport = DeviceTransport.NONE, usbName = "LOOM-8 v0.46")
        val c = DeviceMatcher.capabilities(o)
        assertEquals(DeviceMatcher.NEED_LOOM8, c.reason)
        assertEquals(DeviceMatcher.NEED_LOOM8, c.usbReason)
        assertFalse(c.canWriteBank || c.canUseAssistantOnDevice || c.canUseLcp || c.canScreenMirror)
        assertTrue(c.canPrepareSamples)
    }

    @Test fun versionIsParsedFromAnyReportedString() {
        assertEquals("v0.46", DeviceMatcher.versionOf(null, "", "LOOM-8 v0.46"))
        assertEquals("v0.47.1-beta", DeviceMatcher.versionOf("LOOM-8 v0.47.1-beta"))
        assertEquals("v1.2", DeviceMatcher.versionOf("SR version 1.2", "nope"))
        assertNull(DeviceMatcher.versionOf(null, "LOOM-8"))
    }
}