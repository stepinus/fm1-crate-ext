package fm1.core

/**
 * Which firmware is on the connected FM-1, and what that lets the app do.
 *
 * The redesigned interface only supports LOOM-8: anything else (stock, x0x, SHRUB, a loader in
 * update mode, an unknown unit) is reported as unsupported/unknown and never switches extra UI on.
 * The match is pure data so it can be tested without a device. Real matching against a physical
 * FM-1 is NOT verified on hardware in the beta.7 tests — only the pure rules are.
 */

/** Firmware family recognised on a connected FM-1. */
enum class FirmwareFamily(val label: String) {
    LOOM8("LOOM-8"),
    STOCK("Stock"),
    SHRUB("SHRUB"),
    OTHER("Другая прошивка"),
    UNKNOWN("Не распознана"),
}

/** How the FM-1 is attached right now: USB cable, Bluetooth MIDI, or not attached at all. */
enum class DeviceTransport(val label: String) {
    USB("USB"), BLE("BLE MIDI"), NONE("нет");
}

/** What the matching layer saw when it looked at the FM-1 (probe identity, USB name, SR/LCP hello). */
data class FirmwareObservation(
    val connected: Boolean = false,
    /** USB or BLE MIDI; BLE carries LCP/notes/CC/patterns only, not bank/kit/restore writes. */
    val transport: DeviceTransport = DeviceTransport.NONE,
    /** Identity reply of the running firmware (`FM-1_015`, `ota-...`) or null when it did not answer. */
    val identity: String? = null,
    /** USB product name, e.g. `LOOM-8 v0.46`, `x0x`, `FM-1`. */
    val usbName: String? = null,
    /** Any version string reported by the device (USB name, SR hello, LCP hello). */
    val version: String? = null,
    /** The LOOM-8 screen-reader protocol answered (HELLO/SAY): authoritative LOOM-8. */
    val srAnswered: Boolean = false,
    /** LOOM Control Protocol answered HELLO. */
    val lcpAvailable: Boolean = false,
    val lcpVersion: String? = null,
    /** Capability bits of the LCP HELLO reply, when any. */
    val lcpCaps: Int? = null,
    val inUpdateMode: Boolean = false,
)

/** Matched firmware of the connected unit. */
data class FirmwareProfile(
    val family: FirmwareFamily,
    /** Normalised version like `v0.46` when the unit reported one. */
    val version: String? = null,
    /** Where the match came from: `sr`, `lcp`, `usb-name`, `identity` or `none`. */
    val source: String = "none",
) {
    /** Only LOOM-8 turns device features on. */
    val supported: Boolean get() = family == FirmwareFamily.LOOM8

    /** Short line for the device card: `LOOM-8 v0.46`, `Stock`, `Не распознана`. */
    val title: String get() = when {
        family == FirmwareFamily.LOOM8 -> listOfNotNull("LOOM-8", version).joinToString(" ")
        family == FirmwareFamily.SHRUB -> listOfNotNull("SHRUB", version).joinToString(" ")
        else -> family.label
    }
}

/** What the app may offer right now. Offline work is always allowed; device work needs a connected LOOM-8. */
data class DeviceCapabilities(
    val connected: Boolean,
    val firmware: FirmwareProfile,
    /** How the unit is attached; NONE when not connected. */
    val transport: DeviceTransport = DeviceTransport.NONE,
    /** Offline: generating samples, preparing a bank/kit, presets. Always true. */
    val canPrepareSamples: Boolean = true,
    /** Offline: editing the bank draft in the app. Always true. */
    val canDraftBank: Boolean = true,
    /** Write a sample bank to the unit — USB only (the bank protocol does not run over BLE). */
    val canWriteBank: Boolean = false,
    /** Write a kit to the unit — USB only. */
    val canWriteKit: Boolean = false,
    /** Restore/save a `.loom8` project file over USB-MIDI — USB only. */
    val canRestoreLoom8: Boolean = false,
    /** Any write into the FM-1 (Bank protocol, kits, .loom8) — needs connected LOOM-8 over USB. */
    val canWriteFm1: Boolean = false,
    /** Mirror the unit's screen — USB only (the mirror streams over USB-MIDI). */
    val canScreenMirror: Boolean = false,
    /** Talk to the unit through the assistant (SR/LC/LCP) — a connected LOOM-8 over USB or BLE. */
    val canUseAssistantOnDevice: Boolean = false,
    /** LOOM Control Protocol (control, buttons, transport, patterns) — works over USB and BLE. */
    val canUseLcp: Boolean = false,
    /** SHRUB MIDI profile: notes/CC/NRPN/PC/clock over USB or BLE MIDI. Never mixes with LOOM-8 features. */
    val canUseShrub: Boolean = false,
) {
    /** Why no device feature works at all; null when some do (a BLE link still allows LCP/assistant). */
    val reason: String?
        get() = when {
            !connected -> DeviceMatcher.NOT_CONNECTED
            !firmware.supported -> DeviceMatcher.NEED_LOOM8
            transport == DeviceTransport.NONE -> DeviceMatcher.NEED_LOOM8
            else -> null
        }

    /** Why USB-only actions (bank/kit writes, .loom8 restore, screen mirror) are disabled; null when they work. */
    val usbReason: String?
        get() = when {
            !connected -> DeviceMatcher.NOT_CONNECTED
            !firmware.supported -> DeviceMatcher.NEED_LOOM8
            transport == DeviceTransport.NONE -> DeviceMatcher.NEED_LOOM8
            transport != DeviceTransport.USB -> DeviceMatcher.NEED_USB
            else -> null
        }

    /** Status line for the device card: `Подключён · USB · LOOM-8 v0.46`, `Не подключён`, `… · прошивка не распознана`. */
    val statusLine: String
        get() = when {
            !connected -> "Не подключён"
            firmware.supported -> "Подключён · ${transport.label} · ${firmware.title}"
            firmware.family == FirmwareFamily.SHRUB -> "Подключён · ${transport.label} · ${firmware.title} · MIDI-профиль SHRUB"
            firmware.family == FirmwareFamily.UNKNOWN -> "Подключён · ${transport.label} · прошивка не распознана"
            else -> "Подключён · ${transport.label} · ${firmware.title} (не поддерживается)"
        }
}

object DeviceMatcher {
    /** Exact explanation shown next to disabled device actions. */
    const val NEED_LOOM8 = "Нужен подключённый FM-1 с LOOM-8"
    const val NEED_USB = "Нужно USB-подключение"
    const val NOT_CONNECTED = "FM-1 не подключён — действия с устройством недоступны"

    private val VERSION = Regex("(?i)\\bv?(\\d+\\.\\d+(?:\\.\\d+)?(?:-[a-z0-9.]+)?)")
    private val LOOM8_IDENTITY = Regex("(?i)loom[-_ ]?8")

    /** Pulls `v0.46`-style version out of any reported string; null when there is none. */
    fun versionOf(vararg texts: String?): String? {
        for (t in texts) {
            val m = VERSION.find(t ?: continue) ?: continue
            return "v" + m.groupValues[1]
        }
        return null
    }

    /** Matches the firmware family from the observation. Never throws, never guesses LOOM-8 from nothing. */
    fun match(o: FirmwareObservation): FirmwareProfile {
        if (!o.connected) return FirmwareProfile(FirmwareFamily.UNKNOWN)
        val version = versionOf(o.lcpVersion, o.version, o.usbName)
        if (o.srAnswered) return FirmwareProfile(FirmwareFamily.LOOM8, version, "sr")
        if (o.lcpAvailable) return FirmwareProfile(FirmwareFamily.LOOM8, version, "lcp")
        val name = o.usbName?.trim().orEmpty()
        val lower = name.lowercase()
        if (lower.contains("loom")) return FirmwareProfile(FirmwareFamily.LOOM8, versionOf(name, o.version), "usb-name")
        val id = o.identity?.trim().orEmpty()
        if (id.isNotEmpty()) {
            val ident = Identity(id)
            if (o.inUpdateMode || ident.isLoader) return FirmwareProfile(FirmwareFamily.OTHER, null, "identity")
            if (ident.isStock) return FirmwareProfile(FirmwareFamily.STOCK, null, "identity")
            if (LOOM8_IDENTITY.containsMatchIn(id)) return FirmwareProfile(FirmwareFamily.LOOM8, versionOf(id, o.version), "identity")
            return FirmwareProfile(FirmwareFamily.OTHER, versionOf(id, o.version), "identity")
        }
        if (lower.contains("x0x")) return FirmwareProfile(FirmwareFamily.OTHER, versionOf(name, o.version), "usb-name")
        if (lower.contains("shrub")) return FirmwareProfile(FirmwareFamily.SHRUB, versionOf(name, o.version), "usb-name")
        if (o.inUpdateMode) return FirmwareProfile(FirmwareFamily.OTHER, null, "none")
        return FirmwareProfile(FirmwareFamily.UNKNOWN, null, "none")
    }

    /**
     * Capabilities implied by firmware × transport:
     * offline work is always on; LCP control / assistant talk / patterns need a connected LOOM-8
     * (USB or BLE); bank/kit writes, `.loom8` restore and the screen mirror need USB.
     */
    fun capabilities(o: FirmwareObservation): DeviceCapabilities {
        val profile = match(o)
        val loom = o.connected && profile.supported && o.transport != DeviceTransport.NONE
        val usb = loom && o.transport == DeviceTransport.USB
        return DeviceCapabilities(
            connected = o.connected,
            firmware = profile,
            transport = if (o.connected) o.transport else DeviceTransport.NONE,
            canPrepareSamples = true,
            canDraftBank = true,
            canWriteBank = usb,
            canWriteKit = usb,
            canRestoreLoom8 = usb,
            canWriteFm1 = usb,
            canScreenMirror = usb,
            canUseAssistantOnDevice = loom,
            canUseLcp = loom && o.lcpAvailable,
            canUseShrub = o.connected && profile.family == FirmwareFamily.SHRUB && o.transport != DeviceTransport.NONE,
        )
    }
}