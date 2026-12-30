package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class BootMemoryFlash(initial: ByteArray) : RomFlash {
    var image: ByteArray = initial.copyOf()
    val erased = mutableListOf<Int>()
    val programmed = mutableListOf<Int>()
    override val flashId: Long = 0x856014L
    override val chipKey: Int = RomImage.CHIP_KEY
    override val uid: String? = "0123456789abcdef"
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

private fun assetsDir(): File = listOf("../app/src/main/assets", "app/src/main/assets", "../../app/src/main/assets")
    .map(::File).first { it.isDirectory }

private fun asset(name: String): ByteArray = File(assetsDir(), name).readBytes()

private fun record(name: String, address: Int, length: Int, attr: Int, dataCrc: Int): ByteArray {
    val raw = ByteArray(32)
    JieLi.little(dataCrc.toLong(), 2).copyInto(raw, 2)
    JieLi.little(address.toLong(), 4).copyInto(raw, 4)
    JieLi.little(length.toLong(), 4).copyInto(raw, 8)
    raw[12] = attr.toByte()
    name.encodeToByteArray().copyInto(raw, 16)
    JieLi.little(JieLi.crc16(raw.copyOfRange(2, 32)).toLong(), 2).copyInto(raw, 0)
    return BootFlash.cipher(raw, 65535)
}

private fun keyRecord(): ByteArray = ByteArray(34).also { key ->
    for (i in 0 until 32) key[i] = (0x10 + i).toByte()
    JieLi.little(JieLi.crc16(key.copyOfRange(0, 32)).toLong(), 2).copyInto(key, 32)
}

/** A synthetic FM-1 full flash image carrying m-bootloader [boot] and a valid key/configuration record. */
private fun fm1Image(boot: ByteArray): ByteArray {
    val image = ByteArray(RomImage.SIZE) { 0xFF.toByte() }
    val key = keyRecord()
    val configAt = 0x3F00
    record("header", 0, 0, 0, 0).copyInto(image, 0)
    record("uboot.boot", 0xA0, boot.size, 0x82, JieLi.crc16(boot)).copyInto(image, 32)
    record("isd_config.ini", configAt, key.size, 0, JieLi.crc16(key)).copyInto(image, 64)
    record("app_data", BootFlash.BOOT_END, 0x100, 0x82, 0).copyInto(image, 96)
    key.copyInto(image, configAt)
    BootFlash.cipher(boot.copyOfRange(0, 16), 65535).copyInto(image, 0xA0)
    BootFlash.cipher(boot.copyOfRange(16, boot.size), 65535).copyInto(image, 0xB0)
    return image
}

private fun copyOlder(boot: ByteArray): ByteArray = boot

class BootFlashTest {
    @Test
    fun bundledIdentitiesMatchReleaseArtifacts() {
        val boot24 = asset("fm1-uboot-2.4.boot")
        val boot30 = asset("fm1-uboot-3.0.boot")
        val boot31 = asset("fm1-uboot-3.1.boot")
        assertEquals(BootFlash.BootIdentity("fm1", "2.4-395e6cc"), BootFlash.bootIdentity(boot24))
        assertEquals(BootFlash.BootIdentity("fm1", "3.0-cd3eecf"), BootFlash.bootIdentity(boot30))
        assertEquals(BootFlash.BootIdentity("fm1", "3.1-f71b87f"), BootFlash.bootIdentity(boot31))
        assertEquals("3.1", BootFlash.bootIdentity(boot31)?.shortVersion)
        assertNotNull(BootFlash.bundledForSha(sha256Hex(boot31)))
        assertEquals("fm1-uboot-3.1.boot", BootFlash.bundledForSha(sha256Hex(boot31))?.asset)
        assertEquals("3.1", BootFlash.newestBundled().version)
        assertFailsWith<IllegalArgumentException> { BootFlash.bootIdentity(ByteArray(64)) }
        assertFailsWith<IllegalArgumentException> { BootFlash.bootIdentity(boot31.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }) }
    }

    @Test
    fun detectsInstalledVersionFromBootAreaAndFullImage() {
        val boot24 = asset("fm1-uboot-2.4.boot")
        val image = fm1Image(boot24)
        assertEquals(BootFlash.BootIdentity("fm1", "2.4-395e6cc"), BootFlash.identity(image))
        assertEquals(BootFlash.BootIdentity("fm1", "2.4-395e6cc"), BootFlash.identity(image.copyOfRange(0, BootFlash.BOOT_END)))
        assertTrue(BootFlash.isFm1Image(image, RomImage.CHIP_KEY))
        assertNull(BootFlash.identity(ByteArray(RomImage.SIZE) { 0xFF.toByte() }))
        // Corrupted boot CRC is not reported as a version.
        val damaged = image.copyOf().also { it[0xA0 + 8] = (it[0xA0 + 8].toInt() xor 0x40).toByte() }
        assertNull(BootFlash.identity(damaged))
    }

    @Test
    fun installBuildsShortConfigurationAndPreservesKeyAndEverythingElse() {
        val before = fm1Image(asset("fm1-uboot-2.4.boot"))
        val boot31 = asset("fm1-uboot-3.1.boot")
        val plan = BootFlash.planInstall(before, boot31, "fm1")
        val target = plan.targetImage()

        assertEquals(BootFlash.BootIdentity("fm1", "3.1-f71b87f"), BootFlash.identity(target))
        assertContentEquals(before, before) // baseline readable
        // Everything from 0x4000 to the end of flash (including factory data) is untouched.
        assertContentEquals(before.copyOfRange(BootFlash.BOOT_END, RomImage.SIZE), target.copyOfRange(BootFlash.BOOT_END, RomImage.SIZE))
        assertTrue(plan.changedSectors.isNotEmpty())
        assertTrue(plan.changedSectors.all { it >= 0 && it < BootFlash.BOOT_END && it % BootFlash.SECTOR == 0 })
        assertEquals(listOf(0 until BootFlash.BOOT_END), plan.allowedRanges)
        assertFailsWith<IllegalArgumentException> { plan.checkSector(BootFlash.BOOT_END) }
        assertFailsWith<IllegalArgumentException> { plan.checkSector(RomImage.FACTORY) }
        assertFailsWith<IllegalArgumentException> { plan.checkSector(0x800) }
        // The 34-byte chip-key record survives at the start of the 96-byte short configuration at 0x3FA0.
        assertContentEquals(before.copyOfRange(0x3F00, 0x3F00 + 34), target.copyOfRange(0x3FA0, 0x3FA0 + 34))
        BootFlash.checkBoot(target)
        // The config record now describes the 96-byte blob at 0x3FA0.
        val config = BootFlash.bootTable(target).single { it.name == "isd_config.ini" }
        assertEquals(0x3FA0, config.address)
        assertEquals(96, config.length)

        // Wrong board tag is refused.
        assertFailsWith<IllegalArgumentException> { BootFlash.planInstall(before, boot31, "smk37") }
    }

    @Test
    fun planRejectsChangesOutsideBootArea() {
        val before = fm1Image(asset("fm1-uboot-2.4.boot"))
        val target = before.copyOf().also { it[BootFlash.BOOT_END] = 0 }
        assertFailsWith<IllegalArgumentException> { BootFlashPlan(before, target) }
        val factory = before.copyOf().also { it[RomImage.FACTORY] = 0 }
        assertFailsWith<IllegalArgumentException> { BootFlashPlan(before, factory) }
    }

    @Test
    fun applyWritesOnlyBootSectorsVerifiesAndKeepsFactory() {
        val before = fm1Image(asset("fm1-uboot-2.4.boot"))
        val plan = BootFlash.planInstall(before, asset("fm1-uboot-3.1.boot"), "fm1")
        val flash = BootMemoryFlash(before)
        var last = 0
        BootFlash.apply(flash, plan) { _, percent -> last = percent }
        assertContentEquals(plan.targetImage(), flash.image)
        assertTrue(flash.erased.isNotEmpty() && flash.erased.all { it < BootFlash.BOOT_END })
        assertTrue(flash.programmed.isNotEmpty() && flash.programmed.all { it < BootFlash.BOOT_END })
        assertEquals(plan.changedSectors.toSet(), flash.erased.toSet())
        assertEquals(plan.changedSectors.toSet(), flash.programmed.toSet())
        assertContentEquals(before.copyOfRange(RomImage.FACTORY, RomImage.SIZE), flash.image.copyOfRange(RomImage.FACTORY, RomImage.SIZE))
        assertEquals(100, last)
        assertEquals(BootFlash.BootIdentity("fm1", "3.1-f71b87f"), BootFlash.identity(flash.image))

        // Already at target: no sectors are written.
        val unchanged = BootMemoryFlash(plan.targetImage())
        BootFlash.apply(unchanged, BootFlash.planInstall(plan.targetImage(), asset("fm1-uboot-3.1.boot"), "fm1"))
        assertTrue(unchanged.erased.isEmpty() && unchanged.programmed.isEmpty())

        // A changed baseline blocks every erase.
        val moved = BootMemoryFlash(before.copyOf().also { it[0x9000] = (it[0x9000].toInt() xor 1).toByte() })
        val failure = assertFailsWith<IllegalStateException> { BootFlash.apply(moved, plan) }
        assertTrue(failure.message!!.contains("changed"))
        assertTrue(moved.erased.isEmpty() && moved.programmed.isEmpty())

        // A readback mismatch stops the write instead of claiming success.
        val lying = object : RomFlash {
            override val flashId = 0x856014L
            override val chipKey = RomImage.CHIP_KEY
            override val uid: String? = "0123456789abcdef"
            override fun read(address: Int, length: Int) = ByteArray(length) { 0xAA.toByte() }
            override fun eraseSector(address: Int) { error("unexpected erase") }
            override fun programSector(address: Int, data: ByteArray) {}
        }
        assertFailsWith<IllegalStateException> { BootFlash.apply(lying, plan) }
    }

    @Test
    fun versionComparisonIsSemanticAndIgnoresBuildHash() {
        assertEquals(0, Bootloader.compareVersions("3.1-f71b87f", "3.1"))
        assertEquals(0, Bootloader.compareVersions("v3.1", "3.1"))
        assertTrue(Bootloader.compareVersions("2.4-395e6cc", "3.1") < 0)
        assertTrue(Bootloader.compareVersions("3.10", "3.1") > 0)
        assertTrue(Bootloader.compareVersions("3.0", "3.1") < 0)
        assertEquals(0, Bootloader.compareVersions("10.0", "10.0.0"))
        val json = """
            [
              {"tag_name":"v3.1","prerelease":false,"draft":false,"published_at":"2026-12-05T00:00:00Z","assets":[
                {"name":"fm1-uboot.boot","size":14165,"digest":"sha256:9e6dd8b83c0f258e1533bea9a39bf1226a6ff4315bb4b4c730df89f6e3a33393",
                 "browser_download_url":"https://github.com/jvitkauskas/m-bootloader/releases/download/v3.1/fm1-uboot.boot"},
                {"name":"fm1-uboot.fwsc","size":19284,"digest":"sha256:7918dd5a7df215232884c4a6afcc32ea48f0779fc4198520f02ca89da0916ded",
                 "browser_download_url":"https://github.com/jvitkauskas/m-bootloader/releases/download/v3.1/fm1-uboot.fwsc"}
              ]},
              {"tag_name":"v3.2-rc1","prerelease":true,"draft":false,"assets":[
                {"name":"fm1-uboot.boot","size":1,"digest":"sha256:${"b".repeat(64)}",
                 "browser_download_url":"https://github.com/jvitkauskas/m-bootloader/releases/download/v3.2-rc1/fm1-uboot.boot"}
              ]},
              {"tag_name":"v2.4","prerelease":false,"draft":false,"assets":[
                {"name":"fm1-uboot.boot","size":13760,"digest":"sha256:677ae52a11721b1811b2688b45f6f0cfae51882810e0a4f4b409da08ce5b49e4",
                 "browser_download_url":"https://github.com/jvitkauskas/m-bootloader/releases/download/v2.4/fm1-uboot.boot"}
              ]}
            ]
        """.trimIndent()
        val list = Bootloader.parseBootArtifacts(json)
        val latest = Bootloader.latestStableArtifact(list)
        assertEquals("v3.1", latest?.tag)
        assertEquals("3.1", latest?.version)
        assertNotNull(latest?.let { BootFlash.bundledForSha(it.sha256) })
        assertTrue(Bootloader.parseBootArtifacts("{}").isEmpty())
        assertNull(Bootloader.latestStableArtifact(list.filter { it.prerelease }))
    }
}