package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Wiki-manual tools for the assistant: `fm1_manual_outline`, `fm1_manual_read`, `fm1_manual_search`.
 * Navigation by outline + section id (no embeddings): the compact outline is in the system prompt
 * ([ManualPrompt]), full section text is fetched on demand, and pages longer than `max_chars` come
 * in parts with `has_more`. Sections read in a session are cached with a character budget
 * ([ManualReadCache]) so repeated reads and follow-up parts do not grow the context twice.
 */
@Serializable
data class ManualOutlineEntryDto(val id: String, val title: String, val summary: String)

@Serializable
data class ManualOutlineDto(
    val ok: Boolean = true,
    val manual_id: String = "",
    val title: String = "",
    val version: String = "",
    val tier: String = "",
    val sections: List<ManualOutlineEntryDto> = emptyList(),
    val error: String? = null,
)

@Serializable
data class ManualReadDto(
    val ok: Boolean = true,
    val manual_id: String = "",
    val manual: String = "",
    val version: String = "",
    val section_id: String = "",
    val title: String = "",
    val citation: String = "",
    val part: Int = 0,
    val parts: Int = 1,
    val has_more: Boolean = false,
    val next_part: Int? = null,
    val chars: Int = 0,
    val cached: Boolean = false,
    val text: String = "",
    val error: String? = null,
)

@Serializable
data class ManualHitDto(
    val manual_id: String = "",
    val section_id: String = "",
    val title: String = "",
    val citation: String = "",
    val score: Int = 0,
    val snippet: String = "",
)

@Serializable
data class ManualSearchDto(
    val ok: Boolean = true,
    val manual_id: String = "",
    val query: String = "",
    val total: Int = 0,
    val hits: List<ManualHitDto> = emptyList(),
    val error: String? = null,
)

@Serializable
data class ManualsAllDto(
    val ok: Boolean = true,
    val manuals: List<ManualOutlineDto> = emptyList(),
)

/** Manual tools encode with defaults so `ok/has_more/cached` are always visible to the model. */
internal val manualJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

object ManualTools {
    const val MAX_PART_CHARS = 8000
    const val MIN_PART_CHARS = 400
    const val DEFAULT_PART_CHARS = ManualLibrary.DEFAULT_PAGE_CHARS

    fun outline(library: ManualLibrary?, manualId: String): String {
        if (library == null || library.isEmpty) return manualJson.encodeToString(ManualOutlineDto.serializer(), ManualOutlineDto(ok = false, error = ManualH.NO_MANUALS))
        val id = manualId.trim()
        if (id.isEmpty() || id.equals("all", ignoreCase = true)) {
            val all = library.docs.map { d ->
                ManualOutlineDto(true, d.id, d.title, d.version, d.tier, d.sections.map { ManualOutlineEntryDto(it.id, it.title, it.summary) })
            }
            return manualJson.encodeToString(ManualsAllDto.serializer(), ManualsAllDto(manuals = all))
        }
        val o = library.outline(id) ?: return manualJson.encodeToString(ManualOutlineDto.serializer(),
            ManualOutlineDto(ok = false, error = ManualLibrary.unknownManual(id) + "; доступные: " + library.docs.joinToString(", ") { it.id }))
        return manualJson.encodeToString(ManualOutlineDto.serializer(),
            ManualOutlineDto(true, o.manualId, o.title, o.version, o.tier, o.entries.map { ManualOutlineEntryDto(it.id, it.title, it.summary) }))
    }

    /** Reads a section, paginated; the full section text lives in [cache] (LRU, char budget). */
    fun read(library: ManualLibrary?, cache: ManualReadCache, manualId: String, sectionRef: String, part: Int, maxChars: Int): String {
        if (library == null || library.isEmpty) return manualJson.encodeToString(ManualReadDto.serializer(), ManualReadDto(ok = false, error = ManualH.NO_MANUALS))
        val doc = library.resolve(manualId) ?: return manualJson.encodeToString(ManualReadDto.serializer(),
            ManualReadDto(ok = false, error = ManualLibrary.unknownManual(manualId) + "; доступные: " + library.docs.joinToString(", ") { it.id }))
        val sec = doc.section(sectionRef) ?: return manualJson.encodeToString(ManualReadDto.serializer(),
            ManualReadDto(ok = false, manual_id = doc.id, error = "раздел '$sectionRef' не найден в ${doc.title}; возьми section_id из fm1_manual_outline или найди через fm1_manual_search"))
        val key = doc.id + "/" + sec.id
        val hit = cache.get(key)
        val text = hit?.text ?: sec.body.also { cache.put(ManualReadCache.Entry(key, doc.id, sec.id, it)) }
        val chunks = ManualLibrary.paginate(text, maxChars.coerceIn(MIN_PART_CHARS, MAX_PART_CHARS))
        val p = part.coerceAtLeast(0)
        if (p >= chunks.size) return manualJson.encodeToString(ManualReadDto.serializer(),
            ManualReadDto(ok = false, manual_id = doc.id, section_id = sec.id, title = sec.title, citation = doc.cite(sec),
                part = p, parts = chunks.size, error = "часть $p вне диапазона: у раздела ${sec.id} всего частей ${chunks.size} (part 0..${chunks.size - 1})"))
        val more = p < chunks.size - 1
        return manualJson.encodeToString(ManualReadDto.serializer(), ManualReadDto(
            ok = true, manual_id = doc.id, manual = doc.title, version = doc.version, section_id = sec.id, title = sec.title,
            citation = doc.cite(sec), part = p, parts = chunks.size, has_more = more, next_part = if (more) p + 1 else null,
            chars = chunks[p].length, cached = hit != null, text = chunks[p],
        ))
    }

    fun search(library: ManualLibrary?, manualId: String, query: String, limit: Int): String {
        if (library == null || library.isEmpty) return manualJson.encodeToString(ManualSearchDto.serializer(), ManualSearchDto(ok = false, error = ManualH.NO_MANUALS))
        val r = library.search(manualId, query, limit)
        if (!r.ok) return manualJson.encodeToString(ManualSearchDto.serializer(), ManualSearchDto(ok = false, error = r.error))
        val hits = r.hits.map { h ->
            val doc = library.docs.firstOrNull { it.id == h.manualId }
            val sec = doc?.sections?.firstOrNull { it.id == h.sectionId }
            ManualHitDto(h.manualId, h.sectionId, h.title, if (doc != null && sec != null) doc.cite(sec) else "", h.score, h.snippet)
        }
        return manualJson.encodeToString(ManualSearchDto.serializer(), ManualSearchDto(ok = true, manual_id = r.manualId, query = r.query, total = r.total, hits = hits))
    }
}

object ManualH {
    const val NO_MANUALS = "мануалы не загружены (нет neither встроенных, ни кэша, ни сети) — перезапусти приложение или проверь сеть"
}

@Serializable
data class Fm1ManualOutlineArgs(
    @property:LLMDescription("manual_id: loom8 (LOOM-8 guide), shrub (SHRUB guide), fm1 (FM-1 guide) or all/пусто for every manual")
    val manual_id: String = "",
) : ToolArgs

@LLMDescription("Returns the compact outline (section_id, title, one-line summary) of a firmware manual: loom8, shrub, fm1 or all. Cheap navigation before fm1_manual_read.")
class Fm1ManualOutlineTool(set: AssistantToolSet) : AssistantArgsTool<Fm1ManualOutlineArgs>(set) {
    override val argsSerializer: KSerializer<Fm1ManualOutlineArgs> = Fm1ManualOutlineArgs.serializer()
    override val name: String = "fm1_manual_outline"
    override val description: String = "Compact outline (section ids, titles, summaries) of a manual: manual_id loom8|shrub|fm1|all."
    override fun summary(args: Fm1ManualOutlineArgs) = """{"manual_id":"${args.manual_id}"}"""
    override suspend fun run(args: Fm1ManualOutlineArgs): String = ManualTools.outline(set.manuals, args.manual_id)
}

@Serializable
data class Fm1ManualReadArgs(
    @property:LLMDescription("manual_id: loom8, shrub or fm1")
    val manual_id: String,
    @property:LLMDescription("section_id from the outline/search, or an alias/title of the section (e.g. midi, encoders, menu, slices)")
    val section_id: String,
    @property:LLMDescription("Page of the section, 0-based (long sections are split by max_chars; has_more tells if another part follows)")
    val part: Int = 0,
    @property:LLMDescription("Maximum characters per page, 400..8000 (default 3500)")
    val max_chars: Int = ManualTools.DEFAULT_PART_CHARS,
) : ToolArgs

@LLMDescription("Reads one section of a manual by manual_id + section_id (paginated: part, has_more). Returns the exact text plus its citation `[LOOM-8 guide → MIDI]` for quoting.")
class Fm1ManualReadTool(set: AssistantToolSet) : AssistantArgsTool<Fm1ManualReadArgs>(set) {
    override val argsSerializer: KSerializer<Fm1ManualReadArgs> = Fm1ManualReadArgs.serializer()
    override val name: String = "fm1_manual_read"
    override val description: String = "Read a manual section by manual_id + section_id; paginated with part/has_more, returns the citation string."
    override fun summary(args: Fm1ManualReadArgs) =
        """{"manual_id":"${args.manual_id}","section_id":"${args.section_id}","part":${args.part},"max_chars":${args.max_chars}}"""
    override suspend fun run(args: Fm1ManualReadArgs): String =
        ManualTools.read(set.manuals, set.manualCache, args.manual_id, args.section_id, args.part, args.max_chars)
}

@Serializable
data class Fm1ManualSearchArgs(
    @property:LLMDescription("manual_id to search in (loom8, shrub, fm1) or empty/all for every manual")
    val manual_id: String = "",
    @property:LLMDescription("Keyword or phrase (all words must occur; case-insensitive substring search, no embeddings)")
    val query: String,
    @property:LLMDescription("Maximum number of sections to return, 1..20 (default 8)")
    val limit: Int = 8,
) : ToolArgs

@LLMDescription("Keyword/substring search inside a manual (all query words must occur): returns matching sections with section_id, citation and a short snippet.")
class Fm1ManualSearchTool(set: AssistantToolSet) : AssistantArgsTool<Fm1ManualSearchArgs>(set) {
    override val argsSerializer: KSerializer<Fm1ManualSearchArgs> = Fm1ManualSearchArgs.serializer()
    override val name: String = "fm1_manual_search"
    override val description: String = "Keyword/substring search inside a manual: matching sections with section_id, citation and snippet."
    override fun summary(args: Fm1ManualSearchArgs) = """{"manual_id":"${args.manual_id}","query":"${args.query.replace("\"", "'")}","limit":${args.limit}}"""
    override suspend fun run(args: Fm1ManualSearchArgs): String = ManualTools.search(set.manuals, args.manual_id, args.query, args.limit)
}