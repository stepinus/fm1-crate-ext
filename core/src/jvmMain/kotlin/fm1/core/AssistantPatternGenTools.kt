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

@Serializable
data class Fm1PatternGenerateArgs(
    @property:LLMDescription("Pattern style -> MusicVAE temperature: minimal (0.4), groove (0.5), hypnotic (0.6), busy (0.75), techno (0.75). Any other value is an error.")
    val style: String,
    @property:LLMDescription("Which bar of the 2-bar Magenta generation to keep: 1 (steps 0..15, default) or 2 (steps 16..31). The result is always a 16-step pattern.")
    val bars: Int = 1,
    @property:LLMDescription("Seed (Long, default 0). The engine derives the VAE latent z deterministically from it; TF.js decoder sampling at temperature>0 may still vary (see seedNote in the answer).")
    val seed: Long = 0,
) : ToolArgs

/**
 * `fm1_pattern_generate`: generates a 16-step drum pattern on-device with Magenta.js MusicVAE
 * `drums_2bar_lokl_small` (Apache-2.0) in an offscreen WebView and saves it as a generated template
 * (`magenta-<uuid>`) in [GeneratedPatternStore], ready for `fm1_template_apply`. The checkpoint is
 * downloaded on demand in Settings → Assistant → Генеративные модели; after that generation is
 * fully offline (no network, no keys, no cloud LLM). 9 classes x 16 steps; the pattern is applied to
 * a drum track only through `fm1_template_apply` (plan first, then confirm=true after consent).
 * Counts as one operation of the 250 budget and is NOT in REPEAT_EXEMPT.
 */
@LLMDescription(
    "Generates a 16-step drum pattern on-device with Magenta.js MusicVAE drums_2bar_lokl_small (9 classes: kick, snare, hat_closed, hat_open, tom_low, tom_mid, tom_high, crash, ride; 16 steps) " +
        "and stores it as a generated template id (magenta-<uuid>). Args: style (minimal 0.4, groove 0.5, hypnotic 0.6, busy 0.75, techno 0.75), bars (1 or 2: which bar of the 2-bar generation to keep, default 1), seed (Long, default 0). " +
        "Returns masks per class (9 arrays of 16 0/1 steps). Apply with fm1_template_apply({template: id, confirm: false}) for a plan, then confirm=true only after the user agrees. " +
        "Offline after the checkpoint is downloaded in Settings -> Assistant -> Генеративные модели; if it is missing the tool says so honestly. Never touches the FM-1 by itself."
)
class Fm1PatternGenerateTool(set: AssistantToolSet) : AssistantArgsTool<Fm1PatternGenerateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1PatternGenerateArgs> = Fm1PatternGenerateArgs.serializer()
    override val name: String = "fm1_pattern_generate"
    override val description: String =
        "Generate a 16-step drum pattern on-device (Magenta MusicVAE drums_2bar_lokl_small, 9 classes) and save it as a generated template (magenta-<uuid>). " +
            "style: minimal/groove/hypnotic/busy/techno -> temperature; bars 1|2 selects the bar of the 2-bar generation; seed Long (latent z). " +
            "Returns masks (class -> 16 steps) and a hint to apply via fm1_template_apply (plan first with confirm=false). Offline after the model is downloaded in settings."

    override fun summary(args: Fm1PatternGenerateArgs): String = buildJsonObject {
        put("style", args.style.trim().lowercase().take(20))
        put("bars", args.bars)
        put("seed", args.seed)
    }.toString()

    override suspend fun run(args: Fm1PatternGenerateArgs): String = withContext(Dispatchers.IO) {
        val style = MagentaPattern.styleOf(args.style)
        val allowed = MagentaPattern.STYLES.entries.joinToString(", ") { "${it.key} (${it.value})" }
        if (style == null) {
            return@withContext "неизвестный style '${args.style.trim().take(30)}'. Допустимые style (temperature): $allowed"
        }
        if (args.bars !in 1..MagentaPattern.GENERATED_BARS) {
            return@withContext "bars должен быть 1 или 2 (какой такт 2-барной генерации взять; по умолчанию 1), получено ${args.bars}"
        }
        val generator = set.patternGenerator
            ?: return@withContext "Генератор паттернов Magenta недоступен в этой сборке: движок не подключён. " +
                "Скачай модель в настройках (Settings → Assistant → Генеративные модели) и повтори."
        val temperature = MagentaPattern.STYLES.getValue(style)
        val res = try {
            generator.generate(PatternGenerateRequest(style = style, temperature = temperature, bars = args.bars, seed = args.seed))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext "ошибка генератора Magenta: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}"
        }
        if (!res.ok) {
            val why = res.error?.take(400)?.ifBlank { null } ?: "генератор вернул ошибку"
            return@withContext "Генерация паттерна не удалась: $why"
        }
        val missing = MagentaPattern.CLASSES.filter { it !in res.masks }
        if (missing.isNotEmpty()) {
            return@withContext "Генерация паттерна не удалась: генератор не вернул классы ${missing.joinToString(", ")}"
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
            return@withContext "Генерация паттерна не удалась: не удалось сохранить шаблон $id в хранилище. Проверь свободное место и повтори."
        }
        val seedNote = res.seedNote ?: "seed детерминированно задаёт латент z; сэмплирование декодера TF.js при temperature>0 может быть нестабильным (см. мануал §12)."
        buildJsonObject {
            put("ok", true)
            put("id", id)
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
}