package fm1.core

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.prompt.dsl.Prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.datetime.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Base64
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Offline tests for fm1_audio_analyze: WAV decode -> 16 kHz mono canonical WAV -> base64 -> RouterAI
 * `input_audio` JSON, with an injected audioPost so no network or API key is ever used. Also covers
 * the honest "audio model not set" path, path/size validation, file listing, the repeat guard and
 * the promise that base64 audio never appears in traces/args/error text.
 */
class AssistantAudioToolsTest {
    private class NoopDevice : AssistantDevice {
        var touches = 0
        override suspend fun connect(): DeviceSnapshot { touches++; return DeviceSnapshot() }
        override suspend fun disconnect() { touches++ }
        override suspend fun snapshot(): DeviceSnapshot { touches++; return DeviceSnapshot() }
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean { touches++; return false }
        override suspend fun turn(encoder: Int, clicks: Int): Boolean { touches++; return false }
        override suspend fun master(value: Int): Boolean { touches++; return false }
        override suspend fun releaseAll() { touches++ }
        override suspend fun play(): Boolean { touches++; return false }
        override suspend fun stop(): Boolean { touches++; return false }
        override suspend fun setFirmware(fw: Fm1Firmware) { touches++ }
    }

    private class Capture {
        val urls = ArrayList<String>()
        val bodies = ArrayList<String>()
        val headers = ArrayList<Map<String, String>>()
        val maxBytes = ArrayList<Long>()
        val timeouts = ArrayList<Int>()
        var error: Throwable? = null
        var reply: String = """{"choices":[{"message":{"content":"АНАЛИЗ: ритм 120 BPM, кик и хэт, звук плотный."}}]}"""
        val post: AudioPost = { url, body, headersMap, bytes, timeoutMs ->
            urls += url; bodies += body; headers += headersMap; maxBytes += bytes; timeouts += timeoutMs
            error?.let { throw it }
            reply
        }
        val calls get() = urls.size
    }

    private fun scratchDir(name: String): File = File("build/tmp/audio-test-$name-${System.nanoTime()}").apply { mkdirs() }

    /** 16-bit PCM WAV; data[channel][frame] values in -1..1. */
    private fun wav16(rate: Int, data: Array<DoubleArray>, bits: Int = 16): ByteArray {
        val ch = data.size
        val frames = data[0].size
        val bps = bits / 8
        val dataLen = frames * ch * bps
        val out = ByteArray(44 + dataLen)
        fun ascii(o: Int, s: String) { for (i in s.indices) out[o + i] = s[i].code.toByte() }
        fun le16(o: Int, v: Int) { out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte() }
        fun le32(o: Int, v: Int) {
            out[o] = (v and 0xFF).toByte(); out[o + 1] = ((v shr 8) and 0xFF).toByte()
            out[o + 2] = ((v shr 16) and 0xFF).toByte(); out[o + 3] = ((v shr 24) and 0xFF).toByte()
        }
        ascii(0, "RIFF"); le32(4, 36 + dataLen); ascii(8, "WAVE")
        ascii(12, "fmt "); le32(16, 16); le16(20, 1); le16(22, ch)
        le32(24, rate); le32(28, rate * ch * bps); le16(32, ch * bps); le16(34, bits)
        ascii(36, "data"); le32(40, dataLen)
        var p = 44
        for (f in 0 until frames) for (c in 0 until ch) {
            val v = (data[c][f] * 32767.0).toInt().coerceIn(-32768, 32767)
            le16(p, v and 0xFFFF); p += 2
        }
        return out
    }

    private fun sine(rate: Int, seconds: Double, freq: Double = 440.0, amp: Double = 0.25): DoubleArray =
        DoubleArray((rate * seconds).toInt()) { i -> amp * sin(2.0 * PI * freq * i / rate) }

    private fun config(inbox: File?, recordings: File?, model: String = "google/gemini-2.5-flash", key: String = "test-key", endpoint: String = "https://routerai.ru/api/v1", review: File? = null) =
        AudioAnalysisConfig(model = model, endpoint = endpoint, apiKey = key, inbox = inbox, recordings = recordings, review = review)

    private fun set(cfg: AudioAnalysisConfig, capture: Capture, device: NoopDevice = NoopDevice(), maxOps: Int = AssistantToolSet.DEFAULT_MAX_OPS) =
        AssistantToolSet(device, maxOps = maxOps, audio = cfg, audioPost = capture.post)

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
    private fun ascii(b: ByteArray, o: Int): String = String(b, o, 4, Charsets.US_ASCII)
    private fun sample(b: ByteArray, i: Int): Int = (u16(b, 44 + i * 2).toShort()).toInt()

    @Test fun sendsCanonical16kMonoWavAndParsesRouterAiInputAudioRequest() = runBlocking {
        val dir = scratchDir("send")
        val wav = wav16(44100, arrayOf(sine(44100, 1.0)))
        File(dir, "kick.wav").writeBytes(wav)
        val cap = Capture()
        val d = NoopDevice()
        val toolSet = set(config(dir, null), cap, d)
        val out = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "inbox", file = "kick.wav", question = "Опиши ритм и тембр"))
        assertTrue(out.contains("АНАЛИЗ"), out)
        assertTrue(out.contains("kick.wav"), out)
        assertEquals(0, d.touches, "the audio tool never touches the FM-1")
        assertEquals(1, cap.calls)
        assertEquals("https://routerai.ru/api/v1/chat/completions", cap.urls.single())
        assertEquals("Bearer test-key", cap.headers.single()["Authorization"])
        assertEquals(1_000_000L, cap.maxBytes.single())
        assertEquals(180000, cap.timeouts.single())

        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        assertEquals("google/gemini-2.5-flash", body["model"]!!.jsonPrimitive.content)
        assertEquals(0.2, body["temperature"]!!.jsonPrimitive.content.toDouble())
        val msgs = body["messages"]!!.jsonArray
        assertEquals("system", msgs[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertTrue(msgs[0].jsonObject["content"]!!.jsonPrimitive.content.contains("FM-1"))
        val user = msgs[1].jsonObject
        assertEquals("user", user["role"]!!.jsonPrimitive.content)
        val content = user["content"]!!.jsonArray
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Опиши ритм и тембр", content[0].jsonObject["text"]!!.jsonPrimitive.content)
        val audio = content[1].jsonObject
        assertEquals("input_audio", audio["type"]!!.jsonPrimitive.content)
        val input = audio["input_audio"]!!.jsonObject
        assertEquals("wav", input["format"]!!.jsonPrimitive.content)
        val b64 = input["data"]!!.jsonPrimitive.content
        assertFalse(b64.contains("\n") || b64.contains("\r"), "base64 must be a single line")
        assertTrue(b64.startsWith("UklGR"), "starts with RIFF base64: ${b64.take(8)}")
        val sent = Base64.getDecoder().decode(b64)
        assertEquals("RIFF", ascii(sent, 0)); assertEquals("WAVE", ascii(sent, 8))
        assertEquals(sent.size - 8, u32(sent, 4), "RIFF size")
        assertEquals("fmt ", ascii(sent, 12))
        assertEquals(16, u32(sent, 16), "fmt chunk size")
        assertEquals(1, u16(sent, 20), "PCM")
        assertEquals(1, u16(sent, 22), "mono")
        assertEquals(16000, u32(sent, 24), "16 kHz")
        assertEquals(32000, u32(sent, 28), "byte rate")
        assertEquals(2, u16(sent, 32), "block align")
        assertEquals(16, u16(sent, 34), "16 bit")
        assertEquals("data", ascii(sent, 36))
        assertEquals(sent.size - 44, u32(sent, 40), "data size")
        assertEquals(44 + 32000, sent.size, "1 s at 16 kHz mono 16-bit")

        // Traces: no base64/audio and no full long question; only the answer text.
        val trace = toolSet.traces.single()
        assertEquals("fm1_audio_analyze", trace.tool)
        assertFalse(trace.args.contains(b64.take(24)), "trace args must not contain audio")
        assertFalse(trace.result.contains(b64.take(24)), "trace result must not contain audio")
    }

    @Test fun summaryTruncatesTheQuestionAndNeverCarriesAudio() = runBlocking {
        val dir = scratchDir("summary")
        File(dir, "a.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.2))))
        val cap = Capture()
        val toolSet = set(config(dir, null), cap)
        val longQuestion = "Q".repeat(500)
        toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav", question = longQuestion))
        val trace = toolSet.traces.single()
        assertTrue(trace.args.length < 200, "trace args stay short: ${trace.args.length}")
        assertFalse(trace.args.contains("Q".repeat(80)), "question is clipped to 60 chars")
        assertFalse(trace.args.contains("INPUT_AUDIO") || trace.args.contains("input_audio"))
        // The full question still reached the model (up to 1000 chars).
        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        val text = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertEquals(longQuestion, text)
    }

    @Test fun emptyAudioModelKeyOrEndpointMakesNoNetworkCall() = runBlocking {
        val dir = scratchDir("nonet")
        File(dir, "a.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.2))))
        val cap = Capture()

        val noModel = set(config(dir, null, model = "  "), cap)
        val r1 = noModel.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav"))
        assertTrue(r1.contains("Аудио модель не задана"), r1)
        assertTrue(r1.contains("Settings → Assistant → Аудио модель"), r1)
        assertTrue(r1.contains("google/gemini-2.5-flash"), r1)
        assertEquals(0, cap.calls, "blank audio model never hits the network")

        val noKey = set(config(dir, null, key = ""), cap)
        val r2 = noKey.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav"))
        assertTrue(r2.contains("API key"), r2)
        assertEquals(0, cap.calls)

        val badEndpoint = set(config(dir, null, endpoint = "not-a-url"), cap)
        val r3 = badEndpoint.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav"))
        assertTrue(r3.contains("Endpoint"), r3)
        assertEquals(0, cap.calls)

        // The default constructor keeps old call sites working: audio model is blank, no network.
        val plain = AssistantToolSet(NoopDevice())
        val r4 = plain.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav"))
        assertTrue(r4.contains("Аудио модель не задана"), r4)
    }

    @Test fun rejectsTraversalNonWavMissingAndOversizedFilesBeforeAnyNetwork() = runBlocking {
        val dir = scratchDir("validate")
        File(dir, "ok.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.1))))
        File(dir, "notes.txt").writeText("not audio")
        val cap = Capture()
        val toolSet = set(config(dir, null), cap)

        for (bad in listOf("../evil.wav", "sub/ok.wav", "sub\\ok.wav", "..", ".", ".hidden.wav")) {
            val out = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = bad))
            assertTrue(out.contains("простым именем") || out.contains("выходит за пределы"), "traversal $bad: $out")
        }
        val txt = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "notes.txt"))
        assertTrue(txt.contains("не WAV"), txt)
        val missing = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "nope.wav"))
        assertTrue(missing.contains("не найден") && missing.contains("без file"), missing)

        // Oversized file: size is checked before reading bytes.
        val big = File(dir, "big.wav")
        java.io.RandomAccessFile(big, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
        val tooBig = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "big.wav"))
        assertTrue(tooBig.contains("64 MB"), tooBig)
        assertEquals(0, cap.calls, "invalid inputs never reach the network")
        big.delete()
        println("AUDIO-VALIDATE-CHECKED: traversal=${listOf("../evil.wav", "sub/ok.wav", "sub\\ok.wav", "..", ".", ".hidden.wav").size} nonWav=notes.txt missing=nope.wav oversized=big.wav")
        Unit
    }

    @Test fun emptyFileListsInboxAndRecordingsWithoutNetwork() = runBlocking {
        val inbox = scratchDir("list-inbox")
        val recs = scratchDir("list-rec")
        File(inbox, "kick.wav").writeBytes(wav16(44100, arrayOf(sine(44100, 0.5))))
        File(inbox, "hat.wav").writeBytes(wav16(44100, arrayOf(sine(44100, 0.25))))
        File(inbox, "ignore.txt").writeText("x")
        File(recs, "preview.wav").writeBytes(wav16(22050, arrayOf(sine(22050, 1.0))))
        val cap = Capture()
        val toolSet = set(config(inbox, recs, model = ""), cap)

        val inboxList = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "inbox", file = ""))
        assertTrue(inboxList.contains("kick.wav") && inboxList.contains("hat.wav"), inboxList)
        assertFalse(inboxList.contains("ignore.txt"), inboxList)
        assertTrue(inboxList.contains("0.50") || inboxList.contains("0.5"), "duration shown: $inboxList")
        assertTrue(inboxList.contains("44100 Hz"), inboxList)
        assertTrue(inboxList.contains("KB"), inboxList)
        assertTrue(inboxList.contains("\"source\":\"inbox\""), inboxList)

        val recList = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "recording", file = ""))
        assertTrue(recList.contains("preview.wav"), recList)
        assertTrue(recList.contains("22050 Hz"), recList)
        assertTrue(recList.contains("\"source\":\"recording\""), recList)
        assertEquals(0, cap.calls, "listing is offline")

        val missingRecs = set(config(inbox, File("build/tmp/no-such-recordings-dir"), model = ""), cap)
        val hint = missingRecs.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "recording", file = ""))
        assertTrue(hint.contains("Recordings"), hint)

        val emptyInbox = scratchDir("empty")
        val empty = set(config(emptyInbox, emptyInbox), cap)
        val emptyList = empty.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "inbox", file = ""))
        assertTrue(emptyList.contains("WAV-файлов нет") && emptyList.contains("Samples"), emptyList)

        val badSource = empty.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "microphone", file = ""))
        assertTrue(badSource.contains("inbox") && badSource.contains("recording"), badSource)
    }

    @Test fun stereoAndRateConversionKeepsLevelWithoutAutoGainAndSupportsRecordings() = runBlocking {
        val inbox = scratchDir("convert")
        val recs = scratchDir("convert-rec")
        // Stereo 44100 Hz, both channels amplitude 0.25 (8192/32768): after mono average + 16 kHz resample the
        // level must stay ~8192 (clamp conversion, no peak normalization to 32767).
        val frames = DoubleArray(44100) { i -> 0.25 * sin(2.0 * PI * 440.0 * i / 44100.0) }
        File(recs, "preview.wav").writeBytes(wav16(44100, arrayOf(frames, frames)))
        val cap = Capture()
        val toolSet = set(config(inbox, recs), cap)
        val out = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(source = "recording", file = "preview.wav"))
        assertTrue(out.contains("АНАЛИЗ"), out)
        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        val b64 = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray[1].jsonObject["input_audio"]!!.jsonObject["data"]!!.jsonPrimitive.content
        val sent = Base64.getDecoder().decode(b64)
        assertEquals(16000, u32(sent, 24))
        assertEquals(1, u16(sent, 22), "stereo is mixed to mono")
        assertEquals(44 + 32000, sent.size, "1 s at 16 kHz mono 16-bit")
        var peak = 0
        for (i in 0 until 16000) peak = maxOf(peak, kotlin.math.abs(sample(sent, i)))
        assertTrue(peak in 7500..8800, "no auto-gain: expected peak near 8192 for 0.25 amplitude, got $peak")
    }

    @Test fun onlyTheFirstSixtySecondsAreSent() = runBlocking {
        val dir = scratchDir("long")
        // 65 s at 8 kHz mono (1.04 MB): short enough to build fast, long enough to be clipped to 60 s.
        File(dir, "long.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 65.0, freq = 220.0))))
        val cap = Capture()
        val toolSet = set(config(dir, null), cap)
        toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "long.wav"))
        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        val b64 = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray[1].jsonObject["input_audio"]!!.jsonObject["data"]!!.jsonPrimitive.content
        val sent = Base64.getDecoder().decode(b64)
        val dataLen = u32(sent, 40)
        assertEquals(dataLen, sent.size - 44)
        assertTrue(dataLen <= 60 * 16000 * 2, "at most 60 s at 16 kHz mono 16-bit: $dataLen bytes")
        assertTrue(dataLen >= 59 * 16000 * 2, "nearly the full 60 s kept: $dataLen bytes")
    }

    @Test fun networkErrorsAreHonestAndNeverLeakTheKeyOrAudio() = runBlocking {
        val dir = scratchDir("errors")
        File(dir, "a.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.2))))
        val cap = Capture()
        cap.error = IllegalStateException("HTTP 401: invalid api key test-key Bearer test-key")
        val toolSet = set(config(dir, null), cap)
        val out = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav"))
        assertTrue(out.contains("ошибка анализа звука"), out)
        assertFalse(out.contains("test-key"), "the API key never leaks: $out")
        assertFalse(out.contains("UklGR"), "no base64 in error text")
        val trace = toolSet.traces.single()
        assertFalse(trace.result.contains("test-key"), "no key in trace")

        cap.error = null
        cap.reply = """{"choices":[{"message":{"content":""}}]}"""
        val empty = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav", question = "другое"))
        assertTrue(empty.contains("пустой ответ"), empty)

        cap.reply = """{"choices":[{"message":{"content":"[{\"type\":\"text\",\"text\":\"часть 1 \"},{\"type\":\"text\",\"text\":\"часть 2\"}]"}}]}"""
        val parts = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav", question = "третье"))
        assertTrue(parts.contains("часть 1 часть 2"), parts)

        cap.reply = """{"choices":[{"message":{"content":"${"A".repeat(5000)}"}}]}"""
        val long = toolSet.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav", question = "четвёртое"))
        assertTrue(long.length < 4200, "answer is clipped to 4000 chars: ${long.length}")
    }

    @Test fun identicalPaidRequestIsBlockedOnTheThirdTryAndConsumesOneOperation() = runBlocking {
        val dir = scratchDir("repeat")
        File(dir, "a.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.1))))
        val cap = Capture()
        val toolSet = set(config(dir, null), cap)
        val args = Fm1AudioAnalyzeArgs(source = "inbox", file = "a.wav", question = "ритм")
        assertFalse(toolSet.audioAnalyze.execute(args).contains("повторный вызов"))
        assertFalse(toolSet.audioAnalyze.execute(args).contains("повторный вызов"))
        assertEquals(2, cap.calls)
        val third = toolSet.audioAnalyze.execute(args)
        assertTrue(third.contains("повторный вызов"), third)
        assertEquals(2, cap.calls, "the blocked third call must not hit the network")
        assertFalse(AssistantToolSet.REPEAT_EXEMPT.contains("fm1_audio_analyze"), "audio analysis must not be repeat-exempt")

        // One operation from the per-turn budget.
        val cap2 = Capture()
        val limited = set(config(dir, null), cap2, maxOps = 1)
        val first = limited.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav", question = "первый"))
        assertTrue(first.contains("АНАЛИЗ"), first)
        val second = limited.audioAnalyze.execute(Fm1AudioAnalyzeArgs(file = "a.wav", question = "второй"))
        assertTrue(second.contains("Device operation limit reached (1)"), second)
        assertEquals(1, cap2.calls, "the budget check happens before the network call")
    }

    /** Scripted model: first asks for fm1_audio_analyze, then answers after seeing the tool result. */
    private class AudioTurnExecutor : PromptExecutor {
        val toolNames = ArrayList<List<String>>()
        private val meta = ResponseMetaInfo.create(Clock.System)

        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): List<Message.Response> {
            toolNames += tools.map { it.name }
            val last = prompt.messages.lastOrNull()
            return if (last !is Message.Tool.Result) {
                listOf(
                    Message.Tool.Call(
                        id = "call-audio",
                        tool = "fm1_audio_analyze",
                        content = """{"source":"recording","file":"take.wav","question":"опиши ритм"}""",
                        metaInfo = meta,
                    ),
                )
            } else {
                listOf(Message.Assistant("Готово: звук проанализирован.", meta, "stop"))
            }
        }

        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
        override suspend fun moderate(prompt: Prompt, model: LLModel): ai.koog.prompt.dsl.ModerationResult = error("not used")
        override fun close() {}
    }

    @Test fun runTurnWiresTheAudioConfigAndRecordingsDir() = runBlocking {
        val inbox = scratchDir("turn-inbox")
        val recs = scratchDir("turn-rec")
        File(recs, "take.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.2))))
        val cap = Capture()
        val settings = AssistantSettings(
            endpoint = "https://routerai.ru/api/v1", apiKey = "test-key", model = "~deepseek/deepseek-v4-flash-latest",
            audioModel = "  google/gemini-2.5-flash  ",
        )
        val resolved = settings.resolved()
        assertEquals("google/gemini-2.5-flash", resolved.audioModel)
        val session = ChatSession(id = "audio-turn", title = "audio", messages = listOf(ChatMessage("user", "проанализируй запись", 1)))
        val fake = AudioTurnExecutor()
        val turn = AssistantAgent.runTurn(
            session, "проанализируй запись", settings, NoopDevice(),
            promptExecutor = fake, bankInbox = inbox, recordingsDir = recs, audioPost = cap.post,
        )
        assertEquals("Готово: звук проанализирован.", turn.answer)
        assertTrue(fake.toolNames.first().contains("fm1_audio_analyze"), "the audio tool is offered to the model")
        val trace = turn.traces.single()
        assertEquals("fm1_audio_analyze", trace.tool)
        assertTrue(trace.result.contains("АНАЛИЗ"), trace.result)
        assertFalse(trace.args.contains("test-key") || trace.result.contains(testKey()), "the key never reaches traces")
        assertEquals(1, cap.calls, "exactly one offline audio POST went through the injected audioPost")
        assertEquals("https://routerai.ru/api/v1/chat/completions", cap.urls.single())
        assertEquals("Bearer " + resolved.apiKey, cap.headers.single()["Authorization"])
        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        assertEquals(resolved.audioModel, body["model"]!!.jsonPrimitive.content, "audioModel from resolved settings reached the tool")
        val content = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals("опиши ритм", content[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("wav", content[1].jsonObject["input_audio"]!!.jsonObject["format"]!!.jsonPrimitive.content)
    }

    @Test fun reviewAudioListingIsOfflineAndShowsAllThreeSources() = runBlocking {
        val review = scratchDir("review-list")
        val recs = scratchDir("review-recs")
        val inbox = scratchDir("review-inbox")
        File(review, "take.wav").writeBytes(wav16(16000, arrayOf(sine(16000, 0.5))))
        File(recs, "preview.wav").writeBytes(wav16(22050, arrayOf(sine(22050, 1.0))))
        File(inbox, "kick.wav").writeBytes(wav16(44100, arrayOf(sine(44100, 0.25))))
        val cap = Capture()
        val toolSet = set(config(inbox, recs, model = "", review = review), cap)

        val rvList = toolSet.reviewAudio.execute(Fm1ReviewAudioArgs())
        assertTrue(rvList.contains("take.wav"), rvList)
        assertTrue(rvList.contains("0.50") || rvList.contains("0.5"), "duration shown: $rvList")
        assertTrue(rvList.contains("16000 Hz") && rvList.contains("KB"), rvList)
        assertTrue(rvList.contains("review_audio") && rvList.contains("\"source\":\"review\""), rvList)

        val recList = toolSet.reviewAudio.execute(Fm1ReviewAudioArgs(source = "recording", file = ""))
        assertTrue(recList.contains("preview.wav") && recList.contains("22050 Hz"), recList)
        assertTrue(recList.contains("\"source\":\"recording\""), recList)

        val inList = toolSet.reviewAudio.execute(Fm1ReviewAudioArgs(source = "inbox", file = ""))
        assertTrue(inList.contains("kick.wav") && inList.contains("\"source\":\"inbox\""), inList)
        assertEquals(0, cap.calls, "listing is offline")

        val emptyReview = scratchDir("review-empty")
        val empty = set(config(inbox, recs, review = emptyReview), cap)
        val emptyList = empty.reviewAudio.execute(Fm1ReviewAudioArgs(file = ""))
        assertTrue(emptyList.contains("WAV-файлов нет") && emptyList.contains("Добавить WAV для review_audio"), emptyList)

        val missing = set(config(inbox, recs, review = File("build/tmp/no-such-review-dir"), model = ""), cap)
        val hint = missing.reviewAudio.execute(Fm1ReviewAudioArgs(source = "review", file = ""))
        assertTrue(hint.contains("Review-записи") && hint.contains("Добавить WAV для review_audio"), hint)

        val bad = empty.reviewAudio.execute(Fm1ReviewAudioArgs(source = "microphone", file = ""))
        assertTrue(bad.contains("review") && bad.contains("recording") && bad.contains("inbox"), bad)
    }

    @Test fun reviewAudioBlankModelKeyOrEndpointMakesNoNetworkCall() = runBlocking {
        val review = scratchDir("review-nonet")
        File(review, "take.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.2))))
        val cap = Capture()

        val noModel = set(config(null, null, model = "  ", review = review), cap)
        val r1 = noModel.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav"))
        assertTrue(r1.contains("Аудио модель не задана") && r1.contains("Аудио модель"), r1)
        assertTrue(r1.contains("google/gemini-2.5-flash"), r1)
        assertEquals(0, cap.calls, "blank audio model never hits the network")

        val noKey = set(config(null, null, key = "", review = review), cap)
        assertTrue(noKey.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav")).contains("API key"))
        assertEquals(0, cap.calls)

        val badEndpoint = set(config(null, null, endpoint = "not-a-url", review = review), cap)
        assertTrue(badEndpoint.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav")).contains("Endpoint"))
        assertEquals(0, cap.calls)

        val configured = set(config(null, null, review = review), cap)
        val badName = configured.reviewAudio.execute(Fm1ReviewAudioArgs(file = "../evil.wav", source = "review"))
        assertTrue(badName.contains("простым именем") || badName.contains("выходит за пределы"), badName)
        val missing = configured.reviewAudio.execute(Fm1ReviewAudioArgs(file = "nope.wav", source = "review"))
        assertTrue(missing.contains("не найден") && missing.contains("без file"), missing)
        assertEquals(0, cap.calls)
    }

    @Test fun reviewAudioSendsWavToModelWithReviewPromptAndGoal() = runBlocking {
        val review = scratchDir("review-send")
        val recs = scratchDir("review-send-rec")
        File(review, "take.wav").writeBytes(wav16(44100, arrayOf(sine(44100, 1.0))))
        File(recs, "preview.wav").writeBytes(wav16(16000, arrayOf(sine(16000, 0.2))))
        val cap = Capture()
        cap.reply = """{"choices":[{"message":{"content":"1) Слышно 4/4... 5) вердикт: iterate"}}]}"""
        val d = NoopDevice()
        val toolSet = set(config(null, recs, review = review), cap, d)

        val goal = "проверь плотность кика и баланс микса"
        val out = toolSet.reviewAudio.execute(Fm1ReviewAudioArgs(source = "review", file = "take.wav", goal = goal))
        assertTrue(out.startsWith("Self-review 'take.wav'"), out)
        assertTrue(out.contains("вердикт: iterate"), out)
        assertEquals(0, d.touches, "review_audio never touches the FM-1")
        assertEquals(1, cap.calls)
        assertEquals("https://routerai.ru/api/v1/chat/completions", cap.urls.single())
        assertEquals("Bearer test-key", cap.headers.single()["Authorization"])
        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        assertEquals("google/gemini-2.5-flash", body["model"]!!.jsonPrimitive.content)
        val msgs = body["messages"]!!.jsonArray
        val system = msgs[0].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(system.contains("продюсер-ревизор") && system.contains("вердикт accept/iterate") && system.contains("1) что слышно"), system)
        val content = msgs[1].jsonObject["content"]!!.jsonArray
        assertEquals("text", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        val text = content[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains(goal), "goal reaches the model: $text")
        val audio = content[1].jsonObject
        assertEquals("input_audio", audio["type"]!!.jsonPrimitive.content)
        assertEquals("wav", audio["input_audio"]!!.jsonObject["format"]!!.jsonPrimitive.content)
        val b64 = audio["input_audio"]!!.jsonObject["data"]!!.jsonPrimitive.content
        assertTrue(b64.startsWith("UklGR"), b64.take(8))
        val sent = Base64.getDecoder().decode(b64)
        assertEquals("RIFF", ascii(sent, 0)); assertEquals("WAVE", ascii(sent, 8))
        assertEquals(16000, u32(sent, 24)); assertEquals(1, u16(sent, 22))
        assertEquals(44 + 32000, sent.size)

        // Key and base64 never appear in output, traces or args; trace args stay short.
        val trace = toolSet.traces.single()
        assertEquals("review_audio", trace.tool)
        assertFalse(out.contains("test-key") || out.contains(b64.take(24)), out)
        assertFalse(trace.result.contains("test-key") || trace.result.contains(b64.take(24)), trace.result)
        assertFalse(trace.args.contains(b64.take(24)) || trace.args.contains("test-key"), trace.args)
        assertTrue(trace.args.contains(goal), "the goal is in the trace summary")
        assertTrue(trace.args.length < 220, "trace args stay short: ${trace.args.length}")

        // source=recording also works.
        val recOut = toolSet.reviewAudio.execute(Fm1ReviewAudioArgs(source = "recording", file = "preview.wav", goal = "другой"))
        assertTrue(recOut.startsWith("Self-review 'preview.wav'"), recOut)
        assertEquals(2, cap.calls)
    }

    @Test fun reviewAudioRepeatGuardBudgetAndErrorRedaction() = runBlocking {
        val review = scratchDir("review-repeat")
        File(review, "take.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.1))))
        val cap = Capture()
        val toolSet = set(config(null, null, review = review), cap)
        val args = Fm1ReviewAudioArgs(source = "review", file = "take.wav", goal = "ритм")
        assertFalse(toolSet.reviewAudio.execute(args).contains("повторный вызов"))
        assertFalse(toolSet.reviewAudio.execute(args).contains("повторный вызов"))
        assertEquals(2, cap.calls)
        val third = toolSet.reviewAudio.execute(args)
        assertTrue(third.contains("повторный вызов"), third)
        assertEquals(2, cap.calls, "the blocked third paid call must not hit the network")
        assertFalse(AssistantToolSet.REPEAT_EXEMPT.contains("review_audio"), "review_audio must not be repeat-exempt")

        // One operation from the 250 budget; the budget check happens before the network call.
        val cap2 = Capture()
        val limited = set(config(null, null, review = review), cap2, maxOps = 1)
        val first = limited.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav", goal = "первый"))
        assertTrue(first.startsWith("Self-review"), first)
        val second = limited.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav", goal = "второй"))
        assertTrue(second.contains("Device operation limit reached (1)"), second)
        assertEquals(1, cap2.calls)

        // Network error: honest message, no key/base64 leak.
        val cap3 = Capture()
        cap3.error = IllegalStateException("HTTP 401: invalid api key test-key Bearer test-key")
        val errSet = set(config(null, null, review = review), cap3)
        val err = errSet.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav"))
        assertTrue(err.contains("ошибка self-review звука"), err)
        assertFalse(err.contains("test-key") || err.contains("UklGR"), err)
        val trace = errSet.traces.single()
        assertFalse(trace.result.contains("test-key"), "no key in trace")

        // Empty model reply.
        cap3.error = null
        cap3.reply = """{"choices":[{"message":{"content":""}}]}"""
        assertTrue(errSet.reviewAudio.execute(Fm1ReviewAudioArgs(file = "take.wav", goal = "x")).contains("пустой ответ"))
    }

    private class ReviewTurnExecutor : PromptExecutor {
        val toolNames = ArrayList<List<String>>()
        private val meta = ResponseMetaInfo.create(Clock.System)

        override suspend fun execute(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): List<Message.Response> {
            toolNames += tools.map { it.name }
            val last = prompt.messages.lastOrNull()
            return if (last !is Message.Tool.Result) {
                listOf(
                    Message.Tool.Call(
                        id = "call-review",
                        tool = "review_audio",
                        content = """{"source":"review","file":"take.wav","goal":"проверь микс"}""",
                        metaInfo = meta,
                    ),
                )
            } else {
                listOf(Message.Assistant("Готово: self-review получен.", meta, "stop"))
            }
        }

        override fun executeStreaming(prompt: Prompt, model: LLModel, tools: List<ToolDescriptor>): Flow<StreamFrame> = emptyFlow()
        override suspend fun moderate(prompt: Prompt, model: LLModel): ai.koog.prompt.dsl.ModerationResult = error("not used")
        override fun close() {}
    }

    @Test fun runTurnWiresReviewDirAndReviewAudioTool() = runBlocking {
        val review = scratchDir("turn-review")
        File(review, "take.wav").writeBytes(wav16(8000, arrayOf(sine(8000, 0.2))))
        val cap = Capture()
        val settings = AssistantSettings(
            endpoint = "https://routerai.ru/api/v1", apiKey = "test-key", model = "~deepseek/deepseek-v4-flash-latest",
            audioModel = "google/gemini-2.5-flash",
        )
        val session = ChatSession(id = "review-turn", title = "review", messages = listOf(ChatMessage("user", "сделай ревью", 1)))
        val fake = ReviewTurnExecutor()
        val turn = AssistantAgent.runTurn(
            session, "сделай ревью", settings, NoopDevice(),
            promptExecutor = fake, reviewDir = review, audioPost = cap.post,
        )
        assertEquals("Готово: self-review получен.", turn.answer)
        assertTrue(fake.toolNames.first().contains("review_audio"), "review_audio is offered to the model")
        val trace = turn.traces.single()
        assertEquals("review_audio", trace.tool)
        assertTrue(trace.result.startsWith("Self-review 'take.wav'"), trace.result)
        assertEquals(1, cap.calls)
        assertEquals("Bearer test-key", cap.headers.single()["Authorization"])
        val body = Json.parseToJsonElement(cap.bodies.single()).jsonObject
        assertEquals("google/gemini-2.5-flash", body["model"]!!.jsonPrimitive.content)
    }

    private fun testKey(): String = "test-key"
}