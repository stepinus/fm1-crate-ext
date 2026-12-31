package fm1.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

/** What is remembered about one source between runs. */
@Serializable
data class SourceMeta(
    val lastAttempt: Long = 0,
    val lastFetched: Long = 0,
    val updated: String = "",
    val count: Int = 0,
    val error: String? = null,
)

@Serializable
private data class SourceStateFile(val sources: Map<String, SourceMeta> = emptyMap())

/** Reads one source over the network. Blocking; the repository runs sources in parallel on IO threads. */
object SourceHttp {
    private const val CATALOG_BYTES = 16L * 1024 * 1024
    private const val PREFIX_BYTES = 1024
    private const val GITHUB_DEADLINE_MS = 90_000L

    fun fetch(source: FirmwareSource): ParsedCatalog = when (source.kind) {
        SourceKind.GITHUB_RELEASES -> githubReleases(source)
        else -> SourceParsers.parse(source, Http.getText(source.url, CATALOG_BYTES))
    }

    private fun githubReleases(source: FirmwareSource): ParsedCatalog {
        val repo = source.url.removePrefix("https://github.com/").trim('/')
        require(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo)) { "Not a GitHub repository: ${source.url}" }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(GITHUB_DEADLINE_MS)
        val entries = ArrayList<CatalogEntry>()
        var updated = ""
        for (page in 1..3) {
            check(System.nanoTime() < deadline) { "GitHub took too long" }
            val text = Http.getText("https://api.github.com/repos/$repo/releases?per_page=100&page=$page", CATALOG_BYTES)
            val parsed = SourceParsers.parseGitHubReleases(text, source)
            updated = maxOf(updated, parsed.updated)
            entries += enrich(parsed.entries, deadline)
            if ((text.jsonArraySize() ?: 0) < 100) break
        }
        return ParsedCatalog(entries.distinctBy { it.id }, updated, "Firmware list: GitHub releases of $repo")
    }

    private fun String.jsonArraySize(): Int? = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(this).let { (it as? kotlinx.serialization.json.JsonArray)?.size } }.getOrNull()

    /** Reads the package's first bytes (the identity markers live there) to learn its product and so its device. */
    private fun enrich(entries: List<CatalogEntry>, deadline: Long): List<CatalogEntry> = entries.map { e ->
        if (e.product != null) return@map e
        if (System.nanoTime() >= deadline) return@map e
        val url = e.pkgPath ?: return@map e
        val product = runCatching {
            val head = Http.getBytes(url, PREFIX_BYTES.toLong(), mapOf("Accept" to "application/octet-stream", "Range" to "bytes=0-${PREFIX_BYTES - 1}"))
            FirmwarePackage.parse(head).product
        }.getOrNull() ?: return@map e
        e.copy(product = product, devices = SourceParsers.devicesForProduct(product).ifEmpty { e.devices })
    }
}

/**
 * A catalog made of several sources. Each source has its own cache file (sources/<id>.json) and its own
 * interval; a source that fails keeps its last good cache and its error is reported next to it.
 */
class MultiCatalogRepository(
    private val dir: File,
    private val fetch: (FirmwareSource) -> ParsedCatalog = { SourceHttp.fetch(it) },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val sourcesDir = File(dir, "sources")
    private val stateFile = File(sourcesDir, "state.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

    private fun cacheFile(id: String): File = File(sourcesDir, id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    fun state(): Map<String, SourceMeta> = runCatching { json.decodeFromString<SourceStateFile>(stateFile.readText()).sources }.getOrDefault(emptyMap())

    private fun writeState(metas: Map<String, SourceMeta>) {
        sourcesDir.mkdirs()
        val tmp = File(sourcesDir, "state.json.tmp")
        tmp.writeText(json.encodeToString(SourceStateFile(metas)))
        if (!tmp.renameTo(stateFile)) { stateFile.writeText(tmp.readText()); tmp.delete() }
    }

    private fun readCache(source: FirmwareSource): ParsedCatalog? {
        val f = cacheFile(source.id)
        if (!f.exists()) return null
        return runCatching { ParsedCatalogCodec.decode(json.decodeFromString<SourceCache>(f.readText())) }.getOrNull()
    }

    private fun writeCache(source: FirmwareSource, text: String) {
        sourcesDir.mkdirs()
        val f = cacheFile(source.id)
        val tmp = File(sourcesDir, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }

    private fun infos(sources: List<FirmwareSource>, metas: Map<String, SourceMeta>, parsed: Map<String, ParsedCatalog>): List<CatalogSourceInfo> =
        sources.map { s ->
            val m = metas[s.id]
            val p = parsed[s.id]
            CatalogSourceInfo(
                id = s.id, name = s.name, badge = s.badge, kind = s.kind, url = s.url,
                enabled = s.enabled, builtin = s.builtin, intervalMs = s.minAgeMs,
                lastFetched = m?.lastFetched?.takeIf { it > 0 }, lastAttempt = m?.lastAttempt?.takeIf { it > 0 },
                updated = (p?.updated?.takeIf { it.isNotBlank() } ?: m?.updated?.takeIf { it.isNotBlank() }),
                count = p?.entries?.size ?: m?.count ?: 0,
                error = m?.error,
            )
        }

    private fun assemble(sources: List<FirmwareSource>, metas: Map<String, SourceMeta>, parsed: Map<String, ParsedCatalog>): Catalog? {
        val enabled = sources.filter { it.enabled }
        val infos = infos(sources, metas, parsed)
        val snapshots = enabled.mapNotNull { s -> parsed[s.id]?.let { s to it } }
        if (enabled.isEmpty()) {
            return mergeCatalog(emptyList(), infos)
        }
        if (snapshots.isEmpty()) return null
        return mergeCatalog(snapshots, infos)
    }

    /** The merged catalog from what is cached on the phone; null when no enabled source has ever been read. */
    fun cached(sources: List<FirmwareSource>): Catalog? {
        val parsed = sources.mapNotNull { s -> readCache(s)?.let { s.id to it } }.toMap()
        return assemble(sources, state(), parsed)
    }

    /** Every source's state for the settings screen, whether or not any catalog could be built. */
    fun statuses(sources: List<FirmwareSource>): List<CatalogSourceInfo> {
        val parsed = sources.mapNotNull { s -> readCache(s)?.let { s.id to it } }.toMap()
        return infos(sources, state(), parsed)
    }

    /**
     * Fetches every enabled source that is due (or, with [force], every non-hub one), in parallel.
     * One failing source never stops the others; its error is kept in its [CatalogSourceInfo].
     */
    suspend fun load(sources: List<FirmwareSource>, only: Set<String>? = null, force: Boolean = false): Catalog? {
        val metas = state().toMutableMap()
        val time = now()
        val due = sources.filter { s ->
            if (!s.enabled) return@filter false
            if (only != null && s.id !in only) return@filter false
            val m = metas[s.id]
            val last = m?.lastAttempt ?: 0L
            when {
                last == 0L -> true
                // A failed read must never lock the source out for its whole interval: the next
                // start, "Try again" or refresh has to be able to reach it again.
                m?.error != null -> true
                force && !s.isHub -> true
                else -> time - last >= s.minAgeMs
            }
        }
        if (due.isNotEmpty()) {
            val results = if (due.size == 1) {
                listOf(due[0] to runCatching { fetch(due[0]) })
            } else coroutineScope {
                due.map { s -> async(Dispatchers.IO) { s to runCatching { fetch(s) } } }.awaitAll()
            }
            for ((s, result) in results) {
                result.onSuccess { parsed ->
                    // Our own record format, so a cache survives upstream layout changes.
                    writeCache(s, json.encodeToString(ParsedCatalogCodec.encode(parsed)))
                    metas[s.id] = SourceMeta(lastAttempt = time, lastFetched = time, updated = parsed.updated, count = parsed.entries.size, error = null)
                }.onFailure { failure ->
                    val old = metas[s.id]
                    metas[s.id] = (old ?: SourceMeta()).copy(lastAttempt = time, error = failure.message?.take(200) ?: failure::class.simpleName ?: "Failed")
                }
            }
            writeState(metas)
        }
        val parsed = sources.mapNotNull { s -> readCache(s)?.let { s.id to it } }.toMap()
        return assemble(sources, metas, parsed)
    }
}

/** Cache format: the source's parsed records, so re-reading a cache does not depend on the upstream format. */
object ParsedCatalogCodec {
    fun encode(p: ParsedCatalog): SourceCache {
        return SourceCache(p.updated, p.attribution, p.entries.map(::encodeEntry), p.stock?.let(::encodeEntry))
    }
    private fun encodeEntry(e: CatalogEntry) = CacheEntry(
        e.id, e.name, e.author, e.kind, e.what, e.version, e.date, e.license, e.pkgPath, e.product, e.size, e.sha256,
        e.chip, e.beta, e.linkOnly, e.externalInstall, e.installPage, e.repo, e.editor, e.play, e.site, e.release,
        e.devices, e.cheat, e.video, e.stars, e.added, e.kinds, e.assetId, e.tag, e.source, e.published,
        e.installs, e.installs7, e.installsPrev, e.commits7, e.commits30, e.vintage, e.ambient, e.generative,
        e.builtFromSource, e.color, e.talk, e.usbKeyboard, e.images, e.sourceId,
    )
    fun decode(c: SourceCache): ParsedCatalog = ParsedCatalog(c.entries.map { it.toEntry() }, c.updated, c.attribution, c.stock?.toEntry())
}

@Serializable
data class SourceCache(val updated: String = "", val attribution: String = "", val entries: List<CacheEntry> = emptyList(), val stock: CacheEntry? = null)

@Serializable
data class CacheEntry(
    val id: String, val name: String, val author: String, val kind: String, val what: String,
    val version: String?, val date: String?, val license: String?, val pkgPath: String?, val product: String?,
    val size: Long?, val sha256: String?, val chip: String, val beta: Boolean, val linkOnly: Boolean, val externalInstall: Boolean,
    val installPage: String?, val repo: String?, val editor: String?, val play: String?, val site: String?, val release: String?,
    val devices: List<String>, val cheat: String?, val video: String?, val stars: Int?, val added: String?,
    val kinds: List<String>, val assetId: String?, val tag: String?, val source: String?, val published: String?,
    val installs: Int, val installs7: Int, val installsPrev: Int, val commits7: Int, val commits30: Int,
    val vintage: Boolean, val ambient: Boolean, val generative: Boolean, val builtFromSource: Boolean,
    val color: String?, val talk: String?, val usbKeyboard: Boolean, val images: List<String>, val sourceId: String,
) {
    fun toEntry() = CatalogEntry(
        id = id, name = name, author = author, kind = kind, what = what, version = version, date = date, license = license,
        pkgPath = pkgPath, product = product, size = size, sha256 = sha256, chip = chip, beta = beta, linkOnly = linkOnly,
        externalInstall = externalInstall, installPage = installPage, repo = repo, editor = editor, play = play, site = site,
        release = release, devices = devices, cheat = cheat, video = video, stars = stars, added = added, kinds = kinds,
        assetId = assetId, tag = tag, source = source, published = published, installs = installs, installs7 = installs7,
        installsPrev = installsPrev, commits7 = commits7, commits30 = commits30, vintage = vintage, ambient = ambient,
        generative = generative, builtFromSource = builtFromSource, color = color, talk = talk, usbKeyboard = usbKeyboard,
        images = images, sourceId = sourceId,
    )
}