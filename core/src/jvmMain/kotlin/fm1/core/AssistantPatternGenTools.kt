package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Shared serialization/storage of a Drums Edge pattern result (used by the tool and Models lab). */
internal object DrumsEdgePatterns {
    /** Honest note about velocity/lateness: stored in the pattern, not applied to the FM-1 yet. */
    const val VELOCITY_NOTE: String =
        "velocity и lateness сохранены в шаблоне для превью/будущего; на FM-1 сейчас передаются только шаги (маски 9×16) — velocity/lateness не применяются."

    /** Saves [pattern] as `drumsedge-<uuid>`; returns the id or an error message. */
    fun save(set: AssistantToolSet, pattern: DrumsEdge.Pattern): Pair<String?, String?> {
        val id = set.patternStore.newDrumsEdgeId()
        val stored = GeneratedPattern(
            id = id,
            style = pattern.style,
            temperature = pattern.heat,
            bars = pattern.bar,
            seed = pattern.seed,
            classes = DrumsEdge.CLASSES,
            masks = pattern.masks,
            seedNote = pattern.seedNote,
            createdAt = System.currentTimeMillis(),
            engine = "drumsedge",
            bpm = pattern.bpm,
            heat = pattern.heat,
            fill = pattern.fill,
            velocities = pattern.velocities,
            lateness = pattern.lateness,
        )
        if (!set.patternStore.save(stored)) {
            return null to "не удалось сохранить шаблон $id в хранилище. Проверь свободное место и повтори."
        }
        return id to null
    }

    /** JSON answer of a successful Drums Edge generation: masks 9x16 + masks32 + velocity/lateness. */
    fun resultJson(id: String, pattern: DrumsEdge.Pattern): String = buildJsonObject {
        put("ok", true)
        put("id", id)
        put("engine", "drumsedge")
        put("style", pattern.style)
        put("bpm", pattern.bpm)
        put("heat", pattern.heat)
        put("fill", pattern.fill)
        put("bar", pattern.bar)
        put("seed", pattern.seed)
        putJsonArray("classes") { for (c in DrumsEdge.CLASSES) add(JsonPrimitive(c)) }
        putJsonObject("masks") {
            for (c in DrumsEdge.CLASSES) {
                putJsonArray(c) { for (v in pattern.stepsOf(c)) add(JsonPrimitive(v)) }
            }
        }
        putJsonObject("masks32") {
            for (c in DrumsEdge.CLASSES) {
                val m = pattern.masks32[c] ?: 0
                putJsonArray(c) { for (i in 0 until DrumsEdge.GENERATED_STEPS) add(JsonPrimitive((m shr i) and 1)) }
            }
        }
        putJsonObject("velocities") {
            for (c in DrumsEdge.CLASSES) {
                putJsonArray(c) { for (v in pattern.velocities[c].orEmpty()) add(JsonPrimitive(v)) }
            }
        }
        putJsonObject("lateness") {
            for (c in DrumsEdge.CLASSES) {
                putJsonArray(c) { for (v in pattern.lateness[c].orEmpty()) add(JsonPrimitive(v)) }
            }
        }
        putJsonObject("kit") {
            for (c in DrumsEdge.CLASSES) {
                val sound = MagentaPattern.KIT_MAP.getValue(c)
                putJsonObject(c) {
                    put("sound", sound)
                    put("name", MagentaPattern.kitName(sound))
                }
            }
        }
        put("stepsOn", pattern.stepsOn)
        put("steps", DrumsEdge.STEPS_PER_BAR)
        put("seedNote", pattern.seedNote)
        put("velocityNote", VELOCITY_NOTE)
        put("hint", "Шаблон '$id' сохранён. Вызови fm1_template_apply({\"template\":\"$id\",\"confirm\":false}) и покажи план (маски, звуки кита, целевой трек); " +
            "только после явного согласия — fm1_template_apply({\"template\":\"$id\",\"confirm\":true}) (переключит только отличающиеся drum-шаги и перечитает их).")
    }.toString()
}

@Serializable
data class Fm1PatternGenerateArgs(
    @property:LLMDescription("Pattern style. Drums Edge (default engine): any of the 22 model styles (recommended 8: rock, funk, jazz, latin, hiphop, soul, afrocuban, neworleans; all: afrobeat, afrocuban, blues, country, dance, funk, gospel, highlife, hiphop, jazz, latin, middleeastern, neworleans, pop, punk, reggae, rock, soul, lofi, house, trap, dnb). Magenta legacy: minimal (0.4), groove (0.5), hypnotic (0.6), busy (0.75), techno (0.75). Any other value is an error.")
    val style: String,
    @property:LLMDescription("Engine: \"auto\" (default: Drums Edge for its style names, Magenta legacy for old Magenta style names), \"drumsedge\" (2026 on-device OptimAI Drums Edge), \"magenta\" (legacy Magenta.js MusicVAE). Any other value is an error.")
    val engine: String = "auto",
    @property:LLMDescription("Magenta legacy only: which bar of the 2-bar Magenta generation to keep: 1 (steps 0..15, default) or 2 (steps 16..31). For Drums Edge use bar (falls back to bars when omitted).")
    val bars: Int = 1,
    @property:LLMDescription("Seed (Long, default 0, must be >= 0). Drums Edge: deterministic numpy PCG64 (same style/bpm/heat/fill/seed/bar => same pattern). Magenta: latent z; TF.js sampling at temperature>0 may still vary (see seedNote).")
    val seed: Long = 0,
    @property:LLMDescription("Drums Edge BPM 60..200 (default 110.0). Ignored by Magenta legacy.")
    val bpm: Double? = null,
    @property:LLMDescription("Drums Edge heat 0.1..2.0 (default 0.9; lower = safer, higher = more risky). Ignored by Magenta legacy.")
    val heat: Double? = null,
    @property:LLMDescription("Drums Edge fill (drum fill flag, default false). Ignored by Magenta legacy.")
    val fill: Boolean = false,
    @property:LLMDescription("Drums Edge bar to keep: 1 or 2 (default 1, or bars when bar is omitted). Ignored by Magenta legacy (uses bars).")
    val bar: Int? = null,
) : ToolArgs

/**
 * `fm1_pattern_generate`: generates a 16-step drum pattern on-device and stores it as a generated
 * template ready for `fm1_template_apply`.
 *
 * Two engines:
 *  - **Drums Edge** (2026, on-device, default for its styles, `engine="drumsedge"`): OptimAI Drums
 *    Edge (`drums.bin` 453 KB bundled in the APK, pure Kotlin port, no network/keys/WebView); 32
 *    steps (2 bars 4/4) x 9 drums, 22 styles (recommended 8), bpm 60..200, heat 0.1..2.0, fill,
 *    seed >= 0 (numpy PCG64), bar 1|2. Stored as `drumsedge-<uuid>` with engine/bpm/heat/fill/
 *    velocities/lateness; velocity/lateness are kept for preview/future but only step masks are
 *    applied to the FM-1 today.
 *  - **Magenta legacy** (`engine="magenta"` or an old Magenta style name): Magenta.js MusicVAE
 *    `drums_2bar_lokl_small` (Apache-2.0) in an offscreen WebView; stored as `magenta-<uuid>`.
 *
 * 9 classes x 16 steps; the pattern is applied to a drum track only through `fm1_template_apply`
 * (plan first, then confirm=true after consent). Counts as one operation of the 250 budget and is
 * NOT in REPEAT_EXEMPT.
 */
@LLMDescription(
    "Generates a 16-step drum pattern on-device and stores it as a generated template id. " +
        "Default engine Drums Edge (2026, OptimAI, bundled 453 KB, no network/keys/WebView): style (22 styles, recommended 8: rock, funk, jazz, latin, hiphop, soul, afrocuban, neworleans), bpm 60..200 (110), heat 0.1..2.0 (0.9), fill, seed >= 0, bar 1|2 -> id drumsedge-<uuid>; JSON has masks (9 arrays of 16 0/1), masks32, velocities, lateness (stored for preview/future; FM-1 gets only step masks), engine/bpm/heat/fill. " +
        "Legacy Magenta MusicVAE drums_2bar_lokl_small: engine=\"magenta\" (or old style names minimal 0.4, groove 0.5, hypnotic 0.6, busy 0.75, techno 0.75), bars 1|2, seed -> id magenta-<uuid>. " +
        "Apply with fm1_template_apply({template: id, confirm: false}) for a plan, then confirm=true only after the user agrees. Never touches the FM-1 by itself."
)
class Fm1PatternGenerateTool(set: AssistantToolSet) : AssistantArgsTool<Fm1PatternGenerateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1PatternGenerateArgs> = Fm1PatternGenerateArgs.serializer()
    override val name: String = "fm1_pattern_generate"
    override val description: String =
        "Generate a 16-step drum pattern on-device and save it as a generated template. " +
            "Default Drums Edge (engine=\"drumsedge\" or auto): style (22 styles; recommended rock/funk/jazz/latin/hiphop/soul/afrocuban/neworleans), bpm 60..200, heat 0.1..2.0, fill, seed >= 0, bar 1|2 -> drumsedge-<uuid> (velocity/lateness stored but only step masks are applied on FM-1). " +
            "Magenta legacy (engine=\"magenta\" or old styles minimal/groove/hypnotic/busy/techno): bars 1|2, seed -> magenta-<uuid>. " +
            "Returns masks (class -> 16 steps), stepsOn and a hint to apply via fm1_template_apply (plan first with confirm=false)."

    override fun summary(args: Fm1PatternGenerateArgs): String = buildJsonObject {
        put("style", args.style.trim().lowercase().take(20))
        put("engine", args.engine.trim().lowercase().ifEmpty { "auto" }.take(12))
        put("bars", args.bars)
        put("seed", args.seed)
        args.bpm?.let { put("bpm", it) }
        args.heat?.let { put("heat", it) }
        put("fill", args.fill)
        args.bar?.let { put("bar", it) }
    }.toString()

    private fun engineOf(raw: String): String = raw.trim().lowercase().ifEmpty { "auto" }

    override suspend fun run(args: Fm1PatternGenerateArgs): String = withContext(Dispatchers.IO) {
        val engine = engineOf(args.engine)
        if (engine !in setOf("auto", "drumsedge", "magenta")) {
            return@withContext "engine должен быть \"drumsedge\", \"magenta\" или \"auto\", получено '${args.engine.trim().take(20)}'"
        }
        val magentaStyle = MagentaPattern.styleOf(args.style)
        val edgeStyle = DrumsEdge.styleOf(args.style)
        val useDrumsEdge = when (engine) {
            "drumsedge" -> true
            "magenta" -> false
            else -> when {
                edgeStyle != null -> true
                magentaStyle != null -> false
                else -> {
                    val allowed = MagentaPattern.STYLES.entries.joinToString(", ") { "${it.key} (${it.value})" }
                    return@withContext "неизвестный style '${args.style.trim().take(30)}'. " +
                        "Drums Edge (engine=\"drumsedge\", по умолчанию; 22 стиля, рекомендуемые: ${DrumsEdge.STYLES.joinToString(", ")}; " +
                        "все: ${DrumsEdge.ALL_STYLES.joinToString(", ")}). " +
                        "Magenta legacy (engine=\"magenta\"): $allowed"
                }
            }
        }
        if (useDrumsEdge) return@withContext runDrumsEdge(args)
        if (magentaStyle == null) {
            val allowed = MagentaPattern.STYLES.entries.joinToString(", ") { "${it.key} (${it.value})" }
            return@withContext "неизвестный style '${args.style.trim().take(30)}' для Magenta legacy. Допустимые style (temperature): $allowed. " +
                "Для стилей Drums Edge используй engine=\"drumsedge\" (${DrumsEdge.STYLES.joinToString(", ")})"
        }
        runMagenta(args, magentaStyle)
    }

    private suspend fun runMagenta(args: Fm1PatternGenerateArgs, style: String): String {
        if (args.bars !in 1..MagentaPattern.GENERATED_BARS) {
            return "bars должен быть 1 или 2 (какой такт 2-барной генерации взять; по умолчанию 1), получено ${args.bars}"
        }
        val generator = set.patternGenerator
            ?: return "Генератор паттернов Magenta недоступен в этой сборке: движок не подключён. " +
                "Скачай модель в настройках (Settings → Assistant → Генеративные модели) и повтори."
        val temperature = MagentaPattern.STYLES.getValue(style)
        val res = try {
            generator.generate(PatternGenerateRequest(style = style, temperature = temperature, bars = args.bars, seed = args.seed))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return "ошибка генератора Magenta: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}"
        }
        if (!res.ok) {
            val why = res.error?.take(400)?.ifBlank { null } ?: "генератор вернул ошибку"
            return "Генерация паттерна не удалась: $why"
        }
        val missing = MagentaPattern.CLASSES.filter { it !in res.masks }
        if (missing.isNotEmpty()) {
            return "Генерация паттерна не удалась: генератор не вернул классы ${missing.joinToString(", ")}"
        }
        val masks = MagentaPattern.CLASSES.associateWith { (res.masks[it] ?: 0) and 0xFFFF }
        val id = set.patternStore.newId()
        val pattern = GeneratedPattern(
            id = id,
            style = style,
            temperature = temperature,
            bars = args.bars,
            seed = args.seed,
            masks = masks,
            seedNote = res.seedNote,
            createdAt = System.currentTimeMillis(),
        )
        val saved = set.patternStore.save(pattern)
        if (!saved) {
            return "Генерация паттерна не удалась: не удалось сохранить шаблон $id в хранилище. Проверь свободное место и повтори."
        }
        val seedNote = res.seedNote ?: "seed детерминированно задаёт латент z; сэмплирование декодера TF.js при temperature>0 может быть нестабильным (см. мануал §12)."
        return buildJsonObject {
            put("ok", true)
            put("id", id)
            put("engine", "magenta")
            put("style", style)
            put("temperature", temperature)
            put("bars", args.bars)
            put("seed", args.seed)
            putJsonArray("classes") { for (c in MagentaPattern.CLASSES) add(JsonPrimitive(c)) }
            putJsonObject("masks") {
                for (c in MagentaPattern.CLASSES) {
                    putJsonArray(c) { for (v in MagentaPattern.stepsOf(masks[c] ?: 0)) add(JsonPrimitive(v)) }
                }
            }
            putJsonObject("kit") {
                for (c in MagentaPattern.CLASSES) {
                    putJsonObject(c) {
                        put("sound", MagentaPattern.KIT_MAP.getValue(c))
                        put("name", MagentaPattern.kitName(MagentaPattern.KIT_MAP.getValue(c)))
                    }
                }
            }
            put("stepsOn", MagentaPattern.totalOn(masks))
            put("steps", MagentaPattern.STEPS_PER_BAR)
            put("seedNote", seedNote)
            put("hint", "Шаблон '$id' сохранён. Вызови fm1_template_apply({\"template\":\"$id\",\"confirm\":false}) и покажи план (маски, звуки кита, целевой трек); " +
                "только после явного согласия — fm1_template_apply({\"template\":\"$id\",\"confirm\":true}) (переключит только отличающиеся drum-шаги и перечитает их).")
        }.toString()
    }

    private fun runDrumsEdge(args: Fm1PatternGenerateArgs): String {
        val bar = args.bar ?: args.bars
        val bpm = args.bpm ?: DrumsEdge.DEFAULT_BPM
        val heat = args.heat ?: DrumsEdge.DEFAULT_HEAT
        val pattern = try {
            DrumsEdge.generate(
                style = args.style, bpm = bpm, heat = heat, fill = args.fill, seed = args.seed, bar = bar,
            )
        } catch (e: IllegalArgumentException) {
            return e.message ?: "некорректные параметры Drums Edge"
        } catch (e: Throwable) {
            return "ошибка Drums Edge: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}"
        }
        val (id, err) = DrumsEdgePatterns.save(set, pattern)
        if (id == null) return "Генерация паттерна не удалась: ${err ?: "не удалось сохранить шаблон"}"
        return DrumsEdgePatterns.resultJson(id, pattern)
    }
}