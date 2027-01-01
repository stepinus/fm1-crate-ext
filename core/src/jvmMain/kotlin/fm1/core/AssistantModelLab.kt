package fm1.core

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Thin entry points for the temporary «Models lab» UI and the on-device pattern generators:
 * runs the existing assistant tools (`fm1_template_apply` for a generated pattern,
 * `fm1_texture_generate` for a texture) so the app module does not need koog on its classpath, and
 * wraps the fully on-device Drums Edge generator. Pure pass-through: all logic stays in the core.
 */
object AssistantModelLab {
    /** Applies/plans a generated pattern (`magenta-<uuid>` or `drumsedge-<uuid>`) to drum track [trk] 0..7 (confirm=false → plan only). */
    suspend fun applyPattern(set: AssistantToolSet, template: String, confirm: Boolean, trk: Int): String =
        Fm1TemplateApplyTool(set).execute(Fm1TemplateApplyArgs(template = template, confirm = confirm, trk = trk))

    /** Generates a texture (engine auto/local/cloud) into the Samples inbox; returns the tool's JSON or plain error text. */
    suspend fun generateTexture(set: AssistantToolSet, prompt: String, durationMs: Int, seed: Long, engine: String): String =
        Fm1TextureGenerateTool(set).execute(
            Fm1TextureGenerateArgs(prompt = prompt, durationMs = durationMs, seed = seed, engine = engine)
        )

    /**
     * Generates a 16-step drum pattern with OptimAI Drums Edge (2026, on-device, bundled 453 KB model),
     * stores it in [AssistantToolSet.patternStore] as `drumsedge-<uuid>` and returns the result as JSON:
     * `{ok, id, engine, style, bpm, heat, fill, bar, seed, classes, masks (9x16 0/1), masks32 (9x32 0/1),
     * velocities (9x16 1..127/0), lateness (9x16), kit, stepsOn, steps, seedNote, hint}`.
     * Never touches the FM-1; apply through `fm1_template_apply` (plan first, then confirm=true).
     * Invalid arguments or a missing model return `{ok:false, error}` (honest, no invented pattern).
     */
    suspend fun generateDrumsEdgePattern(
        set: AssistantToolSet,
        style: String,
        bpm: Double,
        heat: Double,
        fill: Boolean,
        seed: Long,
        bar: Int,
    ): String {
        val pattern = try {
            DrumsEdge.generate(style = style, bpm = bpm, heat = heat, fill = fill, seed = seed, bar = bar)
        } catch (e: IllegalArgumentException) {
            return buildJsonObject {
                put("ok", false)
                put("engine", "drumsedge")
                put("error", (e.message ?: "некорректные параметры Drums Edge").take(400))
            }.toString()
        } catch (e: Throwable) {
            return buildJsonObject {
                put("ok", false)
                put("engine", "drumsedge")
                put("error", ("ошибка Drums Edge: " + (e.message ?: e::class.simpleName ?: "ошибка")).take(400))
            }.toString()
        }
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
            return buildJsonObject {
                put("ok", false)
                put("engine", "drumsedge")
                put("error", "не удалось сохранить шаблон $id в хранилище. Проверь свободное место и повтори.")
            }.toString()
        }
        return buildJsonObject {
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
            put("hint", "Шаблон '$id' сохранён. Вызови fm1_template_apply({\"template\":\"$id\",\"confirm\":false}) и покажи план; " +
                "только после явного согласия — fm1_template_apply({\"template\":\"$id\",\"confirm\":true}).")
        }.toString()
    }
}