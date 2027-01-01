package fm1.core

/**
 * Thin entry points for the temporary «Models lab» UI: runs the existing assistant tools
 * (`fm1_template_apply` for a generated Magenta pattern, `fm1_texture_generate` for a texture) so the
 * app module does not need koog on its classpath. Pure pass-through: all logic stays in the tools.
 */
object AssistantModelLab {
    /** Applies/plans a generated pattern (`magenta-<uuid>`) to drum track [trk] 0..7 (confirm=false → plan only). */
    suspend fun applyPattern(set: AssistantToolSet, template: String, confirm: Boolean, trk: Int): String =
        Fm1TemplateApplyTool(set).execute(Fm1TemplateApplyArgs(template = template, confirm = confirm, trk = trk))

    /** Generates a texture (engine auto/local/cloud) into the Samples inbox; returns the tool's JSON or plain error text. */
    suspend fun generateTexture(set: AssistantToolSet, prompt: String, durationMs: Int, seed: Long, engine: String): String =
        Fm1TextureGenerateTool(set).execute(
            Fm1TextureGenerateArgs(prompt = prompt, durationMs = durationMs, seed = seed, engine = engine)
        )
}