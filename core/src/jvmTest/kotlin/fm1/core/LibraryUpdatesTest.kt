package fm1.core

import kotlin.test.*

class LibraryUpdatesTest {
    private fun entry(
        id: String, version: String, date: String, sha: String,
        sourceId: String = HUB_SOURCE_ID, name: String = "AISLING",
    ) = CatalogEntry(
        id = id, name = name, author = "Maker", kind = "synth", what = "", version = version, date = date,
        license = null, pkgPath = "https://example.com/$sha.fwsc", product = "FM-1_910", size = 100, sha256 = sha,
        chip = "any", beta = false, linkOnly = false, externalInstall = false, installPage = null, repo = null,
        editor = null, play = null, site = null, release = null, devices = listOf("m-vave-fm-1"),
        sourceId = sourceId,
    )

    /** [offers] is one firmware's offers, canonical first, as mergeCatalog orders them. */
    private fun catalog(offers: List<CatalogEntry>): Catalog =
        Catalog(updated = "", attribution = "", entries = offers.take(1), stock = null,
            offers = offers.associate { it.id to offers }, allEntries = offers)

    private val oldSha = "a".repeat(64)
    private val newSha = "b".repeat(64)
    private val old = entry("aisling", "1.0", "2026-01-01", oldSha)
    private val newerAlt = entry("awesome-fm1/aisling", "1.1", "2026-02-01", newSha, sourceId = "awesome-fm1")
    private val c = catalog(listOf(old, newerAlt))

    @Test fun updatesForWishlistFavouriteQueueAndInstalled() {
        val wish = Library().flag("aisling", "wish", true, 1).updates(c).single()
        assertEquals(newerAlt.id, wish.entry.id); assertEquals("aisling", wish.currentId)
        assertEquals("1.0", wish.from); assertEquals(oldSha, wish.currentSha)
        assertTrue(UpdateReason.WISH in wish.reasons)

        val fav = Library().flag("aisling", "fav", true, 1).updates(c).single()
        assertTrue(UpdateReason.FAVOURITE in fav.reasons)

        val queued = Library().enqueue("aisling", 1).updates(c).single()
        assertTrue(UpdateReason.QUEUE in queued.reasons); assertEquals(newerAlt.id, queued.entry.id)

        val installed = Library().installed(InstallRecord("aisling", "AISLING", "1.0", "FM-1_910", oldSha, 1)).updates(c).single()
        assertTrue(UpdateReason.INSTALLED in installed.reasons); assertEquals("1.0", installed.from)

        // Wish and favourite on the same firmware are one update with both reasons.
        val both = Library().flag("aisling", "wish", true, 1).flag("aisling", "fav", true, 2).updates(c).single()
        assertEquals(setOf(UpdateReason.WISH, UpdateReason.FAVOURITE), both.reasons)
    }

    @Test fun onlyANewerDifferentFileIsAnUpdate() {
        // Same file: nothing to offer.
        assertTrue(Library().flag("aisling", "wish", true, 1).updates(catalog(listOf(old))).isEmpty())

        // Older date is not an update.
        val older = entry("awesome-fm1/old", "1.2", "2025-12-01", newSha, sourceId = "awesome-fm1")
        assertTrue(Library().flag("aisling", "wish", true, 1).updates(catalog(listOf(old, older))).isEmpty())

        // Same date but an older version is not an update either.
        val olderVersion = entry("awesome-fm1/old", "0.9", "2026-01-01", newSha, sourceId = "awesome-fm1")
        assertTrue(Library().flag("aisling", "wish", true, 1).updates(catalog(listOf(old, olderVersion))).isEmpty())

        // Already at the newest version (even under its qualified id): nothing newer.
        val newest = Library().installed(InstallRecord(newerAlt.id, "AISLING", "1.1", "FM-1_910", newSha, 2))
        assertTrue(newest.updates(c).isEmpty())
        assertTrue(Library().flag(newerAlt.id, "wish", true, 1).updates(c).isEmpty())
    }

    @Test fun updateFromAnotherSourceChangesTheTargetId() {
        val u = Library().enqueue("aisling", 1).updates(c).single()
        assertEquals("aisling", u.currentId)
        assertEquals("awesome-fm1/aisling", u.entry.id)
        assertEquals("awesome-fm1", u.entry.sourceId)
    }

    @Test fun queueUpdateKeepsOrderAndMovesThePosition() {
        var l = Library().enqueue("pre", 1).enqueue("aisling", 2).enqueue("post", 3)
        assertEquals(listOf("pre", "aisling", "post"), l.queue)
        val pos = l.mark("aisling").queue!!
        val u = l.updates(c).single()

        val n = l.applyQueueUpdates(listOf(u), 10)
        assertEquals(listOf("pre", "awesome-fm1/aisling", "post"), n.queue)
        assertEquals(pos, n.mark("awesome-fm1/aisling").queue)
        assertNull(n.mark("aisling").queue)
        // Other marks are untouched.
        assertEquals(l.mark("pre").queue, n.mark("pre").queue)
        assertEquals(l.mark("post").queue, n.mark("post").queue)
        // Idempotent.
        assertEquals(n, n.applyQueueUpdates(listOf(u), 20))
        // Same id: nothing changes in the library.
        val same = FirmwareUpdate(newerAlt, "1.0", newerAlt.id, setOf(UpdateReason.QUEUE), newSha)
        assertSame(l, l.applyQueueUpdates(listOf(same), 20))
        // Non-queued marks are not touched by queue updates.
        val wished = Library().flag("aisling", "wish", true, 1)
        assertSame(wished, wished.applyQueueUpdates(listOf(u), 20))
    }

    @Test fun queueUpdateDoesNotDuplicateAnAlreadyQueuedTarget() {
        val l = Library().enqueue("aisling", 1).enqueue("other", 2).enqueue(newerAlt.id, 3)
        assertEquals(listOf("aisling", "other", "awesome-fm1/aisling"), l.queue)
        val u = FirmwareUpdate(newerAlt, "1.0", "aisling", setOf(UpdateReason.QUEUE), oldSha)
        val n = l.applyQueueUpdates(listOf(u), 10)
        assertEquals(listOf("other", "awesome-fm1/aisling"), n.queue)
        assertNull(n.mark("aisling").queue)
        assertNotNull(n.mark(newerAlt.id).queue)
        // The target kept its own place.
        assertEquals(l.mark(newerAlt.id).queue, n.mark(newerAlt.id).queue)
    }
}