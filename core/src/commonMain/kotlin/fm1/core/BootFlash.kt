package fm1.core

/**
 * FM-1 boot area (`[0, 0x4000)`) parsing and m-bootloader installation.
 *
 * Ported from FM-1 Flasher (MIT, ekim.pl@gmail.com) `FlashLayout.kt` and `DeviceToolsWriter.kt`,
 * themselves adapted from M-Flasher (MIT, Julius Vitkauskas). Only the boot area is ever built or
 * written; everything from [BOOT_END] to the end of flash (including factory data) is preserved.
 */
object BootFlash {
    const val BOOT_END = 0x4000
    const val SHORT_CONFIG = 0x3FA0
    const val SIZE = RomImage.SIZE
    const val SECTOR = RomImage.SECTOR

    /** Bootloader identity from the BANKCB container: tag (e.g. "fm1") and full version (e.g. "3.1-f71b87f"). */
    data class BootIdentity(val tag: String, val version: String) {
        /** Version without the build hash suffix, e.g. "3.1". */
        val shortVersion: String get() = version.substringBefore('-')
    }

    data class Entry(val raw: ByteArray, val name: String, val address: Int, val length: Int, val attr: Int, val crc: Int)

    /** A m-bootloader build shipped inside the app (used for `fm1-uboot.boot` release digests). */
    data class Bundled(val version: String, val sha256: String, val asset: String)

    /** Bundled artifacts verified against the published GitHub release digests. */
    val BUNDLED: List<Bundled> = listOf(
        Bundled("3.1", "9e6dd8b83c0f258e1533bea9a39bf1226a6ff4315bb4b4c730df89f6e3a33393", "fm1-uboot-3.1.boot"),
        Bundled("3.0", "ea52dcec2658904c26fb3c9204dfa9437f094fbce341e0184af583954151e02d", "fm1-uboot-3.0.boot"),
        Bundled("2.4", "677ae52a11721b1811b2688b45f6f0cfae51882810e0a4f4b409da08ce5b49e4", "fm1-uboot-2.4.boot"),
    )

    fun bundledForSha(sha256: String): Bundled? = BUNDLED.firstOrNull { it.sha256.equals(sha256, ignoreCase = true) }
    fun newestBundled(): Bundled = BUNDLED.reduce { a, b -> if (Bootloader.compareVersions(b.version, a.version) >= 0) b else a }

    fun cipher(bytes: ByteArray, initial: Int): ByteArray {
        var key = initial and 0xFFFF
        return ByteArray(bytes.size) { i ->
            val value = (bytes[i].toInt() xor key).toByte()
            key = ((key shl 1) xor if (key and 0x8000 != 0) 0x1021 else 0) and 0xFFFF
            value
        }
    }

    private fun number(bytes: ByteArray, at: Int, size: Int): Long = JieLi.uint(bytes, at, size)
    private fun crc(data: ByteArray, initial: Int = 0): Int = JieLi.crc16(data, initial)
    private fun name(bytes: ByteArray): String = bytes.takeWhile { it != 0.toByte() }.toByteArray().decodeToString()

    private fun entry(bytes: ByteArray): Entry? {
        if (bytes.size != 32 || crc(bytes.copyOfRange(2, 32)) != number(bytes, 0, 2).toInt()) return null
        val address = number(bytes, 4, 4)
        val length = number(bytes, 8, 4)
        val label = name(bytes.copyOfRange(16, 32))
        val attr = bytes[12].toInt() and 255
        // app_area_head contains a CPU entry, not a physical flash address. Directory length can be a sentinel.
        when {
            label == "app_area_head" && attr == 0x83 -> require(address in 0x02000000L until 0x02100000L && length <= SIZE)
            label == "app_dir_head" -> require(address == BOOT_END.toLong() && length in setOf(0L, 0xFFFFFFFFL))
            else -> require(address <= SIZE && length <= SIZE && address + length <= SIZE) { "Flash record outside capacity" }
        }
        return Entry(bytes.copyOf(), label, address.toInt(), length.toInt(), attr, number(bytes, 2, 2).toInt())
    }

    fun bootTable(image: ByteArray): List<Entry> {
        require(image.size in BOOT_END..SIZE) { "Boot image is too small" }
        val header = cipher(image.copyOfRange(0, 32), 65535)
        require(crc(header.copyOfRange(2, 32)) == number(header, 0, 2).toInt()) { "Invalid flash header" }
        val result = mutableListOf<Entry>()
        for (at in 32 until 0xA0 step 32) {
            val record = entry(cipher(image.copyOfRange(at, at + 32), 65535)) ?: break
            require(result.none { it.name == record.name }) { "Duplicate boot record" }
            result += record
        }
        return result
    }

    fun appRead(image: ByteArray, offset: Int, length: Int, key: Int): ByteArray {
        require(offset >= 0 && length >= 0 && BOOT_END.toLong() + offset + length <= image.size)
        val out = ByteArray(length)
        var copied = 0
        while (copied < length) {
            val relative = offset + copied
            val block = relative / 32 * 32
            val start = BOOT_END + block
            require(start + 32 <= image.size) { "Incomplete encrypted block" }
            val plain = cipher(image.copyOfRange(start, start + 32), key xor (block ushr 2))
            val skip = relative % 32
            val count = minOf(32 - skip, length - copied)
            plain.copyInto(out, copied, skip, skip + count)
            copied += count
        }
        return out
    }

    fun appTable(image: ByteArray, key: Int): List<Entry> {
        val result = mutableListOf<Entry>()
        for (i in 0 until 16) {
            if (BOOT_END + (i + 1) * 32 > image.size) break
            val record = entry(appRead(image, i * 32, 32, key)) ?: break
            require(result.none { it.name == record.name }) { "Duplicate application record" }
            result += record
        }
        return result
    }

    fun checkApp(image: ByteArray, key: Int) {
        val table = appTable(image, key)
        val header = table.firstOrNull()
        require(header?.name == "app_area_head" && header.attr == 0x83) { "Application header missing" }
        val files = table.filter { it.attr == 0x82 }
        val app = files.singleOrNull { it.name == "app.bin" } ?: error("Application not found")
        val entry = header.address - 0x02000000
        require(entry >= app.address && entry.toLong() < app.address.toLong() + app.length) { "Invalid application entry" }
        require(files.all { it.length > 0 }) { "Application not found" }
        val ranges = mutableListOf<IntRange>()
        for (file in files) {
            require(file.address >= table.size * 32 && file.address.toLong() + file.length + BOOT_END <= minOf(image.size, RomImage.FACTORY)) {
                "Application file outside image"
            }
            val range = file.address until file.address + file.length
            require(ranges.none { range.first <= it.last && it.first <= range.last }) { "Overlapping application files" }
            ranges += range
            require(crc(appRead(image, file.address, file.length, key)) == file.crc) { "Application checksum failed" }
        }
    }

    /** Extracts and checks the BANKCB container bytes of a bootloader artifact. */
    fun container(boot: ByteArray): ByteArray {
        require(boot.size >= 16 && number(boot, 0, 2) == 1L && crc(boot.copyOfRange(0, 14)) == number(boot, 14, 2).toInt()) {
            "Invalid BANKCB header"
        }
        val offset = number(boot, 8, 4)
        val size = number(boot, 2, 2)
        require(offset >= 16 && size > 0 && offset + size <= boot.size) { "Invalid BANKCB range" }
        return boot.copyOfRange(offset.toInt(), (offset + size).toInt()).also {
            require(crc(it) == number(boot, 12, 2).toInt()) { "Invalid BANKCB payload" }
        }
    }

    fun bootIdentity(boot: ByteArray): BootIdentity? {
        val payload = container(boot)
        if (payload.size < 0x70 || payload.copyOfRange(0x40, 0x48).decodeToString() != "AC79BLID") return null
        return BootIdentity(name(payload.copyOfRange(0x48, 0x50)), name(payload.copyOfRange(0x50, 0x70)))
    }

    fun storedBoot(image: ByteArray): ByteArray {
        val e = bootTable(image).firstOrNull() ?: error("Bootloader missing")
        require(e.name == "uboot.boot" && e.address == 0xA0 && e.length >= 16 && e.address + e.length <= BOOT_END) {
            "Bootloader missing"
        }
        val boot = cipher(image.copyOfRange(e.address, e.address + 16), 65535) +
            cipher(image.copyOfRange(e.address + 16, e.address + e.length), 65535)
        require(crc(boot) == e.crc) { "Bootloader checksum failed" }
        container(boot)
        return boot
    }

    fun checkBoot(image: ByteArray) {
        val boot = storedBoot(image)
        val e = bootTable(image).singleOrNull { it.name == "isd_config.ini" } ?: error("Boot configuration missing")
        require(e.address >= 0xA0 + boot.size && e.length >= 34 && e.address + e.length <= BOOT_END)
        val config = image.copyOfRange(e.address, e.address + e.length)
        require(crc(config) == e.crc && crc(config.copyOfRange(0, 32)) == number(config, 32, 2).toInt()) {
            "Boot configuration or key checksum failed"
        }
        val identity = bootIdentity(boot)
        val version = identity?.version?.substringBefore('-')?.split('.')?.mapNotNull { it.toIntOrNull() }
        val shortSupported = identity?.tag in setOf("fm1", "smk37") && version?.size == 2 &&
            (version[0] > 1 || version[0] == 1 && version[1] >= 4)
        require(shortSupported || e.length > 96) { "Stock bootloader needs full configuration" }
    }

    /** Identity of the bootloader stored in a full flash image or a boot-area image. Null for stock/unknown. */
    fun identity(image: ByteArray): BootIdentity? = runCatching { bootIdentity(storedBoot(image)) }.getOrNull()

    /** True when the image carries FM-1 evidence: an `fm1` m-bootloader, or the stock/V16 layout with no SMK tag. */
    fun isFm1Image(image: ByteArray, key: Int): Boolean {
        val identity = identity(image)
        if (identity != null) return identity.tag == "fm1"
        if (image.size < BOOT_END) return false
        return runCatching {
            val table = appTable(image, key)
            if (table.any { it.name == "PRCT" }) {
                val files = table.filter { it.attr == 0x82 }
                require(files.isNotEmpty())
                val end = files.maxOf { BOOT_END.toLong() + it.address + it.length }.toInt()
                require(end in BOOT_END..RomImage.FACTORY)
            }
            val regions = table.filter { it.attr in listOf(0x12, 0x92) && it.name != "PRCT" && it.length > 0 }
            val stock = regions.any { it.name == "VM" && it.address == 0x93000 } && regions.any { it.name == "USR" && it.address == 0xEA000 }
            val v16 = regions.any { it.name == "VM" && it.address == 0xBA000 } && regions.any { it.name == "SEQ64" && it.address == 0xDA000 } &&
                regions.any { it.name == "BTIF" && it.address == 0xEC000 }
            stock || v16
        }.getOrDefault(false)
    }

    /** Builds the target boot area `[0, 0x4000)` with [boot] installed and the device's key record preserved. */
    internal fun buildBoot(image: ByteArray, boot: ByteArray): ByteArray {
        val identity = bootIdentity(boot)
        val version = identity?.version?.substringBefore('-')?.split('.')
        val major = version?.getOrNull(0)?.toIntOrNull()
        val minor = version?.getOrNull(1)?.toIntOrNull()
        val short = version?.size == 2 && major != null && minor != null && (major > 1 || major == 1 && minor >= 4)
        require(boot.size in 16..(SHORT_CONFIG - 0xA0)) { "Bootloader • invalid file size" }
        val table = bootTable(image)
        require(table.size >= 3 && table[0].name == "uboot.boot" && table[0].address == 0xA0) { "Bootloader • unexpected layout" }
        val config = table[1]
        require(config.name == "isd_config.ini" &&
            config.address >= (if (short) 0x38D0 else 0xA0 + table[0].length) &&
            config.length >= 34 && config.address + config.length <= BOOT_END) { "Bootloader • unexpected configuration" }
        require(table.drop(2).all { it.address >= BOOT_END }) { "Bootloader • data inside boot area" }
        val key = image.copyOfRange(config.address, config.address + 34)
        require(crc(key.copyOfRange(0, 32)) == number(key, 32, 2).toInt()) { "Damaged chip-key record" }
        val settings = JieLi.hexBytes(
            "04 4f 53 43 00 4f 53 43 30 04 4f 53 43 5f 46 52 45 51 00 00 36 6e 01 04 53 59 53 5f 43 4c 4b 00 00 2a 75 " +
                "15 04 48 53 42 5f 44 49 56 00 01 00 00 00 04 4c 53 42 5f 44 49 56 00 02 00 00 00",
        )
        val blob = if (short) key + settings else image.copyOfRange(config.address, config.address + config.length)
        require(short || crc(blob) == config.crc) { "Bootloader • configuration CRC mismatch" }
        val at = if (short) SHORT_CONFIG else maxOf(config.address, (0xA0 + boot.size + 3) and -4)
        require(at + blob.size <= BOOT_END) { "Bootloader • no room for configuration" }
        require(short || (config.address + blob.size until at + blob.size).all { image[it] == (-1).toByte() }) {
            "Bootloader • moving configuration would overwrite data"
        }
        val area = if (short) ByteArray(BOOT_END) { -1 } else image.copyOf(BOOT_END)
        area.fill(-1, 0xA0, at)
        image.copyInto(area, 0, 0, 0xA0)
        fun update(record: Entry, at: Int, address: Int, bytes: ByteArray) {
            val raw = record.raw.copyOf()
            JieLi.little(crc(bytes).toLong(), 2).copyInto(raw, 2)
            JieLi.little(address.toLong(), 4).copyInto(raw, 4)
            JieLi.little(bytes.size.toLong(), 4).copyInto(raw, 8)
            JieLi.little(crc(raw.copyOfRange(2, 32)).toLong(), 2).copyInto(raw, 0)
            cipher(raw, 65535).copyInto(area, at)
        }
        update(table[0], 32, 0xA0, boot)
        update(config, 64, at, blob)
        cipher(boot.copyOfRange(0, 16), 65535).copyInto(area, 0xA0)
        cipher(boot.copyOfRange(16, boot.size), 65535).copyInto(area, 0xB0)
        blob.copyInto(area, at)
        checkBoot(area)
        return area
    }

    /** Builds a validated install plan. Only `[0, 0x4000)` may change; [expectedTag] pins the board. */
    fun planInstall(before: ByteArray, boot: ByteArray, expectedTag: String = "fm1"): BootFlashPlan {
        require(before.size == SIZE) { "Flash image must be $SIZE bytes" }
        val targetIdentity = bootIdentity(boot) ?: error("Unsupported bootloader: no BANKCB identity")
        require(targetIdentity.tag == expectedTag) { "Unsupported bootloader: it is for ${targetIdentity.tag}, not $expectedTag" }
        val area = buildBoot(before, boot)
        val target = before.copyOf()
        area.copyInto(target, 0, 0, BOOT_END)
        return BootFlashPlan(before, target)
    }

    /** Writes only the changed boot-area sectors, verifies each readback, then verifies the whole flash. */
    fun apply(flash: RomFlash, plan: BootFlashPlan, report: (String, Int) -> Unit = { _, _ -> }) {
        val target = plan.targetImage()
        plan.changedSectors.forEach(plan::checkSector)
        report("Checking current flash", 0)
        val current = RomBackup.readAll(flash, { text, percent -> report(text, percent * 30 / 100) }, label = "Checking current flash")
        check(current.contentEquals(plan.before)) { "ROM • flash changed after it was read; nothing was written" }
        if (plan.changedSectors.isEmpty()) {
            report("Nothing to change", 100)
            return
        }
        plan.changedSectors.forEachIndexed { index, address ->
            val sector = target.copyOfRange(address, address + SECTOR)
            report("Writing bootloader sector ${index + 1}/${plan.changedSectors.size}", 30 + index * 60 / plan.changedSectors.size)
            var verified = false
            for (attempt in 1..2) {
                flash.eraseSector(address)
                flash.programSector(address, sector)
                val back = flash.read(address, SECTOR)
                check(back.size == sector.size) { "Verify • short sector read" }
                if (back.contentEquals(sector)) { verified = true; break }
                check(attempt == 1) { "Verify • mismatch at 0x${address.toString(16).uppercase()}" }
            }
            check(verified) { "Verify • sector failed" }
        }
        report("Verifying whole flash", 92)
        val final = RomBackup.readAll(flash, { _, percent -> report("Verifying whole flash", 92 + percent * 8 / 100) })
        check(final.contentEquals(target)) { "ROM • full flash verification failed" }
        report("Verified", 100)
    }
}

/** Immutable boot-area write plan. Changed sectors are restricted to `[0, 0x4000)`; factory/rest are untouched. */
class BootFlashPlan internal constructor(before: ByteArray, target: ByteArray) {
    val before: ByteArray = before.copyOf()
    val allowedRanges: List<IntRange> = listOf(0 until BootFlash.BOOT_END)
    private val targetBytes: ByteArray = target.copyOf()
    val changedSectors: List<Int> = (0 until BootFlash.BOOT_END step BootFlash.SECTOR).filter { address ->
        (address until address + BootFlash.SECTOR).any { before[it] != target[it] }
    }

    init {
        require(before.size == BootFlash.SIZE && target.size == BootFlash.SIZE) { "Flash image must be $BootFlash.SIZE bytes" }
        require((BootFlash.BOOT_END until BootFlash.SIZE).all { before[it] == target[it] }) {
            "Bootloader plan must not touch flash outside the boot area"
        }
        require(changedSectors.all { it >= 0 && it < BootFlash.BOOT_END && it % BootFlash.SECTOR == 0 })
        changedSectors.forEach(::checkSector)
    }

    fun targetImage(): ByteArray = targetBytes.copyOf()

    fun checkSector(address: Int) {
        require(address >= 0 && address % BootFlash.SECTOR == 0) { "Protected flash sector" }
        require(allowedRanges.any { address in it && address + BootFlash.SECTOR - 1 in it }) { "Protected flash sector" }
        require(address in changedSectors) { "Boot sector was not planned" }
    }
}