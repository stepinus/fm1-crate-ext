package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Metadata stored next to a full 1 MiB flash image in `backup.json`. */
@Serializable
data class BackupMeta(
    val id: String,
    val firmwareName: String,
    val product: String = "",
    val createdAt: Long,
    val sha256: String,
    val flashId: Long,
    val chipKey: Int,
    val uid: String? = null,
    val size: Int = RomImage.SIZE,
    val schema: Int = 1,
    val verified: Boolean = true,
)

object BackupJson {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val idPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val shaPattern = Regex("[0-9a-fA-F]{64}")
    private val uidPattern = Regex("[0-9a-fA-F]{16}")

    fun encode(meta: BackupMeta): String = json.encodeToString(meta)

    /** Parses and validates metadata. Refuses anything that could not be a full FM-1 image. */
    fun decode(text: String): BackupMeta {
        require(text.length in 1..16384) { "Backup metadata is empty or too large" }
        val meta = json.decodeFromString<BackupMeta>(text)
        validate(meta)
        return meta
    }

    fun validate(meta: BackupMeta) {
        require(idPattern.matches(meta.id)) { "Backup id is invalid" }
        require(meta.firmwareName.length in 1..200) { "Backup firmware name is invalid" }
        require(meta.product.length <= 200) { "Backup product is invalid" }
        require(meta.createdAt > 0) { "Backup creation time is invalid" }
        require(shaPattern.matches(meta.sha256)) { "Backup SHA-256 is invalid" }
        require(meta.size == RomImage.SIZE) { "Backup size must be 1 MiB, got ${meta.size}" }
        require(meta.chipKey == RomImage.CHIP_KEY) { "Backup chip key is unsupported" }
        require(meta.flashId in RomImage.SUPPORTED_FLASH_IDS) { "Backup JEDEC id is unsupported" }
        require(meta.uid == null || uidPattern.matches(meta.uid)) { "Backup UID is invalid" }
        require(meta.schema in 1..1) { "Backup schema is unsupported" }
    }
}

/** A validated, immutable restore plan. [target] never changes the device's factory sector. */
class FlashRestorePlan internal constructor(
    val before: ByteArray,
    val target: ByteArray,
    val changedSectors: List<Int>,
    val allowedRanges: List<IntRange>,
) {
    init {
        require(before.size == RomImage.SIZE && target.size == RomImage.SIZE) { "Restore image must be 1 MiB" }
        require(changedSectors.all { it % RomImage.SECTOR == 0 }) { "Restore sector is misaligned" }
        changedSectors.forEach(::checkSector)
        require(before.copyOfRange(RomImage.FACTORY, RomImage.SIZE)
            .contentEquals(target.copyOfRange(RomImage.FACTORY, RomImage.SIZE))) { "Restore must keep factory data" }
    }

    fun checkSector(address: Int) {
        require(address >= 0 && address % RomImage.SECTOR == 0) { "Protected flash sector" }
        require(allowedRanges.any { address in it && address + RomImage.SECTOR - 1 in it }) { "Protected flash sector" }
        require(address in changedSectors) { "Restore sector was not planned" }
    }
}

/**
 * Pure backup/restore algorithms over [RomFlash]. Mirrors the M-Flasher behaviour in FM-1 Flasher
 * (double verified read, same-device check, sector erase + 256-byte page programme + full readback).
 */
object RomBackup {
    /** Reads the whole 1 MiB flash, reporting 0..100. */
    fun readAll(flash: RomFlash, report: (String, Int) -> Unit = { _, _ -> }, label: String = "Reading flash"): ByteArray {
        val bytes = ByteArray(RomImage.SIZE)
        for (address in 0 until RomImage.SIZE step RomImage.SECTOR) {
            val block = flash.read(address, RomImage.SECTOR)
            check(block.size == RomImage.SECTOR) { "ROM • short sector read at 0x${address.toString(16).uppercase()}" }
            block.copyInto(bytes, address)
            report(label, (address + RomImage.SECTOR) * 100 / RomImage.SIZE)
        }
        return bytes
    }

    /** Reads twice and accepts only identical results, so a flaky USB read cannot become a backup. */
    fun readVerified(flash: RomFlash, report: (String, Int) -> Unit = { _, _ -> }): ByteArray {
        val first = readAll(flash, { text, percent -> report("$text (1/2)", percent) })
        val second = readAll(flash, { text, percent -> report("$text (2/2)", percent) })
        check(first.contentEquals(second)) { "ROM • the two reads differ; nothing was saved" }
        return first
    }

    /** Builds a same-device restore plan; the current device's factory sector is preserved. */
    fun planRestore(
        meta: BackupMeta,
        backupImage: ByteArray,
        before: ByteArray,
        device: RomIdentity,
    ): FlashRestorePlan {
        BackupJson.validate(meta)
        require(backupImage.size == RomImage.SIZE) { "Backup image must be $RomImage.SIZE bytes" }
        require(before.size == RomImage.SIZE) { "Current flash image must be $RomImage.SIZE bytes" }
        require(sha256Hex(backupImage) == meta.sha256.lowercase()) { "Backup SHA-256 does not match its metadata" }
        require(meta.chipKey == device.chipKey) { "This backup belongs to another chip (chip key differs)" }
        require(meta.flashId == device.flashId) { "This backup belongs to another chip (JEDEC id differs)" }
        require(meta.uid != null && device.uid != null && meta.uid.equals(device.uid, true)) {
            "This backup belongs to another FM-1 (unit UID differs or is missing)"
        }
        val target = backupImage.copyOf()
        before.copyInto(target, RomImage.FACTORY, RomImage.FACTORY, RomImage.SIZE)
        val changes = (0 until RomImage.FACTORY step RomImage.SECTOR).filter { address ->
            (address until address + RomImage.SECTOR).any { before[it] != target[it] }
        }
        return FlashRestorePlan(before.copyOf(), target, changes, listOf(0 until RomImage.FACTORY))
    }

    /**
     * Applies a validated plan: erases/programmes only changed sectors below FACTORY, reads each
     * sector back, then reads the whole flash and requires equality with the planned target.
     */
    fun apply(flash: RomFlash, plan: FlashRestorePlan, report: (String, Int) -> Unit = { _, _ -> }) {
        plan.changedSectors.forEach(plan::checkSector)
        // The baseline was read just before planning; verify it still matches before any erase.
        val current = readAll(flash, label = "Checking current flash")
        check(current.contentEquals(plan.before)) { "ROM • flash changed after it was read; nothing was written" }
        if (plan.changedSectors.isEmpty()) {
            report("Nothing to change", 100)
            return
        }
        plan.changedSectors.forEachIndexed { index, address ->
            val sector = plan.target.copyOfRange(address, address + RomImage.SECTOR)
            report("Writing sector ${index + 1}/${plan.changedSectors.size}", index * 100 / plan.changedSectors.size)
            var verified = false
            var lastError: Throwable? = null
            for (attempt in 1..2) {
                try {
                    flash.eraseSector(address)
                    flash.programSector(address, sector)
                    val back = flash.read(address, RomImage.SECTOR)
                    check(back.size == sector.size) { "Verify • short sector read" }
                    if (back.contentEquals(sector)) { verified = true; break }
                    check(attempt == 2) { "Verify • mismatch at 0x${address.toString(16).uppercase()}" }
                } catch (failure: Exception) {
                    lastError = failure
                    if (attempt == 2) throw failure
                }
            }
            check(verified) { lastError?.message ?: "Verify • sector failed" }
        }
        report("Verifying whole flash", 95)
        val final = readAll(flash, report = { _, percent -> report("Verifying whole flash", 95 + percent * 5 / 100) })
        check(final.contentEquals(plan.target)) { "ROM • full flash verification failed" }
        report("Verified", 100)
    }
}