package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.zip.CRC32

/** One bundled LOOM-8 template as listed in `assets/templates/templates.json`. */
@Serializable
data class TemplateEntry(
    val id: String,
    val title: String = "",
    val description: String = "",
    val bpm: Int = 0,
    val tags: List<String> = emptyList(),
    val kind: String = "loom8",
    val slot: Int = 1,
    val source: TemplateSource = TemplateSource(),
    val file: String = "",
    val version: Int = 2,
    val projFormat: Int = 40,
    val magic: String = "LM8B",
    val objects: Int = 24,
    val slotObjects: List<Int> = emptyList(),
    val bytes: Int = 0,
)

@Serializable
data class TemplateSource(
    val author: String = "",
    val license: String = "",
    val origin: String = "",
)

@Serializable
data class TemplateManifest(
    val schema: Int = 1,
    val note: String = "",
    val templates: List<TemplateEntry> = emptyList(),
)

/**
 * Template catalog the assistant tools read: the manifest and the `.loom8` payloads. The app
 * injects [fromLoader] over Android assets (`app.assets.open`); JVM tests use [fromResources]
 * (Gradle adds `app/src/main/assets` as a test resource root), or a fake map.
 */
interface TemplateCatalog {
    fun entries(): List<TemplateEntry>
    fun entry(template: String): TemplateEntry?
    fun bytes(entry: TemplateEntry): ByteArray?

    companion object {
        /** Catalog from JVM classpath resources `templates/templates.json` + the `.loom8` files. */
        fun fromResources(root: String = "templates"): TemplateCatalog = fromLoader { name ->
            val path = "$root/$name"
            val cl = Thread.currentThread().contextClassLoader ?: TemplateCatalog::class.java.classLoader
            cl?.getResourceAsStream(path)?.use { it.readBytes() }
        }

        /** Catalog over an arbitrary opener (`name` is a manifest-relative file name). */
        fun fromLoader(open: (String) -> ByteArray?): TemplateCatalog = LoaderTemplateCatalog(open)
    }
}

class LoaderTemplateCatalog(private val open: (String) -> ByteArray?) : TemplateCatalog {
    private val manifest: TemplateManifest by lazy {
        val raw = open("templates.json") ?: throw IllegalStateException("templates.json не найден в каталоге шаблонов")
        AssistantToolSet.json.decodeFromString(TemplateManifest.serializer(), raw.decodeToString())
    }

    override fun entries(): List<TemplateEntry> = manifest.templates
    override fun entry(template: String): TemplateEntry? {
        val q = template.trim().lowercase().removeSuffix(".loom8")
        if (q.isEmpty()) return null
        return entries().firstOrNull { it.id.lowercase() == q }
            ?: entries().firstOrNull { it.file.lowercase().removeSuffix(".loom8") == q || it.title.lowercase() == q }
    }

    override fun bytes(entry: TemplateEntry): ByteArray? {
        val f = entry.file
        if (f.isEmpty() || f.contains('/') || f.contains('\\') || f.contains("..")) return null
        return open(f)
    }
}

/** Parsed LOOM-8 backup image (LM8B v2, 24 objects: 1 = settings, 2..8 slot 1, 9..15 slot 2, 16..22 slot 3, 23..24 users). */
data class Loom8Image(
    val flags: Int,
    val objects: List<Loom8Object>,
    val bytes: Int,
)

data class Loom8Object(val id: Int, val data: ByteArray?, val leftOut: Boolean)

/** Validation of the LM8B v2 container used by the templates (magic/version/count/header, object and tail CRC-32). */
object Loom8Backup {
    const val MAGIC = "LM8B"
    const val VERSION = 2
    const val COUNT = 24
    const val HEAD = 16
    const val RECORD = 8
    const val LEFT_OUT = 0xFFFF
    val SLOT1_IDS = 2..8

    private fun u16(d: ByteArray, o: Int): Int = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(d: ByteArray, o: Int): Long = (u16(d, o).toLong()) or (u16(d, o + 2).toLong() shl 16)
    private fun crc32(d: ByteArray, off: Int = 0, len: Int = d.size): Long {
        val c = CRC32()
        c.update(d, off, len)
        return c.value
    }

    /** Parses and fully validates an LM8B v2 image; throws [IllegalArgumentException] with the reason. */
    fun parse(data: ByteArray): Loom8Image {
        require(data.size >= HEAD + COUNT * RECORD + 4) { "файл слишком короткий для LM8B-бэкапа (${data.size} B)" }
        val magic = String(data, 0, 4, Charsets.US_ASCII)
        require(magic == MAGIC) { "не LM8B: magic '$magic'" }
        val ver = u16(data, 4)
        val n = u16(data, 6)
        val flags = u16(data, 8).toInt()
        require(ver == VERSION) { "версия LM8B $ver, ожидалась $VERSION" }
        require(n == COUNT) { "объектов $n, ожидалось $COUNT" }
        val headCrc = u32(data, 12)
        require(headCrc == crc32(data, 0, 12)) { "CRC-32 заголовка не совпадает" }
        var pos = HEAD
        val objs = ArrayList<Loom8Object>(COUNT)
        for (i in 0 until COUNT) {
            val want = i + 1
            val obj = u16(data, pos)
            val len = u16(data, pos + 2)
            val crc = u32(data, pos + 4)
            pos += RECORD
            require(obj == want) { "запись $i: объект $obj, ожидался $want" }
            if (len == LEFT_OUT) {
                require(crc == 0L) { "объект $obj: left-out с ненулевым CRC" }
                objs += Loom8Object(obj, null, true)
                continue
            }
            require(pos + len + 4 <= data.size) { "объект $obj: данные обрезаны" }
            val payload = data.copyOfRange(pos, pos + len)
            require(crc32(payload) == crc) { "объект $obj: CRC-32 не совпадает" }
            objs += Loom8Object(obj, payload, false)
            pos += len
        }
        require(pos + 4 == data.size) { "лишние байты или обрезан хвост (pos=$pos, size=${data.size})" }
        val tail = u32(data, pos)
        require(tail == crc32(data, 0, pos)) { "CRC-32 хвоста не совпадает" }
        return Loom8Image(flags, objs, data.size)
    }

    /** True when only slot 1 objects (2..8) are present and every other object is left-out. */
    fun isSingleProject(image: Loom8Image): Boolean = image.objects.all { o ->
        if (o.id in SLOT1_IDS) !o.leftOut && o.data != null else o.leftOut
    }

    /** Parses and requires the single-project shape (slot 1 only, other objects left-out). */
    fun parseSingleProject(data: ByteArray): Loom8Image {
        val img = parse(data)
        require(isSingleProject(img)) { "не single-project .loom8: должны быть только объекты слота 1 (2..8), остальные left-out" }
        return img
    }
}

@Serializable
data class Fm1TemplateListArgs(
    @property:LLMDescription("Optional filter: tag (microhouse, techno, dub...), template id or part of the title. Empty lists all bundled templates.")
    val filter: String = "",
) : ToolArgs

@Serializable
data class Fm1TemplatePlanArgs(
    @property:LLMDescription("Template id from fm1_template_list (for example microhouse-groove).")
    val template: String,
) : ToolArgs

@Serializable
data class Fm1TemplateApplyArgs(
    @property:LLMDescription("Template id from fm1_template_list, or a generated pattern id from fm1_pattern_generate: `magenta-<uuid>` (legacy Magenta) or `drumsedge-<uuid>` (Drums Edge). Both are accepted.")
    val template: String,
    @property:LLMDescription("Must be true only after the user explicitly agreed to replace slot 1 (bundled .loom8) or to change drum steps (generated pattern). False/omitted only returns the plan and sends nothing.")
    val confirm: Boolean = false,
    @property:LLMDescription("Target drum track 0..7 for a generated pattern (default 0 = T1). Ignored for bundled .loom8 templates.")
    val trk: Int = 0,
) : ToolArgs

/** Shared catalog access, plan JSON and the offline validation used by the three template tools. */
internal object TemplateTooling {
    const val RESTORE_TIMEOUT_MS = 20_000L

    fun catalog(set: AssistantToolSet): TemplateCatalog = set.templates

    fun resolve(set: AssistantToolSet, name: String): Pair<TemplateEntry?, String?> {
        val id = name.trim()
        if (id.isEmpty()) return null to "не указан template; вызови fm1_template_list, чтобы увидеть доступные шаблоны."
        val e = try {
            catalog(set).entry(id)
        } catch (e: Throwable) {
            return null to "каталог шаблонов недоступен: ${(e.message ?: e::class.simpleName ?: "ошибка").take(160)}"
        }
        if (e == null) {
            val ids = runCatching { catalog(set).entries().joinToString(", ") { it.id } }.getOrDefault("")
            return null to "неизвестный шаблон '$id'. Доступные: $ids (вызови fm1_template_list)."
        }
        return e to null
    }

    fun loadValidated(set: AssistantToolSet, e: TemplateEntry): Pair<ByteArray?, String?> {
        val bytes = try {
            catalog(set).bytes(e)
        } catch (ex: Throwable) {
            return null to "не удалось прочитать файл шаблона '${e.file}': ${(ex.message ?: ex::class.java.simpleName).take(160)}"
        }
        if (bytes == null) return null to "файл шаблона '${e.file}' отсутствует в каталоге"
        val err = runCatching { Loom8Backup.parseSingleProject(bytes) }.exceptionOrNull()
        if (err != null) return null to "шаблон '${e.id}' повреждён или не single-project .loom8: ${err.message?.take(160)}"
        if (e.slot != 1 || e.kind != "loom8") return null to "шаблон '${e.id}' имеет неподдерживаемый kind/slot (${e.kind}/${e.slot}); поддерживается loom8, слот 1"
        return bytes to null
    }

    fun planObject(e: TemplateEntry, bytes: ByteArray): JsonObject = buildJsonObject {
        put("template", e.id)
        put("title", e.title)
        put("description", e.description)
        put("bpm", e.bpm)
        put("kind", e.kind)
        put("slot", 1)
        put("bytes", bytes.size)
        put("objects", Loom8Backup.COUNT)
        put("projFormat", e.projFormat)
        put("willReplace", "слот 1 (проект в слоте 1 на FM-1 будет заменён)")
        put("warning", "заменит слот 1; другие слоты/пресеты не трогаются")
        put("keeps", "слоты 2 и 3, пользовательские пресеты (id 23-24) и киты/пресеты (id 1) помечены left-out и не изменяются")
        putJsonArray("requires") {
            addJsonObject { put("step", "STOP"); put("text", "FM-1 не играет (STOP); если играет, restore вернёт STOP FIRST и ничего не изменит") }
            addJsonObject { put("step", "confirm"); put("text", "fm1_template_apply с confirm=true после явного согласия пользователя") }
            addJsonObject { put("step", "SEL"); put("text", "после передачи данных FM-1 спросит RESTORE FROM USB? — пользователь подтверждает SEL на устройстве (STOP/HOME — отмена)") }
        }
        put("confirmRequired", true)
        put("confirm", false)
        put("sent", false)
        put("note", "Шаблон — полный проект слота 1: BPM, паттерны с нотами/pitch/velocity, сцены. Без confirm=true ничего не отправляется.")
    }

    fun planJson(e: TemplateEntry, bytes: ByteArray): String = planObject(e, bytes).toString()

    fun contentInfo(e: TemplateEntry): String =
        "«${e.title}», ${e.bpm} BPM, слот 1, полный проект с нотами/velocity/сценами"
}

/**
 * Application of a generated pattern (`magenta-<uuid>` legacy Magenta or `drumsedge-<uuid>` Drums
 * Edge) through the same `fm1_template_apply` tool: confirm=false returns only the plan (no
 * device/LCP access at all); confirm=true reads the current drum masks of bar page 0 on the target
 * drum track over LCP, toggles ONLY the steps that differ for the mapped kit sounds (never other
 * tracks/sounds), then reads the masks back and verifies. For Drums Edge patterns only the step
 * masks are applied on the FM-1: velocity/lateness stay in the stored pattern for preview/future.
 */
internal object GeneratedPatternTooling {
    private fun classesPerSound(): Map<Int, List<String>> {
        val out = sortedMapOf<Int, MutableList<String>>()
        for (c in MagentaPattern.CLASSES) out.getOrPut(MagentaPattern.KIT_MAP.getValue(c)) { ArrayList() } += c
        return out
    }

    fun planObject(p: GeneratedPattern, trk: Int): JsonObject = buildJsonObject {
        put("template", p.id)
        put("kind", "generated-pattern")
        put("style", p.style)
        put("temperature", p.temperature)
        put("bars", p.bars)
        put("seed", p.seed)
        p.engine?.let { put("engine", it) }
        p.bpm?.let { put("bpm", it) }
        p.heat?.let { put("heat", it) }
        p.fill?.let { put("fill", it) }
        putJsonArray("classes") { for (c in MagentaPattern.CLASSES) add(JsonPrimitive(c)) }
        put("steps", MagentaPattern.STEPS_PER_BAR)
        putJsonObject("masks") {
            for (c in MagentaPattern.CLASSES) {
                putJsonArray(c) { for (v in MagentaPattern.stepsOf(p.masks[c] ?: 0)) add(JsonPrimitive(v)) }
            }
        }
        val perSound = classesPerSound()
        putJsonObject("kit") {
            for (c in MagentaPattern.CLASSES) {
                val sound = MagentaPattern.KIT_MAP.getValue(c)
                putJsonObject(c) {
                    put("sound", sound)
                    put("name", MagentaPattern.kitName(sound))
                    put("note", MagentaPattern.MAPPING_NOTES[c] ?: "")
                }
            }
        }
        putJsonObject("targetTrack") {
            put("trk", trk)
            put("name", "T${trk + 1}")
            put("page", 0)
            put("steps", "0..15")
        }
        val targets = MagentaPattern.kitTargets(p.masks)
        putJsonObject("targetSounds") {
            for ((sound, mask) in targets) {
                val on = Integer.bitCount(mask and 0xFFFF)
                putJsonObject("$sound") {
                    put("name", MagentaPattern.kitName(sound))
                    putJsonArray("classes") { for (c in perSound[sound].orEmpty()) add(JsonPrimitive(c)) }
                    putJsonArray("mask") { for (v in MagentaPattern.stepsOf(mask)) add(JsonPrimitive(v)) }
                    put("stepsOn", on)
                    put("stepsOff", MagentaPattern.STEPS_PER_BAR - on)
                }
            }
        }
        val on = targets.values.sumOf { Integer.bitCount(it and 0xFFFF) }
        put("stepsOn", on)
        put("stepsOff", targets.size * MagentaPattern.STEPS_PER_BAR - on)
        putJsonArray("mappedSounds") { for (s in targets.keys) add(JsonPrimitive(s)) }
        put("confirmRequired", true)
        put("confirm", false)
        put("sent", false)
        put("warning", "меняет только звуки кита ${targets.keys.joinToString(", ")} на треке T${trk + 1} (страница 0, шаги 0..15); другие звуки, треки и сэмплы не трогаются")
        put("note", "confirm=false: только план, без LCP-команд. При confirm=true тул прочитает текущие drum-маски по LCP, переключит только отличающиеся шаги " +
            "(недостающие включит, лишние на этих звуках выключит), перечитает маски и проверит результат.")
        if (p.engine == "drumsedge" || p.velocities.isNotEmpty()) put("velocityNote", DrumsEdgePatterns.VELOCITY_NOTE)
    }

    private fun errorJson(p: GeneratedPattern, trk: Int, status: String, error: String, extra: Map<String, JsonPrimitive> = emptyMap()): String =
        JsonObject(
            buildJsonObject {
                put("template", p.id)
                put("kind", "generated-pattern")
                put("trk", trk)
                put("status", status)
                put("ok", false)
                put("error", error.take(400))
            } + extra
        ).toString()

    private suspend fun readPage(set: AssistantToolSet, trk: Int): Pair<LcpDrumPage?, String?> {
        // A cached page in LcpState is NOT a reply to this request: remember the DRUM_STEPS reply
        // counter before the command and wait for a strictly newer DRUM_STEPS reply that carries the
        // page (wall-clock lastUpdate can be the same millisecond on a fast link).
        val before = set.device.lcpState().drumSeq
        val res = set.device.lcpCommand(Lcp.CMD_DRUM_STEPS_GET, LcpCmd.drumStepsGet(trk, Lcp.NONE_7, 0), 900)
        LcpH.ackError(res)?.let { return null to it }
        val fresh = set.device.lcpAwait(1200) { it.drumSeq > before && it.drum(trk, 0) != null }
        val state = fresh ?: set.device.lcpState()
        if (state.drumSeq <= before) {
            return null to "не удалось дождаться свежего ответа DRUM_STEPS для трека T${trk + 1} (кэш LcpState не считается подтверждением)"
        }
        val page = state.drum(trk, 0)
            ?: return null to "не удалось прочитать drum-шаги трека T${trk + 1} (нет ответа DRUM_STEPS)"
        return page to null
    }

    suspend fun apply(set: AssistantToolSet, p: GeneratedPattern, args: Fm1TemplateApplyArgs): String {
        val trk = args.trk
        if (trk !in 0..7) {
            return JsonObject(planObject(p, trk) + mapOf(
                "status" to JsonPrimitive("error"),
                "ok" to JsonPrimitive(false),
                "error" to JsonPrimitive("drum trk должен быть 0..7 (T1..T8), получено $trk"),
            )).toString()
        }
        if (!args.confirm) {
            return JsonObject(planObject(p, trk) + mapOf(
                "status" to JsonPrimitive("not_sent"),
                "sent" to JsonPrimitive(false),
                "message" to JsonPrimitive(
                    "confirm=false: ничего не отправлено и не прочитано. Покажи план пользователю и вызови fm1_template_apply с confirm=true " +
                        "только после его явного согласия изменить drum-шаги трека T${trk + 1}."
                ),
            )).toString()
        }
        val state = set.device.lcpState()
        if (!state.available) {
            return errorJson(p, trk, "unavailable", "$LCP_UNAVAILABLE. Генеративный паттерн — это drum-шаги по LCP: нужна LOOM-8 Control (0.47).")
        }
        val info = state.tracks[trk]
        if (info != null && info.kit0 == Lcp.NONE_7) {
            return errorJson(p, trk, "error", "трек T${trk + 1} не drum-трек (нет кита): выбери drum-трек 0..7 (T1..T8).")
        }
        val (cur, readErr) = readPage(set, trk)
        if (cur == null) return errorJson(p, trk, "error", readErr ?: "не удалось прочитать drum-шаги")
        val initial = cur.masks.mapValues { it.value and 0xFFFF }
        val targets = MagentaPattern.kitTargets(p.masks)
        data class Toggle(val sound: Int, val step: Int, val on: Boolean)
        val toggles = ArrayList<Toggle>()
        for ((sound, want) in targets) {
            val have = initial[sound] ?: 0
            for (step in 0 until MagentaPattern.STEPS_PER_BAR) {
                val hb = (have shr step) and 1
                val wb = (want shr step) and 1
                if (hb != wb) toggles += Toggle(sound, step, wb == 1)
            }
        }
        var sent = 0
        for (t in toggles) {
            val res = try {
                set.device.lcpCommand(Lcp.CMD_DRUM_STEP_TOGGLE, LcpCmd.drumStepToggle(trk, t.sound, t.step), 900)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return errorJson(p, trk, "error",
                    "ошибка DRUM_STEP_TOGGLE (sound ${t.sound}, step ${t.step}) после ${sent} переключений: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}; шаги могли измениться частично, перечитай fm1_lcp_drum_steps",
                    mapOf("sent" to JsonPrimitive(true), "togglesSent" to JsonPrimitive(sent)))
            }
            val ackErr = LcpH.ackError(res)
            if (ackErr != null) {
                return errorJson(p, trk, "error",
                    "DRUM_STEP_TOGGLE (sound ${t.sound}, step ${t.step}) отклонён: $ackErr; шаги могли измениться частично, перечитай fm1_lcp_drum_steps",
                    mapOf("sent" to JsonPrimitive(true), "togglesSent" to JsonPrimitive(sent)))
            }
            sent++
        }
        val (after, verifyErr) = readPage(set, trk)
        if (after == null) {
            return errorJson(p, trk, "verify_failed",
                "переключения отправлены ($sent), но readback не удался: ${verifyErr ?: "нет ответа DRUM_STEPS"}",
                mapOf("sent" to JsonPrimitive(true), "togglesSent" to JsonPrimitive(sent)))
        }
        val finalMasks = after.masks.mapValues { it.value and 0xFFFF }
        val mismatches = ArrayList<String>()
        for ((sound, want) in targets) if ((finalMasks[sound] ?: 0) != want) mismatches += "sound $sound (${MagentaPattern.kitName(sound)})"
        val others = (initial.keys + finalMasks.keys).filter { it !in targets }.distinct().sorted()
        val othersChanged = others.filter { (initial[it] ?: 0) != (finalMasks[it] ?: 0) }
        val verified = mismatches.isEmpty()
        val enabled = toggles.count { it.on }
        val disabled = toggles.size - enabled
        return buildJsonObject {
            put("template", p.id)
            put("kind", "generated-pattern")
            put("status", if (verified) "applied" else "verify_failed")
            put("ok", verified)
            put("sent", true)
            put("trk", trk)
            put("page", 0)
            put("togglesSent", sent)
            put("stepsEnabled", enabled)
            put("stepsDisabled", disabled)
            put("verified", verified)
            put("othersPreserved", othersChanged.isEmpty())
            putJsonObject("masks") {
                for ((sound, mask) in finalMasks.toSortedMap()) {
                    putJsonArray("$sound") { for (v in MagentaPattern.stepsOf(mask)) add(JsonPrimitive(v)) }
                }
            }
            put("style", p.style)
            put("temperature", p.temperature)
            put("bars", p.bars)
            put("seed", p.seed)
            p.engine?.let { put("engine", it) }
            p.bpm?.let { put("bpm", it) }
            p.heat?.let { put("heat", it) }
            p.fill?.let { put("fill", it) }
            if (p.engine == "drumsedge" || p.velocities.isNotEmpty()) put("velocityNote", DrumsEdgePatterns.VELOCITY_NOTE)
            if (verified) {
                put("message", "Паттерн ${p.id} применён к треку T${trk + 1} (страница 0): переключено $sent шагов (включено $enabled, выключено $disabled); " +
                    "readback совпал с масками. Другие звуки кита, треки и сэмплы не тронуты.")
            } else {
                put("error", "readback не совпал с целевыми масками: ${mismatches.joinToString(", ")}. Перечитай fm1_lcp_drum_steps и повтори/поправь вручную.")
            }
            if (othersChanged.isNotEmpty()) {
                put("warning", "звуки вне маппинга изменились на устройстве: ${othersChanged.joinToString(", ")} — тул их не переключал.")
            }
        }.toString()
    }
}

@LLMDescription("Lists the bundled original LOOM-8 templates (id, title, BPM, tags, source author/license). Offline: does not touch the FM-1 or the network. Optional filter by tag or id/title text.")
class Fm1TemplateListTool(set: AssistantToolSet) : AssistantArgsTool<Fm1TemplateListArgs>(set) {
    override val argsSerializer: KSerializer<Fm1TemplateListArgs> = Fm1TemplateListArgs.serializer()
    override val name: String = "fm1_template_list"
    override val description: String =
        "Offline list of bundled original LOOM-8 templates (id/title/BPM/tags/source, license CC0-1.0). " +
            "Optional filter by tag or text. Does not contact the FM-1; use fm1_template_plan/apply afterwards."

    override fun summary(args: Fm1TemplateListArgs): String = buildJsonObject { put("filter", args.filter.trim().take(40)) }.toString()

    override suspend fun run(args: Fm1TemplateListArgs): String {
        val entries = try {
            set.templates.entries()
        } catch (e: Throwable) {
            return "каталог шаблонов недоступен: ${(e.message ?: e::class.simpleName ?: "ошибка").take(160)}"
        }
        val q = args.filter.trim().lowercase()
        val list = if (q.isEmpty()) entries else entries.filter { e ->
            e.id.lowercase().contains(q) || e.title.lowercase().contains(q) ||
                e.tags.any { it.lowercase().contains(q) } || e.description.lowercase().contains(q)
        }
        if (list.isEmpty()) {
            return if (entries.isEmpty()) "шаблоны не найдены: каталог пуст"
            else "по фильтру '$q' шаблонов нет. Доступные: " + entries.joinToString(", ") { it.id }
        }
        return buildJsonObject {
            put("count", list.size)
            putJsonArray("templates") {
                for (e in list) addJsonObject {
                    put("id", e.id)
                    put("title", e.title)
                    put("bpm", e.bpm)
                    put("kind", e.kind)
                    put("slot", 1)
                    put("bytes", e.bytes)
                    putJsonArray("tags") { for (t in e.tags) add(JsonPrimitive(t)) }
                    putJsonObject("source") {
                        put("author", e.source.author)
                        put("license", e.source.license)
                    }
                }
            }
            put("note", "Оригинальные шаблоны FM1 Crate (CC0-1.0). fm1_template_plan покажет, что будет применено; fm1_template_apply(confirm=true) отправит .loom8 в слот 1.")
        }.toString()
    }
}

@LLMDescription("Shows what a bundled LOOM-8 template would apply: BPM, slot 1, byte size, warning that slot 1 is replaced while other slots/presets stay untouched, STOP requirement and the SEL confirmation on the FM-1. Offline; sends nothing.")
class Fm1TemplatePlanTool(set: AssistantToolSet) : AssistantArgsTool<Fm1TemplatePlanArgs>(set) {
    override val argsSerializer: KSerializer<Fm1TemplatePlanArgs> = Fm1TemplatePlanArgs.serializer()
    override val name: String = "fm1_template_plan"
    override val description: String =
        "Explains what fm1_template_apply would do for a template: slot 1 is replaced, other slots/user presets are not touched, " +
            "bytes to send, requires STOP and SEL confirmation on the FM-1. Offline, no network, nothing sent."

    override fun summary(args: Fm1TemplatePlanArgs): String = buildJsonObject { put("template", args.template.trim().take(60)) }.toString()

    override suspend fun run(args: Fm1TemplatePlanArgs): String {
        val (e, err) = TemplateTooling.resolve(set, args.template)
        if (e == null) return err ?: "шаблон не найден"
        val (bytes, bad) = TemplateTooling.loadValidated(set, e)
        if (bytes == null) return bad ?: "шаблон недоступен"
        return TemplateTooling.planJson(e, bytes)
    }
}

@LLMDescription("Applies a bundled LOOM-8 template to slot 1 of a connected FM-1 via USB-MIDI restore. Without confirm=true only returns the plan and does not touch the device or network. With confirm=true sends the single-project .loom8 and returns 'awaiting_sel' after the FM-1 verified the data; the user must confirm SEL on the device screen.")
class Fm1TemplateApplyTool(set: AssistantToolSet) : AssistantArgsTool<Fm1TemplateApplyArgs>(set) {
    override val argsSerializer: KSerializer<Fm1TemplateApplyArgs> = Fm1TemplateApplyArgs.serializer()
    override val name: String = "fm1_template_apply"
    override val description: String =
        "Applies a LOOM-8 template (full project: BPM, notes/velocity, scenes) to slot 1 over USB-MIDI restore, " +
            "OR a generated pattern (`magenta-<uuid>` legacy Magenta or `drumsedge-<uuid>` Drums Edge) to drum steps of trk 0..7 over LCP. " +
            "Requires confirm=true and the user's explicit agreement: bundled templates replace slot 1 (other slots/presets untouched); " +
            "generated patterns toggle only differing drum steps on the mapped kit sounds of the target track and read them back (velocity/lateness of Drums Edge patterns are stored in the pattern for preview/future, NOT applied to the FM-1). " +
            "Call fm1_template_plan (bundled) or confirm=false first and ask the user; with confirm=false only the plan is returned, without device or network access. " +
            "Bundled templates: user must STOP the transport and confirm SEL on the FM-1 screen after the data is sent."

    override fun summary(args: Fm1TemplateApplyArgs): String = buildJsonObject {
        put("template", args.template.trim().take(60))
        put("confirm", args.confirm)
        if (args.trk != 0) put("trk", args.trk)
    }.toString()

    override suspend fun run(args: Fm1TemplateApplyArgs): String {
        val gen = set.patternStore.load(args.template.trim())
        if (gen != null) return GeneratedPatternTooling.apply(set, gen, args)
        val (e, err) = TemplateTooling.resolve(set, args.template)
        if (e == null) return err ?: "шаблон не найден"
        val (bytes, bad) = TemplateTooling.loadValidated(set, e)
        if (bytes == null) return bad ?: "шаблон недоступен"
        if (!args.confirm) {
            // confirm=false: return the plan plus an explicit refusal; no device call, no network.
            return JsonObject(
                TemplateTooling.planObject(e, bytes) + mapOf(
                    "status" to JsonPrimitive("not_sent"),
                    "sent" to JsonPrimitive(false),
                    "message" to JsonPrimitive(
                        "confirm=false: ничего не отправлено. Покажи план пользователю и вызови fm1_template_apply с confirm=true " +
                            "только после его явного согласия заменить слот 1."
                    ),
                )
            ).toString()
        }
        // The restore protocol itself refuses while playing (STOP FIRST, rc 10); stop the transport first.
        try {
            set.device.stop()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
        val res = try {
            set.device.restoreLoom8(bytes, TemplateTooling.RESTORE_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (ex: Throwable) {
            return buildJsonObject {
                put("template", e.id)
                put("status", "error")
                put("ok", false)
                put("sent", true)
                put("slot", 1)
                put("bytes", bytes.size)
                put("error", "ошибка restore: ${(ex.message ?: ex::class.simpleName ?: "unknown").take(200)}")
            }.toString()
        }
        val status = when {
            res.awaitingSel -> "awaiting_sel"
            res.ok -> "restored"
            res.timeout -> "timeout"
            res.stage == "unsupported" -> "unsupported"
            res.stage == "invalid" -> "invalid"
            else -> "error"
        }
        val message = when (status) {
            "awaiting_sel" ->
                "Данные шаблона ${TemplateTooling.contentInfo(e)} переданы и проверены FM-1 (CRC верен). " +
                    "Сейчас FM-1 спрашивает RESTORE FROM USB? — попроси пользователя нажать SEL на устройстве. " +
                    "STOP/HOME отменит восстановление без изменений. После SEL FM-1 перезагрузится, и трек появится в слоте 1; " +
                    "слоты 2-3 и пользовательские пресеты не трогаются."
            "restored" -> "FM-1 сообщил об успешном восстановлении: шаблон ${e.id} в слоте 1. Слоты 2-3 и пресеты не тронуты."
            "timeout" -> res.error ?: "FM-1 не запросил данные restore за ${TemplateTooling.RESTORE_TIMEOUT_MS / 1000} с. Убедись, что устройство подключено и в меню восстановления (STOP, USB restore); ничего не подтверждено."
            else -> res.error ?: "restore не завершён (${res.stage})"
        }
        return buildJsonObject {
            put("template", e.id)
            put("title", e.title)
            put("status", status)
            put("ok", res.awaitingSel || res.ok)
            put("sent", true)
            put("slot", 1)
            put("bytes", bytes.size)
            put("bytesSent", res.bytesSent)
            put("awaitingSEL", res.awaitingSel)
            put("timeout", res.timeout)
            put("message", message)
            put("warning", "заменит слот 1; другие слоты/пресеты не трогаются")
            if (res.awaitingSel) put("next", "Пользователь нажимает SEL на FM-1 для подтверждения RESTORE FROM USB?; после перезагрузки проект будет в слоте 1.")
            res.error?.let { put("error", it.take(300)) }
        }.toString()
    }
}