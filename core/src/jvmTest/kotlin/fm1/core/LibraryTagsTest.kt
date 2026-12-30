package fm1.core

import kotlin.test.*

class LibraryTagsTest {
    @Test fun setTagsStoresAndReadsBack() {
        val l = Library().enqueue("a", 1).setTags("a", listOf("good 303", "live", "watch_later"), 2)
        assertEquals(listOf("good 303", "live", "watch_later"), l.mark("a").tags)
        assertEquals(l, Library.fromJson(l.toJson()))
        // Same value is a no-op: the library is unchanged, so a sync has nothing to send.
        assertSame(l, l.setTags("a", listOf("good 303", "live", "watch_later"), 3))
        // Clearing tags is a change that survives a merge.
        val cleared = l.setTags("a", emptyList(), 4)
        assertEquals(emptyList(), cleared.mark("a").tags)
        assertEquals(emptyList(), cleared.merge(l).mark("a").tags)
    }

    @Test fun tagsAreNormalized() {
        // Trimmed, blanks dropped, duplicates ignored without regard to case (first spelling wins).
        assertEquals(listOf("Good 303", "LIVE"), Library.normalizeTags(listOf("  Good 303 ", "", "  ", "LIVE", "good 303", "live")))
        // Commas and line breaks are not allowed inside a tag.
        assertEquals(listOf("a b", "c d"), Library.normalizeTags(listOf("a,b", "c\nd")))
        assertEquals(listOf("a b"), Library.normalizeTags(listOf("a\r\nb")))
        // Length limit of 24 chars, trimmed again when the cut lands on a space.
        val long = Library.normalizeTags(listOf("x".repeat(40)))
        assertEquals(24, long.single().length)
        assertEquals(24, Library.normalizeTags(listOf("a".repeat(24) + "b")).single().length)
        // At most 12 tags.
        assertEquals(12, Library.normalizeTags((1..20).map { "tag$it" }).size)
        assertEquals(listOf("tag1", "tag2"), Library.normalizeTags(listOf("tag1", "TAG1", "tag2")).take(2))
    }

    @Test fun markTagsRoundTripThroughCells() {
        val l = Library().enqueue("a", 1).setTags("a", listOf("a", "b"), 2)
        assertEquals("a,b", l.cells["a"]?.get("tags")?.v)
        assertEquals(listOf("a", "b"), l.mark("a").tags)
    }

    @Test fun mergeKeepsTheNewestTagsLikeASync() {
        val base = Library().enqueue("a", 1).enqueue("b", 2).setTags("a", listOf("old"), 3)
        val phone = base.setTags("a", listOf("phone"), 20).setTags("b", listOf("x"), 21)
        val tablet = base.setTags("a", listOf("tablet"), 30)
        val m = phone.merge(tablet)
        assertEquals(m, tablet.merge(phone)); assertEquals(m, m.merge(phone)); assertEquals(m, m.merge(m))
        // Newest edit wins, and the other firmware's tags are kept.
        assertEquals(listOf("tablet"), m.mark("a").tags)
        assertEquals(listOf("x"), m.mark("b").tags)
        // A removal on one device survives merging with an older state.
        val removed = base.setTags("a", emptyList(), 40)
        assertEquals(emptyList(), removed.merge(tablet).mark("a").tags)
        assertEquals(listOf("x"), phone.mark("b").tags)
        assertEquals(emptyList(), removed.mark("b").tags)
        assertEquals(m, Library.fromJson(m.toJson()))
    }

    @Test fun allTagsAreUniqueAcrossTheLibrary() {
        val l = Library().enqueue("a", 1).enqueue("b", 2)
            .setTags("a", listOf("good 303", "live"), 3)
            .setTags("b", listOf("Live", "watch_later"), 4)
        assertEquals(listOf("good 303", "live", "watch_later"), l.allTags())
        // Tags on a firmware that is not in the library do not show up.
        assertEquals(listOf("good 303", "live"), l.drop("b", 5).allTags())
    }

    @Test fun dropClearsTagsAndQueueButKeepsWishAndFavourite() {
        val l = Library().enqueue("a", 1).flag("a", "wish", true, 2).flag("a", "fav", true, 3)
            .setTags("a", listOf("live"), 4)
        val d = l.drop("a", 5)
        assertNull(d.mark("a").queue); assertEquals(emptyList(), d.mark("a").tags)
        assertTrue(d.mark("a").wish); assertTrue(d.mark("a").fav)
    }

    @Test fun queueUpdateMovesTagsToTheNewRecord() {
        val oldSha = "a".repeat(64); val newSha = "b".repeat(64)
        fun entry(id: String, version: String, sha: String) = CatalogEntry(
            id = id, name = "AISLING", author = "Maker", kind = "synth", what = "", version = version, date = "2026-01-01",
            license = null, pkgPath = "https://example.com/$sha.fwsc", product = "FM-1_910", size = 100, sha256 = sha,
            chip = "any", beta = false, linkOnly = false, externalInstall = false, installPage = null, repo = null,
            editor = null, play = null, site = null, release = null, devices = listOf("m-vave-fm-1"), sourceId = HUB_SOURCE_ID,
        )
        val old = entry("aisling", "1.0", oldSha)
        val newer = entry("awesome-fm1/aisling", "1.1", newSha)
        val u = FirmwareUpdate(newer, "1.0", old.id, setOf(UpdateReason.QUEUE), oldSha)
        val l = Library().enqueue(old.id, 1).setTags(old.id, listOf("live"), 2)
        val n = l.applyQueueUpdates(listOf(u), 10)
        assertEquals(listOf("live"), n.mark(newer.id).tags)
        assertEquals(emptyList(), n.mark(old.id).tags)
        assertEquals(n, n.applyQueueUpdates(listOf(u), 20))
    }
}