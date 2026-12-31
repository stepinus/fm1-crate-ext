package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One action the app's emulator should perform for a step.
 * - [key]: a control name (button or knob); [down] selects press vs release (release is implicit in the pipeline).
 * - [turn]: knob ordinal 1..7 and [clicks] turns.
 * - [note]: a keyboard note ("C4", "F#3") in the FM-1 keyboard range F3..G5.
 */
@Serializable
data class TutorAction(val key: String? = null, val down: Boolean? = null, val turn: Int? = null, val clicks: Int? = null, val note: String? = null)

@Serializable
data class TutorStep(
    val text: String,
    val highlight: String? = null,
    val expect: String? = null,
    val demo: List<TutorAction> = emptyList(),
    val source: String? = null,
)

@Serializable
data class TutorModule(val title: String, val steps: List<TutorStep>)

@Serializable
data class TutorCourse(
    val title: String = "",
    val firmware: String = "",
    val generatedAt: Long = 0,
    val modules: List<TutorModule> = emptyList(),
) {
    val stepCount: Int get() = modules.sumOf { it.steps.size }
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

    /** How a model may spell a control: "button:PLAY", "knob 1", "OCT−", "oct-", "key:PLAY". */
    fun normalizeControl(raw: String?): String? {
        val s = raw?.trim()?.uppercase()?.replace("−", "-")?.replace("–", "-") ?: return null
        if (s.isEmpty()) return null
        val tail = s.substringAfterLast(':').substringAfterLast('/').trim()
        val direct = CONTROLS.firstOrNull { it == tail || it == s }
        if (direct != null) return direct
        val compact = tail.replace(" ", "").replace("_", "").replace("-", "")
        CONTROLS.firstOrNull { it.replace("-", "") == compact }?.let { return it }
        val n = Regex("^(?:K|KNOB|ROTARY|ENC|ENCODER)?0?([1-7])$").matchEntire(compact)?.groupValues?.get(1)
        if (n != null && n in listOf("1", "2", "3", "4", "5", "6", "7")) return "K$n"
        return when (compact) {
            "BUTTONPLAY", "PLAYBUTTON" -> "PLAY"
            "SELECTKNOB", "ENCODER" -> "SELECT"
            "PRESETKNOB" -> "PRESET"
            "ALGOKNOB" -> "ALGO"
            "OCTPLUS" -> "OCT+"
            "OCTMINUS" -> "OCT-"
            "KEYS", "KEYBOARD", "PIANO" -> "KEY"
            else -> null
        }
    }

    /** Normalizes model output: drops empty steps/modules and anything that names a control the FM-1 does not have. */
    fun sanitize(course: TutorCourse, now: Long = 0): TutorCourse {
        val modules = ArrayList<TutorModule>()
        var count = 0
        for (m in course.modules) {
            if (count >= MAX_STEPS) break
            val steps = ArrayList<TutorStep>()
            for (step in m.steps) {
                if (count >= MAX_STEPS) break
                val text = step.text.trim()
                if (text.isEmpty()) continue
                val demo = step.demo.asSequence().mapNotNull { a ->
                    val key = normalizeControl(a.key)?.takeIf { it != "KEY" }
                    val turn = a.turn?.let { if (it in 1..7) it else null }
                    val note = TutorNote.normalize(a.note)
                    if (key == null && turn == null && note == null) return@mapNotNull null
                    TutorAction(
                        key = key,
                        down = if (key != null) (a.down ?: true) else null,
                        turn = turn,
                        clicks = turn?.let { (a.clicks ?: 1).coerceIn(-8, 8).let { c -> if (c == 0) 1 else c } },
                        note = note,
                    )
                }.take(12).toList()
                steps += TutorStep(
                    text = text.take(MAX_TEXT),
                    highlight = normalizeControl(step.highlight),
                    expect = step.expect?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT),
                    demo = demo,
                    source = step.source?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
                )
                count++
            }
            if (steps.isNotEmpty()) modules += TutorModule(m.title.trim().ifEmpty { "Lesson" }, steps)
        }
        return TutorCourse(
            title = course.title.trim().ifEmpty { "Tutor" },
            firmware = course.firmware.trim(),
            generatedAt = if (course.generatedAt > 0) course.generatedAt else now,
            modules = modules,
        )
    }

    /** Parses the model's answer, tolerating code fences and a sentence around the JSON object. */
    fun parse(text: String): TutorCourse {
        val cleaned = text.trim().removePrefix("```json").removePrefix("```").trim().removeSuffix("```").trim()
        val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        val candidates = buildList { add(cleaned); val a = cleaned.indexOf('{'); val b = cleaned.lastIndexOf('}'); if (a >= 0 && b > a) add(cleaned.substring(a, b + 1)) }
        for (c in candidates) runCatching { return json.decodeFromString<TutorCourse>(c) }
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
    const val MAX_TEXT = 600
}
