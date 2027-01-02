package fm1.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalFirmwareStoreTest {
    /** A small but structurally valid `.fwsc`: markers in the first 20 blocks spell [name]. */
    private fun fwsc(name: String = "FM-1_015", size: Int = 1200): ByteArray {
        val raw = ByteArray(size) { 0x7D }
        for (i in 0 until FirmwarePackage.MARK_SLOTS) {
            val pos = i * FirmwarePackage.BLOCK + (FirmwarePackage.BLOCK - 1)
            raw[pos] = if (i < name.length) ((name[i].code + i + 1) and 0xFF).toByte() else 0x7D
        }
        return raw
    }

    private fun dir(): File = Files.createTempDirectory("local-fw").toFile().apply { deleteOnExit() }

    @Test fun attachStoresTheFileAndRemembersItAcrossInstances() {
        val d = dir()
        val bytes = fwsc()
        val store = LocalFirmwareStore(d)
        val f = store.attach("linkonly-fw", "my build.fwsc", bytes, 1000L)
        assertEquals("linkonly-fw", f.id); assertEquals("my build.fwsc", f.fileName)
        assertEquals(bytes.size.toLong(), f.size); assertEquals(sha256Hex(bytes), f.sha256)
        assertEquals("FM-1_015", f.product)
        assertEquals(f, LocalFirmwareStore(d).get("linkonly-fw"), "index survives a reopen")
        assertTrue(store.file("linkonly-fw")!!.readBytes().contentEquals(bytes))

        // Re-attaching replaces the bytes and the record, keeping one stored file.
        val other = fwsc("FM-1_016")
        val g = store.attach("linkonly-fw", "other.FWSC", other, 2000L)
        assertEquals("FM-1_016", g.product); assertEquals(2000L, g.addedAt)
        assertEquals(sha256Hex(other), store.get("linkonly-fw")!!.sha256)
        assertTrue(store.file("linkonly-fw")!!.readBytes().contentEquals(other))
        assertEquals(1, store.all().size)
    }

    @Test fun aRealFirmwareIsAcceptedAndJunkIsRefused() {
        val store = LocalFirmwareStore(dir())
        assertFailsWith<IllegalArgumentException> { store.attach("a", "notes.txt", fwsc(), 1L) }
        assertFailsWith<IllegalArgumentException> { store.attach("a", "empty.fwsc", ByteArray(0), 1L) }
        assertFailsWith<IllegalArgumentException> { store.attach("a", "junk.fwsc", ByteArray(2000) { 0 }, 1L) }
        assertFailsWith<IllegalArgumentException> { store.attach("a", "big.fwsc", ByteArray((MAX_FIRMWARE_BYTES + 1).toInt()) { 0x7D }, 1L) }
        assertTrue(store.all().isEmpty())
    }

    @Test fun detachRemovesIndexAndBytes() {
        val d = dir()
        val store = LocalFirmwareStore(d)
        store.attach("x0x", "x.fwsc", fwsc(), 1L)
        assertNotNull(store.file("x0x"))
        store.detach("x0x")
        assertNull(store.get("x0x")); assertNull(store.file("x0x"))
        assertTrue(store.all().isEmpty())
        store.detach("never-there")                         // idempotent
    }

    @Test fun oddIdsStayInsideTheDirectory() {
        val d = dir()
        val store = LocalFirmwareStore(d)
        val f = store.attach("../escape/../id", "f.fwsc", fwsc(), 1L)
        assertEquals("../escape/../id", f.id)
        assertTrue(f.storedName.none { it == '/' || it == '\\' })
        assertEquals(d.canonicalPath, store.file("../escape/../id")!!.parentFile.canonicalPath)
    }
}