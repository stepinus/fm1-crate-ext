package fm1.core

/**
 * USB ROM flash geometry and JieLi M-Flasher protocol primitives.
 *
 * Adapted from FM-1 Flasher (MIT, Copyright (c) 2026 ekim.pl@gmail.com) and M-Flasher
 * (MIT, Copyright (c) 2026 Julius Vitkauskas). See NOTICE.md and the bundled licence texts.
 */
object RomImage {
    const val SIZE = 0x100000
    const val SECTOR = 0x1000
    const val TOTAL_SECTORS = SIZE / SECTOR
    /** The last sector keeps unit calibration/factory data and is never overwritten by a restore. */
    const val FACTORY = 0xFF000
    const val FACTORY_SECTORS = (SIZE - FACTORY) / SECTOR
    const val CHIP_KEY = 0x980F
    val SUPPORTED_FLASH_IDS: Set<Long> = setOf(0x856014L, 0xB36014L, 0xEB6014L)
}

/** Identity of the flash and chip-key read from a connected FM-1 in USB ROM mode. */
data class RomIdentity(val flashId: Long, val chipKey: Int, val uid: String?)

/** The operations a ROM-mode flash connection offers. Pure algorithms in [RomBackup] use this. */
interface RomFlash {
    val flashId: Long
    val chipKey: Int
    val uid: String?
    fun read(address: Int, length: Int): ByteArray
    fun eraseSector(address: Int)
    fun programSector(address: Int, data: ByteArray)
}

/** JieLi-compatible USB ROM protocol constants and byte helpers (from m-flasher, MIT). */
object JieLi {
    const val VENDOR_ID = 0x4C4A
    const val PRODUCT_ID = 0x8057

    /** Tells running FM-1 firmware to re-enumerate as the chip's USB ROM download device. */
    val ROM_MODE_COMMAND: ByteArray = hexBytes("f0 22 24 35 7d f7")

    /** SHA-256 of the bundled RAM loader 1.5 slot images. */
    const val LOADER_A_SHA256 = "38736890c513fd7dc53cc99b274b700af07a571c996174c1188c1e670e9c87ef"
    const val LOADER_B_SHA256 = "6f2c31d1376c606a686b9eb1a75b912be342376690ca7a5c5e9cdc0867ea1ae8"

    fun supports(vendorId: Int, productId: Int) = vendorId == VENDOR_ID && productId == PRODUCT_ID

    fun crc16(data: ByteArray, initial: Int = 0): Int {
        var crc = initial
        for (byte in data) {
            crc = crc xor ((byte.toInt() and 255) shl 8)
            repeat(8) { crc = ((crc shl 1) xor if (crc and 0x8000 != 0) 0x1021 else 0) and 65535 }
        }
        return crc
    }

    /** XOR-obfuscates loader/command data with the JieLi magic table (m-flasher, MIT). */
    fun scramble(data: ByteArray): ByteArray {
        val magic = hexBytes("C3 CF C0 E8 CE D2 B0 AE C4 E3 A3 AC D3 F1 C1 D6")
        var crc = crc16(byteArrayOf(-1, -1), 65535)
        return data.mapIndexed { i, b ->
            crc = crc16(byteArrayOf(magic[i % magic.size]), crc)
            (b.toInt() xor crc).toByte()
        }.toByteArray()
    }

    fun cdb(command: Int, args: ByteArray = ByteArray(0)): ByteArray =
        ByteArray(16) { 0xFF.toByte() }.also {
            require(args.size <= 14) { "SBC command arguments too long" }
            it[0] = (command shr 8).toByte()
            it[1] = command.toByte()
            args.copyInto(it, 2)
        }

    fun be(value: Int, size: Int) = ByteArray(size) { (value ushr (8 * (size - it - 1))).toByte() }

    fun writeArgs(address: Int, data: ByteArray) =
        be(address, 4) + be(data.size, 2) + byteArrayOf(0) + little(crc16(data).toLong(), 2)

    fun checkLoader(reply: ByteArray, address: Int) {
        check(reply.size == 16 && reply.decodeToString(2, 9) == "MFLR1.5" &&
            reply.copyOfRange(10, 14).contentEquals(be(address, 4))) {
            "ROM • loader 1.5 version or RAM slot mismatch"
        }
    }

    fun uint(bytes: ByteArray, offset: Int, length: Int): Long =
        (0 until length).fold(0L) { value, i -> value or ((bytes[offset + i].toLong() and 255) shl (8 * i)) }

    fun little(value: Long, length: Int) = ByteArray(length) { (value ushr (8 * it)).toByte() }

    fun hexBytes(text: String): ByteArray =
        text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    /** Formats the 8-byte flash UID as 16 lowercase hex digits, or null if absent/invalid. */
    fun uidOf(bytes: ByteArray): String? = bytes.takeIf {
        it.size == 8 && it.any { b -> b != 0.toByte() } && it.any { b -> b != (-1).toByte() }
    }?.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

/** An endpoint the app can see; used by [RomTransition] so the rule is testable without Android. */
data class RomEndpoint(val id: Int, val name: String)

/**
 * Two consecutive identical observations are required before a ROM mode switch is accepted.
 * A USB path can be reused after detach/re-attach, so a single observation is not enough.
 */
class RomTransition {
    private var candidate: RomEndpoint? = null

    /** [midiPresent]: the old MIDI endpoint is still attached; [downloads]: ROM devices currently present. */
    fun observe(midiPresent: Boolean, downloads: List<RomEndpoint>): Boolean {
        check(downloads.size <= 1) { "ROM • multiple download endpoints" }
        val port = downloads.singleOrNull()
        if (candidate != null) {
            check(!midiPresent && candidate == port) { "ROM • endpoint changed" }
            return true
        }
        if (!midiPresent) candidate = port
        return false
    }

    companion object {
        /** A fresh endpoint that appeared in both consecutive scans, and was not present before. */
        fun returned(old: Set<RomEndpoint>, first: List<RomEndpoint>, second: List<RomEndpoint>): RomEndpoint? {
            val fresh = first.filterNot(old::contains).singleOrNull() ?: return null
            return fresh.takeIf { second.filterNot(old::contains).singleOrNull() == fresh }
        }
    }
}