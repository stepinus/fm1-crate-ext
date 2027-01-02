package fm1.core

/** Where a firmware guess came from. */
enum class FirmwareDetectSource(val id: String) {
    /** The unit answered LOOM-8's SR screen-reader protocol (HELLO/SAY). Authoritative. */
    SR("sr"),
    /** USB device name carried LOOM or x0x (e.g. "LOOM-8 v0.46", "x0x"). */
    USB_NAME("usb-name"),
    NONE("none"),
}

/**
 * What a physical FM-1 reports about its firmware. [firmware] is null when neither the SR probe
 * nor the USB name could tell; the UI then shows an explicit selector with the saved default.
 */
data class FirmwareDetection(
    val firmware: Fm1Firmware? = null,
    /** Firmware/protocol version as reported (e.g. "v0.46", "SR v1"); null when unknown. */
    val version: String? = null,
    /** Name the device reported (USB product name or SR HELLO name). */
    val deviceName: String? = null,
    val source: FirmwareDetectSource = FirmwareDetectSource.NONE,
) {
    /** True when the SR protocol answered: no guesswork involved. */
    val conclusive: Boolean get() = firmware != null && source == FirmwareDetectSource.SR

    /** A short human line for the UI, including the fallback hint when nothing was detected. */
    fun describe(selected: Fm1Firmware): String = when {
        firmware == null -> buildString {
            append("Прошивка не определена")
            deviceName?.takeIf { it.isNotBlank() }?.let { append(" (USB: $it)") }
            append(": выбрана ${selected.title} по умолчанию. Если на FM-1 официальная LOOM-8 v0.46 — нажми «LOOM-8».")
        }
        source == FirmwareDetectSource.SR -> buildString {
            append("Определено по LOOM-8 SR: ${firmware.title}")
            version?.let { append(" ($it)") }
            deviceName?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
        else -> buildString {
            append("Определено по USB-имени: ${firmware.title}")
            version?.let { append(" ($it)") }
            deviceName?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
    }
}

/**
 * Identifies the firmware on a physical FM-1 over USB-MIDI without guessing the protocol:
 * 1. asks LOOM-8's SR screen reader ([Loom8SysEx.srHello] + [Loom8SysEx.srWhere]) and treats any
 *    valid SR reply (HELLO or SAY) as LOOM-8 — official LOOM-8 v0.46 answers it, x0x ignores it;
 * 2. falls back to the USB device name (LOOM/LOOM-8/fm1-loom -> LOOM-8, x0x -> x0x, plain
 *    "FM-1" with 4c4a:c755 is ambiguous -> null, so the owner picks explicitly).
 */
object Fm1FirmwareDetector {
    private val VERSION = Regex("(?i)\\bv?(\\d+\\.\\d+(?:\\.\\d+)?(?:-[a-z0-9.]+)?)")

    private fun versionIn(text: String?): String? {
        val m = VERSION.find(text ?: return null) ?: return null
        val v = m.groupValues[1]
        return "v$v"
    }

    /** USB-name heuristic only: no device I/O. */
    fun fromUsbName(desc: DeviceDesc?): FirmwareDetection {
        val name = desc?.name?.trim().orEmpty()
        val lower = name.lowercase()
        val version = versionIn(name)
        return when {
            lower.contains("loom") ->
                FirmwareDetection(Fm1Firmware.LOOM8, version, name.ifBlank { null }, FirmwareDetectSource.USB_NAME)
            lower.contains("x0x") ->
                FirmwareDetection(Fm1Firmware.X0X, version, name.ifBlank { null }, FirmwareDetectSource.USB_NAME)
            lower.contains("shrub") ->
                FirmwareDetection(Fm1Firmware.SHRUB, version, name.ifBlank { null }, FirmwareDetectSource.USB_NAME)
            else -> FirmwareDetection(null, version, name.ifBlank { null }, FirmwareDetectSource.NONE)
        }
    }

    /**
     * Full detection: probe SR on [link] for up to [timeoutMs], then fall back to [fromUsbName].
     * Never sends LC (no state changes on the unit); rethrows [LinkLost] so the caller can drop
     * a dead connection.
     */
    suspend fun detect(link: SysexLink, desc: DeviceDesc? = link.desc, timeoutMs: Long = 500): FirmwareDetection {
        val usb = fromUsbName(desc)
        val sr = probeSr(link, timeoutMs, usb.deviceName)
        if (sr != null) return sr
        return usb
    }

    /** Sends SR HELLO + WHERE and reads replies; any valid SR frame identifies LOOM-8. */
    private suspend fun probeSr(link: SysexLink, timeoutMs: Long, usbName: String?): FirmwareDetection? {
        var answered: FirmwareDetection? = null
        try {
            link.send(Loom8SysEx.srHello())
            link.send(Loom8SysEx.srWhere())
            var guard = 0
            while (guard++ < 16) {
                val frame = link.receive(if (guard == 1) timeoutMs else 80) ?: break
                val msg = Loom8SysEx.parseSr(frame) ?: continue
                answered = when (msg) {
                    is Loom8SrMessage.Hello -> {
                        val name = msg.name.trim().ifBlank { usbName }
                        FirmwareDetection(
                            firmware = Fm1Firmware.LOOM8,
                            version = versionIn(name) ?: "SR v${msg.version}",
                            deviceName = name,
                            source = FirmwareDetectSource.SR,
                        )
                    }
                    is Loom8SrMessage.Say -> FirmwareDetection(
                        firmware = Fm1Firmware.LOOM8,
                        version = versionIn(usbName) ?: versionIn(msg.text),
                        deviceName = usbName,
                        source = FirmwareDetectSource.SR,
                    )
                    is Loom8SrMessage.Other -> FirmwareDetection(
                        firmware = Fm1Firmware.LOOM8,
                        version = versionIn(usbName),
                        deviceName = usbName,
                        source = FirmwareDetectSource.SR,
                    )
                }
                // Once the protocol is identified there is nothing more to wait for.
                break
            }
        } catch (e: LinkLost) {
            throw e
        } catch (_: Exception) {
            // A probe must never break opening the link; fall back to the name heuristic.
        }
        if (answered != null) runCatching { link.send(Loom8SysEx.srBye()) }
        return answered
    }
}