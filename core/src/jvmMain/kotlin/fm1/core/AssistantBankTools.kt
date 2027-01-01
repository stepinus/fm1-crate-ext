package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import fm1.core.Bank.BankError
import fm1.core.Bank.BankItem
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlin.math.min

/** Metadata-only description of a staged WAV (no decoded PCM kept in UI state); PCM is decoded on demand. */
data class StagedSample(
    val file: String,
    val sizeBytes: Long,
    val rate: Int? = null,
    val channels: Int? = null,
    val bits: Int? = null,
    val frames: Long? = null,
    val loop: IntArray? = null,
    val error: String? = null,
)

/** Result of a drum-pack bank plan: summary for the UI preview (nothing is written until commit). */
data class BankPackPlan(
    val planId: String,
    val json: String,
    val operation: String,
    val target: String,
    val samples: Int,
    val userSamples: Int,
    val factorySamples: Int,
    val dataBytes: Int,
    val freeBytes: Int,
    val chosenRate: Int,
    val entries: List<String>,
    val existingEntries: List<String>,
    val warnings: List<String>,
)

/** Decoded staged sample used only inside a plan call; never stored in AssistantManager state. */
private data class LoadedStaged(val file: String, val sizeBytes: Long, val wav: Bank.Wav)

private data class WavMeta(val rate: Int, val channels: Int, val bits: Int, val frames: Long)

/** Staged inbox + two-step bank plans/commit. One-shot plan ids; nothing touches the device until commit(confirm=true). */
class BankSession(
    private val device: AssistantDevice,
    val inbox: File?,
    /** Shared plan registry; defaults to the process-wide [BankPlanStore.shared] so plans survive across sessions/turns. */
    val store: BankPlanStore = BankPlanStore.shared,
) {
    val client = BankClient(device)

    data class Plan(
        val id: String,
        val op: String,
        val target: String,
        val image: ByteArray,
        val chosenRate: Int,
        val count: Int,
        val own: Int,
        val factory: Int,
        val dataLen: Int,
        val freeBytes: Int,
        val crc: Long,
        val entries: List<String>,
        val warnings: List<String>,
        /** Base bank snapshot the plan was built on: count/crc/dataLen of the bank when planned. */
        val baseCount: Int = 0,
        val baseCrc: Long = 0L,
        val baseLen: Int = 0,
        val created: Long = 0L,
    )

    /** Snapshot of the bank the plan is built from (items + header identity). */
    internal data class Base(val items: List<BankItem>, val count: Int, val crc: Long, val dataLen: Int)

    /** Runs a whole bank tool operation (info/read/plan/commit) inside one device bank session. */
    suspend fun <T> withBankSession(block: suspend () -> T): T {
        device.beginBankSession()
        try {
            return block()
        } finally {
            device.endBankSession()
        }
    }

    private fun inboxFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && !f.name.startsWith(".") }?.sortedBy { it.name } ?: emptyList()

    /** Cheap WAV header walk (no PCM decode): returns format and declared frame count, with overflow/bounds guards. */
    private fun inspectWavHeader(f: File): WavMeta {
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            if (len < 12) throw BankError("not a WAV file (too short)")
            fun readAt(o: Long, n: Int): ByteArray {
                if (o < 0 || n < 0 || o + n > len) throw BankError("truncated WAV chunk")
                val b = ByteArray(n)
                raf.seek(o)
                raf.readFully(b)
                return b
            }
            fun ascii(o: Long): String = String(readAt(o, 4), Charsets.US_ASCII)
            fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
            fun u32(b: ByteArray, o: Int): Long =
                (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
                    ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)
            if (ascii(0) != "RIFF" || ascii(8) != "WAVE") throw BankError("not a WAV file")
            var pos = 12L
            var fmt: ByteArray? = null
            var dataSize: Long? = null
            while (pos + 8 <= len) {
                val id = ascii(pos)
                val n = u32(readAt(pos + 4, 4), 0)
                if (id == "fmt " && fmt == null) {
                    if (n < 16 || pos + 8 + 16 > len) throw BankError("WAV without a complete fmt chunk")
                    val plen = min(n, min(64L, len - (pos + 8))).toInt()
                    fmt = readAt(pos + 8, plen)
                }
                if (id == "data" && dataSize == null) dataSize = n
                val step = 8L + n + (n and 1L)
                if (step <= 8L) throw BankError("malformed WAV chunk size")
                if (pos + step > len) break
                pos += step
            }
            val fb = fmt ?: throw BankError("WAV without a fmt chunk")
            var tag = u16(fb, 0)
            val ch = u16(fb, 2)
            val rate = u32(fb, 4)
            val bits = u16(fb, 14)
            if (tag == 0xFFFE) {
                if (fb.size < 26) throw BankError("WAV: truncated WAVE_FORMAT_EXTENSIBLE")
                tag = u16(fb, 24)
            }
            val bps = when {
                tag == 1 && bits in setOf(8, 16, 24, 32) -> bits / 8
                tag == 3 && bits == 32 -> 4
                else -> throw BankError("unsupported WAV (tag $tag, $bits bit)")
            }
            if (ch <= 0 || rate <= 0) throw BankError("WAV: invalid channels/rate")
            val frameBytes = ch * bps
            val declared = dataSize ?: 0L
            val frames = declared / frameBytes
            return WavMeta(rate.toInt(), ch, bits, frames)
        }
    }

    fun stagedFiles(): List<StagedSample> {
        val dir = inbox
        if (dir == null || !dir.isDirectory) return emptyList()
        val files = inboxFiles(dir)
        val total = files.sumOf { it.length() }
        return files.map { f ->
            val bad = when {
                f.length() > MAX_FILE_BYTES -> "file larger than 64 MB"
                total > MAX_INBOX_TOTAL_BYTES -> "samples inbox larger than ${MAX_INBOX_TOTAL_BYTES / (1024 * 1024)} MB"
                !f.name.lowercase().endsWith(".wav") -> "not WAV (стерео/MP3/OGG/M4A конвертируйте в Samples-панели; тулы работают только с WAV)"
                else -> null
            }
            if (bad != null) StagedSample(f.name, f.length(), error = bad)
            else try {
                val m = inspectWavHeader(f)
                if (m.frames > MAX_DECODED_FRAMES)
                    StagedSample(f.name, f.length(), m.rate, m.channels, m.bits, m.frames, error = "decoded PCM too long (${m.frames} frames > $MAX_DECODED_FRAMES)")
                else StagedSample(f.name, f.length(), m.rate, m.channels, m.bits, m.frames, null, null)
            } catch (e: Throwable) {
                StagedSample(f.name, f.length(), error = e.message ?: "cannot parse WAV")
            }
        }
    }

    private fun resolveStagedFile(file: String): File {
        val dir = inbox ?: throw BankError("sample inbox не настроен (нет app filesDir/assistant/samples-inbox)")
        if (file.isBlank() || file.contains('/') || file.contains('\\') || file == ".." || file == ".")
            throw BankError("staged file name must be a plain file name from fm1_bank_list_staged, got '$file'")
        val f = File(dir, file)
        if (!f.isFile) throw BankError("staged file '$file' not found; use fm1_bank_list_staged")
        // Size checks happen BEFORE readBytes so an oversized file is never loaded into memory.
        if (f.length() > MAX_FILE_BYTES)
            throw BankError("staged file '$file' is larger than 64 MB (${f.length()} B); maximum is 64 MB")
        val total = inboxFiles(dir).sumOf { it.length() }
        if (total > MAX_INBOX_TOTAL_BYTES)
            throw BankError("samples inbox is larger than ${MAX_INBOX_TOTAL_BYTES / (1024 * 1024)} MB (${total} B total); remove unused staged files")
        if (!file.lowercase().endsWith(".wav"))
            throw BankError("staged file '$file' is not WAV (тулы работают только с WAV; конвертируйте в Samples-панели)")
        return f
    }

    /** Cheap metadata-only validation of a staged WAV (header walk, no PCM decode) for the draft editor. */
    internal fun stagedMeta(file: String): StagedSample {
        val f = resolveStagedFile(file)
        val meta = try { inspectWavHeader(f) } catch (e: Throwable) {
            throw BankError("staged file '$file' is not a supported WAV: ${e.message}")
        }
        if (meta.frames > MAX_DECODED_FRAMES)
            throw BankError("staged file '$file' decoded PCM too long (${meta.frames} frames > $MAX_DECODED_FRAMES)")
        return StagedSample(file, f.length(), meta.rate, meta.channels, meta.bits, meta.frames)
    }

    private fun staged(file: String): LoadedStaged {
        val f = resolveStagedFile(file)
        // Pre-check the decoded PCM limit from the WAV header BEFORE reading/allocating samples.
        val meta = try { inspectWavHeader(f) } catch (e: Throwable) {
            throw BankError("staged file '$file' is not a supported WAV: ${e.message}")
        }
        if (meta.frames > MAX_DECODED_FRAMES)
            throw BankError("staged file '$file' decoded PCM too long (${meta.frames} frames > $MAX_DECODED_FRAMES)")
        val w = try { Bank.readWav(f.readBytes()) } catch (e: Throwable) {
            throw BankError("staged file '$file' is not a supported WAV: ${e.message}")
        }
        if (w.x.size > MAX_DECODED_FRAMES)
            throw BankError("staged file '$file' decoded PCM too long (${w.x.size} frames > $MAX_DECODED_FRAMES)")
        return LoadedStaged(file, f.length(), w)
    }

    /** Decodes a staged WAV file's bytes as a wavetable (E_WT raw frames) for [BankDraftEditor.addWavetables]. */
    internal fun stagedWavetable(file: String): ByteArray {
        val f = resolveStagedFile(file)
        if (f.length() > MAX_FILE_BYTES) throw BankError("staged file '$file' is larger than 64 MB")
        val bytes = try { f.readBytes() } catch (e: Throwable) {
            throw BankError("staged file '$file' cannot be read: ${e.message}")
        }
        return try {
            Bank.wavetableOf(bytes, 16)
        } catch (e: Throwable) {
            throw BankError("'$file': ${e.message ?: e::class.simpleName ?: "not a wavetable"}")
        }
    }

    private fun parseCuts(s: String): IntArray? {
        val t = s.trim()
        if (t.isEmpty()) return null
        val parts = t.split(',', ' ', ';').filter { it.trim().isNotEmpty() }
        val arr = IntArray(parts.size)
        for (i in parts.indices) {
            val v = parts[i].trim().toIntOrNull() ?: throw BankError("cuts must be comma-separated numbers 0..65535: '${parts[i]}'")
            if (v !in 0..65535) throw BankError("cut point must be 0..65535, got $v")
            arr[i] = v
        }
        if (!Bank.cutsValid(arr, 1) && arr.size > 1) {
            // validate structure; min-length check depends on final sample count
            if (arr[0] != 0) throw BankError("cuts must start with 0")
        }
        return arr
    }

    /**
     * Builds a bank item for the draft editor from a staged WAV with explicit metadata/loop/slices
     * (loop and cuts are in source-WAV sample frames / 16-bit slice fractions; null = WAV default/none).
     */
    internal fun buildDraftItem(
        file: String, name: String, root: Int, bars: Int,
        loop: IntArray?, cuts: IntArray?, rate: Int?, defaultRoot: Int, defaultBars: Int,
    ): BankItem {
        val st = staged(file)
        val w = st.wav
        val nm = Bank.cleanName(name.ifBlank { st.file.substringBeforeLast('.') })
        val rt = (if (root < 0) defaultRoot else root).let { if (it < 0) Bank.noteFromName(nm) else it }
        if (rt !in 0..127) throw BankError("root note must be 0..127")
        val b = if (bars < 0) defaultBars else bars
        if (b !in 0..Bank.BARS_MAX) throw BankError("bars must be 0..${Bank.BARS_MAX}")
        val r: Int? = when {
            rate == null || rate == 0 -> null
            rate in Bank.RATES.toList() -> rate
            else -> throw BankError("rate must be 0 (auto: ${Bank.AUTO.joinToString("/")}) or one of ${Bank.RATES.joinToString("/")}")
        }
        var lp: IntArray? = if (loop != null) loop else w.loop?.let {
            intArrayOf(it[0].coerceAtLeast(0), it[1].coerceAtMost(w.x.size))
        }?.takeIf { it[0] < it[1] }
        if (loop != null && loop.isNotEmpty()) {
            if (loop.size != 2 || loop[0] < 0 || loop[1] > w.x.size || loop[0] >= loop[1])
                throw BankError("loop ${loop[0]}..${loop[1]} is not a valid range in ${w.x.size} source samples")
        }
        val c = cuts?.takeIf { it.isNotEmpty() }
        if (c != null && (c.size < 2 || c.size > Bank.CUT_MAX || c[0] != 0 || c.any { it !in 0..65535 }))
            throw BankError("slices: 2..${Bank.CUT_MAX} points 0..65535, the first must be 0")
        return Bank.newItem(nm, w.x, w.rate, lp, rt, b, r, c)
    }

    private fun buildItem(
        st: LoadedStaged, nameArg: String, rootArg: Int, barsArg: Int,
        loopStart: Int, loopEnd: Int, cutsArg: String, rateArg: Int, defaultRoot: Int, defaultBars: Int,
    ): BankItem {
        val w = st.wav
        val base = st.file.substringBeforeLast('.')
        val nm = Bank.cleanName(nameArg.ifBlank { base })
        val root = (if (rootArg < 0) defaultRoot else rootArg).let {
            if (it < 0) Bank.noteFromName(nm) else it
        }
        if (root !in 0..127) throw BankError("root note must be 0..127")
        val bars = if (barsArg < 0) defaultBars else barsArg
        if (bars !in 0..Bank.BARS_MAX) throw BankError("bars must be 0..${Bank.BARS_MAX}")
        val rate = if (rateArg == 0) null else {
            if (rateArg !in Bank.RATES.toList()) throw BankError("rate must be 0 (auto: ${Bank.AUTO.joinToString("/")}) or one of ${Bank.RATES.joinToString("/")}")
            rateArg
        }
        var loop: IntArray? = w.loop?.let {
            intArrayOf(it[0].coerceAtLeast(0), it[1].coerceAtMost(w.x.size))
        }?.takeIf { it[0] < it[1] }
        if (loopStart >= 0 || loopEnd >= 0) {
            if (loopStart < 0 || loopEnd < 0) throw BankError("loopStart and loopEnd must both be given (or both -1 for none/WAV loop)")
            if (loopStart < 0 || loopEnd > w.x.size || loopStart >= loopEnd) throw BankError("loop $loopStart..$loopEnd is not a valid range in ${w.x.size} source samples")
            loop = intArrayOf(loopStart, loopEnd)
        }
        val cuts = parseCuts(cutsArg)
        return Bank.newItem(nm, w.x, w.rate, loop, root, bars, rate, cuts)
    }

    private fun entriesJson(items: List<BankItem>): List<JsonObject> = items.map { it0 ->
        buildJsonObject {
            put("name", it0.name)
            put("factory", Bank.isFactory(it0))
            put("wavetable", Bank.isWt(it0))
            put("rate", it0.rate)
            put("n", if (it0.adpcm.isNotEmpty()) it0.n else it0.samples?.size)
            put("root", it0.root)
            put("bars", it0.bars)
            val lp = it0.loop
            if (lp != null) put("loop", "${lp[0]}..${lp[1]}")
            put("slices", it0.cuts?.size ?: 0)
        }
    }

    private fun resolveSlot(items: List<BankItem>, slot: Int, name: String): Int {
        if (slot >= 0) {
            if (slot >= items.size) throw BankError("slot $slot is out of range (bank has ${items.size} slots, 0..${items.size - 1})")
            return slot
        }
        val q = name.trim().lowercase()
        if (q.isEmpty()) throw BankError("give slot (0..${items.size - 1}) or name of the slot")
        val exact = items.indices.filter { items[it].name.lowercase() == q }
        if (exact.size == 1) return exact[0]
        if (exact.isEmpty()) {
            val part = items.indices.filter { items[it].name.lowercase().contains(q) }
            if (part.size == 1) return part[0]
            if (part.size > 1) throw BankError("name '$name' matches several slots: ${part.joinToString { "${it}:${items[it].name}" }}")
        }
        throw BankError("no slot named '$name'; slots: ${items.indices.joinToString { "$it:${items[it].name}" }}")
    }

    private suspend fun readBase(): Base {
        val r = client.readBank()
        val h = r.header
        return Base(r.items, h?.count ?: 0, h?.crc ?: 0L, r.dataLen)
    }

    /** Cheap current-bank identity (count / header.crc / dataLen) without reading the audio data. */
    internal suspend fun currentBaseInfo(): Triple<Int, Long, Int> {
        val s = client.sinfo()
        if (s.count == 0) return Triple(0, 0L, 0)
        val hdrBytes = client.readBytes(0, Bank.HDR_USED)
        val h = Bank.parseHeader(hdrBytes) ?: throw BankProtocolError("банк: заголовок не распознан")
        return Triple(h.count, h.crc, h.dataLen)
    }

    internal fun mkPlan(op: String, target: String, candidate: List<BankItem>, rate: Int?, warn0: List<String>, base: Base): Plan {
        val built = try {
            Bank.build(candidate, rate)
        } catch (e: Bank.TooLong) {
            throw BankError(e.message ?: "too long")
        } catch (e: Bank.BankError) {
            throw BankError(e.message ?: "invalid bank")
        }
        val hdr = Bank.parseHeader(built.img.copyOfRange(0, Bank.BANK_HDR)) ?: throw BankError("internal: built header unreadable")
        val dataLen = built.img.size - Bank.BANK_HDR
        val own = candidate.count { !Bank.isFactory(it) }
        val warnings = ArrayList<String>()
        warnings.add("загрузка пересобирает банк целиком: стирает все слоты и заливает новый банк; обрыв/выключение в процессе может оставить банк невалидным или пустым")
        warnings.addAll(warn0)
        val id = "plan_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val p = Plan(
            id = id, op = op, target = target, image = built.img, chosenRate = built.chose,
            count = hdr.count, own = own, factory = hdr.count - own, dataLen = dataLen,
            freeBytes = Bank.freeBytes(dataLen), crc = hdr.crc,
            entries = candidate.map { it.name }, warnings = warnings,
            baseCount = base.count, baseCrc = base.crc, baseLen = base.dataLen,
            created = System.currentTimeMillis(),
        )
        store.put(p)
        return p
    }

    internal fun planJson(p: Plan, message: String): String = buildJsonObject {
        put("planned", true)
        put("plan_id", p.id)
        put("operation", p.op)
        put("target", p.target)
        put("message", message)
        put("chosen_rate", p.chosenRate)
        put("samples", p.count)
        put("user_samples", p.own)
        put("factory_samples", p.factory)
        put("data_bytes", p.dataLen)
        put("free_bytes", p.freeBytes)
        put("crc32", p.crc)
        put("entries", buildJsonArray { for (n in p.entries) add(kotlinx.serialization.json.JsonPrimitive(n)) })
        put("warnings", buildJsonArray { for (w in p.warnings) add(kotlinx.serialization.json.JsonPrimitive(w)) })
        put("write_required", "call fm1_bank_commit with this plan_id and confirm=true ONLY after the user explicitly agrees")
    }.toString()

    suspend fun planAdd(file: String, name: String, root: Int, bars: Int, loopStart: Int, loopEnd: Int, cuts: String, rate: Int): String {
        val st = staged(file)
        val base = readBase()
        val items = base.items.toMutableList()
        val item = buildItem(st, name, root, bars, loopStart, loopEnd, cuts, rate, -1, 0)
        items.add(item)
        val warns = ArrayList<String>()
        if (rate == 0 && st.wav.rate != 22050) warns.add("источник ${st.wav.rate} Hz: нужный rate выберет build (AUTO 22050→16000→11025)")
        if (Bank.isFactory(item)) throw BankError("new sample cannot be a factory slot")
        val p = mkPlan("add", st.file, items, if (rate == 0) null else rate, warns, base)
        return planJson(p, "План добавления готов. На устройство ничего не записано. Спросите пользователя и вызывайте fm1_bank_commit(plan_id, confirm=true) только с его согласия.")
    }

    /**
     * Builds ONE plan that adds a whole pack of staged WAVs on top of the current bank (existing
     * slots are preserved; nothing is written to the device until commit(planId, confirm=true)).
     * Throws [BankError] honestly when the device is unreachable, a staged WAV is invalid, the
     * 32 user-slot limit is exceeded or the pack does not fit the 202752-byte bank.
     */
    suspend fun planAddPack(files: List<String>, names: List<String> = emptyList(), rate: Int = 0): BankPackPlan {
        if (files.isEmpty()) throw BankError("список файлов пака пуст: сначала сгенерируйте пак")
        val base = readBase()
        val items = base.items.toMutableList()
        val existing = items.map { it.name }
        val warns = ArrayList<String>()
        for ((i, f) in files.withIndex()) {
            val st = staged(f)
            val item = buildItem(st, names.getOrElse(i) { "" }, -1, 0, -1, -1, "", rate, -1, 0)
            if (Bank.isFactory(item)) throw BankError("новый сэмпл не может быть factory-слотом")
            if (rate == 0 && st.wav.rate != 22050) warns.add("источник ${st.wav.rate} Hz: нужный rate выберет build (AUTO 22050→16000→11025)")
            items.add(item)
        }
        val p = mkPlan("add_pack", "${files.size} files", items, if (rate == 0) null else rate, warns, base)
        val msg = "План добавления пака готов (${files.size} сэмплов, существующие слоты сохраняются; банк пересобирается целиком). " +
            "На устройство ничего не записано; fm1_bank_commit(plan_id, confirm=true) только с согласия пользователя."
        return BankPackPlan(
            planId = p.id, json = planJson(p, msg), operation = p.op, target = p.target,
            samples = p.count, userSamples = p.own, factorySamples = p.factory,
            dataBytes = p.dataLen, freeBytes = p.freeBytes, chosenRate = p.chosenRate,
            entries = p.entries, existingEntries = existing, warnings = p.warnings,
        )
    }

    suspend fun planRemove(slot: Int, name: String): String {
        val base = readBase()
        val items = base.items.toMutableList()
        if (items.isEmpty()) throw BankError("банк пуст: удалять нечего")
        val idx = resolveSlot(items, slot, name)
        val old = items.removeAt(idx)
        val warns = ArrayList<String>()
        if (Bank.isFactory(old)) warns.add("удаляется factory-слот '${old.name}': его нельзя восстановить из банка (только перепрошивка/пересборка с эталона)")
        val p = mkPlan("remove", "${idx}:${old.name}", items, null, warns, base)
        return planJson(p, "План удаления готов. На устройство ничего не записано. Спросите пользователя и вызывайте fm1_bank_commit(plan_id, confirm=true) только с его согласия.")
    }

    suspend fun planReplace(slot: Int, name: String, file: String, newName: String, root: Int, bars: Int, loopStart: Int, loopEnd: Int, cuts: String, rate: Int, allowFactoryReplace: Boolean = false): String {
        val st = staged(file)
        val base = readBase()
        val items = base.items.toMutableList()
        if (items.isEmpty()) throw BankError("банк пуст: заменять нечего (используйте fm1_bank_plan_add_sample)")
        val idx = resolveSlot(items, slot, name)
        val old = items[idx]
        if (Bank.isWt(old)) throw BankError("слот $idx — wavetable (флаги 0x02); замена wavetable не поддерживается, выберите обычный сэмпл")
        if (Bank.isFactory(old) && !allowFactoryReplace)
            throw BankError("слот $idx — factory-слот '${old.name}': его замена безвозвратно теряет factory-сэмпл. Если пользователь сознательно согласен, передайте allow_factory_replace=true")
        val item = buildItem(
            st, newName.ifBlank { old.name }, root, bars, loopStart, loopEnd, cuts, rate,
            defaultRoot = old.root, defaultBars = old.bars,
        )
        items[idx] = item
        val warns = ArrayList<String>()
        if (Bank.isFactory(old) && allowFactoryReplace) warns.add("заменяется factory-слот '${old.name}': безвозвратно теряется factory-сэмпл (восстановление только перепрошивкой/пересборкой с эталона)")
        if (old.cuts != null && old.cuts.isNotEmpty()) warns.add("срезы (slices) заменяемого слота '${old.name}' не переносятся; задайте cuts='...' если нужны")
        if (old.loop != null && loopStart < 0 && loopEnd < 0 && st.wav.loop == null) warns.add("loop старого слота не перенесён (у нового WAV нет smpl-loop; задайте loopStart/loopEnd)")
        val p = mkPlan("replace", "${idx}:${old.name}", items, if (rate == 0) null else rate, warns, base)
        return planJson(p, "План замены готов. На устройство ничего не записано. Спросите пользователя и вызывайте fm1_bank_commit(plan_id, confirm=true) только с его согласия.")
    }

    /**
     * Builds a one-time plan from an edited [BankDraft] (see [BankDraftEditor]). Returns the plan with
     * the slot diff and warnings; nothing is written until [commit] with confirm=true.
     */
    suspend fun planFromDraft(draft: BankDraft, message: String? = null): BankDraftPlan =
        BankDraftEditor(this).planFromDraft(draft, message)

    suspend fun commit(planId: String, confirm: Boolean): String {
        if (planId.isBlank()) return commitError("plan_id is required; build a plan first (fm1_bank_plan_add/remove/replace_sample)")
        if (!confirm) {
            return buildJsonObject {
                put("committed", false)
                put("confirm_required", true)
                put("plan_id", planId)
                put("message", "confirm=false: загрузка НЕ начата. Спросите пользователя и передайте confirm=true только после его явного согласия; банк пересобирается целиком и обрыв может его испортить.")
            }.toString()
        }
        val plan = store.get(planId) ?: return commitError("plan_id '$planId' не найден или уже использован (plan_id одноразовый); постройте план заново")
        return store.commitMutex.withLock {
            if (store.get(planId) == null)
                return@withLock commitError("plan_id '$planId' не найден или уже использован (plan_id одноразовый); постройте план заново")
            val info = try { client.info() } catch (e: Throwable) {
                return@withLock commitError("bank INFO failed: ${e.message}; устройство не изменялось")
            }
            if (info.isCard) return@withLock commitError("LOOM-8 SD: загрузка сэмпл-банка по USB-MIDI не поддерживается (банк на SD-карте) — устройство не изменялось")
            // Base guard: re-read the current bank identity and refuse to overwrite a bank that changed since the plan
            // was built (e.g. another plan was committed, or samples were changed on the device). Never erase/write here.
            val curBase = try { currentBaseInfo() } catch (e: Throwable) {
                return@withLock commitError(
                    "не удалось перечитать банк перед записью: ${e.message}; устройство не изменялось",
                    planId = plan.id, stage = "stale",
                )
            }
            if (curBase.first != plan.baseCount || curBase.second != plan.baseCrc || curBase.third != plan.baseLen) {
                return@withLock commitError(
                    "банк на FM-1 изменился с момента построения плана — постройте план заново " +
                        "(база плана: ${plan.baseCount} слотов, crc 0x${plan.baseCrc.toString(16)}, ${plan.baseLen} B; " +
                        "сейчас на FM-1: ${curBase.first} слотов, crc 0x${curBase.second.toString(16)}, ${curBase.third} B); " +
                        "устройство не изменялось",
                    planId = plan.id, stage = "stale",
                )
            }
            val expectedHdr = Bank.parseHeader(plan.image.copyOfRange(0, Bank.BANK_HDR))
            // The firmware writes only the header up to its entries (samples.c sb_end: SMP_ENT0 + count*SMP_ENT);
            // bytes past them are 0xFF/old flash bytes there and are never read, so a byte-for-byte compare of the
            // whole 2 KiB header would fail on a real device even when the bank is valid.
            val hdrUsed = Bank.ENT0 + plan.count * Bank.ENT
            device.setBankBusy(true)
            var actual: String? = null
            var readbackError: String? = null
            try {
                try {
                    client.sendBank(plan.image, plan.id) { _ -> }
                    // The upload sequence completed: the plan is spent (single-use), remove it from the shared store.
                    store.remove(plan.id)
                } catch (e: Throwable) {
                    device.bankProgress(plan.id, "failed", 0, 0)
                    return@withLock commitError(
                        "загрузка банка оборвалась/отклонена: ${e.message}. ВАЖНО: банк на FM-1 мог остаться невалидным или пустым — не выключайте питание и повторите загрузку целиком.",
                        planId = plan.id, stage = "failed",
                    )
                }
                device.bankProgress(plan.id, "readback", 0, 0)
                try {
                    val r = client.readBank()
                    actual = if (r.header == null) "empty" else buildJsonObject {
                        put("samples", r.header.count)
                        put("data_bytes", r.dataLen)
                        put("free_bytes", Bank.freeBytes(r.dataLen))
                        put("crc32", r.header.crc)
                        put("entries", buildJsonArray { for (item in r.items) add(kotlinx.serialization.json.JsonPrimitive(item.name)) })
                    }.toString()
                    // Compare the whole written bank, not only counts: header CRC, every header entry (name/flags/
                    // rate/length/offsets/loop/bars/slices), data length and the exact image bytes.
                    readbackError = when {
                        r.header == null -> "readback mismatch: после записи банк пуст (ожидалось ${plan.count} сэмплов)"
                        r.header.count != plan.count -> "readback mismatch: число сэмплов ${r.header.count} вместо ${plan.count}"
                        r.header.crc != plan.crc -> "readback mismatch: header.crc 0x${r.header.crc.toString(16)} вместо 0x${plan.crc.toString(16)}"
                        r.dataLen != plan.dataLen -> "readback mismatch: размер данных ${r.dataLen} B вместо ${plan.dataLen} B"
                        expectedHdr == null || r.header.entries != expectedHdr.entries ->
                            "readback mismatch: header.entries не совпадают с записанным образом (${r.items.joinToString { it.name }} вместо ${plan.entries})"
                        r.image == null || r.image.size != plan.image.size ||
                            plan.image.indices.any { i ->
                                (i < hdrUsed || i >= Bank.BANK_HDR) && r.image[i] != plan.image[i]
                            } ->
                            "readback mismatch: содержимое банка побайтно не совпало с записанным образом (данные и заголовок до конца записей)"
                        else -> null
                    }
                } catch (e: Throwable) {
                    readbackError = "перечитать банк после записи не удалось: ${e.message}"
                }
            } finally {
                device.setBankBusy(false)
            }
            device.bankProgress(plan.id, "done", 1, 1)
            buildJsonObject {
                put("ok", readbackError == null)
                put("status", if (readbackError == null) "ok" else if (readbackError.startsWith("readback mismatch")) "readback_mismatch" else "readback_failed")
                put("committed", true)
                put("plan_id", plan.id)
                put("operation", plan.op)
                put("target", plan.target)
                put("chosen_rate", plan.chosenRate)
                put("written_samples", plan.count)
                put("written_data_bytes", plan.dataLen)
                actual?.let { put("actual", kotlinx.serialization.json.Json.parseToJsonElement(it)) }
                readbackError?.let {
                    put("error", it)
                    put("readback_warning", it)
                }
                put("message", if (readbackError == null) "банк записан и перечитан: состояние совпадает с планом" else "банк записан, но проверка после записи НЕ прошла: $readbackError")
            }.toString()
        }
    }

    private fun commitError(message: String, planId: String = "", stage: String = ""): String = buildJsonObject {
        put("committed", false)
        put("error", message)
        if (planId.isNotEmpty()) put("plan_id", planId)
        if (stage.isNotEmpty()) put("stage", stage)
        put("device_bank_warning", "если загрузка уже началась, банк мог остаться невалидным/пустым: не выключайте FM-1, повторите загрузку")
    }.toString()

    fun abort(planId: String): String {
        val removed = store.abort(planId)
        return buildJsonObject {
            put("aborted", true)
            put("cleared_plans", removed)
            put("message", "незавершённых планов очищено: $removed; активная USB-загрузка (если идёт) не прерывается этим вызовом — дождитесь её результата")
        }.toString()
    }

    companion object {
        /** Maximum staged WAV file size (checked before readBytes). */
        const val MAX_FILE_BYTES = 64L * 1024 * 1024
        /** Maximum total size of all staged files in the inbox. */
        const val MAX_INBOX_TOTAL_BYTES = 256L * 1024 * 1024
        /** Maximum decoded PCM length in frames (8M frames: ~6 min at 22050 Hz, ~64 MB mono double array). */
        const val MAX_DECODED_FRAMES = 8_000_000
    }
}

// ---- tool args ----

@Serializable
data class Fm1BankPlanAddArgs(
    @property:LLMDescription("Staged file name from fm1_bank_list_staged (plain name in samples-inbox, WAV only)")
    val file: String,
    @property:LLMDescription("Optional sample name (max 11 chars after clean-up); default from file name")
    val name: String = "",
    @property:LLMDescription("Root note 0..127; -1 = auto from name or C4 (60)")
    val root: Int = -1,
    @property:LLMDescription("Bars 0..16 shown by the loop; 0 = none")
    val bars: Int = 0,
    @property:LLMDescription("Loop start in source WAV samples; -1 = use WAV smpl loop or none")
    val loopStart: Int = -1,
    @property:LLMDescription("Loop end (exclusive) in source WAV samples; -1 = use WAV smpl loop or none")
    val loopEnd: Int = -1,
    @property:LLMDescription("Optional comma-separated slice start points as 16-bit fractions 0..65535 (first must be 0); empty = no slices")
    val cuts: String = "",
    @property:LLMDescription("Sample rate: 0 = auto (AUTO 22050→16000→11025), or 11025/16000/22050/32000")
    val rate: Int = 0,
) : ToolArgs

@Serializable
data class Fm1BankPlanRemoveArgs(
    @property:LLMDescription("Slot number from fm1_bank_read (0..count-1); -1 to resolve by name")
    val slot: Int = -1,
    @property:LLMDescription("Slot name (case-insensitive) when slot=-1; never guess — read fm1_bank_read first")
    val name: String = "",
) : ToolArgs

@Serializable
data class Fm1BankPlanReplaceArgs(
    @property:LLMDescription("Slot number to replace; -1 to resolve by name")
    val slot: Int = -1,
    @property:LLMDescription("Name of the existing slot when slot=-1 (case-insensitive)")
    val name: String = "",
    @property:LLMDescription("Staged WAV file name from fm1_bank_list_staged")
    val file: String,
    @property:LLMDescription("Optional new sample name; empty = keep old name")
    val newName: String = "",
    @property:LLMDescription("Root note 0..127; -1 = keep old slot root")
    val root: Int = -1,
    @property:LLMDescription("Bars 0..16; -1 = keep old slot bars")
    val bars: Int = -1,
    @property:LLMDescription("Loop start in source WAV samples; -1 = WAV smpl loop or none")
    val loopStart: Int = -1,
    @property:LLMDescription("Loop end (exclusive) in source WAV samples; -1 = WAV smpl loop or none")
    val loopEnd: Int = -1,
    @property:LLMDescription("Comma-separated slice start points 0..65535; empty = no slices")
    val cuts: String = "",
    @property:LLMDescription("Sample rate: 0 = auto, or 11025/16000/22050/32000")
    val rate: Int = 0,
    @property:LLMDescription("Must stay false unless the user explicitly agrees to permanently lose a factory sample; replacing a factory slot is refused otherwise")
    val allowFactoryReplace: Boolean = false,
) : ToolArgs

@Serializable
data class Fm1BankCommitArgs(
    @property:LLMDescription("One-time plan_id returned by fm1_bank_plan_*")
    val planId: String,
    @property:LLMDescription("MUST be true only after the user explicitly agreed to overwrite the whole bank; false refuses to write")
    val confirm: Boolean = false,
) : ToolArgs

@Serializable
data class Fm1BankAbortArgs(
    @property:LLMDescription("plan_id to drop; empty = drop all pending plans")
    val planId: String = "",
) : ToolArgs

// ---- tools ----

@LLMDescription(
    "Reads LOOM-8 sample-bank metadata over USB-MIDI (F0 7D 46 4C): device name/type (LOOM-8 stock/Control, LOOM-8 SD), " +
        "bank count, size/used KB and slot names/rates/lengths. Read-only, nothing is written. On x0x returns 'сэмпл-банк недоступен: …'."
)
class Fm1BankInfoTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_bank_info", "Read sample-bank metadata (INFO + SINFO).") {
    override suspend fun run(): String = set.bank.withBankSession {
        val info = try { set.bank.client.info() } catch (e: Throwable) { return@withBankSession "error: ${e.message}" }
        val s = try { set.bank.client.sinfo() } catch (e: Throwable) {
            return@withBankSession buildJsonObject {
                put("device", info.name); put("card", info.isCard); put("error", e.message)
            }.toString()
        }
        buildJsonObject {
            put("device", info.name)
            put("card", info.isCard)
            put("writes_supported", !info.isCard)
            put("version", s.version)
            put("size_kb", s.sizeKb)
            put("used_kb", s.usedKb)
            put("samples", s.count)
            put("free_bytes_approx", Bank.freeBytes(s.usedKb * 1024))
            put("entries", buildJsonArray {
                for (e in s.entries) add(buildJsonObject {
                    put("name", e.name); put("rate", e.rate); put("n", e.n)
                })
            })
        }.toString()
    }
}

@LLMDescription(
    "Reads the complete LOOM-8 sample bank over USB-MIDI (SINFO + READ with CRC check) and returns slots: names, flags " +
        "(factory/user/wavetable), rate, length, root, bars, loop, slices, encoded data sizes and exact free bytes. Read-only."
)
class Fm1BankReadTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_bank_read", "Read the whole sample bank and list slots.") {
    override suspend fun run(): String = set.bank.withBankSession {
        val r = try { set.bank.client.readBank() } catch (e: Throwable) { return@withBankSession "error: ${e.message}" }
        val h = r.header
        if (h == null) return@withBankSession buildJsonObject { put("empty", true); put("samples", 0); put("message", "банк пуст (нет сэмплов)") }.toString()
        buildJsonObject {
            put("version", h.ver)
            put("samples", h.count)
            put("data_bytes", r.dataLen)
            put("free_bytes", Bank.freeBytes(r.dataLen))
            put("crc32", h.crc)
            put("slots", buildJsonArray {
                for (idx in r.items.indices) {
                    val item = r.items[idx]
                    add(buildJsonObject {
                        put("slot", idx)
                        put("name", item.name)
                        put("factory", Bank.isFactory(item))
                        put("wavetable", Bank.isWt(item))
                        put("rate", item.rate)
                        put("n", item.n)
                        put("root", item.root)
                        put("bars", item.bars)
                        val lp = item.loop
                        if (lp != null) put("loop", "${lp[0]}..${lp[1]}")
                        put("slices", item.cuts?.size ?: 0)
                        put("ck_bytes", item.ckb.size)
                        put("adpcm_bytes", item.adpcm.size)
                    })
                }
            })
        }.toString()
    }
}

@LLMDescription("Lists WAV files prepared in the app's Samples inbox with duration, sample rate, channels and bits. Tools only use these staged files; there is no file picker tool.")
class Fm1BankListStagedTool(set: AssistantToolSet) : AssistantNoArgTool(set, "fm1_bank_list_staged", "List staged WAV files in the Samples inbox.") {
    override suspend fun run(): String {
        val list = set.bank.stagedFiles()
        return buildJsonObject {
            put("inbox_configured", set.bank.inbox != null)
            put("count", list.size)
            put("files", buildJsonArray {
                for (f in list) add(buildJsonObject {
                    put("file", f.file); put("size_bytes", f.sizeBytes)
                    if (f.error == null && f.rate != null && f.frames != null) {
                        put("rate", f.rate); put("channels", f.channels); put("bits", f.bits)
                        put("frames", f.frames)
                        put("duration_s", (f.frames.toDouble() / f.rate).let { (it * 1000).toLong() / 1000.0 })
                        f.loop?.let { l -> put("wav_loop", "${l[0]}..${l[1]}") }
                    } else put("error", f.error ?: "unreadable")
                })
            })
        }.toString()
    }
}

@LLMDescription(
    "Builds (WITHOUT writing the device) a plan to add a staged WAV to the LOOM-8 bank at the best AUTO rate that fits, " +
        "checks bank limits (max 32 user + 13 factory = 45 slots, 202752 data bytes) and returns a one-time plan_id, " +
        "slot summary and warnings. Nothing is written until fm1_bank_commit(plan_id, confirm=true) after the user explicitly agrees."
)
class Fm1BankPlanAddTool(set: AssistantToolSet) : AssistantArgsTool<Fm1BankPlanAddArgs>(set) {
    override val argsSerializer: KSerializer<Fm1BankPlanAddArgs> = Fm1BankPlanAddArgs.serializer()
    override val name: String = "fm1_bank_plan_add_sample"
    override val description: String = "Plan adding a staged WAV to the sample bank (no device writes)."
    override fun summary(args: Fm1BankPlanAddArgs): String = "{\"file\":\"${args.file}\"}"
    override suspend fun run(args: Fm1BankPlanAddArgs): String = set.bank.withBankSession {
        try {
            set.bank.planAdd(args.file, args.name, args.root, args.bars, args.loopStart, args.loopEnd, args.cuts, args.rate)
        } catch (e: Throwable) { "error: ${e.message}" }
    }
}

@LLMDescription(
    "Builds (WITHOUT writing the device) a plan to remove one slot from the LOOM-8 bank by slot number or name, checks the " +
        "result fits and returns a one-time plan_id and summary. Requires commit(confirm=true) after explicit user agreement."
)
class Fm1BankPlanRemoveTool(set: AssistantToolSet) : AssistantArgsTool<Fm1BankPlanRemoveArgs>(set) {
    override val argsSerializer: KSerializer<Fm1BankPlanRemoveArgs> = Fm1BankPlanRemoveArgs.serializer()
    override val name: String = "fm1_bank_plan_remove_sample"
    override val description: String = "Plan removing a bank slot (no device writes)."
    override fun summary(args: Fm1BankPlanRemoveArgs): String = "{\"slot\":${args.slot}}"
    override suspend fun run(args: Fm1BankPlanRemoveArgs): String = set.bank.withBankSession {
        try {
            set.bank.planRemove(args.slot, args.name)
        } catch (e: Throwable) { "error: ${e.message}" }
    }
}

@LLMDescription(
    "Builds (WITHOUT writing the device) a plan to replace an existing LOOM-8 bank slot by a staged WAV, preserving its " +
        "position and (unless overridden) name/root/bars, and returns a one-time plan_id and summary with warnings. " +
        "Replacing a factory slot is refused unless allow_factory_replace=true (default false) and the user explicitly agrees " +
        "to permanently lose that factory sample. Nothing is written until fm1_bank_commit(plan_id, confirm=true) after the user explicitly agrees."
)
class Fm1BankPlanReplaceTool(set: AssistantToolSet) : AssistantArgsTool<Fm1BankPlanReplaceArgs>(set) {
    override val argsSerializer: KSerializer<Fm1BankPlanReplaceArgs> = Fm1BankPlanReplaceArgs.serializer()
    override val name: String = "fm1_bank_plan_replace_sample"
    override val description: String = "Plan replacing a bank slot with a staged WAV (no device writes)."
    override fun summary(args: Fm1BankPlanReplaceArgs): String = "{\"slot\":${args.slot},\"file\":\"${args.file}\"}"
    override suspend fun run(args: Fm1BankPlanReplaceArgs): String = set.bank.withBankSession {
        try {
            set.bank.planReplace(args.slot, args.name, args.file, args.newName, args.root, args.bars, args.loopStart, args.loopEnd, args.cuts, args.rate, args.allowFactoryReplace)
        } catch (e: Throwable) { "error: ${e.message}" }
    }
}

@LLMDescription(
    "Commits a bank plan: overwrites the LOOM-8 sample bank with the full rebuilt bank (BEGIN, WRITE pages, HDR parts, END), " +
        "then re-reads and verifies it. REQUIRES confirm=true AND a plan_id from fm1_bank_plan_*. NEVER set confirm=true on " +
        "your own: first show the user the plan and warnings, ask explicitly, and only commit with their consent. Upload " +
        "replaces the whole bank; an interruption can leave the bank invalid or empty. plan_id is single-use."
)
class Fm1BankCommitTool(set: AssistantToolSet) : AssistantArgsTool<Fm1BankCommitArgs>(set) {
    override val argsSerializer: KSerializer<Fm1BankCommitArgs> = Fm1BankCommitArgs.serializer()
    override val name: String = "fm1_bank_commit"
    override val description: String = "Commit a bank plan with explicit confirm=true and plan_id; verifies after upload."
    override fun summary(args: Fm1BankCommitArgs): String = "{\"plan_id\":\"${args.planId}\",\"confirm\":${args.confirm}}"
    override suspend fun run(args: Fm1BankCommitArgs): String = set.bank.withBankSession {
        try {
            set.bank.commit(args.planId, args.confirm)
        } catch (e: Throwable) { "error: ${e.message}" }
    }
}

@LLMDescription("Aborts/drops pending (uncommitted) bank plans, all or one plan_id. Does not cancel an upload that is already in progress.")
class Fm1BankAbortTool(set: AssistantToolSet) : AssistantArgsTool<Fm1BankAbortArgs>(set) {
    override val argsSerializer: KSerializer<Fm1BankAbortArgs> = Fm1BankAbortArgs.serializer()
    override val name: String = "fm1_bank_abort"
    override val description: String = "Drop pending bank plan(s); no device writes."
    override fun summary(args: Fm1BankAbortArgs): String = "{\"plan_id\":\"${args.planId}\"}"
    override suspend fun run(args: Fm1BankAbortArgs): String = set.bank.abort(args.planId)
}