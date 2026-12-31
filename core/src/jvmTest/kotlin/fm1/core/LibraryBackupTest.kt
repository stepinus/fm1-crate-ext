package fm1.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.*

class LibraryBackupTest {
    private fun sample() = buildLibraryBackup(
        library = Library()
            .enqueue("a", 1)
            .flag("a", "fav", true, 2)
            .setTags("a", listOf("live", "303"), 3)
            .set("b", "note", "try this", 4)
            .installed(InstallRecord("a", "Firmware A", "1.0", "prod", "sha-a", 5)),
        settings = mapOf("sort" to Cell("name", 10), "alerts" to Cell("true", 11)),
        device = "Pixel",
        now = 12,
        createdAt = 7,
    )

    @Test fun roundtripKeepsEverything() {
        val original = sample()
        val text = original.toJson()
        val back = LibraryBackup.fromJson(text)
        assertEquals(original, back)
        assertTrue(back.library.mark("a").fav && back.library.mark("a").tried)
        assertEquals(listOf("live", "303"), back.library.mark("a").tags)
        assertEquals("try this", back.library.mark("b").note)
        assertEquals("name", back.settings["sort"]?.v)
        assertEquals(1, back.format); assertEquals("fm1-crate", back.app); assertEquals("library", back.kind)
        assertEquals(7, back.createdAt); assertEquals(12, back.updatedAt)
    }

    @Test fun unknownKeysAreIgnoredButWrongKindAndNewerFormatAreRejected() {
        val ok = sample().toJson()
        val withExtra = Json.parseToJsonElement(ok).jsonObject.let { o ->
            buildJsonObject { for ((k, v) in o) put(k, v); put("futureField", "x") }.toString()
        }
        assertEquals(sample().library, LibraryBackup.fromJson(withExtra).library)

        val wrongKind = ok.replace("\"kind\":\"library\"", "\"kind\":\"settings\"")
        assertFails { LibraryBackup.fromJson(wrongKind) }
        val wrongApp = ok.replace("\"app\":\"fm1-crate\"", "\"app\":\"other\"")
        assertFails { LibraryBackup.fromJson(wrongApp) }
        val newer = ok.replace("\"format\":1", "\"format\":2")
        assertFails { LibraryBackup.fromJson(newer) }
        assertFails { LibraryBackup.fromJson("{}") }
    }

    @Test fun mergeKeepsNewestCellPerFieldAndIsIdempotent() {
        val base = Library().set("a", "fav", "1", 10).set("a", "note", "old", 10).set("b", "wish", "1", 10)
        val phone = base.set("a", "note", "phone", 20).set("c", "rating", "4", 21)
        val tablet = base.set("a", "fav", "", 30).set("b", "wish", "", 15)
        val a = buildLibraryBackup(phone, mapOf("sort" to Cell("name", 10), "alerts" to Cell("false", 20)), "phone", 25, createdAt = 5)
        val b = buildLibraryBackup(tablet, mapOf("sort" to Cell("date", 30), "alerts" to Cell("true", 15)), "tablet", 35, createdAt = 3)

        val merged = a.merge(b)
        assertFalse(merged.library.mark("a").fav)           // tablet removed it later
        assertEquals("phone", merged.library.mark("a").note) // phone changed it later
        assertFalse(merged.library.mark("b").wish)           // tablet cleared it later
        assertEquals(4, merged.library.mark("c").rating)
        assertEquals("date", merged.settings["sort"]?.v)     // tablet setting is newer
        assertEquals("false", merged.settings["alerts"]?.v)  // phone setting is newer
        assertEquals(3, merged.createdAt); assertEquals(35, merged.updatedAt); assertEquals("tablet", merged.device)

        assertEquals(merged, merged.merge(a))                // order does not matter
        assertEquals(merged, merged.merge(b))
        assertEquals(merged, merged.merge(merged))           // stays put
    }

    @Test fun mergingLibrariesWithEqualTimestampsIsDeterministic() {
        val a = buildLibraryBackup(Library().set("x", "note", "b", 5), emptyMap(), "a", 5)
        val b = buildLibraryBackup(Library().set("x", "note", "a", 5), emptyMap(), "b", 5)
        val ab = a.merge(b); val ba = b.merge(a)
        assertEquals(ab.library, ba.library)
        assertEquals(ab.device, ba.device)
    }

    @Test fun historyIsMergedWithoutDuplicates() {
        val r1 = InstallRecord("a", "A", "1", "p", "s1", 10)
        val r2 = InstallRecord("b", "B", "2", "p", "s2", 20)
        val a = buildLibraryBackup(Library(history = listOf(r1)), emptyMap(), "a", 10)
        val b = buildLibraryBackup(Library(history = listOf(r1, r2)), emptyMap(), "b", 20)
        val m = a.merge(b)
        assertEquals(listOf(r1, r2), m.library.history)
        assertEquals(m, m.merge(b))
    }

    @Test fun tooLargeBackupIsRejected() {
        val huge = "x".repeat(LibraryBackup.MAX_BYTES)
        val big = buildLibraryBackup(Library().set("a", "note", huge, 1), emptyMap(), "phone", 2)
        assertFailsWith<IllegalArgumentException> { big.toJson() }
        assertFailsWith<IllegalArgumentException> { LibraryBackup.fromJson("{\"pad\":\"" + huge + "\"}") }
    }

    @Test fun summaryCountsWhatIsInside() {
        val s = sample().summary()
        assertEquals(2, s.cells)
        assertEquals(1, s.fav)
        assertEquals(1, s.tried)
        assertEquals(1, s.queue)
        assertEquals(1, s.history)
        assertEquals(2, s.settings)
        assertEquals(12, s.updatedAt)
    }
}