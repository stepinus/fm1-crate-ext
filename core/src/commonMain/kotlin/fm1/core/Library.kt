package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One value and when it was set. Merging keeps the newest, so two phones can both change things offline. */
@Serializable
data class Cell(val v: String, val at: Long)

@Serializable
data class InstallRecord(val entryId: String?, val name: String, val version: String?, val product: String, val sha256: String, val at: Long)

/** What the user thinks of one firmware. [tags] are the user's own labels for a firmware kept in the library. */
data class Mark(val wish: Boolean, val fav: Boolean, val tried: Boolean, val rating: Int, val note: String, val queue: Double?, val skipped: Boolean, val tags: List<String> = emptyList()) {
    val any get() = wish || fav || tried || rating > 0 || note.isNotEmpty() || queue != null
}

/** Everything the user keeps: marks per firmware and what was installed when. Immutable; every change returns a new one. */
@Serializable
data class Library(val format: Int = 1, val cells: Map<String, Map<String, Cell>> = emptyMap(), val history: List<InstallRecord> = emptyList()) {
    private fun s(id: String, f: String) = cells[id]?.get(f)?.v ?: ""
    fun mark(id: String) = Mark(s(id, "wish") == "1", s(id, "fav") == "1", s(id, "tried") == "1", s(id, "rating").toIntOrNull() ?: 0,
        s(id, "note"), s(id, "queue").toDoubleOrNull(), s(id, "skip") == "1", parseTags(s(id, "tags")))

    fun set(id: String, field: String, value: String, now: Long): Library {
        val old = cells[id]?.get(field)
        if ((old?.v ?: "") == value) return this
        // Never older than what it replaces, or a phone with a slow clock could not change anything.
        val at = maxOf(now, (old?.at ?: 0) + 1)
        return copy(cells = cells + (id to (cells[id].orEmpty() + (field to Cell(value, at)))))
    }
    fun flag(id: String, field: String, on: Boolean, now: Long) = set(id, field, if (on) "1" else "", now)

    fun ids(pick: (Mark) -> Boolean) = cells.keys.filter { pick(mark(it)) }
    /** Firmware ids to try, in order. */
    val queue: List<String> get() = cells.keys.mapNotNull { id -> mark(id).queue?.let { id to it } }.sortedWith(compareBy({ it.second }, { it.first })).map { it.first }
    fun enqueue(id: String, now: Long, first: Boolean = false): Library {
        val pos = queue.mapNotNull { mark(it).queue }
        return set(id, "queue", (if (first) (pos.minOrNull() ?: 1.0) - 1 else (pos.maxOrNull() ?: 0.0) + 1).toString(), now)
    }
    fun dequeue(id: String, now: Long) = set(id, "queue", "", now)
    /** Set the user's tags for [id], normalized: trimmed, no empties, no commas or line breaks, case-insensitively unique, at most [MAX_TAG_LENGTH] chars and [MAX_TAGS] tags. */
    fun setTags(id: String, tags: List<String>, now: Long): Library = set(id, "tags", normalizeTags(tags).joinToString(","), now)
    /** Remove [id] from the library: no longer kept offline, and its tags go with it. Wish, favourite and other marks stay. */
    fun drop(id: String, now: Long): Library = dequeue(id, now).set(id, "tags", "", now)
    /** Every distinct tag used by a firmware in the library. */
    fun allTags(): List<String> = queue.flatMap { mark(it).tags }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    /** Put [id] at [index] of the queue. Only that firmware's position changes, so a merge keeps the rest. */
    fun move(id: String, index: Int, now: Long): Library {
        val rest = (queue - id).map { mark(it).queue!! }
        val i = index.coerceIn(0, rest.size)
        val before = rest.getOrNull(i - 1); val after = rest.getOrNull(i)
        val p = when { before == null && after == null -> 1.0; before == null -> after!! - 1; after == null -> before + 1; else -> (before + after) / 2 }
        return set(id, "queue", p.toString(), now)
    }

    val current: InstallRecord? get() = history.lastOrNull()
    fun lastInstall(id: String) = history.lastOrNull { it.entryId == id }

    /** A verified install: it is tried now, and the firmware stays in the library (with its place and tags). */
    fun installed(r: InstallRecord): Library {
        val h = copy(history = (history + r).sortedBy { it.at }.takeLast(MAX_HISTORY))
        val id = r.entryId?.takeIf { it != STOCK_ID } ?: return h
        return h.flag(id, "tried", true, r.at).flag(id, "wish", false, r.at)
    }

    /** The unit reports [identity]. If that is not what was installed last, another tool changed it: record what can be known. */
    fun reconcile(identity: String, catalog: Catalog?, now: Long): Library {
        current?.let { if (Identities.matches(identity, it.product)) return this }
        if (Preflight.isStockProduct(identity)) return copy(history = history + InstallRecord(STOCK_ID, "Official ${identity.substringAfter("_0").let { "V$it" }}", null, identity, "", now))
        val only = catalog?.entries?.filter { it.product != null && Identities.matches(identity, it.product) }?.singleOrNull()
        val r = InstallRecord(only?.id, only?.name ?: "Unknown firmware ($identity)", null, identity, "", now)
        return if (only != null) installed(r) else copy(history = history + r)
    }

    /** Both libraries together. The order does not matter and merging twice changes nothing. */
    fun merge(o: Library): Library {
        val ids = cells.keys + o.cells.keys
        val merged = ids.associateWith { id ->
            val a = cells[id].orEmpty(); val b = o.cells[id].orEmpty()
            (a.keys + b.keys).associateWith { f -> listOfNotNull(a[f], b[f]).maxWith(compareBy({ it.at }, { it.v })) }
        }
        return Library(maxOf(format, o.format), merged, (history + o.history).distinct().sortedWith(compareBy({ it.at }, { it.sha256 }, { it.product }, { it.name })).takeLast(MAX_HISTORY))
    }

    fun toJson(): String = json.encodeToString(this)

    companion object {
        const val STOCK_ID = "stock-v15"
        const val MAX_HISTORY = 500
        const val FORMAT = 1
        const val MAX_TAG_LENGTH = 24
        const val MAX_TAGS = 12
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        /** Throws when [text] is not a library: a sync must never replace a file it cannot read. */
        fun fromJson(text: String): Library = json.decodeFromString<Library>(text).also { require(it.format == 1) { "made by a newer version of the app" } }
        private fun parseTags(text: String): List<String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        /** Same rules as [setTags]: safe to split into cells, at most [MAX_TAGS] distinct tags. */
        fun normalizeTags(tags: List<String>): List<String> {
            val out = ArrayList<String>()
            val seen = HashSet<String>()
            for (raw in tags) {
                val cleaned = raw.replace(Regex("[,\\r\\n]"), " ").replace(Regex("\\s+"), " ").trim().take(MAX_TAG_LENGTH).trim()
                if (cleaned.isEmpty() || !seen.add(cleaned.lowercase())) continue
                out += cleaned
                if (out.size >= MAX_TAGS) break
            }
            return out
        }
    }
}

/** Why a newer version was found. One firmware can be kept in several ways at once. */
enum class UpdateReason { INSTALLED, FAVOURITE, WISH, QUEUE }

data class FirmwareUpdate(
    val entry: CatalogEntry,
    val from: String?,
    /** The id the library uses now; [entry]'s id differs when the newer version comes from another source. */
    val currentId: String = entry.id,
    val reasons: Set<UpdateReason> = emptySet(),
    /** The SHA-256 of the version in use now, for finding the old preloaded package. */
    val currentSha: String? = null,
)

private fun versionCompare(a: String?, b: String?): Int? =
    if (a == null || b == null) null else Bootloader.compareVersions(a, b)

/** A different file is only an update when it is not older: later date, or same date and not an older version. */
private fun isNewerOffer(candidate: CatalogEntry, ref: CatalogEntry): Boolean {
    if (candidate.sha256 == null || candidate.sha256 == ref.sha256) return false
    val c = candidate.sortDate; val r = ref.sortDate
    if (c.isNotEmpty() && r.isNotEmpty()) {
        if (c < r) return false
        if (c == r) versionCompare(candidate.version, ref.version)?.let { if (it < 0) return false }
        return true
    }
    // No usable dates: an explicitly older version is still not an update.
    versionCompare(candidate.version, ref.version)?.let { if (it < 0) return false }
    return true
}

/** Newer packages for what is on the unit, favourites, wishlist and the queue, from any source. */
fun Library.updates(c: Catalog): List<FirmwareUpdate> {
    val out = LinkedHashMap<String, FirmwareUpdate>()
    fun add(base: CatalogEntry, currentSha: String, from: String?, reasons: Set<UpdateReason>) {
        if (currentSha.isEmpty()) return
        val offers = c.offersOf(base.id).ifEmpty { listOf(base) }
        val prev = out[base.id]
        if (prev != null) { out[base.id] = prev.copy(reasons = prev.reasons + reasons); return }
        val ref = offers.firstOrNull { it.sha256 == currentSha } ?: base
        val best = offers.filter { it.sha256 != null && it.sha256 != currentSha && isNewerOffer(it, ref) }
            .maxWithOrNull(compareBy<CatalogEntry> { it.sortDate }.thenBy { if (it.sourceId == HUB_SOURCE_ID) 0 else 1 })
            ?: return
        out[base.id] = FirmwareUpdate(best, from, base.id, reasons, currentSha)
    }

    // Installed history, as before: what is on the unit, or a favourite that was installed once.
    for (id in history.mapNotNull { it.entryId }.distinct()) {
        val last = lastInstall(id)?.takeIf { it.sha256.isNotEmpty() } ?: continue
        val base = c.allEntries.firstOrNull { it.id == id }
            ?: c.allEntries.firstOrNull { it.sha256 == last.sha256 && it.product == last.product }
            ?: continue
        val offers = c.offersOf(base.id)
        val kept = offers.any { mark(it.id).fav } || current?.entryId == id || current?.entryId in offers.map { it.id }
        if (!kept) continue
        add(base, last.sha256, last.version, setOf(UpdateReason.INSTALLED))
    }

    // Favourites, wishlist and the queue: whichever record the library points at is the current file.
    for (id in cells.keys) {
        val m = mark(id)
        val reasons = buildSet {
            if (m.fav) add(UpdateReason.FAVOURITE)
            if (m.wish) add(UpdateReason.WISH)
            if (m.queue != null) add(UpdateReason.QUEUE)
        }
        if (reasons.isEmpty()) continue
        val base = c.allEntries.firstOrNull { it.id == id } ?: c.offersOf(id).firstOrNull() ?: continue
        val sha = base.sha256 ?: continue
        add(base, sha, base.version, reasons)
    }
    return out.values.toList()
}

/** Everything the library still points at: queued, wished, favourited and what was installed last. */
fun Library.referencedShas(c: Catalog): Set<String> = buildSet {
    current?.sha256?.takeIf { it.isNotEmpty() }?.let(::add)
    for (id in cells.keys) {
        val m = mark(id)
        if (m.queue == null && !m.wish && !m.fav) continue
        val base = c.allEntries.firstOrNull { it.id == id } ?: c.offersOf(id).firstOrNull() ?: continue
        base.sha256?.let(::add)
    }
}

/**
 * Moves queued items to the newer record without changing their place in the queue.
 * The old id's queue position is copied to the new id and cleared on the old one; other marks stay untouched.
 * A newer record that is already queued is not added twice. Applying the same updates again changes nothing.
 */
fun Library.applyQueueUpdates(updates: List<FirmwareUpdate>, now: Long): Library {
    var l = this
    for (u in updates) {
        val old = u.currentId; val neu = u.entry.id
        if (neu == old) continue
        val pos = l.mark(old).queue ?: continue
        val oldTags = l.mark(old).tags
        l = if (l.mark(neu).queue != null) l.dequeue(old, now)
            else l.set(old, "queue", "", now).set(neu, "queue", pos.toString(), now)
        if (oldTags.isNotEmpty()) {
            if (l.mark(neu).tags.isEmpty()) l = l.set(neu, "tags", oldTags.joinToString(","), now)
            l = l.set(old, "tags", "", now)
        }
    }
    return l
}
