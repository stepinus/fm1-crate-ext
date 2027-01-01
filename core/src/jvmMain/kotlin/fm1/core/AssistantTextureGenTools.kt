package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class Fm1TextureGenerateArgs(
    @property:LLMDescription("Sound effect / foley / texture description, e.g. \"a heavy door slams shut in a stone hallway\", \"low sub boom\", \"metal chain rattle\", \"soft rain on a tin roof\".")
    val prompt: String,
    @property:LLMDescription("Requested length in milliseconds, 200..2000 (default 1000). The model renders 2 s; output is trimmed to a one-shot up to this length.")
    val durationMs: Int = 1000,
    @property:LLMDescription("Noise seed (Long, default 0). Same seed + prompt = same sound; negative seed = random (cloud sa3cpp uses -1).")
    val seed: Long = 0,
    @property:LLMDescription("Where to render: \"auto\" (default: on-device TinyAudio-MF if downloaded, else cloud if configured), \"local\" (on-device only, offline), or \"cloud\" (Stable Audio 3 via configured provider sa3cpp/fal).")
    val engine: String = "auto",
) : ToolArgs

/**
 * `fm1_texture_generate`: one-shot sound effect / texture -> Samples inbox WAV.
 * Local engine: experimental on-device TinyAudio-MF (2 s int8 ONNX export, downloaded on demand,
 * fully offline). Cloud engine: Stable Audio 3 (sa3.cpp self-host or fal.ai small-sfx) through the
 * provider configured in Settings → Assistant → Stable Audio 3 (облако); prompt is sent to that
 * service only in cloud mode and keys/URLs are never echoed. Same post-processing as
 * fm1_sample_generate: one-shot trim (5 ms RMS, peak*0.02 or -45 dBFS, +20 ms tail, >=80 ms),
 * 22.05 kHz mono 16-bit WAV, peak 0.89, fades, `txt_<slug>_<seed>_<n>.wav` in Samples inbox,
 * 1 op of the 250 budget, NOT in REPEAT_EXEMPT, never touches the FM-1.
 */
@LLMDescription("Generates one short sound effect / texture (200..2000 ms, default 1000) from a text prompt and writes a 22.05 kHz mono 16-bit WAV into the Samples inbox as txt_<slug>_<seed>_<n>.wav, ready for fm1_bank_list_staged / fm1_bank_plan_add_sample / fm1_bank_commit. engine=auto uses the experimental on-device TinyAudio-MF model (2 s, downloaded on demand in Settings -> Assistant -> Генеративные модели, fully offline) when ready, otherwise the cloud Stable Audio 3 provider configured in Settings -> Assistant -> Stable Audio 3 (облако); engine=local forces offline TinyAudio-MF, engine=cloud forces the cloud provider. Honest error when neither model nor provider is available. Never touches the FM-1; keys are never shown.")
class Fm1TextureGenerateTool(set: AssistantToolSet) : AssistantArgsTool<Fm1TextureGenerateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1TextureGenerateArgs> = Fm1TextureGenerateArgs.serializer()
    override val name: String = "fm1_texture_generate"
    override val description: String =
        "Generate one short sound effect/texture (200..2000 ms) from a prompt and stage it as a 22.05 kHz mono WAV in the Samples inbox " +
            "for fm1_bank_list_staged -> fm1_bank_plan_add_sample -> fm1_bank_commit. " +
            "engine=auto (default): on-device TinyAudio-MF if downloaded, else cloud Stable Audio 3 if configured; " +
            "engine=local: offline TinyAudio-MF only; engine=cloud: Stable Audio 3 (sa3cpp/fal) only. Never touches the FM-1."

    override fun summary(args: Fm1TextureGenerateArgs): String = buildJsonObject {
        put("prompt", args.prompt.trim().replace(Regex("\\s+"), " ").take(80))
        put("durationMs", args.durationMs)
        put("seed", args.seed)
        put("engine", args.engine.trim().lowercase())
    }.toString()

    private fun slugOf(prompt: String): String {
        val s = prompt.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(24)
            .trim('_')
        return s.ifBlank { "texture" }
    }

    private fun notDownloadedMessage(): String =
        "Модель TinyAudio-MF не скачана. Скачай модель в настройках: Settings → Assistant → Генеративные модели → «Скачать TinyAudio-MF (эксперим., ${TinyAudioManifest.SIZE_LABEL})» и повтори."

    private fun noProviderMessage(): String =
        "Облачный провайдер Stable Audio 3 не настроен. Открой Settings → Assistant → Stable Audio 3 (облако), выбери провайдера sa3cpp (свой сервер, по умолчанию ${Sa3Defaults.BASE_SA3CPP}) или fal (нужен API-ключ, по умолчанию ${Sa3Defaults.BASE_FAL}) и повтори."

    override suspend fun run(args: Fm1TextureGenerateArgs): String = withContext(Dispatchers.IO) {
        val prompt = args.prompt.trim().replace(Regex("\\s+"), " ")
        if (prompt.isEmpty()) return@withContext "не задан prompt: опиши звук, например \"a heavy door slams shut in a stone hallway\" или \"low sub boom\"."
        val wantMs = args.durationMs.coerceIn(200, 2000)
        val engineRaw = args.engine.trim().lowercase().ifBlank { "auto" }
        if (engineRaw !in setOf("auto", "local", "cloud")) {
            return@withContext "неизвестный engine '${args.engine.take(20)}': допустимо auto, local или cloud."
        }
        val generator = set.textureGenerator
        val localReady = generator != null && set.textureLocalReady
        val backend = set.sfxBackend
        val chosen = when (engineRaw) {
            "local" -> {
                if (generator == null) return@withContext "Локальный генератор текстур TinyAudio-MF недоступен в этой сборке: движок не подключён."
                if (!set.textureLocalReady) return@withContext notDownloadedMessage()
                "local"
            }
            "cloud" -> {
                if (backend == null) return@withContext noProviderMessage()
                "cloud"
            }
            else -> when {
                localReady -> "local"
                backend != null -> "cloud"
                else -> return@withContext "Генерация текстуры недоступна: ${notDownloadedMessage()} Либо ${noProviderMessage().replaceFirstChar { it.lowercase() }}"
            }
        }

        var samples: DoubleArray
        var rate: Int
        var provider: String = chosen
        var usedSeed = args.seed
        if (chosen == "local") {
            val res = try {
                generator!!.generate(TextureGenerateRequest(prompt = prompt, seed = args.seed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return@withContext "ошибка локального генератора TinyAudio-MF: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}"
            }
            if (!res.ok || res.samples.isEmpty()) {
                val why = res.error?.take(400)?.ifBlank { null } ?: "генератор вернул пустой звук"
                return@withContext "Генерация не удалась: $why"
            }
            samples = res.samples
            rate = res.sampleRate
        } else {
            val req = SfxRequest(
                prompt = prompt,
                durationSec = wantMs / 1000f,
                steps = 8,
                seed = args.seed,
                cfgScale = 1.0,
                sampler = "auto",
            )
            val res = try {
                backend!!.generate(req)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return@withContext "ошибка облачного генератора Stable Audio 3: ${(e.message ?: e::class.simpleName ?: "ошибка").take(240)}"
            }
            if (!res.ok || res.wav == null || res.wav.isEmpty()) {
                val why = res.error?.take(400)?.ifBlank { null } ?: "сервис вернул пустой ответ"
                return@withContext "Облачная генерация не удалась: $why"
            }
            val wav = try {
                Bank.readWav(res.wav)
            } catch (e: Throwable) {
                return@withContext "Облачный сервис вернул не WAV: ${(e.message ?: e::class.simpleName ?: "ошибка").take(160)}"
            }
            samples = wav.x
            rate = wav.rate
            provider = res.provider.ifBlank { backend.name }
            if (res.seed != null) usedSeed = res.seed
        }

        val trimmed = TinyAudioPost.trimOneShot(samples, rate, wantMs)
        if (trimmed.isEmpty()) return@withContext "Генерация не удалась: генератор вернул тишину."
        val processed = SampleWav.postProcess(trimmed, rate)
            ?: return@withContext "Генерация не удалась: генератор вернул пустой/бессмысленный звук (нет сигнала)."
        val inbox = set.audioConfig.inbox
        if (inbox == null || (!inbox.isDirectory && !inbox.mkdirs())) {
            return@withContext "Samples inbox недоступен (нет папки staged inbox). Добавь WAV в панели Samples и повтори."
        }
        val seedPart = if (args.seed < 0) "m${-args.seed}" else args.seed.toString()
        val base = "txt_${slugOf(prompt)}_$seedPart"
        val file = try {
            SampleWav.writeNewWav(inbox, base, processed.wavBytes)
        } catch (e: Throwable) {
            return@withContext "не удалось записать WAV в Samples inbox: ${(e.message ?: e::class.simpleName ?: "ошибка").take(200)}"
        }
        buildJsonObject {
            put("ok", true)
            put("file", file.name)
            put("path", file.absolutePath)
            put("relative", file.name)
            put("prompt", prompt)
            put("seed", usedSeed)
            put("rate", processed.rate)
            put("samples", processed.frames)
            put("durationMs", processed.durationMs)
            put("bytes", processed.wavBytes.size)
            put("engine", chosen)
            put("provider", provider)
            put("hint", "Файл в Samples inbox. Вызови fm1_bank_list_staged, затем fm1_bank_plan_add_sample({\"file\":\"${file.name}\"}), покажи план пользователю; только после явного согласия — fm1_bank_commit({\"planId\":\"...\",\"confirm\":true}).")
        }.toString()
    }
}