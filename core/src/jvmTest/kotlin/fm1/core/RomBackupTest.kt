package fm1.core

import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UID = "0123456789abcdef"
private val TEMP_ROOT = File("build/tmp")

private class MemoryFlash(
    override val flashId: Long = 0x856014L,
    override val chipKey: Int = RomImage.CHIP_KEY,
    override val uid: String? = UID,
    initial: ByteArray,
) : RomFlash {
    var image: ByteArray = initial.copyOf()
    val erased = mutableListOf<Int>()
    val programmed = mutableListOf<Int>()

    override fun read(address: Int, length: Int): ByteArray {
        require(address >= 0 && address + length <= image.size)
        return image.copyOfRange(address, address + length)
    }

    override fun eraseSector(address: Int) {
        erased += address
        for (i in address until address + RomImage.SECTOR) image[i] = 0xFF.toByte()
    }

    override fun programSector(address: Int, data: ByteArray) {
        programmed += address
        require(data.size == RomImage.SECTOR)
        data.copyInto(image, address)
    }
}

private class TwiceDifferentFlash(private val first: ByteArray, private val second: ByteArray) : RomFlash {
    override val flashId = 0x856014L
    override val chipKey = RomImage.CHIP_KEY
    override val uid = UID
    private var calls = 0
    override fun read(address: Int, length: Int): ByteArray {
        val source = if (calls / (RomImage.SIZE / RomImage.SECTOR) == 0) first else second
        calls++
        return source.copyOfRange(address, address + length)
    }
    override fun eraseSector(address: Int) = error("unexpected erase")
    override fun programSector(address: Int, data: ByteArray) = error("unexpected write")
}

private fun image(seed: Int, factory: Byte = 0x5A): ByteArray =
    ByteArray(RomImage.SIZE) { i -> if (i >= RomImage.FACTORY) factory else (i * 31 + seed).toByte() }

private fun meta(
    bytes: ByteArray,
    createdAt: Long = 1_700_000_000_000L,
    id: String = "11111111-2222-3333-4444-555555555555",
    firmwareName: String = "FM-1_015",
    product: String = "FM-1",
    flashId: Long = 0x856014L,
    chipKey: Int = RomImage.CHIP_KEY,
    uid: String? = UID,
) = BackupMeta(
    id = id,
    firmwareName = firmwareName,
    product = product,
    createdAt = createdAt,
    sha256 = sha256Hex(bytes),
    flashId = flashId,
    chipKey = chipKey,
    uid = uid,
    size = bytes.size,
)

class RomBackupTest {
    @Test
    fun metadataRoundTripsAndRejectsInvalidFields() {
        val bytes = image(1)
        val original = meta(bytes)
        val encoded = BackupJson.encode(original)
        assertEquals(original, BackupJson.decode(encoded))
        assertTrue(encoded.contains("\"firmwareName\""))
        assertTrue(encoded.contains("\"createdAt\""))
        assertTrue(encoded.contains("\"sha256\""))

        // Unknown fields from a newer app version are ignored.
        val withExtra = encoded.replace("\"schema\": 1", "\"schema\": 1, \"extra\": \"future\"")
        assertEquals(original, BackupJson.decode(withExtra))

        fun rejects(change: BackupMeta.() -> BackupMeta) {
            assertFailsWith<IllegalArgumentException> { BackupJson.validate(original.change()) }
        }
        rejects { copy(sha256 = "xyz") }
        rejects { copy(size = RomImage.SIZE - 1) }
        rejects { copy(uid = "not-a-uid") }
        rejects { copy(id = "nope") }
        rejects { copy(firmwareName = "") }
        rejects { copy(chipKey = 0x1234) }
        rejects { copy(flashId = 0x123456L) }
        rejects { copy(createdAt = 0) }
        rejects { copy(schema = 99) }
        assertFailsWith<IllegalArgumentException> { BackupJson.decode("") }
        assertFailsWith<IllegalArgumentException> { BackupJson.decode("{\"id\": 1}") }
    }

    @Test
    fun storeSavesAtomicallyListsNewestFirstAndVerifies() {
        val root = File(TEMP_ROOT, "rom-store-${UUID.randomUUID()}")
        try {
            val store = BackupStore(root)
            val older = image(1)
            val newer = image(2)
            val a = store.save(older, "FM-1_015", "FM-1", 1000, 0x856014L, RomImage.CHIP_KEY, UID)
            val b = store.save(newer, "Custom", "FM-1", 2000, 0x856014L, RomImage.CHIP_KEY, UID)

            val listed = store.list()
            assertEquals(listOf(b.id, a.id), listed.map { it.id })
            assertEquals(listOf("Custom", "FM-1_015"), listed.map { it.firmwareName })
            assertTrue(listed.all { it.verified })
            assertEquals(older.size, a.size)

            val dir = File(root, a.id)
            assertTrue(File(dir, BackupStore.IMAGE_NAME).isFile)
            assertTrue(File(dir, BackupStore.MANIFEST_NAME).isFile)
            assertFalse(dir.listFiles().orEmpty().any { it.name.endsWith(".part") })
            assertContentEquals(older, store.load(a))
            assertContentEquals(newer, store.loadForWrite(b))

            // A tampered image fails its hash check.
            val imageFile = File(dir, BackupStore.IMAGE_NAME)
            val tampered = older.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            imageFile.writeBytes(tampered)
            assertFailsWith<IllegalArgumentException> { store.load(a) }

            // Incomplete/corrupt directories do not appear in the list.
            val broken = File(root, "99999999-2222-3333-4444-555555555555").apply { mkdirs() }
            File(broken, BackupStore.MANIFEST_NAME).writeText("{ broken")
            File(broken, BackupStore.IMAGE_NAME).writeBytes(ByteArray(RomImage.SIZE))
            assertNull(store.list().singleOrNull { it.id == broken.name })
            assertFailsWith<IllegalStateException> { store.loadForWrite(meta(older, id = broken.name)) }

            // Refuses wrongly sized images and low disk space without leaving a visible backup.
            val before = store.list().map { it.id }.toSet()
            assertFailsWith<IllegalArgumentException> {
                store.save(ByteArray(1024), "Bad", "FM-1", 3000, 0x856014L, RomImage.CHIP_KEY, UID)
            }
            val tight = BackupStore(root) { 0L }
            assertFailsWith<IllegalStateException> {
                tight.save(image(3), "No space", "FM-1", 4000, 0x856014L, RomImage.CHIP_KEY, UID)
            }
            assertEquals(before, store.list().map { it.id }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun restorePlanKeepsFactoryDataAndRequiresSameDevice() {
        val before = image(1, factory = 0x5A)
        val backup = image(2, factory = 0x11) // backup's own factory bytes must be ignored
        val m = meta(backup)
        val device = RomIdentity(0x856014L, RomImage.CHIP_KEY, UID)
        val plan = RomBackup.planRestore(m, backup, before, device)

        assertContentEquals(before.copyOfRange(RomImage.FACTORY, RomImage.SIZE),
            plan.target.copyOfRange(RomImage.FACTORY, RomImage.SIZE))
        assertTrue(plan.changedSectors.isNotEmpty())
        assertTrue(plan.changedSectors.all { it < RomImage.FACTORY && it % RomImage.SECTOR == 0 })
        assertEquals(listOf(0 until RomImage.FACTORY), plan.allowedRanges)
        assertFailsWith<IllegalArgumentException> { plan.checkSector(RomImage.FACTORY) }
        assertTrue(0 in plan.allowedRanges.single())

        val flash = MemoryFlash(initial = before)
        RomBackup.apply(flash, plan)
        assertContentEquals(plan.target, flash.image)
        assertTrue(flash.erased.isNotEmpty() && flash.erased.all { it < RomImage.FACTORY })
        assertTrue(flash.programmed.isNotEmpty() && flash.programmed.all { it < RomImage.FACTORY })
        assertTrue(flash.image.copyOfRange(RomImage.FACTORY, RomImage.SIZE).all { it == 0x5A.toByte() })
        assertEquals(flash.erased.toSet(), plan.changedSectors.toSet())

        // Same-device checks: UID, flash id and chip key must all match.
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m, backup, before, RomIdentity(0x856014L, RomImage.CHIP_KEY, "fedcba9876543210"))
        }
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m, backup, before, RomIdentity(0xB36014L, RomImage.CHIP_KEY, UID))
        }
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m, backup, before, RomIdentity(0x856014L, 0x1234, UID))
        }
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m, backup, before, RomIdentity(0x856014L, RomImage.CHIP_KEY, null))
        }
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m.copy(uid = null), backup, before, device)
        }
        // Wrong length or hash.
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m, backup.copyOf(RomImage.SIZE - 1), before, device)
        }
        val changed = backup.copyOf().also { it[5] = (it[5].toInt() xor 0x7F).toByte() }
        assertFailsWith<IllegalArgumentException> { RomBackup.planRestore(m, changed, before, device) }
        // Metadata validation runs too.
        assertFailsWith<IllegalArgumentException> {
            RomBackup.planRestore(m.copy(sha256 = "0".repeat(63)), backup, before, device)
        }
    }

    @Test
    fun readsAndApplyRejectUnstableFlashes() {
        val bytes = image(4)
        val flash = MemoryFlash(initial = bytes)
        assertContentEquals(bytes, RomBackup.readVerified(flash))

        assertFailsWith<IllegalStateException> {
            RomBackup.readVerified(TwiceDifferentFlash(bytes, image(5)))
        }

        val before = image(6)
        val plan = RomBackup.planRestore(meta(bytes), bytes, before, RomIdentity(0x856014L, RomImage.CHIP_KEY, UID))
        // If the flash changed between planning and writing, nothing may be erased.
        val moved = MemoryFlash(initial = before.also { it[0] = (it[0].toInt() xor 1).toByte() })
        val failure = assertFailsWith<IllegalStateException> { RomBackup.apply(moved, plan) }
        assertTrue(failure.message!!.contains("changed"))
        assertTrue(moved.erased.isEmpty() && moved.programmed.isEmpty())
    }

    @Test
    fun jieLiPrimitivesAndRomTransitionRules() {
        assertTrue(JieLi.supports(0x4C4A, 0x8057))
        assertFalse(JieLi.supports(0x4C4A, 0xC755))
        assertContentEquals(byteArrayOf(0xF0.toByte(), 0x22, 0x24, 0x35, 0x7D, 0xF7.toByte()), JieLi.ROM_MODE_COMMAND)

        assertNull(JieLi.uidOf(ByteArray(8)))
        assertNull(JieLi.uidOf(ByteArray(8) { 0xFF.toByte() }))
        assertNull(JieLi.uidOf(ByteArray(7)))
        assertEquals("0123456789abcdef", JieLi.uidOf(byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte())))

        // scramble is deterministic and reversible by XORing the same stream.
        val data = ByteArray(10) { it.toByte() }
        val scrambled = JieLi.scramble(data)
        assertContentEquals(data, JieLi.scramble(scrambled))
        // CDB leaves unused bytes as 0xFF and starts with the big-endian command.
        val cdb = JieLi.cdb(0xFD05, JieLi.be(0x1000, 4) + JieLi.be(256, 2))
        assertEquals(16, cdb.size)
        assertEquals(0xFD, cdb[0].toInt() and 0xFF)
        assertEquals(0x05, cdb[1].toInt() and 0xFF)
        assertContentEquals(byteArrayOf(0, 0, 0x10, 0, 1, 0), cdb.copyOfRange(2, 8))
        assertTrue(cdb.copyOfRange(8, 16).all { it == 0xFF.toByte() })

        val ep = RomEndpoint(1, "/dev/bus/usb/001/002")
        val transition = RomTransition()
        assertFalse(transition.observe(midiPresent = true, downloads = listOf(ep)))
        assertFalse(transition.observe(midiPresent = false, downloads = listOf(ep)))
        assertTrue(transition.observe(midiPresent = false, downloads = listOf(ep)))
        assertFailsWith<IllegalStateException> { transition.observe(midiPresent = true, downloads = listOf(ep)) }

        val other = RomEndpoint(2, "/dev/bus/usb/001/003")
        assertEquals(other, RomTransition.returned(setOf(ep), listOf(ep, other), listOf(other)))
        assertNull(RomTransition.returned(setOf(ep, other), listOf(ep, other), listOf(ep, other)))
        val fresh = RomTransition()
        assertFailsWith<IllegalStateException> { fresh.observe(midiPresent = false, downloads = listOf(ep, other)) }
    }
}