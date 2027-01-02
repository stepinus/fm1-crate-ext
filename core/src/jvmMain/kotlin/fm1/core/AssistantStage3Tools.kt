package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

/**
 * Stage 3 (beta.10) chat tools:
 *  - `fm1_sample_pack_generate` — «сгенерируй 16 драм-сэмплов и залей в слоты 1–16»: generates up to
 *    32 tinygroove pads / TinyAudio-MF textures through the persistent [GenerationQueue], stores them
 *    in the local [GeneratedLibrary] and (optionally) builds a bank plan for the whole pack. Plan
 *    only: the FM-1 is never written by this tool (fm1_bank_commit + confirm is still required).
 *  - `fm1_kit_build` — «собери кит из последних 11 и сохрани как KIT»: builds the 11-key kit image
 *    from generated pads (+ factory samples for the rest), and (only with confirm=true after the
 *    destructive confirm card) commits the bank, KIT_PUTs the kit to K1..K8 and KIT_GETs it back.
 *  - `fm1_generated_library` — lists the local generated pads/kits library (read-only).
 */
@Serializable
data class Fm1SamplePackGenerateArgs(
    @property:LLMDescription("Number of samples to generate, 1..32 (default 16).")
    val count: Int = 16,
    @property:LLMDescription("Generator: \"tinygroove\" (drums), \"tinyaudio-mf\" (texture from prompt, needs the downloaded model) or \"auto\" (default: tinygroove drum pads, or tinyaudio-mf when only a texture prompt/model is available).")
    val model: String = "auto",
    @property:LLMDescription("Optional prompt: tinygroove drum words (e.g. \"909 techno kick, tight\") or a texture description for tinyaudio-mf.")
    val prompt: String = "",
    @property:LLMDescription("Optional comma-separated tinygroove categories (kick,snare,...); empty = cycle through all 16 (or the prompt category).")
    val categories: String = "",
    @property:LLMDescription("Base noise seed (Long, default 0); slot i uses seed+i so every pad differs and can be regenerated with the same seed.")
    val seed: Long = 0,
    @property:LLMDescription("Extra tinygroove tags (comma-separated full tags like \"genre:techno,source:TR-909\").")
    val tags: String = "",
    @property:LLMDescription("True = also build a bank plan that appends this pack to the LOOM-8 bank (plan only; fm1_bank_commit with confirm=true is still required to write).")
    val applyToBank: Boolean = false,
    @property:LLMDescription("Optional sample rate for the bank plan: 0 = auto (22050→16000→11025), or 11025/16000/22050/32000.")
    val rate: Int = 0,
) : ToolArgs

@Serializable
data class Fm1KitBuildArgs(
    @property:LLMDescription("Kit name (printable ASCII, ≤11 chars), e.g. \"GenKit\".")
    val name: String = "GenKit",
    @property:LLMDescription("Target user kit slot on the FM-1: 0..7 = K1..K8 (default 0).")
    val slot: Int = 0,
    @property:LLMDescription("Comma-separated pad names or ids from the generated library. Empty = take the last `count` generated pads.")
    val pads: String = "",
    @property:LLMDescription("How many of the latest generated pads to use when pads is empty (1..11, default 11).")
    val count: Int = 11,
    @property:LLMDescription("MUST be true only after the user explicitly agreed to write to the FM-1; false (default) returns the kit plan and writes nothing.")
    val confirm: Boolean = false,
) : ToolArgs

@Serializable
data class Fm1GeneratedLibraryArgs(
    @property:LLMDescription("Optional filter: \"pads\", \"kits\" or empty = both.")
    val kind: String = "",
) : ToolArgs

fun AssistantToolSet.stage3Library(): GeneratedLibrary? {
    val dir = stage3Dir ?: return null
    return GeneratedLibrary(File(dir, "library")).load()
}

fun AssistantToolSet.stage3Queue(): GenerationQueue? {
    val dir = stage3Dir ?: return null
    return GenerationQueue(File(dir, "queue.json"))
}

private fun assistantToken(raw: String, max: Int = 80): String =
    raw.trim().replace(Regex("\\s+"), " ").take(max)

@LLMDescription(
    "Generates a whole pack of on-device samples (1..32) in one call: tinygroove drum one-shots (cycle through the 16 categories, or the prompt category) " +
        "or TinyAudio-MF textures (prompt), with per-slot seeds. Pads are written to the Samples inbox, kept in the local generated library (name/tags/model/seed), " +
        "and the persistent queue survives pause/restart. With applyToBank=true it also builds a bank plan that appends the pack to the LOOM-8 bank (nothing is written " +
        "to the FM-1 by this tool: fm1_bank_commit(plan_id, confirm=true) is still required). Offline, no keys."
)
class Fm1SamplePackGenerateTool(set: AssistantToolSet) : AssistantArgsTool<Fm1SamplePackGenerateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1SamplePackGenerateArgs> = Fm1SamplePackGenerateArgs.serializer()
    override val name: String = "fm1_sample_pack_generate"
    override val description: String =
        "Generate a pack of 1..32 on-device samples (tinygroove drums or TinyAudio-MF textures) into the Samples inbox + local library (pads/kits with name, tags, model, seed); " +
            "optional applyToBank=true builds a bank plan for the whole pack (fm1_bank_commit(confirm=true) still required). Offline, never touches the FM-1."

    override fun summary(args: Fm1SamplePackGenerateArgs): String = buildJsonObject {
        put("count", args.count)
        put("model", assistantToken(args.model, 20))
        put("prompt", assistantToken(args.prompt, 60))
        put("seed", args.seed)
        put("applyToBank", args.applyToBank)
    }.toString()

    override suspend fun run(args: Fm1SamplePackGenerateArgs): String = withContext(Dispatchers.IO) {
        val n = args.count.coerceIn(1, Stage3.MAX_PACK_SLOTS)
        val inbox = set.audioConfig.inbox
            ?: return@withContext "Samples inbox недоступен: добавь WAV в панели Samples и повтори."
        val lib = set.stage3Library() ?: return@withContext "Локальная библиотека недоступна: нет каталога stage3."
        val queue = set.stage3Queue() ?: return@withContext "Очередь генерации недоступна: нет каталога stage3."

        val modelArg = args.model.trim().lowercase().ifBlank { "auto" }
        if (modelArg !in setOf("auto", Stage3.MODEL_TINYGROOVE, Stage3.MODEL_TEXTURE)) {
            return@withContext "неизвестная модель '${args.model.take(20)}': допустимо tinygroove, tinyaudio-mf или auto."
        }
        val prompt = args.prompt.trim()
        val model = when {
            modelArg != "auto" -> modelArg
            set.sampleGenerator != null -> Stage3.MODEL_TINYGROOVE
            set.textureGenerator != null && prompt.isNotEmpty() -> Stage3.MODEL_TEXTURE
            else -> Stage3.MODEL_TINYGROOVE
        }
        if (model == Stage3.MODEL_TINYGROOVE && set.sampleGenerator == null) {
            return@withContext "Генератор сэмплов tinygroove недоступен: скачай модель в Settings → Assistant → Генеративные модели."
        }
        if (model == Stage3.MODEL_TEXTURE && (set.textureGenerator == null || prompt.isEmpty())) {
            return@withContext "Генератор текстур TinyAudio-MF недоступен или не задан prompt: скачай модель в Settings → Assistant → Генеративные модели и укажи описание звука."
        }

        val extraTags = args.tags.split(',').map { it.trim() }.filter { it in TinyGrooveCatalog.TAGS }
        val explicitCats = args.categories.split(',').map { it.trim().lowercase() }.filter { it in TinyGrooveCatalog.CATEGORIES }
        val parsed = if (model == Stage3.MODEL_TINYGROOVE && prompt.isNotEmpty()) TinyGroovePromptParser.parse(prompt) else null
        val cats: List<String> = when {
            model == Stage3.MODEL_TEXTURE -> listOf(assistantToken(prompt, 24).ifBlank { "texture" })
            explicitCats.isNotEmpty() -> explicitCats
            parsed != null -> listOf(parsed.category)
            else -> TinyGrooveCatalog.CATEGORIES
        }
        val tags: List<String> = ((parsed?.tags ?: emptyList()) + extraTags).distinct().take(4)
        val items = (0 until n).map { i ->
            val cat = cats[i % cats.size]
            QueueItem(
                name = if (model == Stage3.MODEL_TEXTURE) "texture_${i + 1}" else "${cat}_${i + 1}",
                category = if (model == Stage3.MODEL_TEXTURE) assistantToken(prompt, 24).lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "texture" } else cat,
                model = model, prompt = prompt, tags = tags, seed = args.seed + i,
                decay = parsed?.decay, brightness = parsed?.brightness, pitch = parsed?.pitch,
                durationMs = 1000,
            )
        }
        // A new pack starts a fresh queue (previous finished items are dropped, the file is rewritten).
        queue.reset(items)
        val generated = ArrayList<GeneratedPad>()
        val finalState = try {
            queue.run(
                sampleGenerator = set.sampleGenerator,
                textureGenerator = if (set.textureLocalReady) set.textureGenerator else null,
                outDir = inbox,
                onPad = { pad ->
                    val src = File(inbox, pad.file)
                    val named = if (pad.name.isEmpty()) pad.copy(name = pad.category) else pad
                    lib.addPad(named, src)
                    generated += named
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext "Генерация пака не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(300)}"
        }
        if (generated.isEmpty()) {
            val firstErr = finalState.items.firstOrNull { it.error != null }?.error
            return@withContext "Генерация не удалась: ${firstErr ?: finalState.report()}"
        }
        val padNames = generated.map { it.file }
        buildJsonObject {
            put("ok", true)
            put("generated", generated.size)
            put("requested", n)
            put("model", model)
            put("seed", args.seed)
            putJsonArray("pads") {
                for (p in generated) add(JsonPrimitive(p.file))
            }
            putJsonArray("library_pads") {
                for (p in generated) add(JsonPrimitive(p.id))
            }
            put("report", finalState.report())
            if (args.applyToBank) {
                try {
                    val plan = set.bank.planAddPack(padNames, generated.map { it.name }, args.rate)
                    putJsonObject("plan") {
                        put("plan_id", plan.planId)
                        put("samples", plan.samples)
                        put("user", plan.userSamples)
                        put("data_bytes", plan.dataBytes)
                        put("free_bytes", plan.freeBytes)
                        put("chosen_rate", plan.chosenRate)
                        putJsonArray("entries") { for (e in plan.entries) add(JsonPrimitive(e)) }
                        putJsonArray("warnings") { for (w in plan.warnings) add(JsonPrimitive(w)) }
                    }
                    put("hint", "Пак на ${generated.size} сэмплов готов, план банка ${plan.planId} построен; на FM-1 НИЧЕГО не записано. Покажи план/предупреждения и вызывай fm1_bank_commit({\"plan_id\":\"${plan.planId}\",\"confirm\":true}) только после явного согласия.")
                } catch (e: Throwable) {
                    put("plan_error", (e.message ?: e::class.simpleName ?: "ошибка").take(300))
                }
            } else {
                put("hint", "Сэмплы в Samples inbox и локальной библиотеке. Вызови fm1_bank_list_staged/fm1_bank_plan_add_sample или fm1_kit_build, чтобы собрать кит.")
            }
        }.toString()
    }
}

@LLMDescription(
    "Builds a LOOM-8 drum kit (11 black keys) from generated pads: takes up to 11 pads from the local generated library (default: the latest 11), fills the remaining keys " +
        "with factory samples, and saves it as a KIT (K1..K8). confirm=false (default) returns the key plan only and writes nothing. confirm=true commits the bank draft that " +
        "contains the pads and then sends KIT_PUT + KIT_GET readback — destructive: use only after the user's explicit consent on the plan/confirm card."
)
class Fm1KitBuildTool(set: AssistantToolSet) : AssistantArgsTool<Fm1KitBuildArgs>(set) {
    override val argsSerializer: KSerializer<Fm1KitBuildArgs> = Fm1KitBuildArgs.serializer()
    override val name: String = "fm1_kit_build"
    override val description: String =
        "Build a kit (11 keys) from the latest generated pads (+ factory samples for the rest) and save it as a KIT on the FM-1 (K1..K8): " +
            "confirm=false returns the key plan; confirm=true commits the bank and sends KIT_PUT + KIT_GET. Requires the kit layout from the app."

    override fun summary(args: Fm1KitBuildArgs): String = buildJsonObject {
        put("name", assistantToken(args.name, 20))
        put("slot", args.slot)
        put("pads", assistantToken(args.pads, 60))
        put("count", args.count)
        put("confirm", args.confirm)
    }.toString()

    override suspend fun run(args: Fm1KitBuildArgs): String = withContext(Dispatchers.IO) {
        val layout = set.kitLayout ?: return@withContext "kitdata.json не загружен: сборка кита недоступна в этой сессии."
        val lib = set.stage3Library() ?: return@withContext "Локальная библиотека недоступна: нет каталога stage3."
        val inbox = set.audioConfig.inbox ?: return@withContext "Samples inbox недоступен."
        val all = lib.pads
        if (all.isEmpty()) return@withContext "В локальной библиотеке нет сгенерированных падов: сначала сгенерируй пак (fm1_sample_pack_generate)."
        val wanted: List<GeneratedPad> = if (args.pads.isNotBlank()) {
            val tokens = args.pads.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val resolved = tokens.mapNotNull { t -> lib.findPad(t) }
            if (resolved.size != tokens.size) {
                val missing = tokens.filter { t -> lib.findPad(t) == null }
                return@withContext "не найдены в библиотеке: ${missing.joinToString(", ")}. Доступно: ${all.takeLast(20).joinToString(", ") { it.name }}"
            }
            resolved
        } else {
            all.takeLast(args.count.coerceIn(1, 11))
        }
        val pads = wanted.takeLast(layout.keyCount)
        if (pads.isEmpty()) return@withContext "не выбрано ни одного пада для кита."
        val keys = ArrayList<String>()
        for (p in pads) keys += "user:${p.id}"
        var factoryFill = 0
        while (keys.size < layout.keyCount) {
            keys += "factory:${factoryFill % layout.nfact}"
            factoryFill++
        }
        if (!args.confirm) {
            val plan = buildJsonObject {
                put("ok", true)
                put("confirm_required", true)
                put("name", args.name)
                put("slot", args.slot)
                put("writes", false)
                putJsonArray("keys") { for ((i, k) in keys.withIndex()) add(JsonPrimitive("${layout.keys.getOrElse(i) { "key ${i + 1}" }}=$k")) }
                putJsonArray("pads") { for (p in pads) add(JsonPrimitive(p.name)) }
                put("message", "План кита готов: на FM-1 НИЧЕГО не записано. Банк будет пересобран с этими падами, затем KIT_PUT в K${args.slot + 1} и KIT_GET. Вызови fm1_kit_build с confirm=true только после явного согласия пользователя.")
            }
            return@withContext plan.toString()
        }
        if (args.slot !in 0 until KitLayout.USER_KITS) return@withContext "слот ${args.slot} вне K1..K8 (0..${KitLayout.USER_KITS - 1})"

        // The pads must be in the Samples inbox: restore them from the library copy if the inbox was cleared.
        val restored = lib.restoreToInbox(pads, inbox)
        if (restored.isEmpty()) return@withContext "не удалось восстановить WAV падов из библиотеки в Samples inbox."

        val session = set.bank
        val editor = BankDraftEditor(session)
        val result = try {
            val draft = session.withBankSession { editor.load() }
            val added = editor.addFiles(draft, restored.map { it.file })
            val slots = added.slots
            val choices = ArrayList<KitKeyChoice>()
            for (p in restored) {
                val idx = slots.indexOfLast { it.kind == BankDraftSlot.Kind.NEW && it.file == p.file }
                if (idx < 0) continue
                choices += KitKeyChoice.user(slots[idx])
            }
            if (choices.isEmpty()) return@withContext "пады не добавились в драфт банка (проверь лимит 32 слота и размер банка)."
            while (choices.size < layout.keyCount) choices += KitKeyChoice.factory(factoryFillPart(choices, layout))
            val chosen = choices.take(layout.keyCount)
            val base = layout.kits.firstOrNull()?.img?.let { KitImage.parse(it, layout) }
                ?: return@withContext "в kitdata.json нет стартового кита."
            val kitClient = KitClient(set.device, layout)
            val saver = KitSaver(
                layout = layout,
                commitBank = { val plan = session.planFromDraft(added); session.commit(plan.planId, true) },
                put = { s, img -> kitClient.kitPut(s, img) },
                readback = { s -> kitClient.kitGet(s) },
            )
            val res = saver.save(
                base = base, name = args.name, keys = chosen, changed = chosen.indices.toSet(),
                slots = slots, slot = args.slot, hasBankChanges = true,
            )
            Triple(res, restored.map { it.id }, chosen)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return@withContext "Сборка кита не удалась: ${(e.message ?: e::class.simpleName ?: "ошибка").take(300)}"
        }
        val (res, padIds, chosenKeys) = result
        val savedKit = lib.addKit(
            GeneratedKit(
                name = KitMaker.cleanName(layout, args.name).ifBlank { "GenKit" },
                slot = args.slot, keys = chosenKeys.map { c ->
                    when (c.kind) {
                        KitKeyChoice.Kind.USER -> "user:${c.slotId ?: ""}"
                        KitKeyChoice.Kind.FACTORY -> "factory:${c.factory}"
                        KitKeyChoice.Kind.MODEL -> "model:${c.model}"
                        KitKeyChoice.Kind.LOST -> "lost:${c.lost}"
                    }
                },
                pads = padIds, seed = pads.lastOrNull()?.seed ?: 0,
                model = pads.lastOrNull()?.model ?: Stage3.MODEL_TINYGROOVE,
                createdAt = System.currentTimeMillis(),
            )
        )
        buildJsonObject {
            put("ok", res.rc == 0)
            put("kit", savedKit.name)
            put("slot", args.slot)
            put("rc", res.rc)
            put("bank_committed", res.bankCommitted)
            put("readback_name", res.readback?.name?.let { JsonPrimitive(it) } ?: JsonNull)
            putJsonArray("keys") {
                val back = res.readback
                for (k in 0 until layout.keyCount) {
                    val v = back?.keyOf(k)
                    add(JsonPrimitive(if (v == null) "key ${k + 1}: ?" else "${layout.keys.getOrElse(k) { "key ${k + 1}" }}: model=${v.model} k=${v.k}"))
                }
            }
            put("keys_json", keys.joinToString(","))
            put("message", if (res.rc == 0) "Кит «${savedKit.name}» сохранён в K${args.slot + 1} (KIT_PUT rc=0, KIT_GET ${if (res.readback != null) "OK" else "пусто"})." else "KIT_PUT вернул rc=${res.rc}.")
        }.toString()
    }

    private fun factoryFillPart(choices: List<KitKeyChoice>, layout: KitLayout): Int {
        // After user pads, fill the remaining keys with factory samples 0,1,2,... without duplicates.
        val used = choices.filter { it.kind == KitKeyChoice.Kind.FACTORY }.map { it.factory }.toSet()
        var i = 0
        while (i < layout.nfact && i in used) i++
        return i % layout.nfact
    }
}

@LLMDescription("Lists the local library of generated pads and kits (name, category/model, seed, tags, loop/slices for pads; keys/slot/pads for kits). Read-only, no network.")
class Fm1GeneratedLibraryTool(set: AssistantToolSet) : AssistantArgsTool<Fm1GeneratedLibraryArgs>(set) {
    override val argsSerializer: KSerializer<Fm1GeneratedLibraryArgs> = Fm1GeneratedLibraryArgs.serializer()
    override val name: String = "fm1_generated_library"
    override val description: String = "List the local library of generated pads and kits (name, model, seed, tags, loop/slices; kit keys/slot). Read-only."

    override suspend fun run(args: Fm1GeneratedLibraryArgs): String {
        val lib = set.stage3Library() ?: return "Локальная библиотека недоступна: нет каталога stage3."
        val kind = args.kind.trim().lowercase()
        return buildJsonObject {
            put("ok", true)
            if (kind.isEmpty() || kind == "pads") {
                putJsonArray("pads") {
                    for (p in lib.pads.takeLast(64)) {
                        add(buildJsonObject {
                            put("id", p.id); put("name", p.name); put("category", p.category); put("model", p.model)
                            put("seed", p.seed); put("file", p.file); put("frames", p.frames)
                            put("tags", p.tags.joinToString(","))
                            put("loop", p.loop?.let { "${it[0]}..${it[1]}" } ?: "")
                            put("slices", p.slices.size)
                        })
                    }
                }
            }
            if (kind.isEmpty() || kind == "kits") {
                putJsonArray("kits") {
                    for (k in lib.kits.takeLast(32)) {
                        add(buildJsonObject {
                            put("id", k.id); put("name", k.name); put("slot", k.slot); put("seed", k.seed)
                            put("model", k.model); put("keys", k.keys.joinToString(",")); put("pads", k.pads.size)
                        })
                    }
                }
            }
        }.toString()
    }
}
