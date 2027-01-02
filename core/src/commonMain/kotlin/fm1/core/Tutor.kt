package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * One ordered action of a tutor step. The JSON schema is:
 * `{"op":"press"|"turn"|"note"|"key", "id":..., "clicks":..., "holdMs":..., "gapMs":..., "label":...}`
 * - `press`: press a face button (`id` 0..13) or name a control in `key` (PLAY, SAVE, ...).
 * - `turn`: turn a knob; `id` is the encoder 0..6 (SELECT, ALGO, K1..K4, PRESET) or `knob`/`turn` is
 *   the knob ordinal 1..7; `clicks` is the number of detents (negative = counter-clockwise).
 * - `note`: play a keyboard note by name ("C4", "F#3", F3..G5).
 * - `key`: press a keyboard key by id 14..40 (or a control name, like `press`).
 *
 * Older lessons used `key`/`down`/`turn`/`clicks`/`note` without `op`; [Tutor.normalizeAction]
 * infers the operation from those fields so old cached lessons and tests still work.
 */
@Serializable
data class TutorAction(
    /** "press", "turn", "note" or "key"; inferred when absent. */
    val op: String? = null,
    /** Button id 0..13, keyboard key id 14..40, or encoder id 0..6 for a turn. */
    val id: Int? = null,
    /** Control name (PLAY, K1, ...); an alternative to `id`, kept for older lessons. */
    val key: String? = null,
    val down: Boolean? = null,
    /** Knob ordinal 1..7 (as models write `turn`). */
    val turn: Int? = null,
    /** Alias of [turn]. */
    val knob: Int? = null,
    val clicks: Int? = null,
    val note: String? = null,
    val holdMs: Int? = null,
    val gapMs: Int? = null,
    /** Human label of the action, e.g. "PLAY" or "K1". */
    val label: String? = null,
)

/**
 * One step of a tutor course: what the annotation says and what the engine does.
 * JSON: `{"id","title","text","targets":[...],"actions":[...],"menu","enter":[...],"highlight","expect","autoCredit","humanHint","source","module"}`
 * - `text` is the annotation body; `title` an optional short heading.
 * - `targets` are the controls to point at (the first one, or `highlight`, is the main anchor).
 * - `actions` are the ordered ops [TutorPipeline] plays for "Выполнить за меня" and matches the
 *   owner's own gestures against when `autoCredit` is true.
 * - `menu` is the canonical x0x menu the step runs in (HOME, SONG, EDIT, SEQ, ARP, LFO, FX, GLO);
 *   `enter` is the route of controls to press from the HOME root to reach it. Every auto-run step
 *   is prefixed by [TutorPipeline.prologue] (reset to HOME + route to `menu`), so a step always
 *   starts in the right menu even if the owner switched screens in between.
 */
@Serializable
data class TutorStep(
    val text: String,
    val highlight: String? = null,
    val expect: String? = null,
    val actions: List<TutorAction> = emptyList(),
    val source: String? = null,
    val id: String = "",
    val title: String = "",
    val targets: List<String> = emptyList(),
    val autoCredit: Boolean = true,
    val humanHint: String? = null,
    val module: String = "",
    /** Canonical target menu of the step, e.g. "EDIT" or "HOME"; null means HOME. */
    val menu: String? = null,
    /** Route from the HOME root to [menu] as control names ([] for HOME, ["HOME"] for SONG, ["EDIT"], ...). */
    val enter: List<String> = emptyList(),
) {
    /** Legacy name for the same ordered actions (`demo` in old lessons and tests). */
    val demo: List<TutorAction> get() = actions

    /** Legacy constructor: an older lesson's `demo` list becomes [actions]. */
    constructor(text: String, highlight: String? = null, expect: String? = null, demo: List<TutorAction>, source: String? = null) : this(
        text = text, highlight = highlight, expect = expect, actions = demo, source = source,
    )
}

@Serializable
data class TutorModule(val title: String, val steps: List<TutorStep>)

/**
 * A whole tutor course, plain data read from a JSON file and interpreted by the engine
 * ([TutorPipeline] for the ops, the app's TutorStage for the overlay). JSON:
 * `{"firmware":"X0X","goal":"live","title":"...","steps":[...]}`
 *
 * [modules] is a read-only grouping of [steps] by their `module` title, kept for older callers.
 */
@Serializable
data class TutorCourse(
    val title: String = "",
    val firmware: String = "",
    val generatedAt: Long = 0,
    val goal: String = "",
    val steps: List<TutorStep> = emptyList(),
) {
    val stepCount: Int get() = steps.size

    /** Steps grouped by [TutorStep.module]; steps without a module go under "Lesson". */
    val modules: List<TutorModule>
        get() {
            if (steps.isEmpty()) return emptyList()
            val groups = LinkedHashMap<String, MutableList<TutorStep>>()
            for (s in steps) groups.getOrPut(s.module.ifBlank { "Lesson" }) { ArrayList() } += s
            return groups.map { TutorModule(it.key, it.value) }
        }
}

/**
 * The tutor's plan: a handful of sections the owner should learn in order, each with a goal and
 * the pages it is based on. Made by the planner agent, then written out section by section.
 */
@Serializable
data class TutorPlanSection(
    val title: String = "",
    val goal: String = "",
    val sources: List<String> = emptyList(),
)

@Serializable
data class TutorPlan(
    val title: String = "",
    val sections: List<TutorPlanSection> = emptyList(),
)

object Tutor {
    /** The OpenAI-compatible endpoint the tutor uses unless the owner sets another one. */
    const val DEFAULT_ENDPOINT = "https://routerai.ru/api/v1"

    /** The exact model id for the default endpoint: the same DeepSeek Flash model Hermes runs on (the `~` is part of the id). */
    const val DEFAULT_MODEL = "~deepseek/deepseek-v4-flash-latest"

    /** The controls a lesson may mention. Names match the labels drawn by the app's FM-1 layout. */
    val CONTROLS: List<String> = listOf(
        "SELECT", "PRESET", "ALGO", "K1", "K2", "K3", "K4",
        "OCT-", "OCT+", "FX", "SCL", "ENV", "LFO", "EDIT", "GLO", "HOME", "SAVE", "ARP", "SEQ", "PLAY", "REC",
        "KEY",
    )

    /** Shown instead of offering the Tutor for firmware outside the supported families. */
    const val X0X_ONLY: String = "Tutor пока только для x0x и LOOM-8"

    /** The Tutor covers x0x-family firmware (x0x and forks such as X0X-RMX). */
    fun isX0x(vararg names: String?): Boolean = names.any { n ->
        val s = n?.trim()?.lowercase().orEmpty()
        s.isNotEmpty() && "x0x" in s
    }

    /** True when a name/repo/id identifies LOOM-8 (id `loom`, name `LOOM-8`, repo `fm1-loom`). */
    fun isLoom8(vararg names: String?): Boolean = names.any { n ->
        val s = n?.trim()?.lowercase().orEmpty()
        if (s.isEmpty()) return@any false
        val compact = s.replace("-", "").replace(" ", "").replace("_", "").replace(".", "")
        "loom8" in compact || "fm1loom" in compact || s == "loom"
    }

    /** Firmware family of a course's `firmware` field, or of a catalog entry's id/name/repo. */
    fun firmwareOf(vararg names: String?): Fm1Firmware? = when {
        isLoom8(*names) -> Fm1Firmware.LOOM8
        isX0x(*names) -> Fm1Firmware.X0X
        else -> null
    }

    /** True when this catalog entry is a firmware the Tutor can teach (x0x or LOOM-8). */
    fun supports(entry: CatalogEntry?): Boolean =
        entry != null && firmwareOf(entry.id, entry.name, entry.repo) != null

    /** True when the firmware name alone identifies a supported lesson. */
    fun supportsFirmware(firmware: String?): Boolean = isX0x(firmware) || isLoom8(firmware)

    fun firmwareOfFirmware(firmware: String?): Fm1Firmware = if (isLoom8(firmware)) Fm1Firmware.LOOM8 else Fm1Firmware.X0X
    fun firmwareOfEntry(entry: CatalogEntry?): Fm1Firmware =
        if (entry != null && isLoom8(entry.id, entry.name, entry.repo)) Fm1Firmware.LOOM8 else Fm1Firmware.X0X

    /**
     * Label of the button that opens the Tutor for [firmware]. Never says "x0x" on a LOOM-8
     * firmware; an unknown/generic family gets the neutral "Тутор FM-1".
     */
    fun tutorLabel(firmware: Fm1Firmware): String = when (firmware) {
        Fm1Firmware.LOOM8 -> "Тутор LOOM-8"
        Fm1Firmware.X0X -> "Тутор x0x"
        Fm1Firmware.SHRUB -> "Тутор FM-1"
    }

    /** Label of the Tutor button from catalog entry names (id/name/repo); null names give the generic label. */
    fun tutorLabel(vararg names: String?): String = when {
        isLoom8(*names) -> "Тутор LOOM-8"
        isX0x(*names) -> "Тутор x0x"
        else -> "Тутор FM-1"
    }

    /** Label of the button for a catalog entry, following its firmware family. */
    fun tutorLabel(entry: CatalogEntry?): String = tutorLabel(firmwareOfEntry(entry))

    /** Label of the hardware-tutor entry ("physical FM-1") for [firmware]. */
    fun physicalLabel(firmware: Fm1Firmware): String = when (firmware) {
        Fm1Firmware.LOOM8 -> "Тутор на FM-1 · LOOM-8"
        Fm1Firmware.X0X -> "Тутор на FM-1 · x0x"
        Fm1Firmware.SHRUB -> "Тутор на FM-1 · FM-1"
    }

    /** How a model may spell a control: "button:PLAY", "knob 1", "OCT−", "oct-", "key:PLAY". */
    fun normalizeControl(raw: String?): String? {
        val s = raw?.trim()?.uppercase()?.replace("−", "-")?.replace("–", "-") ?: return null
        if (s.isEmpty()) return null
        val tail = s.substringAfterLast(':').substringAfterLast('/').trim()
        val direct = CONTROLS.firstOrNull { it == tail || it == s }
        if (direct != null) return direct
        val compact = tail.replace(" ", "").replace("_", "").replace("-", "")
        if (compact == "SEL") return "SCL" // x0x draws the SEL button as SCL on the FM-1 face
        CONTROLS.firstOrNull { it.replace("-", "") == compact }?.let { return it }
        val n = Regex("^(?:K|KNOB|ROTARY|ENC|ENCODER)?0?([1-7])$").matchEntire(compact)?.groupValues?.get(1)
        if (n != null && n in listOf("1", "2", "3", "4", "5", "6", "7")) return "K$n"
        return when (compact) {
            "BUTTONPLAY", "PLAYBUTTON" -> "PLAY"
            "SELECTKNOB", "ENCODER" -> "SELECT"
            "PRESETKNOB", "PRESETS" -> "PRESET"
            "ALGOKNOB", "ALGORITHM" -> "ALGO"
            "OCTPLUS" -> "OCT+"
            "OCTMINUS" -> "OCT-"
            "KEYS", "KEYBOARD", "PIANO" -> "KEY"
            else -> null
        }
    }

    private fun clamp(v: Int?, lo: Int, hi: Int, def: Int): Int = (v ?: def).coerceIn(lo, hi)

    /**
         * Canonicalizes a screen name from a lesson into one of the tutor's canonical menus.
         * The canonical set is shared with LOOM-8 (HOME = Arrange, SONG, EDIT, SEQ, ENV, ARP, LFO,
         * FX, GLO); aliases are read with the course's firmware family, so x0x's old names keep
         * their meaning ([firmware] defaults to x0x).
         */
        fun normalizeMenu(raw: String?, firmware: Fm1Firmware = Fm1Firmware.X0X): String? {
            val s = raw?.trim()?.uppercase()?.replace("−", "-")?.replace("–", "-") ?: return null
            if (s.isEmpty()) return null
            val tail = s.substringAfterLast(':').substringAfterLast('/').trim()
            for (c in listOf(tail, s)) {
                TutorPipeline.MENUS.firstOrNull { it == c }?.let { return it }
                val compact = c.replace(" ", "").replace("_", "").replace("-", "")
                if (firmware == Fm1Firmware.LOOM8) {
                    when (compact) {
                        "MAIN", "PATTERN", "PATTERNS", "ARRANGE", "ARRANGEMENT" -> return "HOME"
                        "SONGS" -> return "SONG"
                        "STEPS", "FEEL", "EUCLID", "BAR", "SEQUENCER" -> return "SEQ"
                        "PART", "PARTS", "SOUND", "SOUNDS", "TRACK", "KIT", "ENGINE", "NOTES", "OUTPUT", "PLAY" -> return "EDIT"
                        "AMPENV", "ENVELOPE", "FILTER", "FILTERENV", "MODENV", "MODENV1", "MODENV2", "KITFILTER" -> return "ENV"
                        "LFO2" -> return "LFO"
                        "CHARACTER", "INSERT", "INSERT1", "INSERT2", "SENDS", "THROWS", "EFFECT", "EFFECTS" -> return "FX"
                        "PLAYERS", "PLAYERS2", "PLAYERS3", "HOLD", "WEAVE", "GENERATOR" -> return "ARP"
                        "MIX", "MASTER", "MIXER", "MASTEREQ", "MASTERFX", "MASTERFILTER", "MASTEROUT", "SETUP", "STATUS", "GLOBAL", "SETTING", "SETTINGS" -> return "GLO"
                    }
                    continue
                }
                when (compact) {
                    "PATTERN", "PATTERNS", "MAIN" -> return "HOME"
                    "SONGS", "ARRANGE", "ARRANGEMENT" -> return "SONG"
                    "PART", "PARTS", "SOUND", "SOUNDS", "TRACK", "KIT" -> return "EDIT"
                    "STEP", "STEPS", "SEQUENCER" -> return "SEQ"
                    "ENV", "ENVELOPE", "AMPENV", "FILTERENV" -> return "ENV"
                    "GEN", "GENERATOR", "GRID", "GRIDS", "TB3PO" -> return "ARP"
                    "MIX", "MIXER", "MASTER" -> return "LFO"
                    "REVERB", "DELAY", "EFFECTS", "EFFECT" -> return "FX"
                    "GLOBAL", "SETTING", "SETTINGS", "CONFIG" -> return "GLO"
                }
            }
            return null
        }

    /**
     * Canonicalizes one raw action from a JSON step (or a legacy `demo` entry) into the schema's
     * press/turn/note/key shape, or null when it names no control the FM-1 has. Shared by
     * [sanitize] (data files, AI output) and [TutorPipeline] (when a step is used without sanitize).
     */
    fun normalizeAction(raw: TutorAction): TutorAction? {
        val op = raw.op?.trim()?.lowercase()?.takeIf { it in setOf("press", "turn", "note", "key") }
        // `down: false` in older lessons was a release, not an action the pipeline plays.
        if (raw.down == false && op != "turn" && op != "note") return null
        val key = normalizeControl(raw.key)
        val note = TutorNote.normalize(raw.note)

        // turn: an explicit encoder id 0..6, a knob name (K1..), or a knob ordinal (turn/knob 1..7)
        val wantsTurn = op == "turn" || (op == null && (raw.turn != null || raw.knob != null || (key != null && TutorPipeline.knobId(key) != null)))
        if (wantsTurn) {
            val fromKey = key?.let { TutorPipeline.knobId(it) }
            val fromOrdinal = (raw.turn ?: raw.knob)?.takeIf { it in 1..7 }?.let { TutorPipeline.knobAt(it) }
            val fromId = raw.id?.takeIf { it in 0..6 }
            val encoder = fromKey ?: fromOrdinal?.second ?: fromId ?: return null
            val label = when {
                fromKey != null -> key
                fromOrdinal != null -> fromOrdinal.first
                else -> raw.label?.let { normalizeControl(it) } ?: TutorPipeline.knobLabel(encoder) ?: return null
            }
            val clicks = clamp(raw.clicks, -8, 8, 1).let { if (it == 0) 1 else it }
            return TutorAction(
                op = "turn", id = encoder, clicks = clicks, label = label,
                gapMs = clamp(raw.gapMs, 0, 2000, 240),
            )
        }

        // note: a keyboard note by name
        if (op == "note" || (op == null && raw.note != null)) {
            if (note == null) return null
            val id = TutorNote.keyId(note) ?: return null
            return TutorAction(
                op = "note", id = id, note = note, label = raw.label?.trim()?.ifEmpty { null } ?: note,
                holdMs = clamp(raw.holdMs, 20, 2000, 180), gapMs = clamp(raw.gapMs, 0, 2000, 220),
            )
        }

        // key: a keyboard key id 14..40 (a named control is treated like press)
        if (op == "key" && raw.id != null && raw.id in 14..40) {
            val name = TutorNote.nameFor(raw.id)
            return TutorAction(
                op = "key", id = raw.id, note = name, label = raw.label?.trim()?.ifEmpty { null } ?: name ?: "KEY",
                holdMs = clamp(raw.holdMs, 20, 2000, 180), gapMs = clamp(raw.gapMs, 0, 2000, 220),
            )
        }

        // press: a face button by control name or by id 0..13 (a keyboard id 14..40 is a key press)
        if (key != null) {
            val knob = TutorPipeline.knobId(key)
            if (knob != null) {
                val clicks = clamp(raw.clicks, -8, 8, 1).let { if (it == 0) 1 else it }
                return TutorAction(
                    op = "turn", id = knob, clicks = clicks, label = key,
                    gapMs = clamp(raw.gapMs, 0, 2000, 240),
                )
            }
            val id = TutorPipeline.buttonId(key) ?: return null
            return TutorAction(
                op = "press", id = id, key = key, label = key,
                holdMs = clamp(raw.holdMs, 20, 2000, 90), gapMs = clamp(raw.gapMs, 0, 2000, 150),
            )
        }
        if (raw.id != null) {
            val id = raw.id
            return when (id) {
                in 0..13 -> TutorAction(
                    op = "press", id = id, label = raw.label?.trim()?.ifEmpty { null } ?: TutorPipeline.buttonLabel(id) ?: "BUTTON $id",
                    holdMs = clamp(raw.holdMs, 20, 2000, 90), gapMs = clamp(raw.gapMs, 0, 2000, 150),
                )
                in 14..40 -> {
                    val name = TutorNote.nameFor(id)
                    TutorAction(
                        op = "key", id = id, note = name, label = raw.label?.trim()?.ifEmpty { null } ?: name ?: "KEY $id",
                        holdMs = clamp(raw.holdMs, 20, 2000, 180), gapMs = clamp(raw.gapMs, 0, 2000, 220),
                    )
                }
                else -> null
            }
        }
        return null
    }

    private fun rawActions(step: TutorStep): List<TutorAction> = when {
        step.actions.isNotEmpty() -> step.actions
        else -> emptyList()
    }

    /** Normalizes model output: drops empty steps/modules and anything that names a control the FM-1 does not have. */
    fun sanitize(course: TutorCourse, now: Long = 0, goal: String = ""): TutorCourse {
        val firmware = firmwareOfFirmware(course.firmware)
        val steps = ArrayList<TutorStep>()
        var count = 0
        for (raw in course.steps) {
            if (count >= MAX_STEPS) break
            val text = raw.text.trim()
            if (text.isEmpty()) continue
            val actions = rawActions(raw).asSequence().mapNotNull { normalizeAction(it) }.take(MAX_ACTIONS).toList()
            val explicitTargets = raw.targets.mapNotNull { normalizeControl(it) }
            val actionTargets = actions.mapNotNull { a ->
                if (a.op == "note" || a.op == "key") "KEY" else normalizeControl(a.label)
            }
            val targets = (explicitTargets + actionTargets).distinct()
            val highlight = normalizeControl(raw.highlight) ?: targets.firstOrNull()
            val finalTargets = if (targets.isEmpty() && highlight != null) listOf(highlight) else targets
            val id = raw.id.trim().ifEmpty { "s${count + 1}" }
            // Target menu: canonical name; a missing menu is derived from the last menu control in `enter`.
            // `enter` is the route from the HOME root; HOME itself needs no route.
            val rawEnter = raw.enter.mapNotNull { normalizeControl(it) }
            val menu = normalizeMenu(raw.menu, firmware) ?: rawEnter.asReversed().firstNotNullOfOrNull { normalizeMenu(it, firmware) }
            val enter = when {
                menu == null -> emptyList()
                menu == "HOME" -> emptyList()
                rawEnter.isNotEmpty() -> rawEnter
                else -> TutorPipeline.routeFor(menu, firmware)
            }
            steps += TutorStep(
                text = text.take(MAX_TEXT),
                highlight = highlight,
                expect = raw.expect?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT),
                actions = actions,
                source = raw.source?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
                id = id,
                title = raw.title.trim().take(MAX_TITLE),
                targets = finalTargets,
                autoCredit = raw.autoCredit,
                humanHint = raw.humanHint?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT),
                module = raw.module.trim().take(MAX_TITLE),
                menu = menu,
                enter = enter,
            )
            count++
        }
        return TutorCourse(
            title = course.title.trim().ifEmpty { "Tutor" },
            firmware = course.firmware.trim(),
            generatedAt = if (course.generatedAt > 0) course.generatedAt else now,
            goal = course.goal.trim().ifBlank { goal.trim() },
            steps = steps,
        )
    }

    // ---- JSON parsing (tolerant of fences/prose; reads the canonical `steps` schema and the older `modules` one) ----

    private fun jsonCandidates(text: String): List<JsonObject> {
        val cleaned = text.trim().removePrefix("```json").removePrefix("```").trim().removeSuffix("```").trim()
        val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        val sources = buildList {
            add(cleaned)
            val a = cleaned.indexOf('{'); val b = cleaned.lastIndexOf('}')
            if (a >= 0 && b > a) add(cleaned.substring(a, b + 1))
        }
        val out = ArrayList<JsonObject>()
        for (s in sources) runCatching { out += json.parseToJsonElement(s) as JsonObject }
        return out
    }

    private fun str(o: JsonObject, key: String): String? =
        (o[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun int(o: JsonObject, key: String): Int? = (o[key] as? JsonPrimitive)?.intOrNull
    private fun long(o: JsonObject, key: String): Long? = (o[key] as? JsonPrimitive)?.longOrNull
    private fun bool(o: JsonObject, key: String): Boolean? = (o[key] as? JsonPrimitive)?.booleanOrNull
    private fun objects(o: JsonObject, key: String): List<JsonObject> =
        (o[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
    private fun strings(o: JsonObject, key: String): List<String> =
        (o[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } } ?: emptyList()

    /** A field that may be one string or an array of strings (e.g. `"enter":["EDIT"]` or `"enter":"EDIT"`). */
    private fun stringOrStrings(o: JsonObject, key: String): List<String> {
        val raw = o[key] ?: return emptyList()
        return when (raw) {
            is JsonArray -> raw.mapNotNull { e ->
                when (e) {
                    is JsonPrimitive -> e.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    is JsonObject -> (e["key"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    else -> null
                }
            }
            is JsonPrimitive -> raw.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }
    }

    private fun parseAction(o: JsonObject): TutorAction = TutorAction(
        op = str(o, "op") ?: str(o, "type"),
        id = int(o, "id"),
        key = str(o, "key"),
        down = bool(o, "down"),
        turn = int(o, "turn"),
        knob = int(o, "knob"),
        clicks = int(o, "clicks"),
        note = str(o, "note"),
        holdMs = int(o, "holdMs") ?: int(o, "hold"),
        gapMs = int(o, "gapMs") ?: int(o, "gap"),
        label = str(o, "label"),
    )

    private fun parseStep(o: JsonObject, module: String): TutorStep? {
        val text = str(o, "text") ?: str(o, "annotation") ?: str(o, "title") ?: return null
        val rawActions = objects(o, "actions").ifEmpty { objects(o, "demo") } + objects(o, "ops")
        return TutorStep(
            text = text,
            highlight = str(o, "highlight") ?: strings(o, "targets").firstOrNull(),
            expect = str(o, "expect"),
            actions = rawActions.map { parseAction(it) },
            source = str(o, "source"),
            id = str(o, "id").orEmpty(),
            title = str(o, "title").orEmpty(),
            targets = strings(o, "targets"),
            autoCredit = bool(o, "autoCredit") ?: bool(o, "autocredit") ?: true,
            humanHint = str(o, "humanHint") ?: str(o, "hint") ?: str(o, "human_hint"),
            module = str(o, "module") ?: module,
            menu = str(o, "menu") ?: str(o, "screen"),
            enter = stringOrStrings(o, "enter"),
        )
    }

    /** Parses the model's answer (or a data file), tolerating code fences and a sentence around the JSON object. */
    fun parse(text: String): TutorCourse {
        for (o in jsonCandidates(text)) {
            val steps = ArrayList<TutorStep>()
            for (s in objects(o, "steps")) parseStep(s, "")?.let { steps += it }
            if (steps.isEmpty()) {
                for (m in objects(o, "modules")) {
                    val title = str(m, "title").orEmpty()
                    for (s in objects(m, "steps")) parseStep(s, title)?.let { steps += it }
                }
            }
            val hasShape = o.containsKey("steps") || o.containsKey("modules") || o.containsKey("title") || o.containsKey("firmware")
            if (!hasShape) continue
            return TutorCourse(
                title = str(o, "title").orEmpty(),
                firmware = str(o, "firmware").orEmpty(),
                generatedAt = long(o, "generatedAt") ?: 0L,
                goal = str(o, "goal").orEmpty(),
                steps = steps,
            )
        }
        throw IllegalArgumentException("The tutor did not return a lesson (no valid JSON)")
    }

    /** Parses the planner's answer, tolerating code fences and a sentence around the JSON object. */
    fun parsePlan(text: String): TutorPlan {
        val cleaned = text.trim().removePrefix("```json").removePrefix("```").trim().removeSuffix("```").trim()
        val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        val candidates = buildList { add(cleaned); val a = cleaned.indexOf('{'); val b = cleaned.lastIndexOf('}'); if (a >= 0 && b > a) add(cleaned.substring(a, b + 1)) }
        for (c in candidates) runCatching { return json.decodeFromString<TutorPlan>(c) }
        throw IllegalArgumentException("The tutor did not return a plan (no valid JSON)")
    }

    const val MAX_STEPS = 40
    const val MAX_ACTIONS = 12
    const val MAX_TEXT = 600
    const val MAX_TITLE = 120
}