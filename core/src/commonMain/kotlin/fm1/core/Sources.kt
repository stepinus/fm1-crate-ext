package fm1.core

import kotlinx.serialization.json.*

const val HUB_SOURCE_ID = "firmwarehub"

/** Where a catalog comes from, and how its JSON is read. */
enum class SourceKind { HUB, AWESOME, MUTANT, MVAVE_OPEN, THIRD_PARTY, GITHUB_RELEASES }

/** One place firmware lists are read from. [badge] is the short label shown next to non-hub firmwares. */
data class FirmwareSource(
    val id: String,
    val name: String,
    val url: String,
    val kind: SourceKind,
    val badge: String,
    val enabled: Boolean = true,
    val builtin: Boolean = true,
    /** Minimum time between reads of this source. The Firmware Hub asks for at most once a day. */
    val minAgeMs: Long = 8 * FirmwareSource.HOUR,
) {
    val isHub: Boolean get() = id == HUB_SOURCE_ID

    companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
        const val AWESOME_URL = "https://raw.githubusercontent.com/ekim-pl/awesome-fm1/main"
        const val MUTANT_URL = "https://mutant.cloud/catalog.json"

        val presets: List<FirmwareSource> = listOf(
            FirmwareSource(HUB_SOURCE_ID, "The Firmware Hub", "$HUB_URL/catalog.json", SourceKind.HUB, "Hub", enabled = true, minAgeMs = DAY),
            FirmwareSource("awesome-fm1", "Awesome FM-1", "$AWESOME_URL/catalog.json", SourceKind.AWESOME, "Awesome"),
            FirmwareSource("mutant-cloud", "Mutant Cloud", MUTANT_URL, SourceKind.MUTANT, "Mutant"),
            FirmwareSource("mvave-open", "M-VAVE Open", "$AWESOME_URL/official/mvave-open.json", SourceKind.MVAVE_OPEN, "M-VAVE", minAgeMs = DAY),
            FirmwareSource("awesome-third-party", "Awesome third-party", "$AWESOME_URL/third-party/catalog.json", SourceKind.THIRD_PARTY, "Third-party", minAgeMs = DAY),
        )

        fun preset(id: String): FirmwareSource? = presets.firstOrNull { it.id == id }

        private val repoName = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

        /** A GitHub repository as a source: its releases, with `.fwsc` assets. Accepts a URL or `owner/name`. */
        fun github(input: String): FirmwareSource? {
            val repo = input.trim()
                .removePrefix("https://github.com/").removePrefix("http://github.com/")
                .removePrefix("github.com/").trimEnd('/').removeSuffix(".git")
            if (!repoName.matches(repo) || repo.split('/').any { it == "." || it == ".." }) return null
            val id = "github:" + repo.lowercase()
            return FirmwareSource(id, "GitHub: $repo", "https://github.com/$repo", SourceKind.GITHUB_RELEASES, "GitHub", enabled = true, builtin = false)
        }
    }
}

/** One source as the UI sees it: its settings and how its last read went. */
data class CatalogSourceInfo(
    val id: String, val name: String, val badge: String, val kind: SourceKind, val url: String,
    val enabled: Boolean, val builtin: Boolean, val intervalMs: Long,
    val lastFetched: Long?, val lastAttempt: Long?, val updated: String?, val count: Int, val error: String?,
)

data class ParsedCatalog(val entries: List<CatalogEntry>, val updated: String = "", val attribution: String = "", val stock: CatalogEntry? = null)

/** How one JSON document is turned into crate's [CatalogEntry] records, tagged with their source. */
object SourceParsers {
    fun parse(source: FirmwareSource, text: String): ParsedCatalog = when (source.kind) {
        SourceKind.HUB -> fromHub(text)
        SourceKind.GITHUB_RELEASES -> parseGitHubReleases(text, source)
        else -> fromAggregate(source, text)
    }

    private fun fromHub(text: String): ParsedCatalog {
        val c = CatalogParser.parse(text)
        return ParsedCatalog(c.entries, c.updated, c.attribution, c.stock)
    }

    // ---- lenient JSON helpers for the other catalogs ----
    private fun JsonObject.txt(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
    private fun JsonObject.bool(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.lng(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.strs(k: String): List<String> = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

    private val hex64 = Regex("[a-f0-9]{64}")

    private fun kindList(o: JsonObject): List<String> {
        val k = o["kind"]
        val list = when (k) {
            is JsonArray -> k.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(k.contentOrNull)
            else -> emptyList()
        }
        return list.ifEmpty { listOfNotNull(o.txt("primaryTag")).ifEmpty { listOf("other") } }
    }

    /** M-VAVE's own device codes and model names, as crate spells them. */
    internal fun normalizeDevice(v: String): String? = when (v.trim().lowercase()) {
        "fm1", "m-vave-fm-1", "fm-1" -> "m-vave-fm-1"
        "smk37", "m-vave-smk-37-pro", "smk-37", "smk-37 pro", "smk-37 elite" -> "m-vave-smk-37-pro"
        "m-vave-smk-37-elite", "m-vave-mke-p37", "mke-p37", "smc-mixer", "m-vave-smc-mixer" -> v.trim()
        else -> v.trim().takeIf { it.isNotEmpty() }
    }

    internal fun devicesForProduct(product: String): List<String> = when {
        product.startsWith("FM-1") -> listOf("m-vave-fm-1")
        product.startsWith("SMK-37") -> listOf("m-vave-smk-37-pro")
        else -> emptyList()
    }

    private fun devices(o: JsonObject, product: String?): List<String> {
        val given = o.strs("devices").mapNotNull(::normalizeDevice)
        if (given.isNotEmpty()) return given
        return product?.let(::devicesForProduct) ?: emptyList()
    }

    private fun encPath(p: String) = p.split('/').joinToString("/") { percent(it) }

    private fun imageUrl(raw: String?, source: FirmwareSource): String? {
        val v = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            v.startsWith("https://") || v.startsWith("http://") -> v
            v.startsWith("//") -> "https:$v"
            v.startsWith("/") -> HUB_URL + encPath(v)
            source.kind == SourceKind.MUTANT -> "https://mutant.cloud/$v"
            else -> HUB_URL + "/" + encPath(v)
        }
    }

    private fun aggregateEntry(source: FirmwareSource, o: JsonObject): CatalogEntry? {
        val rawId = o.txt("id") ?: o.txt("entry") ?: return null
        val product = o.txt("product") ?: return null
        val sha = o.txt("sha256")?.lowercase()?.takeIf { hex64.matches(it) } ?: return null
        val kinds = kindList(o)
        val repo = o.txt("repo")
        val pkg = o.txt("pkg")?.let { p ->
            if (p.startsWith("https://") || p.startsWith("http://")) p else HUB_URL + "/" + encPath(p.trimStart('/'))
        }
        val repoImage = (((o["fmhub"] as? JsonObject)?.get("data") as? JsonObject)?.txt("image"))?.trimStart('/')
        val images = listOfNotNull(
            imageUrl(o.txt("image") ?: o.txt("card"), source),
            if (repo != null && repoImage != null) "https://raw.githubusercontent.com/$repo/HEAD/${encPath(repoImage)}" else null,
        )
        val published = o.txt("published") ?: o.txt("date")
        val date = o.txt("date") ?: published?.take(10)
        val asset = (o["asset"] as? JsonPrimitive)?.contentOrNull?.substringBefore(' ')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        return CatalogEntry(
            id = "${source.id}/$rawId",
            name = o.txt("name") ?: rawId,
            author = o.txt("author") ?: "",
            kind = kinds.first(),
            what = o.txt("what") ?: "",
            version = o.txt("version"),
            date = date,
            license = o.txt("lic") ?: o.txt("license"),
            pkgPath = pkg,
            product = product,
            size = o.lng("size"),
            sha256 = sha,
            chip = o.txt("chip") ?: "unknown",
            beta = o.bool("beta"),
            linkOnly = o.bool("linkOnly"),
            externalInstall = o.bool("externalInstall"),
            installPage = o.txt("install"),
            repo = repo,
            editor = o.txt("editor"),
            play = o.txt("play"),
            site = o.txt("site"),
            release = o.txt("release"),
            devices = devices(o, product),
            cheat = o.txt("cheat"),
            video = o.txt("video"),
            stars = o.lng("stars")?.toInt(),
            added = o.txt("added") ?: date,
            kinds = kinds,
            assetId = asset,
            tag = o.txt("tag"),
            source = o.txt("source"),
            published = published,
            installs = o.lng("installs")?.toInt() ?: 0,
            installs7 = o.lng("installs7")?.toInt() ?: 0,
            installsPrev = o.lng("installsPrev")?.toInt() ?: 0,
            commits7 = o.lng("commits7")?.toInt() ?: 0,
            commits30 = o.lng("commits30")?.toInt() ?: 0,
            vintage = o.bool("vintage"),
            ambient = o.bool("ambient"),
            generative = o.bool("generative"),
            builtFromSource = (o["provenance"] as? JsonObject)?.bool("verified") ?: false,
            color = o.txt("color"),
            talk = o.txt("talk"),
            usbKeyboard = (o["hid"] as? JsonObject)?.bool("keyboard") ?: false,
            images = images,
            sourceId = source.id,
        )
    }

    /** Awesome FM-1, Mutant Cloud, M-VAVE Open and the third-party list all use "firmwares": [...]. */
    private fun fromAggregate(source: FirmwareSource, text: String): ParsedCatalog {
        val root = Json.parseToJsonElement(text).jsonObject
        val list = (root["firmwares"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { o -> aggregateEntry(source, o) } } ?: emptyList()
        val lic = root["license"] as? JsonObject
        val attribution = lic?.txt("attribution") ?: when (source.kind) {
            SourceKind.AWESOME, SourceKind.THIRD_PARTY -> "Firmware list: Awesome FM-1 – github.com/ekim-pl/awesome-fm1 (MIT)"
            SourceKind.MUTANT -> "Firmware list: Mutant Cloud – mutant.cloud"
            SourceKind.MVAVE_OPEN -> "Firmware list: M-VAVE Open – open.m-vave.com"
            else -> source.name
        }
        // M-VAVE Open's stock row is its "synth/stock" entry; nothing else in these files is the official V15.
        val seen = HashSet<String>()
        val unique = list.filter { seen.add(it.id) }
        return ParsedCatalog(unique, root.txt("updated") ?: "", attribution)
    }

    /** GitHub releases: every non-draft release's `.fwsc` assets with a published sha256 digest. */
    fun parseGitHubReleases(text: String, source: FirmwareSource): ParsedCatalog {
        val repo = source.url.removePrefix("https://github.com/").trim('/')
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        val releases = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["releases"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val entries = ArrayList<CatalogEntry>()
        var updated = ""
        for (item in releases) {
            val r = item as? JsonObject ?: continue
            if (r.bool("draft")) continue
            val tag = r.txt("tag_name") ?: ""
            val published = r.txt("published_at") ?: ""
            updated = maxOf(updated, published)
            val html = "https://github.com/$repo/releases/tag/$tag"
            for (a in (r["assets"] as? JsonArray).orEmpty()) {
                val asset = a as? JsonObject ?: continue
                val name = asset.txt("name") ?: continue
                if (!name.endsWith(".fwsc", ignoreCase = true)) continue
                val digest = asset.txt("digest")?.removePrefix("sha256:")?.lowercase()?.takeIf { hex64.matches(it) } ?: continue
                val assetId = asset.lng("id")?.takeIf { it > 0 }?.toString() ?: continue
                val size = asset.lng("size")
                val api = "https://api.github.com/repos/$repo/releases/assets/$assetId"
                entries += CatalogEntry(
                    id = "${source.id}/$assetId",
                    name = name.dropLast(5),
                    author = repo.substringBefore('/'),
                    kind = "other",
                    what = (r.txt("body") ?: "").take(2000),
                    version = tag,
                    date = published.take(10).takeIf { it.isNotEmpty() },
                    license = null,
                    pkgPath = api,
                    product = null,
                    size = size,
                    sha256 = digest,
                    chip = "unknown",
                    beta = r.bool("prerelease"),
                    linkOnly = false,
                    externalInstall = false,
                    installPage = html,
                    repo = repo,
                    editor = null,
                    play = null,
                    site = "https://github.com/$repo/releases",
                    release = html,
                    devices = listOf("m-vave-fm-1"),
                    added = published.take(10).takeIf { it.isNotEmpty() },
                    kinds = listOf("other"),
                    assetId = assetId,
                    tag = tag,
                    source = html,
                    published = published,
                    images = emptyList(),
                    sourceId = source.id,
                )
            }
        }
        return ParsedCatalog(entries.distinctBy { it.id }, updated, "Firmware list: GitHub releases of $repo")
    }
}

/**
 * Folds a name for comparison: lower case, Latin diacritics and a few lookalike Cyrillic
 * letters to ASCII, combining marks dropped, punctuation and spacing to single spaces.
 * So "Anemoïa", "anemoiа" (Cyrillic а), "Anemoia" and "ANEMOIA!" all become "anemoia".
 */
fun normalizeFirmwareName(s: String): String {
    val out = StringBuilder(s.length)
    for (raw in s.lowercase()) {
        var c = raw
        // full-width ASCII to plain ASCII
        if (c in '\uFF01'..'\uFF5E') c = (c.code - 0xFEE0).toChar()
        // zero-width characters and soft hyphen vanish
        if (c == '\u00AD' || c in '\u200B'..'\u200D' || c == '\u2060' || c == '\uFEFF') continue
        // combining marks and variation selectors vanish
        if (c in '\u0300'..'\u036F' || c in '\u1AB0'..'\u1AFF' || c in '\u1DC0'..'\u1DFF' ||
            c in '\u20D0'..'\u20FF' || c in '\uFE00'..'\uFE0F' || c in '\uFE20'..'\uFE2F') continue
        if (c.isWhitespace() || c == '\u00A0' || c == '\u202F' || c == '\u2007') {
            if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            continue
        }
        val folded = LATIN_FOLD[c]
        if (folded != null) {
            out.append(folded)
        } else if (c.isLetterOrDigit()) {
            out.append(c)
        } else {
            // punctuation, symbols and separators become spaces
            if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
        }
    }
    return out.toString().trim()
}

/** Normalized version: "V1.2" and "v1.2 " are the same version. */
fun normalizeFirmwareVersion(v: String?): String {
    val s = (v ?: "").trim().lowercase()
    val noV = if (s.length > 1 && s[0] == 'v' && s[1].isDigit()) s.substring(1) else s
    return noV.replace(Regex("[\\s_]+"), " ").trim()
}

private val LATIN_FOLD: Map<Char, String> = buildMap {
    fun putAll(s: String, base: Char) { for (c in s) put(c, base.toString()) }
    putAll("àáâãäåāăą", 'a')
    putAll("çćĉċč", 'c')
    putAll("ďđð", 'd')
    putAll("èéêëēĕėęě", 'e')
    putAll("ĝğġģ", 'g')
    putAll("ĥħ", 'h')
    putAll("ìíîïĩīĭįı", 'i')
    putAll("ĵ", 'j')
    putAll("ķ", 'k')
    putAll("ĺļľŀł", 'l')
    putAll("ñńņňŉŋ", 'n')
    putAll("òóôõöøōŏő", 'o')
    putAll("ŕŗř", 'r')
    putAll("śŝşš", 's')
    putAll("ţťŧ", 't')
    putAll("ùúûüũūŭůűų", 'u')
    putAll("ŵ", 'w')
    putAll("ýÿŷ", 'y')
    putAll("źżž", 'z')
    putAll("ƒ", 'f')
    put('æ', "ae"); put('œ', "oe"); put('ß', "ss"); put('þ', "th")
    // Cyrillic letters that are commonly typed instead of lookalike Latin ones.
    put('а', "a"); put('е', "e"); put('о', "o"); put('с', "c"); put('р', "p")
    put('х', "x"); put('у', "y"); put('і', "i"); put('ї', "i"); put('ё', "e")
}

private fun normalizeRepo(repo: String?): String =
    (repo ?: "").trim().trimEnd('/').lowercase().removeSuffix(".git").trim()

/**
 * Two records are the same firmware when they come from the same repository and carry the same
 * folded name; without a repository the folded name alone decides (author spellings vary by source).
 */
fun CatalogEntry.groupKey(): String {
    val r = normalizeRepo(repo)
    val n = normalizeFirmwareName(name)
    return if (r.isNotEmpty()) "r:$r|$n" else "n:$n"
}

/** The date a version sorts by: yyyy-mm-dd of when it was published. */
val CatalogEntry.sortDate: String get() = (published ?: date ?: "").take(10)

/**
 * Puts the snapshots of the enabled sources together. Every distinct version of a firmware is kept
 * as an offer; one offer per firmware is canonical (the hub's, when it has one) and keeps its hub id
 * so the library, history and wishlist made before there were several sources keep working.
 */
fun mergeCatalog(snapshots: List<Pair<FirmwareSource, ParsedCatalog>>, sources: List<CatalogSourceInfo>): Catalog {
    val badges = sources.associate { it.id to it.badge }
    val updated = snapshots.map { it.second.updated }.filter { it.isNotBlank() }.maxOrNull().orEmpty()
    val attribution = snapshots.firstOrNull { it.first.isHub }?.second?.attribution
        ?: snapshots.firstOrNull { it.second.attribution.isNotBlank() }?.second?.attribution
        ?: "Firmware lists: ${sources.filter { it.enabled }.joinToString(", ") { it.name }}"
    val stock = snapshots.firstOrNull { it.first.isHub }?.second?.stock ?: snapshots.firstNotNullOfOrNull { it.second.stock }

    // Old hub first: it decides ids, badges and which record of the same file wins.
    val ordered = snapshots.sortedBy { if (it.first.isHub) 0 else 1 }.flatMap { (_, parsed) ->
        parsed.entries.filter { e ->
            val fm1 = "m-vave-fm-1" in e.devices
            val sha = e.sha256
            fm1 && sha != null && sha.length == 64
        }
    }
    // Group by firmware; the same file (same sha256) from another source is one offer, hub's record kept.
    // Records are joined when they share a folded group key, a sha256, or the same folded version and name
    // (with the same repository or author), so spelling and source differences do not split a firmware.
    val n = ordered.size
    val parent = IntArray(n) { it }
    fun find(x: Int): Int {
        var r = x
        while (parent[r] != r) r = parent[r]
        var c = x
        while (parent[c] != r) { val next = parent[c]; parent[c] = r; c = next }
        return r
    }
    fun union(a: Int, b: Int) {
        val ra = find(a); val rb = find(b)
        if (ra != rb) parent[maxOf(ra, rb)] = minOf(ra, rb)
    }
    val firstByKey = HashMap<String, Int>()
    for ((i, e) in ordered.withIndex()) {
        val keys = ArrayList<String>(8)
        keys += "g:" + e.groupKey()
        e.sha256?.let { keys += "s:$it" }
        val ver = normalizeFirmwareVersion(e.version)
        val name = normalizeFirmwareName(e.name)
        val compact = name.replace(" ", "")
        val author = normalizeFirmwareName(e.author)
        val repoKey = normalizeRepo(e.repo)
        // Same author and folded name always belongs together, even when one source omits the repo
        // or a version differs: the same firmware across sources should stay one card with offers.
        if (author.isNotEmpty()) {
            keys += "an:$name|$author"
            keys += "anc:$compact|$author"
        }
        if (ver.isNotEmpty()) {
            if (author.isNotEmpty()) {
                keys += "av:$name|$ver|$author"
                keys += "acv:$compact|$ver|$author"
            }
            if (repoKey.isNotEmpty()) {
                keys += "rv:$repoKey|$name|$ver"
                keys += "rcv:$repoKey|$compact|$ver"
            }
        }
        for (k in keys) {
            val prev: Int? = firstByKey[k]
            if (prev != null) union(i, prev) else firstByKey[k] = i
        }
    }
    val groupedIndices = LinkedHashMap<Int, MutableList<Int>>()
    for (i in 0 until n) {
        val root = find(i)
        groupedIndices.getOrPut(root) { ArrayList() } += i
    }
    // For one sha256 keep one record: the hub's, else the newest (ties by id so the result is stable).
    val byShaPreference = compareBy<CatalogEntry> { if (it.sourceId == HUB_SOURCE_ID) 0 else 1 }
        .thenByDescending { it.sortDate }
        .thenBy { it.id }
    val offersByEntryId = LinkedHashMap<String, List<CatalogEntry>>()
    val canonical = ArrayList<CatalogEntry>()
    val all = ArrayList<CatalogEntry>()
    val offerOrder = compareByDescending<CatalogEntry> { it.sortDate }
        .thenBy { if (it.sourceId == HUB_SOURCE_ID) 0 else 1 }
        .thenBy { it.id }
    for ((_, indices) in groupedIndices) {
        val entries = indices.map { ordered[it] }
        val bySha = LinkedHashMap<String, CatalogEntry>()
        val unique = ArrayList<CatalogEntry>()
        for (e in entries) {
            val sha = e.sha256
            if (sha == null) { unique += e; continue }
            val prev = bySha[sha]
            if (prev == null) {
                bySha[sha] = e
                unique += e
            } else if (byShaPreference.compare(e, prev) < 0) {
                bySha[sha] = e
                unique[unique.indexOf(prev)] = e
            }
        }
        val sorted = unique.sortedWith(offerOrder)
        val head = sorted.firstOrNull { it.sourceId == HUB_SOURCE_ID } ?: sorted.first()
        // The canonical offer leads; the rest follow newest first, for the version picker.
        val list = listOf(head) + sorted.filter { it.id != head.id }
        // Every id that entered the group (including a dropped same-sha duplicate) resolves to its offers,
        // so a library mark made on an old alternate id still finds the firmware.
        for (e in entries) offersByEntryId[e.id] = list
        canonical += head
        all += list
    }
    canonical.sortWith(compareBy({ it.name.lowercase() }, { it.id }))
    return Catalog(
        updated = updated, attribution = attribution, entries = canonical, stock = stock,
        offers = offersByEntryId, sources = sources, sourceBadges = badges, allEntries = all,
    )
}

