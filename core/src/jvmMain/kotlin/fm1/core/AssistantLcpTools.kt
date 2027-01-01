package fm1.core

import ai.koog.agents.core.tools.SimpleTool
import ai.koog.agents.core.tools.ToolArgs
import ai.koog.agents.core.tools.annotations.LLMDescription
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * LOOM-8 Control (LCP v1) tools: state/menu mirror, parameters, scenes, patterns, steps, transport
 * and project/song flows through the mirrored SEL lists.
 *
 * All tools call [AssistantDevice.lcpCommand]/[lcpAwait] and never fake an unsupported operation:
 * on a stock LOOM-8/x0x (or without Control firmware) they return [LCP_UNAVAILABLE]; commands the
 * firmware does not implement (0x05/0x06/0x12, SONG_STATE, PLAY SONG from a non-zero slot, project
 * deletion) are rejected with an honest message. Project save/load never confirms a destructive
 * ask unless the caller passed the matching allow_* flag. Every call counts against the same
 * 250-operation per-turn budget as the base tools (see [AssistantToolSet.track]).
 */
internal object LcpH {
    fun unavailable(): String = "$LCP_UNAVAILABLE."

    /**
     * Structured answer for `fm1_lcp_status` when LCP is not available: never a bare sentence, so the
     * model can tell stock LOOM-8 (no HELLO_REPLY) from x0x/unconnected and stop retrying LCP.
     */
    fun unavailableJson(snap: DeviceSnapshot): String {
        val reason = when {
            !snap.connected -> "not_connected"
            snap.firmware == Fm1Firmware.X0X.id -> "x0x_firmware"
            snap.firmware != Fm1Firmware.LOOM8.id -> "not_loom8"
            snap.lcp -> "state_unavailable"
            snap.lcpReason.isNullOrBlank() -> "no_hello_reply"
            else -> snap.lcpReason!!
        }
        val detail = when (reason) {
            "not_connected" -> "FM-1 не подключён: вызови fm1_connect."
            "x0x_firmware" -> "прошивка x0x не поддерживает LCP: доступны только ноты и start/stop."
            "not_loom8" -> "подключена не LOOM-8: LCP есть только в LOOM-8 Control."
            "send_failed" -> "не удалось отправить LCP HELLO по USB-MIDI; проверь подключение и повтори fm1_connect."
            "state_unavailable" -> "LCP HELLO был получен, но состояние ещё не пришло; вызови fm1_lcp_get_state."
            else -> "на LCP HELLO не пришло HELLO_REPLY за $LCP_HELLO_TIMEOUT_MS мс: это стоковая LOOM-8 без Control " +
                "(кнопки/SR работают, шаги/темп/паттерны по LCP недоступны). Установи/перешей LOOM-8 Control (0.47)."
        }
        return buildJsonObject {
            put("available", false)
            put("reason", reason)
            put("text", "$LCP_UNAVAILABLE.")
            put("detail", detail)
            put("name", snap.name)
            put("firmware", snap.firmware)
            put("version", snap.version)
            put("source", snap.source)
            put("lcp", snap.lcp)
            put("helloReply", false)
            put("helloTimeoutMs", LCP_HELLO_TIMEOUT_MS.toInt())
            put("next", "не вызывай LCP-инструменты повторно в этом ходе; сообщи пользователю, что нужна LOOM-8 Control (0.47), " +
                "и используй только базовые средства (fm1_button, fm1_turn, fm1_note, fm1_play, fm1_stop, fm1_status).")
        }.toString()
    }

    fun ackError(res: LcpCommandResult, allowPart: Boolean = false): String? {
        res.error?.let { return it }
        if (res.timeout) return "timeout: no LCP reply from the FM-1"
        val a = res.ack ?: return if (res.ok) null else "no ACK from the FM-1"
        if (a.status == Lcp.ERR_OK) return null
        if (allowPart && a.status == Lcp.ERR_PART) return null
        return "LCP error ${Lcp.errName(a.status)} (status ${a.status}) for cmd 0x${hex(a.cmd)}"
    }

    fun ackSuffix(res: LcpCommandResult, allowPart: Boolean = false): String {
        val a = res.ack ?: return ""
        return if (allowPart && a.status == Lcp.ERR_PART) " [PART: pasted, some locks left out]" else ""
    }

    fun hex(v: Int): String = v.toString(16).uppercase().padStart(2, '0')

    fun norm(s: String): String = s.lowercase().replace('ё', 'е').replace('_', ' ').trim()

    fun rowTypeName(t: Int): String = when (t and 0x07) {
        Lcp.MR_NOTE -> "NOTE"
        Lcp.MR_HEAD -> "HEAD"
        Lcp.MR_ACTION -> "ACTION"
        Lcp.MR_MENU -> "MENU"
        Lcp.MR_VALUE -> "VALUE"
        Lcp.MR_CHOICE -> "CHOICE"
        else -> "?"
    }

    fun transportName(mode: Int): String = when (mode) {
        0 -> "stop"
        1 -> "play"
        2 -> "continue"
        else -> "mode $mode"
    }

    fun fwVersion(hello: LcpReply.HelloReply?): String =
        if (hello == null) "?" else "${hello.fwMajor}.${hello.fwMinor.toString().padStart(2, '0')}"

    fun statusJson(s: LcpState): String = buildJsonObject {
        put("available", s.available)
        put("firmware", fwVersion(s.hello))
        put("caps", s.hello?.caps ?: 0)
        put("rev", s.rev)
        put("projGen", s.projGen)
        put("projSlot", s.projSlot)
        put("ntrk", s.hello?.ntrk ?: 0)
        put("nscene", s.hello?.nscene ?: 0)
        put("snapshotInProgress", s.snapshot?.inProgress == true)
        put("busyReplies", s.pending.size)
        s.selected?.let { sel ->
            putJsonObject("selected") {
                put("uiTrk", sel.uiTrk); put("instTrk", sel.instTrk); put("dsound", sel.dsound); put("r2Page", sel.r2Page)
            }
        }
        s.transport?.let { t ->
            putJsonObject("transport") {
                put("play", t.play); put("rec", t.rec); put("rmode", t.rmode); put("songOn", t.songOn)
                put("bpm", t.bpmX10 / 10.0)
            }
        }
        s.scene?.let { sc ->
            putJsonObject("scene") {
                put("active", sc.active); put("cued", if (sc.cued == Lcp.NONE_7) null else sc.cued)
                put("policy", sc.policy); put("page", sc.page); put("usedMask", s.sceneMask)
            }
        }
        putJsonArray("usedScenes") { for (i in 0 until 32) if ((s.sceneMask shr i) and 1 == 1) add(i) }
        s.patterns?.let { p ->
            putJsonObject("patterns") {
                putJsonArray("pat") { p.pat.forEach { add(it) } }
                putJsonArray("cued") { p.cued.forEach { add(if (it == Lcp.NONE_7) -1 else it) } }
                putJsonArray("usedTracks") { for (t in 0 until 8) if (p.usedMask and usedBits(t) != 0L) add(t) }
            }
        }
        s.auxPatterns?.let { p ->
            putJsonObject("auxPatterns") {
                putJsonArray("pat") { p.pat.forEach { add(if (it == Lcp.NONE_7) -1 else it) } }
                putJsonArray("cued") { p.cued.forEach { add(if (it == Lcp.NONE_7) -1 else it) } }
                put("usedMask", p.usedMask)
            }
        }
        putJsonArray("tracks") {
            for (t in s.tracks.keys.sorted()) {
                val ti = s.tracks[t] ?: continue
                addJsonObject {
                    put("trk", ti.trk); put("name", ti.name); put("eng", ti.eng); put("ch", ti.ch)
                    put("drug", ti.kit0 != Lcp.NONE_7); put("kslot", if (ti.kslot == Lcp.NONE_7) null else ti.kslot)
                }
            }
        }
        putJsonArray("params") {
            val inst = s.currentInstTrk()
            for (pid in 0..Lcp.P_ENGINE) {
                val p = s.param(inst, pid) ?: continue
                addJsonObject {
                    put("pid", p.pid); put("name", p.name); put("val", p.value); put("hi", p.hi)
                    put("lo", p.lo); put("text", p.text); put("flags", p.flags)
                    if (p.live != null) put("live", p.live)
                }
            }
        }
        menuJsonInto(this, s.menu)
        s.playhead?.let { ph ->
            putJsonObject("playhead") { put("trk", ph.trk); put("stopped", ph.stopped) }
        }
    }.toString()

    private fun usedBits(t: Int): Long = 0xFFL shl (t * 8)

    fun menuJsonInto(o: kotlinx.serialization.json.JsonObjectBuilder, m: LcpMenuState) {
        val menu = m.menu
        if (menu == null || !menu.open) {
            o.put("menu", false)
            if (m.ask) o.put("askOpen", true)
            return
        }
        o.putJsonObject("menu") {
            put("flags", menu.flags); put("ask", menu.ask); put("files", menu.files)
            put("gen", menu.gen); put("depth", menu.depth); put("n", menu.n); put("sel", menu.sel)
            put("first", menu.first); put("total", menu.total); put("title", menu.title)
            put("rowsComplete", m.rowsComplete)
            putJsonArray("rows") {
                for (i in 0 until menu.n) {
                    val r = m.row(i)
                    if (r == null) {
                        addJsonObject { put("row", i); put("missing", true) }
                    } else {
                        addJsonObject {
                            put("row", r.row); put("type", rowTypeName(r.type)); put("typeRaw", r.type)
                            put("name", r.name); put("value", r.value)
                            if (r.off) put("off", true)
                            if (r.opens) put("opens", true)
                            if (r.list) put("list", true)
                            if (r.amount) put("amount", true)
                        }
                    }
                }
            }
            m.opts?.let { op ->
                putJsonObject("opts") {
                    put("row", op.row); put("n", op.n); put("cur", if (op.cur == Lcp.NONE_7) null else op.cur)
                    put("from", op.from); put("count", op.count); put("complete", op.complete)
                    put("amount", op.amount)
                    putJsonArray("names") { op.names.forEach { add(it) } }
                    if (op.hi != null) put("hi", op.hi)
                    if (op.valCur != null) put("val", op.valCur)
                }
            }
        }
    }

    fun menuText(s: LcpState): String = buildJsonObject {
        menuJsonInto(this, s.menu)
    }.toString()

    fun optsText(op: LcpReply.MenuOpts?): String {
        if (op == null) return "no options (MENU_OPTS not received)"
        return buildJsonObject {
            put("gen", op.gen); put("row", op.row); put("n", op.n); put("from", op.from); put("count", op.count)
            put("complete", op.complete); put("amount", op.amount)
            put("cur", if (op.cur == Lcp.NONE_7) null else op.cur)
            putJsonArray("names") { op.names.forEach { add(it) } }
            if (op.hi != null) put("hi", op.hi)
            if (op.valCur != null) put("val", op.valCur)
        }.toString()
    }

    fun describeRows(m: LcpState): String {
        val menu = m.menu.menu ?: return "no menu"
        return buildString {
            append("menu gen=${menu.gen} title=\"${menu.title}\" n=${menu.n} sel=${menu.sel}")
            for (i in 0 until menu.n) {
                val r = m.menu.row(i) ?: continue
                append("\n  [${r.row}] ${rowTypeName(r.type)} \"${r.name}\" = \"${r.value}\"")
                if (r.off) append(" (off)")
            }
        }
    }
}

// ---- small shared base for LCP tools ----

abstract class LcpNoArgTool(
    set: AssistantToolSet,
    name: String,
    description: String,
) : AssistantNoArgTool(set, name, description) {
    suspend fun state(): LcpState = set.device.lcpState()
}

abstract class LcpArgsTool<T : ToolArgs>(set: AssistantToolSet) : AssistantArgsTool<T>(set)

// ---- status / get_state / menu ----

@LLMDescription(
    "Reads the cached LCP state of a LOOM-8 Control unit: available, firmware/caps, project gen/slot, selected track/page, " +
        "transport (play/rec/song/bpm), scenes, patterns, track names, current params and the mirrored SEL menu. " +
        "If LCP is unavailable it returns structured JSON {available:false, reason, detail, name, version, source, helloTimeoutMs} " +
        "(stock LOOM-8 without Control, x0x, or not connected); do NOT call LCP tools again after available:false."
)
class Fm1LcpStatusTool(set: AssistantToolSet) : LcpNoArgTool(set, "fm1_lcp_status", "Read cached LCP state (LOOM-8 Control) or a structured unavailable reason.") {
    override suspend fun run(): String {
        val s = state()
        if (!s.available) return LcpH.unavailableJson(set.device.snapshot())
        return LcpH.statusJson(s)
    }
}

@LLMDescription("Requests a fresh full LCP snapshot (GET_STATE 0x7F), waits for the STATE_BOUNDARY end and returns the merged state. Use when state may be stale or after project load.")
class Fm1LcpGetStateTool(set: AssistantToolSet) : LcpNoArgTool(set, "fm1_lcp_get_state", "Request a fresh full LCP snapshot and return it.") {
    override suspend fun run(): String {
        val before = state()
        if (!before.available) return LcpH.unavailable()
        val res = set.device.lcpCommand(Lcp.CMD_GET_STATE, LcpCmd.getState(0x7F), 2500)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(2500) { it.snapshot?.inProgress == false && it.pending.isEmpty() && it.lastUpdate >= before.lastUpdate } ?: state()
        return LcpH.statusJson(after)
    }
}

@LLMDescription("Reads the mirrored SEL menu/list (or the open yes/no question): title, gen, row count, selection, rows with type/name/value and any MENU_OPTS. Does not send anything.")
class Fm1LcpMenuTool(set: AssistantToolSet) : LcpNoArgTool(set, "fm1_lcp_menu", "Read the mirrored SEL menu / question.") {
    override suspend fun run(): String {
        val s = state()
        if (!s.available) return LcpH.unavailable()
        if (s.menu.menu?.open != true) return "no menu open"
        return LcpH.menuText(s)
    }
}

@Serializable
data class Fm1LcpMenuActionArgs(
    @property:LLMDescription("Menu generation from the live fm1_lcp_menu / fm1_lcp_status (default -1 = current live menu gen; a stale gen is refused)")
    val gen: Int = -1,
    @property:LLMDescription("Row number from the live menu (0..n-1); -1 to resolve by rowName")
    val row: Int = -1,
    @property:LLMDescription("Optional substring of the live row name (case-insensitive) when row is -1; never guess localized names — read fm1_lcp_menu first")
    val rowName: String = "",
    @property:LLMDescription("Turn amount for VALUE/AMOUNT rows, -64..63 (0 = SEL: run action/open submenu/apply pick)")
    val delta: Int = 0,
    @property:LLMDescription("Option index to pick (0..125), or 127 (0x7F) to request the row's option names/range; -1 = none. Must not be combined with a non-zero delta.")
    val opt: Int = -1,
) : ToolArgs

@LLMDescription(
    "Drives the mirrored SEL menu: SEL a row (delta 0: run ACTION, enter MENU/CHOICE), turn a VALUE/AMOUNT row by delta, " +
        "pick an option index (opt) or request its option names/range (opt 127). Refused while a yes/no question (ASK) is open — use fm1_lcp_confirm. " +
        "For the special row ids 0x40..0x48 (parameter options) any gen works."
)
class Fm1LcpMenuActionTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpMenuActionArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpMenuActionArgs> = Fm1LcpMenuActionArgs.serializer()
    override val name: String = "fm1_lcp_menu_action"
    override val description: String = "Drives the mirrored SEL menu: SEL a row (delta 0: run ACTION, enter MENU/CHOICE), turn a VALUE/AMOUNT row by delta, pick an option index (opt) or request its option names/range (opt 127). Refused while a yes/no question (ASK) is open — use fm1_lcp_confirm. For the special row ids 0x40..0x48 (parameter options) any gen works."
    override fun summary(args: Fm1LcpMenuActionArgs): String =
        "{\"row\":${args.row},\"rowName\":\"${args.rowName}\",\"delta\":${args.delta},\"opt\":${args.opt}}"

    override suspend fun run(args: Fm1LcpMenuActionArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        val menu = s.menu.menu
        val explicitSpecial = args.row in 0x40..0x48
        if (!explicitSpecial && (menu == null || !menu.open)) return "no menu open (read fm1_lcp_menu or open SEL first)"
        if (!explicitSpecial && menu!!.ask) return "a yes/no question is open (\"${menu.title}\"); answer it with fm1_lcp_confirm"
        if (args.delta !in -64..63) return "delta must be -64..63"
        if (args.opt < -1 || args.opt > 0x7F) return "opt must be -1 (none), 0..125 (pick) or 127 (request options)"
        if (args.opt >= 0 && args.delta != 0) return "opt and non-zero delta cannot be combined"
        val rowIdx: Int = when {
            args.row >= 0 -> args.row
            args.rowName.isNotBlank() -> {
                if (menu == null || !menu.open) return "no menu open (read fm1_lcp_menu or open SEL first)"
                val needle = LcpH.norm(args.rowName)
                val matches = s.menu.rows.values.filter { LcpH.norm(it.name).contains(needle) && !it.off }
                if (matches.size == 1) matches.first().row
                else return "rowName '${args.rowName}' matched ${matches.size} rows; use the row number.\n${LcpH.describeRows(s)}"
            }
            else -> return "row or rowName is required.\n${LcpH.describeRows(s)}"
        }
        val special = rowIdx in 0x40..0x48
        if (special) {
            if (args.opt != 0x7F) return "special row 0x${LcpH.hex(rowIdx)} (parameter options) only accepts opt=127 (request options); sel/delta/pick are not supported on it"
        } else {
            if (menu == null || !menu.open) return "no menu open (read fm1_lcp_menu or open SEL first)"
            if (args.gen >= 0 && args.gen != menu.gen) return "stale menu gen ${args.gen}; live gen is ${menu.gen} — re-read fm1_lcp_menu"
            if (rowIdx < 0 || rowIdx >= menu.n) return "row $rowIdx out of range 0..${menu.n - 1}"
        }
        val row = if (special) LcpReply.MenuRow(0, rowIdx, Lcp.MR_VALUE, "param options row 0x${LcpH.hex(rowIdx)}", "")
        else s.menu.row(rowIdx) ?: return "row $rowIdx is not known yet (rows incomplete); wait and re-read fm1_lcp_menu"
        if (row.off && args.delta == 0 && args.opt < 0) return "row $rowIdx is marked off/unusable now"
        val gen = if (special) 0 else menu!!.gen
        if (args.opt == 0x7F) {
            val res = set.device.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(gen, rowIdx, 0, 0x7F), 800)
            LcpH.ackError(res)?.let { return it }
            val after = set.device.lcpAwait(1200) { st ->
                val op = st.menu.opts
                op != null && op.row == rowIdx && op.complete
            }
            val op = after?.menu?.opts ?: set.device.lcpState().menu.opts
            return "options for row $rowIdx (${row.name}): " + LcpH.optsText(if (op?.row == rowIdx) op else null)
        }
        val cmdArgs = when {
            args.opt >= 0 -> LcpCmd.menuRow(gen, rowIdx, 0, args.opt)
            else -> LcpCmd.menuRow(gen, rowIdx, args.delta)
        }
        val res = set.device.lcpCommand(Lcp.CMD_MENU_ROW, cmdArgs, 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(700) { st ->
            val m = st.menu.menu ?: return@lcpAwait false
            m.gen != (menu?.gen ?: -1) || m.ask || st.menu.rows[rowIdx]?.value != row.value
        } ?: set.device.lcpState()
        return LcpH.menuText(after)
    }
}

@Serializable
data class Fm1LcpConfirmArgs(
    @property:LLMDescription("true = YES (UI_NAV 0), false = NO (UI_NAV 3) for the open question")
    val yes: Boolean,
) : ToolArgs

@LLMDescription("Answers the open yes/no question (MENU flags ASK) with YES or NO. Refuses when no question is open.")
class Fm1LcpConfirmTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpConfirmArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpConfirmArgs> = Fm1LcpConfirmArgs.serializer()
    override val name: String = "fm1_lcp_confirm"
    override val description: String = "Answers the open yes/no question (MENU flags ASK) with YES or NO. Refuses when no question is open."
    override fun summary(args: Fm1LcpConfirmArgs): String = "{\"yes\":${args.yes}}"

    override suspend fun run(args: Fm1LcpConfirmArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        val menu = s.menu.menu
        if (menu == null || !menu.ask) return "no yes/no question is open (MENU.ASK is not set)"
        val title = menu.title
        val res = set.device.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(if (args.yes) Lcp.NAV_SEL else Lcp.NAV_HOME), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(800) { it.menu.menu?.ask == false } ?: return "answered question \"$title\" (${if (args.yes) "YES" else "NO"}), but the question still appears open"
        return "answered \"$title\" with ${if (args.yes) "YES" else "NO"}.\n" + LcpH.menuText(set.device.lcpState())
    }
}

@Serializable
data class Fm1LcpUiNavArgs(
    @property:LLMDescription("UI op: SEL, NEXT, PREV, HOME, GLO, ARP, EDIT, SEQ, REC_ON, REC_OFF, MV_L, MV_R, ENG+, ENG-, GLO_MIX, FX_SENDS, ENV, LFO, UNDO or the numeric op 0..18")
    val op: String,
) : ToolArgs

@LLMDescription(
    "Sends an LCP UI navigation op (UI_NAV): SEL, NEXT, PREV, HOME, GLO, ARP, EDIT, SEQ, REC_ON/REC_OFF (only the Record Settings hold, not recording), " +
        "MV_L/MV_R (requires a held step), ENG+/ENG- (current track), GLO_MIX, FX_SENDS, ENV, LFO, UNDO. Returns the resulting menu/page state."
)
class Fm1LcpUiNavTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpUiNavArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpUiNavArgs> = Fm1LcpUiNavArgs.serializer()
    override val name: String = "fm1_lcp_ui_nav"
    override val description: String = "Sends an LCP UI navigation op (UI_NAV): SEL, NEXT, PREV, HOME, GLO, ARP, EDIT, SEQ, REC_ON/REC_OFF (only the Record Settings hold, not recording), MV_L/MV_R (requires a held step), ENG+/ENG- (current track), GLO_MIX, FX_SENDS, ENV, LFO, UNDO. Returns the resulting menu/page state."
    override fun summary(args: Fm1LcpUiNavArgs): String = "{\"op\":\"${args.op}\"}"

    override suspend fun run(args: Fm1LcpUiNavArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        val op = navOp(args.op) ?: return "unknown UI op '${args.op}' (use SEL, NEXT, PREV, HOME, GLO, ARP, EDIT, SEQ, REC_ON, REC_OFF, MV_L, MV_R, ENG+, ENG-, GLO_MIX, FX_SENDS, ENV, LFO, UNDO or 0..18)"
        val prevGen = s.menu.gen
        val prevPage = s.selected?.r2Page
        val res = set.device.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(op), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(500) { st -> st.menu.gen != prevGen || st.selected?.r2Page != prevPage } ?: set.device.lcpState()
        return "ui op ${navName(op)} (0x${LcpH.hex(op)}) sent.\n" + LcpH.menuText(after)
    }

    private fun navOp(raw: String): Int? {
        raw.trim().toIntOrNull()?.let { if (it in 0..18) return it }
        return when (raw.trim().uppercase().replace(" ", "")) {
            "SEL", "SELECT" -> Lcp.NAV_SEL
            "NEXT" -> Lcp.NAV_NEXT
            "PREV", "PREVIOUS" -> Lcp.NAV_PREV
            "HOME" -> Lcp.NAV_HOME
            "GLO", "GLOBAL" -> Lcp.NAV_GLO
            "ARP" -> Lcp.NAV_ARP
            "EDIT" -> Lcp.NAV_EDIT
            "SEQ" -> Lcp.NAV_SEQ
            "REC_ON", "RECON", "REC+HOLD" -> Lcp.NAV_REC_ON
            "REC_OFF", "RECOFF" -> Lcp.NAV_REC_OFF
            "MV_L", "MVL" -> Lcp.NAV_MV_L
            "MV_R", "MVR" -> Lcp.NAV_MV_R
            "ENG+", "ENG_PLUS" -> Lcp.NAV_ENG_PLUS
            "ENG-", "ENG_MINUS" -> Lcp.NAV_ENG_MINUS
            "GLO_MIX", "GLOMIX", "MIX" -> Lcp.NAV_GLO_MIX
            "FX_SENDS", "FXSENDS", "SENDS" -> Lcp.NAV_FX_SENDS
            "ENV" -> Lcp.NAV_ENV
            "LFO" -> Lcp.NAV_LFO
            "UNDO" -> Lcp.NAV_UNDO
            else -> null
        }
    }

    private fun navName(op: Int): String = when (op) {
        Lcp.NAV_SEL -> "SEL"; Lcp.NAV_NEXT -> "NEXT"; Lcp.NAV_PREV -> "PREV"; Lcp.NAV_HOME -> "HOME"
        Lcp.NAV_GLO -> "GLO"; Lcp.NAV_ARP -> "ARP"; Lcp.NAV_EDIT -> "EDIT"; Lcp.NAV_SEQ -> "SEQ"
        Lcp.NAV_REC_ON -> "REC_ON"; Lcp.NAV_REC_OFF -> "REC_OFF"; Lcp.NAV_MV_L -> "MV_L"; Lcp.NAV_MV_R -> "MV_R"
        Lcp.NAV_ENG_PLUS -> "ENG+"; Lcp.NAV_ENG_MINUS -> "ENG-"; Lcp.NAV_GLO_MIX -> "GLO_MIX"
        Lcp.NAV_FX_SENDS -> "FX_SENDS"; Lcp.NAV_ENV -> "ENV"; Lcp.NAV_LFO -> "LFO"; Lcp.NAV_UNDO -> "UNDO"
        else -> "op"
    }
}

// ---- params ----

private fun resolveTrk(st: LcpState, trk: Int): Int =
    if (trk < 0 || trk == Lcp.NONE_7) Lcp.NONE_7 else trk

private fun paramJson(s: LcpState, pid: Int): String {
    val p = s.currentParam(pid) ?: return "{}"
    return buildJsonObject {
        put("pid", p.pid); put("name", p.name); put("val", p.value); put("hi", p.hi); put("lo", p.lo); put("text", p.text); put("flags", p.flags)
        if (p.live != null) put("live", p.live)
    }.toString()
}

@Serializable
data class Fm1LcpParamSetArgs(
    @property:LLMDescription("Track 0..13, or -1 (0x7F) for the active/selected track")
    val trk: Int = -1,
    @property:LLMDescription("Logical parameter id: 0 MASTER, 1 SELECT, 2 PRESETS, 3 ALGO, 4..7 K1..K4 (current page's four knobs), 8 ENGINE (engine choice)")
    val pid: Int,
    @property:LLMDescription("Absolute value 0..hi from PARAM_DESC (PARAM_SET selects value; for pid 4..7 turns the knob; for pid 8 picks the engine)")
    val value: Int,
) : ToolArgs

@LLMDescription("Sets one LCP parameter (PARAM_SET) to an absolute value; validates against the cached PARAM_DESC hi and returns the refreshed PARAM_STATE.")
class Fm1LcpParamSetTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpParamSetArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpParamSetArgs> = Fm1LcpParamSetArgs.serializer()
    override val name: String = "fm1_lcp_param_set"
    override val description: String = "Sets one LCP parameter (PARAM_SET) to an absolute value; validates against the cached PARAM_DESC hi and returns the refreshed PARAM_STATE."
    override fun summary(args: Fm1LcpParamSetArgs): String = "{\"trk\":${args.trk},\"pid\":${args.pid},\"value\":${args.value}}"

    override suspend fun run(args: Fm1LcpParamSetArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.pid !in 0..Lcp.P_ENGINE) return "pid must be 0..8"
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.value !in 0..16382) return "value must be 0..16382"
        if (args.trk >= 0 && args.trk != s.currentInstTrk() && args.pid > 3) {
            // pid 4..7 are the screen's knobs of the active screen; trk is only meaningful for 0..3/8.
        }
        val cachedTrk = if (args.trk == -1) s.currentInstTrk() else args.trk
        val desc = s.param(cachedTrk, args.pid) ?: s.currentParam(args.pid)
        if (desc != null && args.value > desc.hi) return "value ${args.value} is above cached hi ${desc.hi} for pid ${args.pid} (${desc.name})"
        if (desc != null && args.value < desc.lo) return "value ${args.value} is below cached lo ${desc.lo} for pid ${args.pid} (${desc.name})"
        val res = set.device.lcpCommand(
            Lcp.CMD_PARAM_SET,
            LcpCmd.paramSet(resolveTrk(s, args.trk), args.pid, args.value), 800,
        )
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(500) { it.currentParam(args.pid)?.value == args.value }
        val after = set.device.lcpState()
        return "set pid ${args.pid} = ${args.value} (ack ${res.ack?.let { Lcp.errName(it.status) } ?: "ok"}): " + paramJson(after, args.pid)
    }
}

@Serializable
data class Fm1LcpParamDeltaArgs(
    @property:LLMDescription("Track 0..13 or -1 for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Logical parameter id 0..7 (pid 0 is MASTER; pid 1..3 step by the encoder; pid 4..7 turn the screen knob)")
    val pid: Int,
    @property:LLMDescription("Signed turn amount -64..63 (pid 1..3 and list rows usually use +1/-1)")
    val delta: Int,
) : ToolArgs

@LLMDescription("Turns one LCP parameter relatively (PARAM_DELTA). pid 0 = MASTER absolute delta; pid 1..3 encoder steps (±1 typical); pid 4..7 current page knobs.")
class Fm1LcpParamDeltaTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpParamDeltaArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpParamDeltaArgs> = Fm1LcpParamDeltaArgs.serializer()
    override val name: String = "fm1_lcp_param_delta"
    override val description: String = "Turns one LCP parameter relatively (PARAM_DELTA). pid 0 = MASTER absolute delta; pid 1..3 encoder steps (±1 typical); pid 4..7 current page knobs."
    override fun summary(args: Fm1LcpParamDeltaArgs): String = "{\"trk\":${args.trk},\"pid\":${args.pid},\"delta\":${args.delta}}"

    override suspend fun run(args: Fm1LcpParamDeltaArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.pid !in 0..7) return "pid must be 0..7 (use fm1_lcp_param_set for pid 8 ENGINE)"
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.delta !in -64..63 || args.delta == 0) return "delta must be a non-zero signed 7-bit value -64..63"
        if (args.pid in 1..3 && args.delta != 1 && args.delta != -1) {
            // The firmware range-checks the encoder step; keep it explicit for the model.
            return "pid ${args.pid} accepts delta +1 or -1 only"
        }
        val res = set.device.lcpCommand(
            Lcp.CMD_PARAM_DELTA,
            LcpCmd.paramDelta(resolveTrk(s, args.trk), args.pid, args.delta), 800,
        )
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(500) { it.currentParam(args.pid)?.value != s.currentParam(args.pid)?.value }
        return "param delta ${args.delta} on pid ${args.pid} sent: " + paramJson(set.device.lcpState(), args.pid)
    }
}

@Serializable
data class Fm1LcpParamOptionsArgs(
    @property:LLMDescription("Logical parameter id 0..8 (8 = ENGINE choice)")
    val pid: Int,
) : ToolArgs

@LLMDescription("Asks the firmware for a parameter's option names/range (MENU_ROW row 0x40+pid, opt 0x7F) and returns MENU_OPTS: either discrete names or an amount hi/val range. For pid 8 this is the engine list.")
class Fm1LcpParamOptionsTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpParamOptionsArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpParamOptionsArgs> = Fm1LcpParamOptionsArgs.serializer()
    override val name: String = "fm1_lcp_param_options"
    override val description: String = "Asks the firmware for a parameter's option names/range (MENU_ROW row 0x40+pid, opt 0x7F) and returns MENU_OPTS: either discrete names or an amount hi/val range. For pid 8 this is the engine list."
    override fun summary(args: Fm1LcpParamOptionsArgs): String = "{\"pid\":${args.pid}}"

    override suspend fun run(args: Fm1LcpParamOptionsArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.pid !in 0..Lcp.P_ENGINE) return "pid must be 0..8"
        val row = 0x40 + args.pid
        val res = set.device.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(0, row, 0, 0x7F), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(1200) { st ->
            val op = st.menu.opts
            op != null && op.row == row && op.complete
        }
        val op = after?.menu?.opts ?: set.device.lcpState().menu.opts
        return LcpH.optsText(if (op?.row == row) op else null)
    }
}

@Serializable
data class Fm1LcpSelectTrackArgs(
    @property:LLMDescription("Track 0..7, 8 Conductor (AUX_BRAIN), 9 AUX_PUNCH, 10 AUX_FX1, 11 AUX_FX2, 12 WEAVE, 13 MOD (see TRACK_INFO names)")
    val trk: Int,
) : ToolArgs

@LLMDescription("Selects a track (SELECT_TRACK) and returns the new TRACK_SELECTED (ui/inst track, drum sound, screen page) and its TRACK_INFO.")
class Fm1LcpSelectTrackTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpSelectTrackArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSelectTrackArgs> = Fm1LcpSelectTrackArgs.serializer()
    override val name: String = "fm1_lcp_select_track"
    override val description: String = "Selects a track (SELECT_TRACK) and returns the new TRACK_SELECTED (ui/inst track, drum sound, screen page) and its TRACK_INFO."
    override fun summary(args: Fm1LcpSelectTrackArgs): String = "{\"trk\":${args.trk}}"

    override suspend fun run(args: Fm1LcpSelectTrackArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk !in 0..13) return "trk must be 0..13"
        val res = set.device.lcpCommand(Lcp.CMD_SELECT_TRACK, LcpCmd.selectTrack(args.trk), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(700) { it.selected?.uiTrk == args.trk || it.selected?.instTrk == args.trk } ?: set.device.lcpState()
        return "selected track ${args.trk}: " + buildJsonObject {
            after.selected?.let { sel ->
                put("uiTrk", sel.uiTrk); put("instTrk", sel.instTrk); put("dsound", sel.dsound); put("r2Page", sel.r2Page)
            }
            after.tracks[args.trk]?.let { ti ->
                putJsonObject("track") { put("trk", ti.trk); put("name", ti.name); put("eng", ti.eng); put("ch", ti.ch) }
            }
        }.toString()
    }
}

// ---- transport / tempo ----

@Serializable
data class Fm1LcpTransportArgs(
    @property:LLMDescription("Transport mode: stop, play, continue (= play from current position/wait external clock), or toggle. 'song' is not supported by TRANSPORT_SET; use fm1_lcp_song_play.")
    val mode: String,
) : ToolArgs

@LLMDescription("Controls the sequencer transport with TRANSPORT_SET: stop (0), play (1), continue (2), toggle (4). Returns TRANSPORT_STATE (play/rec/song_on/bpm).")
class Fm1LcpTransportTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpTransportArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpTransportArgs> = Fm1LcpTransportArgs.serializer()
    override val name: String = "fm1_lcp_transport"
    override val description: String = "Controls the sequencer transport with TRANSPORT_SET: stop (0), play (1), continue (2), toggle (4). Returns TRANSPORT_STATE (play/rec/song_on/bpm)."
    override fun summary(args: Fm1LcpTransportArgs): String = "{\"mode\":\"${args.mode}\"}"

    override suspend fun run(args: Fm1LcpTransportArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        val mode = when (args.mode.trim().lowercase()) {
            "stop", "0" -> 0
            "play", "1" -> 1
            "continue", "cont", "2" -> 2
            "toggle", "4" -> 4
            "song", "3" -> return "TRANSPORT_SET mode 3 (song) is UNSUP in this firmware; use fm1_lcp_song_play (SEL PLAY SONG from slot 0) or fm1_lcp_song_stop"
            else -> return "unknown transport mode '${args.mode}' (stop, play, continue, toggle)"
        }
        val res = set.device.lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(mode), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(700) { st ->
            val t = st.transport ?: return@lcpAwait false
            when (mode) {
                0 -> t.play == 0
                1 -> t.play == 1
                2 -> t.play == 1 || t.play == 2
                4 -> true
                else -> true
            }
        } ?: set.device.lcpState()
        val t = after.transport
        return "transport ${LcpH.transportName(if (mode == 4) (t?.play ?: 0) else mode)}: " + buildJsonObject {
            if (t != null) {
                put("play", t.play); put("rec", t.rec); put("rmode", t.rmode); put("songOn", t.songOn); put("bpm", t.bpmX10 / 10.0)
            }
        }.toString()
    }
}

@Serializable
data class Fm1LcpTempoArgs(
    @property:LLMDescription("Tempo in BPM 40.0..220.0 (sent as bpm_x10, e.g. 98.5 -> 985)")
    val bpm: Double,
) : ToolArgs

@LLMDescription("Sets the tempo (TEMPO_SET, bpm*10; firmware clamps to 40..220 BPM) and returns TRANSPORT_STATE.")
class Fm1LcpTempoTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpTempoArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpTempoArgs> = Fm1LcpTempoArgs.serializer()
    override val name: String = "fm1_lcp_tempo"
    override val description: String = "Sets the tempo (TEMPO_SET, bpm*10; firmware clamps to 40..220 BPM) and returns TRANSPORT_STATE."
    override fun summary(args: Fm1LcpTempoArgs): String = "{\"bpm\":${args.bpm}}"

    override suspend fun run(args: Fm1LcpTempoArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.bpm < 40.0 || args.bpm > 220.0 || args.bpm.isNaN()) return "bpm must be 40.0..220.0"
        val x10 = kotlin.math.round(args.bpm * 10.0).toInt()
        val res = set.device.lcpCommand(Lcp.CMD_TEMPO_SET, LcpCmd.tempoSet(x10), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(700) { it.transport?.bpmX10 == x10 } ?: set.device.lcpState()
        return "tempo set to ${x10 / 10.0} BPM (app reports ${((after.transport?.bpmX10 ?: x10) / 10.0)} BPM)"
    }
}

// ---- scenes ----

@Serializable
data class Fm1LcpSceneSelectArgs(
    @property:LLMDescription("Scene 0..31")
    val scene: Int,
    @property:LLMDescription("Create/switch to the scene if it is empty (default false)")
    val createIfEmpty: Boolean = false,
    @property:LLMDescription("Switch immediately even while playing (default false = cue at the scene boundary)")
    val immediate: Boolean = false,
) : ToolArgs

@LLMDescription("Selects/cues a scene (SCENE_SELECT). While playing it cues unless immediate=true; createIfEmpty creates an empty scene. Returns SCENE_STATE/MASK.")
class Fm1LcpSceneSelectTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpSceneSelectArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSceneSelectArgs> = Fm1LcpSceneSelectArgs.serializer()
    override val name: String = "fm1_lcp_scene_select"
    override val description: String = "Selects/cues a scene (SCENE_SELECT). While playing it cues unless immediate=true; createIfEmpty creates an empty scene. Returns SCENE_STATE/MASK."
    override fun summary(args: Fm1LcpSceneSelectArgs): String =
        "{\"scene\":${args.scene},\"createIfEmpty\":${args.createIfEmpty},\"immediate\":${args.immediate}}"

    override suspend fun run(args: Fm1LcpSceneSelectArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.scene !in 0..31) return "scene must be 0..31"
        val flags = (if (args.createIfEmpty) 1 else 0) or (if (args.immediate) 2 else 0)
        val res = set.device.lcpCommand(Lcp.CMD_SCENE_SELECT, LcpCmd.sceneSelect(args.scene, flags), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(700) { st -> st.scene?.active == args.scene || st.scene?.cued == args.scene }
        return sceneText(set.device.lcpState())
    }
}

@Serializable
data class Fm1LcpSceneCreateArgs(
    @property:LLMDescription("Scene 0..31")
    val scene: Int,
    @property:LLMDescription("Switch to the new scene (flag bit0; default true)")
    val switch: Boolean = true,
    @property:LLMDescription("Switch immediately while playing (flag bit1; default false)")
    val immediate: Boolean = false,
) : ToolArgs

@LLMDescription("Creates (or clears/recreates) a scene with SCENE_CREATE and optionally switches to it; returns SCENE_STATE/MASK. Used scene with used patterns may be rejected by the firmware if not empty — use scene_clear first if needed.")
class Fm1LcpSceneCreateTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpSceneCreateArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSceneCreateArgs> = Fm1LcpSceneCreateArgs.serializer()
    override val name: String = "fm1_lcp_scene_create"
    override val description: String = "Creates (or clears/recreates) a scene with SCENE_CREATE and optionally switches to it; returns SCENE_STATE/MASK. Used scene with used patterns may be rejected by the firmware if not empty — use scene_clear first if needed."
    override fun summary(args: Fm1LcpSceneCreateArgs): String =
        "{\"scene\":${args.scene},\"switch\":${args.switch},\"immediate\":${args.immediate}}"

    override suspend fun run(args: Fm1LcpSceneCreateArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.scene !in 0..31) return "scene must be 0..31"
        val flags = (if (args.switch) 1 else 0) or (if (args.immediate) 2 else 0)
        val res = set.device.lcpCommand(Lcp.CMD_SCENE_CREATE, LcpCmd.sceneCreate(args.scene, flags), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(700) { st -> ((st.sceneMask shr args.scene) and 1) == 1 && (args.immediate || !args.switch || st.scene?.active == args.scene) }
        return sceneText(set.device.lcpState())
    }
}

@Serializable
data class Fm1LcpSceneClearArgs(
    @property:LLMDescription("Scene 0..31 to clear")
    val scene: Int,
) : ToolArgs

@LLMDescription("Clears a scene (SCENE_CLEAR) — destructive to the scene's bit data; returns SCENE_MASK/SCENE_STATE.")
class Fm1LcpSceneClearTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpSceneClearArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSceneClearArgs> = Fm1LcpSceneClearArgs.serializer()
    override val name: String = "fm1_lcp_scene_clear"
    override val description: String = "Clears a scene (SCENE_CLEAR) — destructive to the scene's bit data; returns SCENE_MASK/SCENE_STATE."
    override fun summary(args: Fm1LcpSceneClearArgs): String = "{\"scene\":${args.scene}}"

    override suspend fun run(args: Fm1LcpSceneClearArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.scene !in 0..31) return "scene must be 0..31"
        val res = set.device.lcpCommand(Lcp.CMD_SCENE_CLEAR, LcpCmd.sceneClear(args.scene), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(700) { st -> ((st.sceneMask shr args.scene) and 1) == 0 }
        return sceneText(set.device.lcpState())
    }
}

private fun sceneText(s: LcpState): String = buildJsonObject {
    put("sceneMask", s.sceneMask)
    putJsonArray("usedScenes") { for (i in 0 until 32) if ((s.sceneMask shr i) and 1 == 1) add(i) }
    s.scene?.let { sc ->
        putJsonObject("scene") {
            put("active", sc.active); put("cued", if (sc.cued == Lcp.NONE_7) null else sc.cued)
            put("policy", sc.policy); put("page", sc.page)
        }
    }
}.toString()

// ---- patterns ----

private fun patStateText(s: LcpState): String = buildJsonObject {
    s.patterns?.let { p ->
        putJsonArray("pat") { p.pat.forEach { add(if (it == Lcp.NONE_7) -1 else it) } }
        putJsonArray("cued") { p.cued.forEach { add(if (it == Lcp.NONE_7) -1 else it) } }
        putJsonArray("used") {
            for (t in 0 until 8) for (pat in 0 until 8) if ((p.usedMask shr (t * 8 + pat)) and 1L == 1L) addJsonObject { put("trk", t); put("pat", pat) }
        }
    }
}.toString()

@Serializable
data class Fm1LcpPatternSelectArgs(
    @property:LLMDescription("Track 0..13 or -1 (0x7F) for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Pattern 0..7, or -1 (0x7F) for none (stop pattern on that track)")
    val pat: Int = -1,
) : ToolArgs

@LLMDescription("Selects a pattern on a track (PATTERN_SELECT; pat -1 = none). Returns PATTERN_STATE/AUX_PATTERN_STATE.")
class Fm1LcpPatternSelectTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpPatternSelectArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpPatternSelectArgs> = Fm1LcpPatternSelectArgs.serializer()
    override val name: String = "fm1_lcp_pattern_select"
    override val description: String = "Selects a pattern on a track (PATTERN_SELECT; pat -1 = none). Returns PATTERN_STATE/AUX_PATTERN_STATE."
    override fun summary(args: Fm1LcpPatternSelectArgs): String = "{\"trk\":${args.trk},\"pat\":${args.pat}}"

    override suspend fun run(args: Fm1LcpPatternSelectArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.pat !in -1..7) return "pat must be 0..7 or -1 (none)"
        val trk = if (args.trk < 0) Lcp.NONE_7 else args.trk
        val pat = if (args.pat < 0) Lcp.NONE_7 else args.pat
        val res = set.device.lcpCommand(Lcp.CMD_PATTERN_SELECT, LcpCmd.patternSelect(trk, pat), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(600) { st ->
            if (trk == Lcp.NONE_7) st.patterns?.pat?.contains(pat) == true
            else st.patterns?.pat?.getOrNull(trk) == pat || st.auxPatterns != null
        }
        return patStateText(set.device.lcpState())
    }
}

@Serializable
data class Fm1LcpPatternClearArgs(
    @property:LLMDescription("Track 0..13 or -1 (0x7F) for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Pattern 0..7 to clear")
    val pat: Int,
) : ToolArgs

@LLMDescription("Clears a pattern (PATTERN_CLEAR) — destructive to its steps; returns PATTERN_STATE.")
class Fm1LcpPatternClearTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpPatternClearArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpPatternClearArgs> = Fm1LcpPatternClearArgs.serializer()
    override val name: String = "fm1_lcp_pattern_clear"
    override val description: String = "Clears a pattern (PATTERN_CLEAR) — destructive to its steps; returns PATTERN_STATE."
    override fun summary(args: Fm1LcpPatternClearArgs): String = "{\"trk\":${args.trk},\"pat\":${args.pat}}"

    override suspend fun run(args: Fm1LcpPatternClearArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.pat !in 0..7) return "pat must be 0..7"
        val trk = if (args.trk < 0) Lcp.NONE_7 else args.trk
        val res = set.device.lcpCommand(Lcp.CMD_PATTERN_CLEAR, LcpCmd.patternClear(trk, args.pat), 800)
        LcpH.ackError(res)?.let { return it }
        return "pattern cleared.\n" + patStateText(set.device.lcpState())
    }
}

@Serializable
data class Fm1LcpPatternCloneArgs(
    @property:LLMDescription("Track 0..13 or -1 (0x7F) for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Source pattern 0..7")
    val src: Int,
    @property:LLMDescription("Destination pattern 0..7 (must differ from src)")
    val dst: Int,
    @property:LLMDescription("Switch to the destination pattern and go to its Steps screen (flags bit0, default true)")
    val go: Boolean = true,
    @property:LLMDescription("Overwrite destination if it is in use (flags bit1, default false)")
    val overwrite: Boolean = false,
) : ToolArgs

@LLMDescription("Clones a pattern src->dst on a track (PATTERN_CLONE). Refuses to overwrite a used destination unless overwrite=true.")
class Fm1LcpPatternCloneTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpPatternCloneArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpPatternCloneArgs> = Fm1LcpPatternCloneArgs.serializer()
    override val name: String = "fm1_lcp_pattern_clone"
    override val description: String = "Clones a pattern src->dst on a track (PATTERN_CLONE). Refuses to overwrite a used destination unless overwrite=true."
    override fun summary(args: Fm1LcpPatternCloneArgs): String =
        "{\"trk\":${args.trk},\"src\":${args.src},\"dst\":${args.dst},\"go\":${args.go},\"overwrite\":${args.overwrite}}"

    override suspend fun run(args: Fm1LcpPatternCloneArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.src !in 0..7 || args.dst !in 0..7) return "src and dst must be 0..7"
        if (args.src == args.dst) return "src and dst must differ"
        val flags = (if (args.go) 1 else 0) or (if (args.overwrite) 2 else 0)
        val trk = if (args.trk < 0) Lcp.NONE_7 else args.trk
        val res = set.device.lcpCommand(Lcp.CMD_PATTERN_CLONE, LcpCmd.patternClone(trk, args.src, args.dst, flags), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(600) { st -> st.patterns?.pat?.getOrNull(args.dst) == args.dst || st.patterns?.pat != null }
        return "cloned ${args.src} -> ${args.dst}.\n" + patStateText(set.device.lcpState())
    }
}

@Serializable
data class Fm1LcpPatternLenArgs(
    @property:LLMDescription("Track 0..13 or -1 (0x7F) for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Pattern length in steps 1..256 (WEAVE track 12: 1..64)")
    val len: Int,
) : ToolArgs

@LLMDescription("Sets a pattern's length in steps (PATTERN_LEN). WEAVE (trk 12) accepts 1..64; others 1..256.")
class Fm1LcpPatternLenTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpPatternLenArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpPatternLenArgs> = Fm1LcpPatternLenArgs.serializer()
    override val name: String = "fm1_lcp_pattern_length"
    override val description: String = "Sets a pattern's length in steps (PATTERN_LEN). WEAVE (trk 12) accepts 1..64; others 1..256."
    override fun summary(args: Fm1LcpPatternLenArgs): String = "{\"trk\":${args.trk},\"len\":${args.len}}"

    override suspend fun run(args: Fm1LcpPatternLenArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        val trk = if (args.trk < 0) s.selected?.uiTrk ?: 0 else args.trk
        val max = if (trk == 12) 64 else 256
        if (args.len !in 1..max) return "len must be 1..$max for trk $trk"
        val res = set.device.lcpCommand(Lcp.CMD_PATTERN_LEN, LcpCmd.patternLen(if (args.trk < 0) Lcp.NONE_7 else args.trk, args.len), 800)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(600) { st -> st.tracks[trk] != null }
        return "pattern length set to ${args.len} on trk $trk."
    }
}

@Serializable
data class Fm1LcpClipPasteArgs(
    @property:LLMDescription("Kind: 'pattern' (0), 'bar' (1) or 'scene' (2)")
    val kind: String,
    @property:LLMDescription("Source track 0..13 for pattern/bar (ignored for scene)")
    val srcTrk: Int = 0,
    @property:LLMDescription("Source pattern 0..7 for pattern/bar (ignored for scene)")
    val srcPat: Int = 0,
    @property:LLMDescription("Source bar 0..15 for bar, or source scene 0..31 for scene (ignored for pattern)")
    val srcIdx: Int = 0,
    @property:LLMDescription("Destination track 0..13 for pattern/bar (ignored for scene)")
    val dstTrk: Int = 0,
    @property:LLMDescription("Destination pattern 0..7 for pattern/bar (ignored for scene)")
    val dstPat: Int = 0,
    @property:LLMDescription("Destination bar 0..15 for bar, or destination scene 0..31 for scene (ignored for pattern)")
    val dstIdx: Int = 0,
    @property:LLMDescription("Go to the destination (flags bit0; default true: selects pattern and goes to Steps, or switches scene)")
    val go: Boolean = true,
    @property:LLMDescription("Write over a pattern/scene already in use (flags bit1; default false)")
    val overwrite: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Copies a whole pattern, a 16-step bar or a whole scene (CLIP_PASTE 0x1D). ACK PART means pasted partially (some locks had no free lane). " +
        "Refuses to overwrite a used destination unless overwrite=true; returns the resulting pattern/scene state."
)
class Fm1LcpClipPasteTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpClipPasteArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpClipPasteArgs> = Fm1LcpClipPasteArgs.serializer()
    override val name: String = "fm1_lcp_clip_paste"
    override val description: String = "Copies a whole pattern, a 16-step bar or a whole scene (CLIP_PASTE 0x1D). ACK PART means pasted partially (some locks had no free lane). Refuses to overwrite a used destination unless overwrite=true; returns the resulting pattern/scene state."
    override fun summary(args: Fm1LcpClipPasteArgs): String =
        "{\"kind\":\"${args.kind}\",\"srcTrk\":${args.srcTrk},\"srcPat\":${args.srcPat},\"srcIdx\":${args.srcIdx},\"dstTrk\":${args.dstTrk},\"dstPat\":${args.dstPat},\"dstIdx\":${args.dstIdx},\"overwrite\":${args.overwrite}}"

    override suspend fun run(args: Fm1LcpClipPasteArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        val kind = when (args.kind.trim().lowercase()) {
            "pattern", "pat", "0" -> Lcp.CLIP_PATTERN
            "bar", "1" -> Lcp.CLIP_BAR
            "scene", "2" -> Lcp.CLIP_SCENE
            else -> return "kind must be 'pattern', 'bar' or 'scene'"
        }
        val flags = (if (args.go) 1 else 0) or (if (args.overwrite) 2 else 0)
        when (kind) {
            Lcp.CLIP_SCENE -> {
                if (args.srcIdx !in 0..31 || args.dstIdx !in 0..31) return "scene indices must be 0..31"
                if (args.srcIdx == args.dstIdx) return "source and destination scenes must differ"
            }
            Lcp.CLIP_BAR -> {
                if (args.srcTrk !in 0..13 || args.dstTrk !in 0..13) return "tracks must be 0..13"
                if (args.srcPat !in 0..7 || args.dstPat !in 0..7) return "patterns must be 0..7"
                if (args.srcIdx !in 0..15 || args.dstIdx !in 0..15) return "bar indices must be 0..15"
            }
            else -> {
                if (args.srcTrk !in 0..13 || args.dstTrk !in 0..13) return "tracks must be 0..13"
                if (args.srcPat !in 0..7 || args.dstPat !in 0..7) return "patterns must be 0..7"
                if (args.srcTrk == args.dstTrk && args.srcPat == args.dstPat) return "source and destination patterns must differ"
            }
        }
        val res = set.device.lcpCommand(
            Lcp.CMD_CLIP_PASTE,
            LcpCmd.clipPaste(kind, args.srcTrk, args.srcPat, args.srcIdx, args.dstTrk, args.dstPat, args.dstIdx, flags), 1000,
        )
        LcpH.ackError(res, allowPart = true)?.let { return it }
        val part = LcpH.ackSuffix(res, allowPart = true)
        return (if (kind == Lcp.CLIP_SCENE) "scene pasted$part.\n" + sceneText(set.device.lcpState()) else "paste ok$part.\n" + patStateText(set.device.lcpState()))
    }
}

// ---- steps ----

private fun stepsText(t: LcpReply.TrackSteps?): String {
    if (t == null) return "{}"
    val p = t.page
    fun bits(mask: Int): List<Int> {
        val out = ArrayList<Int>()
        for (s in 0 until 16) if ((mask shr s) and 1 == 1) out += 16 * p + s
        return out
    }
    return buildJsonObject {
        put("trk", t.trk); put("page", t.page); put("len", t.len)
        put("stepMask", t.step); put("tailMask", t.tail); put("heldMask", t.held)
        putJsonArray("onsets") { bits(t.step).forEach { add(it) } }
        putJsonArray("tails") { bits(t.tail).forEach { add(it) } }
        putJsonArray("held") { bits(t.held).forEach { add(it) } }
    }.toString()
}

private fun drumText(d: LcpDrumPage?): String {
    if (d == null) return "{}"
    return buildJsonObject {
        put("trk", d.trk); put("page", d.page); put("len", d.len)
        putJsonObject("masks") {
            for (s in d.masks.keys.sorted()) {
                val m = d.masks[s] ?: 0
                putJsonArray("$s") { for (i in 0 until 16) if ((m shr i) and 1 == 1) add(i) }
            }
        }
    }.toString()
}

@Serializable
data class Fm1LcpStepToggleArgs(
    @property:LLMDescription("Track 0..13 or -1 (0x7F) for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Page/bar 0..15, or -1 (0x7F) for the current bar")
    val page: Int = -1,
    @property:LLMDescription("Step pad 0..15 within the page")
    val step: Int,
) : ToolArgs

@LLMDescription("Taps a step pad (STEP_PAD down then up quickly, which toggles the step) and returns the refreshed TRACK_STEPS masks for that page.")
class Fm1LcpStepToggleTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpStepToggleArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpStepToggleArgs> = Fm1LcpStepToggleArgs.serializer()
    override val name: String = "fm1_lcp_step_toggle"
    override val description: String = "Taps a step pad (STEP_PAD down then up quickly, which toggles the step) and returns the refreshed TRACK_STEPS masks for that page."
    override fun summary(args: Fm1LcpStepToggleArgs): String = "{\"trk\":${args.trk},\"page\":${args.page},\"step\":${args.step}}"

    override suspend fun run(args: Fm1LcpStepToggleArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.page != -1 && args.page !in 0..15) return "page must be 0..15 or -1 (current bar)"
        if (args.step !in 0..15) return "step must be 0..15"
        val trk = if (args.trk < 0) Lcp.NONE_7 else args.trk
        val page = if (args.page < 0) Lcp.NONE_7 else args.page
        val down = set.device.lcpCommand(Lcp.CMD_STEP_PAD, LcpCmd.stepPad(trk, page, args.step, true), 800)
        LcpH.ackError(down)?.let { return it }
        delay(25)
        val up = set.device.lcpCommand(Lcp.CMD_STEP_PAD, LcpCmd.stepPad(trk, page, args.step, false), 800)
        LcpH.ackError(up)?.let { return it }
        val after = set.device.lcpAwait(600) { it.trackSteps.isNotEmpty() } ?: set.device.lcpState()
        val realTrk = if (args.trk < 0) after.selected?.uiTrk ?: -1 else args.trk
        val realPage = if (args.page < 0) 0 else args.page
        val st = after.steps(realTrk, realPage) ?: after.trackSteps.values.firstOrNull { it.trk == realTrk }
        return "tapped step ${args.step} on trk $realTrk: " + stepsText(st)
    }
}

@Serializable
data class Fm1LcpTrackStepsArgs(
    @property:LLMDescription("Track 0..13 or -1 for the active track")
    val trk: Int = -1,
    @property:LLMDescription("Page/bar 0..15 or -1 (0x7F) for the current bar")
    val page: Int = -1,
) : ToolArgs

@LLMDescription("Reads a track's step masks for one bar (TRACK_STEPS_GET): onset steps, tie/tail bits and held steps.")
class Fm1LcpTrackStepsTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpTrackStepsArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpTrackStepsArgs> = Fm1LcpTrackStepsArgs.serializer()
    override val name: String = "fm1_lcp_track_steps"
    override val description: String = "Reads a track's step masks for one bar (TRACK_STEPS_GET): onset steps, tie/tail bits and held steps."
    override fun summary(args: Fm1LcpTrackStepsArgs): String = "{\"trk\":${args.trk},\"page\":${args.page}}"

    override suspend fun run(args: Fm1LcpTrackStepsArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..13) return "trk must be -1 (active) or 0..13"
        if (args.page != -1 && args.page !in 0..15) return "page must be 0..15 or -1 (current bar)"
        val trk = if (args.trk < 0) Lcp.NONE_7 else args.trk
        val page = if (args.page < 0) Lcp.NONE_7 else args.page
        val res = set.device.lcpCommand(Lcp.CMD_TRACK_STEPS_GET, LcpCmd.trackStepsGet(trk, page), 900)
        LcpH.ackError(res)?.let { return it }
        if (args.trk >= 0 && args.page >= 0) {
            val st = set.device.lcpAwait(900) { it.steps(args.trk, args.page) != null }
            return stepsText(st?.steps(args.trk, args.page) ?: set.device.lcpState().steps(args.trk, args.page))
        }
        val after = set.device.lcpAwait(900) { it.trackSteps.isNotEmpty() } ?: set.device.lcpState()
        return stepsText(after.trackSteps.values.lastOrNull())
    }
}

@Serializable
data class Fm1LcpDrumStepsArgs(
    @property:LLMDescription("Drum track 0..7 (only drum tracks accept DRUM_STEPS)")
    val trk: Int,
    @property:LLMDescription("Sound 0..10, or -1 (0x7F) for all 11 sounds")
    val sound: Int = -1,
    @property:LLMDescription("Bar page 0..15")
    val page: Int = 0,
) : ToolArgs

@LLMDescription("Reads drum step masks for a bar (DRUM_STEPS_GET), one sound or all 11.")
class Fm1LcpDrumStepsTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpDrumStepsArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpDrumStepsArgs> = Fm1LcpDrumStepsArgs.serializer()
    override val name: String = "fm1_lcp_drum_steps"
    override val description: String = "Reads drum step masks for a bar (DRUM_STEPS_GET), one sound or all 11."
    override fun summary(args: Fm1LcpDrumStepsArgs): String = "{\"trk\":${args.trk},\"sound\":${args.sound},\"page\":${args.page}}"

    override suspend fun run(args: Fm1LcpDrumStepsArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk !in 0..7) return "drum trk must be 0..7"
        if (args.sound != -1 && args.sound !in 0..10) return "sound must be 0..10 or -1 (all)"
        if (args.page !in 0..15) return "page must be 0..15"
        val sound = if (args.sound < 0) Lcp.NONE_7 else args.sound
        val res = set.device.lcpCommand(Lcp.CMD_DRUM_STEPS_GET, LcpCmd.drumStepsGet(args.trk, sound, args.page), 900)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(800) { it.drum(args.trk, args.page) != null }
        return drumText(set.device.lcpState().drum(args.trk, args.page))
    }
}

@Serializable
data class Fm1LcpDrumStepToggleArgs(
    @property:LLMDescription("Drum track 0..7")
    val trk: Int,
    @property:LLMDescription("Sound 0..10")
    val sound: Int,
    @property:LLMDescription("Absolute step number in the pattern (0..len-1, up to 255)")
    val step: Int,
) : ToolArgs

@LLMDescription("Toggles one drum sound's step (DRUM_STEP_TOGGLE) and returns the refreshed DRUM_STEPS masks for that bar.")
class Fm1LcpDrumStepToggleTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpDrumStepToggleArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpDrumStepToggleArgs> = Fm1LcpDrumStepToggleArgs.serializer()
    override val name: String = "fm1_lcp_drum_step_toggle"
    override val description: String = "Toggles one drum sound's step (DRUM_STEP_TOGGLE) and returns the refreshed DRUM_STEPS masks for that bar."
    override fun summary(args: Fm1LcpDrumStepToggleArgs): String = "{\"trk\":${args.trk},\"sound\":${args.sound},\"step\":${args.step}}"

    override suspend fun run(args: Fm1LcpDrumStepToggleArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk !in 0..7) return "drum trk must be 0..7"
        if (args.sound !in 0..10) return "sound must be 0..10"
        if (args.step !in 0..255) return "step must be 0..255"
        val res = set.device.lcpCommand(Lcp.CMD_DRUM_STEP_TOGGLE, LcpCmd.drumStepToggle(args.trk, args.sound, args.step), 900)
        LcpH.ackError(res)?.let { return it }
        set.device.lcpAwait(800) { it.drum(args.trk, args.step / 16) != null }
        return drumText(set.device.lcpState().drum(args.trk, args.step / 16))
    }
}

// ---- remaining LCP v1 commands (PRESET_STEP, SCENE_PAGE, RECORD_SET, MUTE_SET, BRAIN_KEY) ----

@Serializable
data class Fm1LcpPresetStepArgs(
    @property:LLMDescription("Track 0..7 or -1 (0x7F) for the active instrument track")
    val trk: Int = -1,
    @property:LLMDescription("Signed non-zero step direction, normally 1 or -1")
    val dir: Int,
    @property:LLMDescription("Optional drum sound 0..10 (only for drum tracks; -1 = whole preset/kit step)")
    val snd: Int = -1,
) : ToolArgs

@LLMDescription(
    "Steps the current preset (PRESET_STEP): trk 0..7 or -1 for the active instrument, dir ±1 (non-zero). " +
        "On a drum track without snd it steps the kit; with snd 0..10 it steps that sound across kits and marks the kit edited. MIDI tracks are UNSUP."
)
class Fm1LcpPresetStepTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpPresetStepArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpPresetStepArgs> = Fm1LcpPresetStepArgs.serializer()
    override val name: String = "fm1_lcp_preset_step"
    override val description: String = "Steps the current preset/kit (PRESET_STEP); optional drum sound 0..10 for a single drum key."
    override fun summary(args: Fm1LcpPresetStepArgs): String = "{\"trk\":${args.trk},\"dir\":${args.dir},\"snd\":${args.snd}}"

    override suspend fun run(args: Fm1LcpPresetStepArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.trk != -1 && args.trk !in 0..7) return "trk must be -1 (active) or 0..7"
        if (args.dir == 0 || args.dir !in -64..63) return "dir must be signed non-zero (-64..63; normally 1 or -1)"
        if (args.snd != -1 && args.snd !in 0..10) return "snd must be -1 (none) or 0..10"
        val trk = if (args.trk < 0) Lcp.NONE_7 else args.trk
        val res = set.device.lcpCommand(Lcp.CMD_PRESET_STEP, LcpCmd.presetStep(trk, args.dir, args.snd), 800)
        LcpH.ackError(res)?.let { return it }
        return buildJsonObject {
            put("command", "PRESET_STEP"); put("ok", true); put("trk", args.trk); put("dir", args.dir)
            put("snd", if (args.snd < 0) null else args.snd)
            put("ack", Lcp.errName(res.ack?.status ?: Lcp.ERR_OK))
        }.toString()
    }
}

@Serializable
data class Fm1LcpScenePageArgs(
    @property:LLMDescription("Scene page 0 or 1, or -1 (0x7F) to toggle the scene page")
    val page: Int = -1,
) : ToolArgs

@LLMDescription("Sets the scene page shown in the SEL grid (SCENE_PAGE): 0, 1, or -1 to toggle it.")
class Fm1LcpScenePageTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpScenePageArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpScenePageArgs> = Fm1LcpScenePageArgs.serializer()
    override val name: String = "fm1_lcp_scene_page"
    override val description: String = "Sets the scene page (0/1) or toggles it (-1) via SCENE_PAGE."
    override fun summary(args: Fm1LcpScenePageArgs): String = "{\"page\":${args.page}}"

    override suspend fun run(args: Fm1LcpScenePageArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.page !in -1..1) return "page must be 0, 1, or -1 (toggle)"
        val p = if (args.page < 0) Lcp.NONE_7 else args.page
        val res = set.device.lcpCommand(Lcp.CMD_SCENE_PAGE, LcpCmd.scenePage(p), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpAwait(600) { it.scene != null && (args.page < 0 || it.scene.page == args.page) } ?: set.device.lcpState()
        return buildJsonObject {
            put("command", "SCENE_PAGE"); put("requested", args.page); put("scenePage", after.scene?.page)
            put("active", after.scene?.active)
        }.toString()
    }
}

@Serializable
data class Fm1LcpRecordSetArgs(
    @property:LLMDescription("Record mode 0..3: 0 off, 1 live record (starts playback if stopped), 2 arm step record (stopped only), 3 toggle")
    val mode: Int,
) : ToolArgs

@LLMDescription("Controls recording (RECORD_SET): 0 off, 1 live record, 2 arm step record (only stopped, not MOD), 3 toggle based on current state. Returns transport state.")
class Fm1LcpRecordSetTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpRecordSetArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpRecordSetArgs> = Fm1LcpRecordSetArgs.serializer()
    override val name: String = "fm1_lcp_record_set"
    override val description: String = "Sets record mode (0 off, 1 live, 2 arm step, 3 toggle) via RECORD_SET."
    override fun summary(args: Fm1LcpRecordSetArgs): String = "{\"mode\":${args.mode}}"

    override suspend fun run(args: Fm1LcpRecordSetArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.mode !in 0..3) return "mode must be 0 (off), 1 (live), 2 (arm step) or 3 (toggle)"
        val res = set.device.lcpCommand(Lcp.CMD_RECORD_SET, LcpCmd.recordSet(args.mode), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpState()
        return buildJsonObject {
            put("command", "RECORD_SET"); put("mode", args.mode)
            after.transport?.let { t ->
                put("play", t.play); put("rec", t.rec); put("rmode", t.rmode); put("songOn", t.songOn)
            }
        }.toString()
    }
}

@Serializable
data class Fm1LcpMuteSetArgs(
    @property:LLMDescription("Mute kind 0..4: 0 note mute (trk 0..9 or 13, val 0/1/2 toggle), 1 mixer mute (trk 0..7, val 0..3 where 3 toggles), 2 solo (trk 0..7, sub 0 exclusive / 1 additive, val 0/1/2), 3 kit note mute (drum track, sub=sound 0..10, val 0/1/2), 4 kit audio mute (drum track, sub=sound 0..10, val 0/1/2)")
    val kind: Int,
    @property:LLMDescription("Track number: kind 0 → 0..9 or 13 (MOD); kinds 1..4 → 0..7 (kinds 3/4 must be a drum track)")
    val trk: Int,
    @property:LLMDescription("Sub-index: solo additive flag (0/1) for kind 2; drum sound 0..10 for kinds 3/4; 0 otherwise")
    val sub: Int = 0,
    @property:LLMDescription("Value: 0 off, 1 on, 2 toggle (kind 1 also accepts 3 = toggle mix)")
    val value: Int,
) : ToolArgs

@LLMDescription("Sets note mute, mixer mute, solo, kit note mute or kit audio mute (MUTE_SET). kind 0..4 with track/sub/value as described; returns the mirrored mute state.")
class Fm1LcpMuteSetTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpMuteSetArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpMuteSetArgs> = Fm1LcpMuteSetArgs.serializer()
    override val name: String = "fm1_lcp_mute_set"
    override val description: String = "Sets mute/solo state (MUTE_SET): kind 0 note mute, 1 mix mute, 2 solo, 3 kit note mute, 4 kit audio mute."
    override fun summary(args: Fm1LcpMuteSetArgs): String =
        "{\"kind\":${args.kind},\"trk\":${args.trk},\"sub\":${args.sub},\"value\":${args.value}}"

    override suspend fun run(args: Fm1LcpMuteSetArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.kind !in 0..4) return "kind must be 0..4"
        val isDrum = s.tracks[args.trk]?.let { it.kit0 != Lcp.NONE_7 } ?: false
        val trkOk: Boolean; val subOk: Boolean; val valOk: Boolean
        when (args.kind) {
            0 -> { trkOk = args.trk in 0..9 || args.trk == 13; subOk = true; valOk = args.value in 0..2 }
            1 -> { trkOk = args.trk in 0..7; subOk = true; valOk = args.value in 0..3 }
            2 -> { trkOk = args.trk in 0..7; subOk = args.sub in 0..1; valOk = args.value in 0..2 }
            3 -> { trkOk = args.trk in 0..7 && isDrum; subOk = args.sub in 0..10; valOk = args.value in 0..2 }
            else -> { trkOk = args.trk in 0..7 && isDrum; subOk = args.sub in 0..10; valOk = args.value in 0..2 }
        }
        if (!trkOk) return "trk ${args.trk} is not valid for MUTE_SET kind ${args.kind}" + if (args.kind in 3..4 && !isDrum) " (not a known drum track)" else ""
        if (!subOk) return "sub ${args.sub} is not valid for MUTE_SET kind ${args.kind}"
        if (!valOk) return "value ${args.value} is not valid for MUTE_SET kind ${args.kind}"
        val res = set.device.lcpCommand(Lcp.CMD_MUTE_SET, LcpCmd.muteSet(args.kind, args.trk, args.sub, args.value), 800)
        LcpH.ackError(res)?.let { return it }
        val after = set.device.lcpState()
        return buildJsonObject {
            put("command", "MUTE_SET"); put("kind", args.kind); put("trk", args.trk); put("sub", args.sub); put("value", args.value)
            after.mute?.let { m ->
                putJsonObject("mute") {
                    put("noteMask", m.noteMask); put("solo", m.solo)
                    putJsonArray("mix") { m.mix.forEach { add(it) } }
                    put("kitNoteMask", m.kitNoteMask); put("kitKeyMask", m.kitKeyMask)
                }
            }
        }.toString()
    }
}

@Serializable
data class Fm1LcpBrainKeyArgs(
    @property:LLMDescription("MIDI note 1..127 (Conductor key)")
    val note: Int,
    @property:LLMDescription("true = key down, false = key up")
    val on: Boolean,
) : ToolArgs

@LLMDescription("Presses/releases a Conductor (AUX_BRAIN) key (BRAIN_KEY): note 1..127, on true/false. Tracks external notes and chord memory; records a step only when the Conductor is selected and step record is armed.")
class Fm1LcpBrainKeyTool(set: AssistantToolSet) : LcpArgsTool<Fm1LcpBrainKeyArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpBrainKeyArgs> = Fm1LcpBrainKeyArgs.serializer()
    override val name: String = "fm1_lcp_brain_key"
    override val description: String = "Presses/releases a Conductor (AUX_BRAIN) key via BRAIN_KEY (note 1..127, on true/false)."
    override fun summary(args: Fm1LcpBrainKeyArgs): String = "{\"note\":${args.note},\"on\":${args.on}}"

    override suspend fun run(args: Fm1LcpBrainKeyArgs): String {
        val s = set.device.lcpState()
        if (!s.available) return LcpH.unavailable()
        if (args.note !in 1..127) return "note must be 1..127"
        val res = set.device.lcpCommand(Lcp.CMD_BRAIN_KEY, LcpCmd.brainKey(args.note, args.on), 800)
        LcpH.ackError(res)?.let { return it }
        return buildJsonObject {
            put("command", "BRAIN_KEY"); put("ok", true); put("note", args.note); put("on", args.on)
        }.toString()
    }
}
