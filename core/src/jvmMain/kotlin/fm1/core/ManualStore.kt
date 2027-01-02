package fm1.core

import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Remote-first loader for the assistant wiki manuals (LOOM-8, FM-1, SHRUB) — the same idea as the
 * Tutor's remote docs, but versioned: the bundled APK copies are the fallback of last resort.
 *
 * Order for every manual:
 *   1. remote `index.json` + `<id>.md` (fresh download, validated: parses, id matches, version is
 *      not older than the bundled copy) — cached atomically on disk so the next start is offline;
 *   2. disk cache (last good download);
 *   3. bundled copy from APK assets (`app/src/main/assets/manuals`).
 * Any error keeps the previous cache and falls back; the result reports per-manual [Source] and
 * version so the UI can say honestly what is loaded. Manual updates ship without rebuilding the APK:
 * push a new `manuals/index.json` + `*.md` to [DEFAULT_INDEX_URL]'s directory.
 */
class ManualStore(
    private val cacheDir: File?,
    private val bundled: () -> Map<String, String>,
    private val fetch: (String) -> String? = { url -> runCatching { Http.getText(url, maxBytes = 1_500_000L, readTimeoutMs = 20000) }.getOrNull() },
    private val indexUrl: String = DEFAULT_INDEX_URL,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    enum class Source(val id: String, val label: String) {
        REMOTE("remote", "с сервера"), CACHE("cache", "кэш на диске"), BUNDLED("bundled", "встроен в APK")
    }

    data class Status(
        val manualId: String,
        val title: String,
        val version: String,
        val source: Source,
        val note: String = "",
    )

    data class Loaded(
        val library: ManualLibrary,
        val statuses: List<Status> = emptyList(),
        val updated: String = "",
        val remoteError: String? = null,
        val cached: Boolean = false,
    ) {
        val isEmpty: Boolean get() = library.isEmpty
        /** `LOOM-8 v0.46 (встроен в APK) · SHRUB v2.95 (кэш на диске) · FM-1 v1.0 (встроен в APK)` */
        fun line(): String = statuses.joinToString(" · ") { s ->
            val short = if (s.title.endsWith(" guide")) s.title.removeSuffix(" guide") else s.title
            "$short v${s.version} (${s.source.label})" + if (s.note.isNotBlank()) " — ${s.note}" else ""
        }
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun parseIndex(text: String?): ManualIndex? = runCatching {
        text?.let { json.decodeFromString(ManualIndex.serializer(), it) }?.takeIf { it.schema == 1 && it.manuals.isNotEmpty() }
    }.getOrNull()

    /** Loads manuals: remote when [online], then cache, then bundled. Blocking; call off the UI thread. */
    fun load(online: Boolean = true): Loaded {
        val bundledTexts = runCatching { bundled() }.getOrDefault(emptyMap())
        val bundledDocs = parseAll(bundledTexts).associateBy { it.id }
        val cachedTexts = readCache()
        val cachedDocs = parseAll(cachedTexts).associateBy { it.id }
        val cachedIndex = parseIndex(cachedTexts[INDEX_NAME])

        var remoteError: String? = null
        var remoteDocs: Map<String, ManualDoc> = emptyMap()
        var remoteIndex: ManualIndex? = null
        var freshRemote = false
        if (online && indexUrl.isNotBlank()) {
            val attempt = runCatching {
                val indexText = fetch(indexUrl) ?: throw IllegalStateException("index.json не скачан")
                val index = parseIndex(indexText) ?: throw IllegalStateException("index.json не прошёл проверку (schema/пустой список)")
                val docs = LinkedHashMap<String, ManualDoc>()
                for (e in index.manuals) {
                    val file = e.file.ifBlank { e.id + ".md" }
                    val url = dirUrl() + file
                    val text = fetch(url) ?: throw IllegalStateException("$file не скачан")
                    val doc = ManualDoc.parse(text)
                    require(doc.id == e.id) { "$file: id '${doc.id}' не совпадает с index '${e.id}'" }
                    docs[doc.id] = doc
                }
                index to docs
            }
            attempt.onSuccess { (index, docs) ->
                // Version check: keep a remote manual only if its version is not older than the bundled one.
                val accepted = LinkedHashMap<String, ManualDoc>()
                val rejected = LinkedHashMap<String, ManualDoc>()
                for ((id, doc) in docs) {
                    val base = bundledDocs[id]
                    if (base == null || compareVersions(doc.version, base.version) >= 0) accepted[id] = doc else rejected[id] = doc
                }
                if (accepted.isNotEmpty()) {
                    writeCache(index, accepted)
                    remoteDocs = accepted
                    remoteIndex = index
                    freshRemote = true
                }
                if (rejected.isNotEmpty()) {
                    remoteError = "сервер отдал старые версии: " + rejected.entries.joinToString(", ") { "${it.key} v${it.value.version}" }
                }
            }.onFailure { remoteError = it.message ?: it::class.simpleName ?: "ошибка сети" }
        } else if (online) {
            remoteError = "URL мануалов не настроен"
        }

        // Per manual: remote > cache > bundled.
        val order = LinkedHashSet<String>()
        order += remoteDocs.keys
        order += bundledDocs.keys
        order += cachedDocs.keys
        order += cachedIndex?.manuals?.map { it.id }.orEmpty()
        val docs = ArrayList<ManualDoc>()
        val statuses = ArrayList<Status>()
        for (id in order) {
            val remote = remoteDocs[id]
            val cached = cachedDocs[id]
            val base = bundledDocs[id]
            when {
                remote != null -> { docs += remote; statuses += Status(id, remote.title, remote.version, Source.REMOTE) }
                cached != null && (base == null || compareVersions(cached.version, base.version) >= 0 ||
                    cached.updated > base.updated) ->
                    { docs += cached; statuses += Status(id, cached.title, cached.version, Source.CACHE) }
                base != null -> { docs += base; statuses += Status(id, base.title, base.version, Source.BUNDLED) }
                cached != null -> { docs += cached; statuses += Status(id, cached.title, cached.version, Source.CACHE) }
            }
        }
        return Loaded(
            library = ManualLibrary(docs),
            statuses = statuses,
            updated = remoteIndex?.updated ?: cachedIndex?.updated ?: "",
            remoteError = remoteError,
            cached = !freshRemote && cachedDocs.isNotEmpty(),
        )
    }

    private fun dirUrl(): String = indexUrl.substringBeforeLast('/') + "/"

    /** Parses every `*.md` text (index.json is ignored). Bad files are skipped, never fatal. */
    private fun parseAll(texts: Map<String, String>): List<ManualDoc> {
        val out = ArrayList<ManualDoc>()
        for ((name, text) in texts) {
            if (!name.endsWith(".md")) continue
            runCatching { ManualDoc.parse(text) }.getOrNull()?.let { out += it }
        }
        return out
    }

    private fun readCache(): Map<String, String> {
        val dir = cacheDir ?: return emptyMap()
        if (!dir.isDirectory) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (f in dir.listFiles().orEmpty()) {
            if (!f.isFile || !(f.name.endsWith(".md") || f.name == INDEX_NAME)) continue
            runCatching { out[f.name] = f.readText() }
        }
        return out
    }

    /**
     * Atomic cache replace: every file is written to a temp sibling, fsynced and moved over the
     * target; `index.json` is written last, so a crash mid-update leaves the previous cache intact.
     */
    private fun writeCache(index: ManualIndex, docs: Map<String, ManualDoc>) {
        val dir = cacheDir ?: return
        if (!dir.isDirectory && !dir.mkdirs()) return
        val staged = ArrayList<Pair<File, File>>()
        try {
            for (doc in docs.values) {
                val target = File(dir, doc.id + ".md")
                val tmp = File(dir, ".tmp-" + doc.id + "-" + clockMs() + ".md")
                tmp.writeText(ManualDoc.render(doc))
                staged += tmp to target
            }
            val idxTmp = File(dir, ".tmp-index-" + clockMs() + ".json")
            idxTmp.writeText(json.encodeToString(ManualIndex.serializer(), index))
            staged += idxTmp to File(dir, INDEX_NAME)
            for ((tmp, target) in staged) {
                runCatching { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
                    .onFailure { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            }
        } catch (e: Throwable) {
            for ((tmp, _) in staged) runCatching { tmp.delete() }
        }
    }

    companion object {
        const val INDEX_NAME = "index.json"
        /** Remote manuals directory: raw files in the fork's `dev` branch — update them without an APK release. */
        const val DEFAULT_INDEX_URL = "https://raw.githubusercontent.com/stepinus/fm1-crate-ext/dev/app/src/main/assets/manuals/index.json"

        /** Numeric-ish version compare: `0.46` < `0.47`, `2.95` > `2.94`, `1.0.0` == `1.0`. Unparseable -> 0 (equal). */
        fun compareVersions(a: String, b: String): Int {
            fun parts(s: String) = Regex("\\d+").findAll(s).map { it.value.toIntOrNull() ?: 0 }.toList()
            val pa = parts(a).ifEmpty { listOf(0) }
            val pb = parts(b).ifEmpty { listOf(0) }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val x = pa.getOrElse(i) { 0 }
                val y = pb.getOrElse(i) { 0 }
                if (x != y) return x.compareTo(y)
            }
            return 0
        }
    }
}

/** Serialises a [ManualDoc] back to the markdown format `ManualDoc.parse` reads (used for the cache). */
fun ManualDoc.Companion.render(doc: ManualDoc): String = buildString {
    append("---\n")
    append("id: ").append(doc.id).append('\n')
    append("title: ").append(doc.title).append('\n')
    append("short: ").append(doc.short).append('\n')
    append("version: ").append(doc.version).append('\n')
    append("tier: ").append(doc.tier).append('\n')
    if (doc.source.isNotBlank()) append("source: ").append(doc.source).append('\n')
    if (doc.updated.isNotBlank()) append("updated: ").append(doc.updated).append('\n')
    if (doc.note.isNotBlank()) append("note: ").append(doc.note.replace('\n', ' ')).append('\n')
    if (doc.aliases.isNotEmpty()) {
        append("aliases:\n")
        for ((k, v) in doc.aliases.toSortedMap()) append("  ").append(k).append(": ").append(v).append('\n')
    }
    append("---\n")
    append("# ").append(doc.title).append("\n\n")
    for (s in doc.sections) {
        append("## ").append(s.title).append(" {#").append(s.id).append("}\n")
        if (s.summary.isNotBlank()) append("Summary: ").append(s.summary).append("\n\n")
        append(s.body).append("\n\n")
    }
}.trimEnd() + "\n"