package fm1.core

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
 * Project and song flows that LCP only exposes through the mirrored SEL lists + asks.
 *
 * Rules enforced here:
 * - never hardcode localized menu strings: rows are resolved from the live MENU/MENU_ROW (name keywords
 *   or type); when resolution is ambiguous the tool returns the live list and asks the model to use
 *   fm1_lcp_menu_action with an explicit row number;
 * - stop the transport before project save/load;
 * - never confirm an ask on save/load without the explicit allow_* flag (the tool answers NO and reports
 *   the question);
 * - after load wait for a new proj_gen (boundary) and the requested slot;
 * - song playback is only "SEL PLAY SONG" (starts at slot 0); any other slot is honestly unsupported;
 * - SONG_STATE and commands 0x05/0x06/0x12 are not used (they do not exist in this firmware).
 */
internal object LcpMenuH {
    val tokensProject = listOf("project", "проект", "proj")
    val tokensNew = listOf("new", "нов", "созд", "create")
    val tokensSave = listOf("save", "сохр", "запис")
    val tokensCreateAsk = listOf("new", "нов", "созд", "create")
    val tokensDiscardAsk = listOf("lose", "потер", "несохран", "unsaved", "discard", "сброс")

    fun readyError(s: LcpState): String? = if (s.available) null else LcpH.unavailable()

    fun hasToken(name: String, tokens: List<String>): Boolean {
        val n = LcpH.norm(name)
        return tokens.any { n.contains(it) }
    }

    suspend fun refreshState(d: AssistantDevice): LcpState = d.lcpState()

    suspend fun closeList(d: AssistantDevice): String? {
        val s = d.lcpState()
        if (s.menu.ask) return "a yes/no question is open (\"${s.menu.menu?.title}\"); answer it with fm1_lcp_confirm first"
        if (s.menu.menu?.open == true) {
            val prev = s.menu.gen
            val res = d.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(Lcp.NAV_HOME), 700)
            LcpH.ackError(res)?.let { return it }
            d.lcpAwait(600) { it.menu.menu?.open != true || it.menu.gen != prev }
        }
        return null
    }

    suspend fun openRootList(d: AssistantDevice, navOp: Int, timeoutMs: Long = 1400): String? {
        closeList(d)?.let { return it }
        val nav = d.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(navOp), 800)
        LcpH.ackError(nav)?.let { return it }
        d.lcpAwait(700) { it.menu.menu?.open != true }
        val prevGen = d.lcpState().menu.gen
        val sel = d.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(Lcp.NAV_SEL), 800)
        LcpH.ackError(sel)?.let { return it }
        val st = d.lcpAwait(timeoutMs) { it.menu.open && it.menu.rowsComplete && it.menu.gen != prevGen }
        if (st == null) {
            val cur = d.lcpState()
            return "SEL list did not open (or rows did not finish) in time.\n" + LcpH.describeRows(cur)
        }
        return null
    }

    suspend fun openSubmenu(d: AssistantDevice, rowIdx: Int, timeoutMs: Long = 1400): String? {
        val s = d.lcpState()
        val m = s.menu.menu ?: return "no menu open"
        if (!m.open || m.ask) return "cannot open submenu while no list or a question is open"
        val row = s.menu.row(rowIdx) ?: return "row $rowIdx is unknown"
        if (row.off) return "row $rowIdx (${row.name}) is off/unusable"
        val prevGen = m.gen
        val res = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(m.gen, rowIdx, 0), 800)
        LcpH.ackError(res)?.let { return it }
        val st = d.lcpAwait(timeoutMs) { it.menu.open && it.menu.rowsComplete && it.menu.gen != prevGen }
        if (st == null) {
            return "submenu did not open (or rows did not finish).\n" + LcpH.describeRows(d.lcpState())
        }
        return null
    }

    suspend fun confirmAsk(d: AssistantDevice, yes: Boolean, timeoutMs: Long = 900): String? {
        val res = d.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(if (yes) Lcp.NAV_SEL else Lcp.NAV_HOME), 800)
        LcpH.ackError(res)?.let { return it }
        d.lcpAwait(timeoutMs) { it.menu.menu?.ask != true } ?: return "answer sent but the question still appears open"
        return null
    }

    suspend fun requestOptions(d: AssistantDevice, gen: Int, rowIdx: Int, timeoutMs: Long = 1400): Pair<String?, LcpReply.MenuOpts?> {
        val res = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(gen, rowIdx, 0, 0x7F), 800)
        LcpH.ackError(res)?.let { return it to null }
        val st = d.lcpAwait(timeoutMs) { st ->
            val op = st.menu.opts
            op != null && op.row == rowIdx && op.complete
        } ?: return "no complete MENU_OPTS for row $rowIdx within ${timeoutMs} ms" to d.lcpState().menu.opts
        return null to st.menu.opts
    }

    suspend fun stopTransport(d: AssistantDevice): String? {
        val t = d.lcpState().transport
        if (t != null && t.play == 0 && t.rec == 0) return null
        val res = d.lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(0), 800)
        LcpH.ackError(res)?.let { return it }
        d.lcpAwait(700) { it.transport?.play == 0 }
        return null
    }

    fun slotRows(s: LcpState): List<LcpReply.MenuRow> {
        val rows = s.menu.rows.values.sortedBy { it.row }.filter { r ->
            r.kind == Lcp.MR_ACTION && !r.off && hasToken(r.name, tokensProject) && !hasToken(r.name, tokensNew)
        }
        if (rows.isNotEmpty()) return rows
        // Fallback for a fully localized list: ACTION rows with a trailing number.
        return s.menu.rows.values.sortedBy { it.row }.filter { r ->
            r.kind == Lcp.MR_ACTION && !r.off && !hasToken(r.name, tokensNew) && r.name.any { it.isDigit() }
        }
    }

    fun saveRow(s: LcpState): LcpReply.MenuRow? {
        val rows = s.menu.rows.values.sortedBy { it.row }.filter { !it.off }
        val byName = rows.filter { hasToken(it.name, tokensSave) && (it.kind == Lcp.MR_CHOICE || it.kind == Lcp.MR_VALUE) }
        if (byName.size == 1) return byName.first()
        val choices = rows.filter { it.kind == Lcp.MR_CHOICE }
        if (choices.size == 1) return choices.first()
        val choiceLike = rows.filter { it.kind == Lcp.MR_CHOICE || (it.kind == Lcp.MR_VALUE && it.list) }
        return choiceLike.singleOrNull()
    }

    fun projectRow(s: LcpState): LcpReply.MenuRow? {
        val rows = s.menu.rows.values.sortedBy { it.row }.filter { !it.off }
        val byName = rows.filter { it.kind == Lcp.MR_MENU && hasToken(it.name, tokensProject) }
        if (byName.size == 1) return byName.first()
        val exact = rows.filter { it.kind == Lcp.MR_MENU && LcpH.norm(it.name).trim() in listOf("projects", "проекты", "project") }
        if (exact.size == 1) return exact.first()
        val menus = rows.filter { it.kind == Lcp.MR_MENU }
        return if (menus.size == 1) menus.first() else null
    }

    suspend fun openProjectsMenu(d: AssistantDevice): String? {
        openRootList(d, Lcp.NAV_GLO)?.let { return it }
        val s = d.lcpState()
        val row = projectRow(s) ?: return "could not identify the PROJECTS row in the GLO list (localized?); use fm1_lcp_menu + fm1_lcp_menu_action with the live row number.\n" + LcpH.describeRows(s)
        openSubmenu(d, row.row)?.let { return it }
        return null
    }

    fun projectListJson(s: LcpState): String = buildJsonObject {
        put("projSlot", s.projSlot); put("projGen", s.projGen)
        val slots = slotRows(s)
        putJsonArray("projects") {
            slots.forEachIndexed { i, r ->
                addJsonObject {
                    put("slot", i); put("row", r.row); put("name", r.name); put("value", r.value)
                    put("current", i == s.projSlot)
                }
            }
        }
        putJsonObject("menu") {
            val m = s.menu.menu
            if (m != null) {
                put("gen", m.gen); put("title", m.title); put("n", m.n); put("sel", m.sel); put("rowsComplete", s.menu.rowsComplete)
            }
            saveRow(s)?.let { r ->
                putJsonObject("saveTo") { put("row", r.row); put("name", r.name); put("value", r.value); put("type", LcpH.rowTypeName(r.type)) }
            }
            putJsonArray("rows") {
                for (i in 0 until (s.menu.menu?.n ?: 0)) {
                    val r = s.menu.row(i) ?: continue
                    addJsonObject {
                        put("row", r.row); put("type", LcpH.rowTypeName(r.type)); put("name", r.name); put("value", r.value)
                        if (r.off) put("off", true)
                    }
                }
            }
        }
    }.toString()

    suspend fun ensureSongPage(d: AssistantDevice): String? {
        var s = d.lcpState()
        if (s.menu.ask) return "a yes/no question is open; answer it with fm1_lcp_confirm first"
        if (s.menu.menu?.open == true) {
            closeList(d)?.let { return it }
            s = d.lcpState()
        }
        var tries = 0
        while (s.selected?.r2Page != Lcp.PAGE_SONG && tries < 3) {
            val prev = s.selected?.r2Page
            val res = d.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(Lcp.NAV_HOME), 800)
            LcpH.ackError(res)?.let { return it }
            d.lcpAwait(700) { it.selected?.r2Page != prev }
            s = d.lcpState()
            tries++
        }
        if (s.selected?.r2Page != Lcp.PAGE_SONG) {
            return "could not reach the Song page with UI_NAV HOME (r2_page=${s.selected?.r2Page}); navigate there manually and retry"
        }
        return null
    }

    suspend fun openSongList(d: AssistantDevice): String? {
        ensureSongPage(d)?.let { return it }
        val prevGen = d.lcpState().menu.gen
        val sel = d.lcpCommand(Lcp.CMD_UI_NAV, LcpCmd.uiNav(Lcp.NAV_SEL), 800)
        LcpH.ackError(sel)?.let { return it }
        val st = d.lcpAwait(1400) { it.menu.open && it.menu.rowsComplete && it.menu.gen != prevGen }
        if (st == null) return "Song SEL list did not open.\n" + LcpH.describeRows(d.lcpState())
        return null
    }

    fun songTokens(action: String): List<String> {
        val a = LcpH.norm(action)
        return when {
            a.contains("play") || a.contains("игр") || a.contains("start") -> listOf("play song", "play", "игр", "song")
            a.contains("clear") || a.contains("очист") -> listOf("clear", "очист")
            a.contains("insert") || a.contains("встав") -> listOf("insert", "встав")
            a.contains("dup") || a.contains("копи") || a.contains("duplic") -> listOf("dup", "duplic", "дубл", "копи")
            a.contains("del") || a.contains("удал") || a.contains("remove") -> listOf("del", "удал", "remove")
            a.contains("rise") || a.contains("riser") || a.contains("нараст") -> listOf("ris", "rise", "нараст", "подъем")
            a.contains("cut") || a.contains("срез") || a.contains("обрез") -> listOf("cut", "срез", "обрез")
            a.contains("tail") || a.contains("хвост") -> listOf("tail", "хвост")
            a.contains("loop") || a.contains("цикл") || a.contains("repeat") || a.contains("rep") -> listOf("loop", "цикл", "rep")
            a.contains("len") || a.contains("длин") -> listOf("len", "длин", "bars", "step")
            a.contains("scene") || a.contains("сцен") -> listOf("scene", "сцен")
            else -> listOf(a)
        }
    }

    fun findSongRow(s: LcpState, action: String): Pair<LcpReply.MenuRow?, String?> {
        val tokens = songTokens(action)
        val rows = s.menu.rows.values.sortedBy { it.row }.filter { !it.off && it.kind in listOf(Lcp.MR_ACTION, Lcp.MR_CHOICE, Lcp.MR_VALUE, Lcp.MR_NOTE) }
        val exact = tokens.map { it.trim() }.filter { it.length > 2 }
        val hits = rows.filter { r ->
            val n = LcpH.norm(r.name)
            tokens.any { n.contains(it) && (it.length > 2 || tokens.size == 1) }
        }
        val narrowed = if (hits.size > 1) {
            val withExact = hits.filter { r -> LcpH.norm(r.name).contains(LcpH.norm(action)) }
            if (withExact.isNotEmpty()) withExact else hits
        } else hits
        val actions = narrowed.filter { it.kind == Lcp.MR_ACTION }
        val pick = when {
            actions.size == 1 -> actions.first()
            narrowed.size == 1 -> narrowed.first()
            else -> null
        }
        if (pick == null) {
            return null to "could not resolve Song action '${action}' from the live SEL rows (${narrowed.size} candidates). Use fm1_lcp_menu + fm1_lcp_menu_action with the live row number.\n" + LcpH.describeRows(s)
        }
        return pick to null
    }
}

abstract class LcpMenuArgsTool<T : ToolArgs>(set: AssistantToolSet) : AssistantArgsTool<T>(set) {
    suspend fun d(): AssistantDevice = set.device
}

// ---- project list / save / load ----

@LLMDescription(
    "Opens the PROJECTS list through GLO -> SEL -> PROJECTS and returns the live project slots " +
        "(slot index 0-based, row, live name/value, current flag) plus the SAVE TO pick row. Also leaves the projects list open for fm1_lcp_menu_action."
)
class Fm1LcpProjectListTool(set: AssistantToolSet) : LcpNoArgTool(set, "fm1_lcp_project_list", "Open and list projects via GLO SEL PROJECTS.") {
    override suspend fun run(): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        LcpMenuH.openProjectsMenu(d)?.let { return it }
        return LcpMenuH.projectListJson(d.lcpState())
    }
}

@Serializable
data class Fm1LcpProjectSaveArgs(
    @property:LLMDescription("Destination project slot 0..15 (see fm1_lcp_project_list)")
    val slot: Int,
    @property:LLMDescription("Explicitly allow replacing an existing project when the FM-1 asks; false = the tool answers NO and reports the question (never loses data by default)")
    val allowReplace: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Saves the current LOOM-8 Control project into a slot (stop transport first, GLO->SEL->PROJECTS, pick SAVE TO option, SEL). " +
        "If the FM-1 asks to replace the target, confirms ONLY with allowReplace=true; otherwise answers NO and reports the ask. " +
        "Verifies the saved slot via a fresh STATE_BOUNDARY quota (projSlot)."
)
class Fm1LcpProjectSaveTool(set: AssistantToolSet) : LcpMenuArgsTool<Fm1LcpProjectSaveArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpProjectSaveArgs> = Fm1LcpProjectSaveArgs.serializer()
    override val name: String = "fm1_lcp_project_save"
    override val description: String = "Saves the current LOOM-8 Control project into a slot (stop transport first, GLO->SEL->PROJECTS, pick SAVE TO option, SEL). If the FM-1 asks to replace the target, confirms ONLY with allowReplace=true; otherwise answers NO and reports the ask. Verifies the saved slot via a fresh STATE_BOUNDARY quota (projSlot)."
    override fun summary(args: Fm1LcpProjectSaveArgs): String = "{\"slot\":${args.slot},\"allowReplace\":${args.allowReplace}}"

    override suspend fun run(args: Fm1LcpProjectSaveArgs): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        if (args.slot !in 0..15) return "slot must be 0..15"
        LcpMenuH.stopTransport(d)?.let { return it }
        LcpMenuH.openProjectsMenu(d)?.let { return it }
        val s = d.lcpState()
        val m = s.menu.menu ?: return "no projects menu"
        val save = LcpMenuH.saveRow(s) ?: return "could not identify the SAVE TO pick row; use fm1_lcp_menu_action.\n" + LcpH.describeRows(s)
        val (optErr, opts) = LcpMenuH.requestOptions(d, m.gen, save.row, 1400)
        if (optErr != null) return optErr
        if (opts == null) return "no options for SAVE TO row ${save.row}"
        if (opts.names.isEmpty()) return "SAVE TO options have no names (amount mode?); cannot pick slot ${args.slot}"
        if (args.slot >= opts.names.size) return "slot ${args.slot} out of range 0..${opts.names.size - 1} (firmware offers ${opts.names.size} slots)"
        val pick = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(m.gen, save.row, 0, args.slot), 800)
        LcpH.ackError(pick)?.let { return it }
        val picked = d.lcpAwait(900) { st ->
            val r = st.menu.row(save.row)
            r != null && r.value == opts.names[args.slot]
        } ?: d.lcpState()
        val pr = picked.menu.row(save.row)
        if (pr == null || pr.value != opts.names[args.slot]) {
            return "could not set SAVE TO to slot ${args.slot} (expected '${opts.names[args.slot]}', row now '${pr?.value}')"
        }
        val before = picked
        val sel = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(pr.let { picked.menu.menu?.gen ?: m.gen }, save.row, 0), 800)
        LcpH.ackError(sel)?.let { return it }
        val afterAsk = d.lcpAwait(1000) { st -> st.menu.ask || st.menu.gen != (picked.menu.menu?.gen ?: m.gen) || st.menu.menu?.open != true } ?: d.lcpState()
        if (afterAsk.menu.ask) {
            val q = afterAsk.menu.menu?.title.orEmpty()
            if (!args.allowReplace) {
                LcpMenuH.confirmAsk(d, false)?.let { return it }
                return "refused to replace an existing project: FM-1 asked \"$q\". No data was changed; call fm1_lcp_project_save with allowReplace=true to confirm."
            }
            LcpMenuH.confirmAsk(d, true)?.let { return it }
        }
        // Verify via a fresh boundary (GET_STATE): its slot is the active project slot.
        val gs = d.lcpCommand(Lcp.CMD_GET_STATE, LcpCmd.getState(0), 1500)
        LcpH.ackError(gs)?.let { return it }
        val done = d.lcpAwait(1500) { it.snapshot?.inProgress == false && it.projSlot == args.slot } ?: d.lcpState()
        if (done.projSlot != args.slot) {
            return "save was not confirmed: projSlot is ${done.projSlot}, expected ${args.slot} (FM-1 may have refused: recording active, transport playing, or slot not writable)"
        }
        return buildJsonObject {
            put("saved", true); put("slot", args.slot); put("projSlot", done.projSlot); put("projGen", done.projGen)
            put("previousSlot", before.projSlot)
            put("askConfirmed", afterAsk.menu.ask && args.allowReplace)
        }.toString()
    }
}

@Serializable
data class Fm1LcpProjectLoadArgs(
    @property:LLMDescription("Project slot 0..15 to open (see fm1_lcp_project_list)")
    val slot: Int,
    @property:LLMDescription("Explicitly allow discarding unsaved changes when the FM-1 asks (\"lose unsaved changes\"); default false = answers NO and reports the ask")
    val allowDiscard: Boolean = false,
    @property:LLMDescription("Explicitly allow creating a new project in an empty slot when the FM-1 asks (\"new project in project N?\"); default false = answers NO and reports the ask")
    val allowCreate: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Loads/opens a project slot (stop transport, GLO->SEL->PROJECTS, SEL the slot row). Never confirms a question unless the matching flag is set: " +
        "allowDiscard for losing unsaved changes, allowCreate for creating a new project in an empty slot; otherwise answers NO and reports the ask title. " +
        "Waits for a new proj_gen and the target projSlot in STATE_BOUNDARY and returns the state. Loading an empty slot creates a new project."
)
class Fm1LcpProjectLoadTool(set: AssistantToolSet) : LcpMenuArgsTool<Fm1LcpProjectLoadArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpProjectLoadArgs> = Fm1LcpProjectLoadArgs.serializer()
    override val name: String = "fm1_lcp_project_load"
    override val description: String = "Loads/opens a project slot (stop transport, GLO->SEL->PROJECTS, SEL the slot row). Never confirms a question unless the matching flag is set: allowDiscard for losing unsaved changes, allowCreate for creating a new project in an empty slot; otherwise answers NO and reports the ask title. Waits for a new proj_gen and the target projSlot in STATE_BOUNDARY and returns the state. Loading an empty slot creates a new project."
    override fun summary(args: Fm1LcpProjectLoadArgs): String =
        "{\"slot\":${args.slot},\"allowDiscard\":${args.allowDiscard},\"allowCreate\":${args.allowCreate}}"

    override suspend fun run(args: Fm1LcpProjectLoadArgs): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        if (args.slot !in 0..15) return "slot must be 0..15"
        LcpMenuH.stopTransport(d)?.let { return it }
        LcpMenuH.openProjectsMenu(d)?.let { return it }
        val s = d.lcpState()
        val m = s.menu.menu ?: return "no projects menu"
        val slots = LcpMenuH.slotRows(s)
        if (slots.isEmpty()) return "could not identify project slot rows; use fm1_lcp_menu_action.\n" + LcpH.describeRows(s)
        if (args.slot >= slots.size) return "slot ${args.slot} out of range 0..${slots.size - 1} (firmware shows ${slots.size} project rows)"
        val row = slots[args.slot]
        if (row.off) return "project slot ${args.slot} row is off/unusable now"
        val oldGen = s.projGen
        val oldSlot = s.projSlot
        if (oldSlot == args.slot) return "project slot ${args.slot} (${row.name}) is already open; nothing to load"
        val sel = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(m.gen, row.row, 0), 800)
        LcpH.ackError(sel)?.let { return it }
        val event = d.lcpAwait(1400) { st -> st.menu.ask || st.projGen != oldGen || st.menu.gen != m.gen || st.menu.menu?.open != true } ?: d.lcpState()
        var askTitle: String? = null
        if (event.menu.ask) {
            askTitle = event.menu.menu?.title.orEmpty()
            val qn = LcpH.norm(askTitle)
            val isCreate = LcpMenuH.tokensCreateAsk.any { qn.contains(it) }
            val isLose = LcpMenuH.tokensDiscardAsk.any { qn.contains(it) }
            val permitted: Boolean = when {
                isCreate && !isLose -> args.allowCreate
                isLose && !isCreate -> args.allowDiscard
                else -> args.allowCreate && args.allowDiscard
            }
            if (!permitted) {
                LcpMenuH.confirmAsk(d, false)?.let { return it }
                val need = when {
                    isCreate && !isLose -> "allowCreate=true"
                    isLose && !isCreate -> "allowDiscard=true"
                    else -> "allowDiscard=true and allowCreate=true (question text is ambiguous)"
                }
                return "refused to confirm \"$askTitle\" while loading slot ${args.slot}: pass $need to confirm. No data was changed."
            }
            LcpMenuH.confirmAsk(d, true)?.let { return it }
        }
        val loaded = d.lcpAwait(3000) { st -> st.projGen != oldGen && st.projSlot == args.slot } ?: d.lcpState()
        if (loaded.projGen == oldGen) {
            return "load did not change proj_gen (still $oldGen; projSlot=${loaded.projSlot}); the FM-1 may have refused or a question is still open. State:\n" +
                LcpH.statusJson(loaded)
        }
        if (loaded.projSlot != args.slot) {
            return "load changed proj_gen $oldGen -> ${loaded.projGen} but projSlot is ${loaded.projSlot}, expected ${args.slot}"
        }
        return buildJsonObject {
            put("loaded", true); put("slot", args.slot)
            put("oldGen", oldGen); put("projGen", loaded.projGen); put("projSlot", loaded.projSlot)
            if (askTitle != null) put("confirmedAsk", askTitle)
            put("state", LcpH.statusJson(loaded))
        }.toString()
    }
}

// ---- song ----

@Serializable
data class Fm1LcpSongPlayArgs(
    @property:LLMDescription("Song slot to start from; only 0 is supported via LCP (PLAY SONG row resets to slot 0); any other slot returns an honest unsupported error")
    val slot: Int = 0,
) : ToolArgs

@LLMDescription(
    "Starts song playback through the mirrored SEL menu on the Song page: navigates HOME to Song, opens SEL, resolves the live PLAY SONG row and SELs it. " +
        "Only slot 0 is possible via LCP (PLAY SONG row restarts from slot 0; SONG_SLOT_SELECT 0x12 and SONG_STATE are not supported by this firmware) — " +
        "any other slot is rejected honestly. Verifies TRANSPORT_STATE play=1 and song_on=1."
)
class Fm1LcpSongPlayTool(set: AssistantToolSet) : LcpMenuArgsTool<Fm1LcpSongPlayArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSongPlayArgs> = Fm1LcpSongPlayArgs.serializer()
    override val name: String = "fm1_lcp_song_play"
    override val description: String = "Starts song playback through the mirrored SEL menu on the Song page: navigates HOME to Song, opens SEL, resolves the live PLAY SONG row and SELs it. Only slot 0 is possible via LCP (PLAY SONG row restarts from slot 0; SONG_SLOT_SELECT 0x12 and SONG_STATE are not supported by this firmware) — any other slot is rejected honestly. Verifies TRANSPORT_STATE play=1 and song_on=1."
    override fun summary(args: Fm1LcpSongPlayArgs): String = "{\"slot\":${args.slot}}"

    override suspend fun run(args: Fm1LcpSongPlayArgs): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        if (args.slot != 0) {
            return "unsupported via LCP: PLAY SONG always starts from song slot 0 (LCP has no song-slot/song-state command; 0x12 SONG_SLOT_SELECT and 0x4F SONG_STATE are not supported by this firmware), requested slot ${args.slot}. Only slot 0 is allowed."
        }
        LcpMenuH.openSongList(d)?.let { return it }
        val s = d.lcpState()
        val m = s.menu.menu ?: return "no Song SEL"
        val (row, err) = LcpMenuH.findSongRow(s, "play")
        if (row == null) return err ?: "PLAY SONG row not found"
        if (row.kind != Lcp.MR_ACTION) return "row ${row.row} (${row.name}) is ${LcpH.rowTypeName(row.type)}, not an ACTION; use fm1_lcp_menu_action if it is a choice"
        val res = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(m.gen, row.row, 0), 800)
        LcpH.ackError(res)?.let { return it }
        val st = d.lcpAwait(1800) { it.transport?.songOn == 1 && it.transport?.play == 1 } ?: d.lcpState()
        return buildJsonObject {
            put("row", row.row); put("rowName", row.name)
            val t = st.transport
            put("songOn", t?.songOn); put("play", t?.play); put("bpm", (t?.bpmX10 ?: 0) / 10.0)
            if (t?.songOn != 1 || t?.play != 1) put("note", "PLAY SONG was selected but TRANSPORT_STATE did not show song_on=1/play=1; check fm1_lcp_status")
        }.toString()
    }
}

@Serializable
data class Fm1LcpSongEditSlotArgs(
    @property:LLMDescription("Song slot index 0..63 (K1 = name_slot on the Song page)")
    val slot: Int,
    @property:LLMDescription("Scene for that slot 0..31, or -1 to leave unchanged")
    val scene: Int = -1,
    @property:LLMDescription("Bars/repeat for that slot 1..64, or -1 to leave unchanged")
    val bars: Int = -1,
    @property:LLMDescription("Loop on/off (0 or 1), or -1 to leave unchanged")
    val loop: Int = -1,
) : ToolArgs

@LLMDescription(
    "Edits a song slot through the Song page's four screen knobs with PARAM_SET: K1 (pid 4) = slot 0..63, " +
        "K2 (pid 5) = scene 0..31, K3 (pid 6) = bars/repeat 1..64, K4 (pid 7) = loop 0/1. Navigates to the Song page first (HOME). " +
        "Validates against cached PARAM_DESC hi and verifies each PARAM_STATE."
)
class Fm1LcpSongEditSlotTool(set: AssistantToolSet) : LcpMenuArgsTool<Fm1LcpSongEditSlotArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSongEditSlotArgs> = Fm1LcpSongEditSlotArgs.serializer()
    override val name: String = "fm1_lcp_song_edit_slot"
    override val description: String = "Edits a song slot through the Song page's four screen knobs with PARAM_SET: K1 (pid 4) = slot 0..63, K2 (pid 5) = scene 0..31, K3 (pid 6) = bars/repeat 1..64, K4 (pid 7) = loop 0/1. Navigates to the Song page first (HOME). Validates against cached PARAM_DESC hi and verifies each PARAM_STATE."
    override fun summary(args: Fm1LcpSongEditSlotArgs): String =
        "{\"slot\":${args.slot},\"scene\":${args.scene},\"bars\":${args.bars},\"loop\":${args.loop}}"

    override suspend fun run(args: Fm1LcpSongEditSlotArgs): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        if (args.slot !in 0..63) return "slot must be 0..63"
        if (args.scene != -1 && args.scene !in 0..31) return "scene must be 0..31 or -1"
        if (args.bars != -1 && args.bars !in 1..64) return "bars must be 1..64 or -1"
        if (args.loop != -1 && args.loop !in 0..1) return "loop must be 0 or 1, or -1"
        LcpMenuH.ensureSongPage(d)?.let { return it }
        val fresh = d.lcpCommand(Lcp.CMD_GET_STATE, LcpCmd.getState(0x20), 1600)
        LcpH.ackError(fresh)?.let { return it }
        d.lcpAwait(1600) { it.snapshot?.inProgress == false } ?: delay(200)
        val writes = ArrayList<Pair<Int, Int>>().apply {
            add(Lcp.P_K1 to args.slot)
            if (args.scene >= 0) add(Lcp.P_K2 to args.scene)
            if (args.bars >= 0) add(Lcp.P_K3 to args.bars)
            if (args.loop >= 0) add(Lcp.P_K4 to args.loop)
        }
        val result = ArrayList<String>()
        var st = d.lcpState()
        for ((pid, value) in writes) {
            val desc = st.currentParam(pid)
            if (desc != null) {
                if (value > desc.hi) return "value $value for K${pid - 3} is above hi ${desc.hi} (${desc.name}); not sent"
                if (value < desc.lo) return "value $value for K${pid - 3} is below lo ${desc.lo} (${desc.name}); not sent"
            }
            val res = d.lcpCommand(Lcp.CMD_PARAM_SET, LcpCmd.paramSet(Lcp.NONE_7, pid, value), 800)
            LcpH.ackError(res)?.let { return it }
            st = d.lcpAwait(600) { it.currentParam(pid)?.value == value } ?: d.lcpState()
            val now = st.currentParam(pid)
            result.add("K${pid - 3}(${now?.name ?: pid})=${value}")
            if (now == null || now.value != value) return "PARAM_SET $pid=$value was accepted but PARAM_STATE reports ${now?.value}; state: " + LcpH.statusJson(st)
        }
        return "song slot updated: " + result.joinToString(", ")
    }
}

@Serializable
data class Fm1LcpSongActionArgs(
    @property:LLMDescription("Action keyword to resolve against the live Song SEL rows (e.g. clear, insert, dup, delete, rise, cut, tail, loop, len); localized names are matched from the live list")
    val action: String,
    @property:LLMDescription("Option index to pick for a CHOICE/LIST row (uses MENU_OPTS options), or -1 to SEL the row/run its default action")
    val pick: Int = -1,
    @property:LLMDescription("Confirm a yes/no ask triggered by the row (e.g. destructive clear/delete) — only when true; default false answers NO")
    val confirm: Boolean = false,
) : ToolArgs

@LLMDescription(
    "Invokes an action row on the Song page's mirrored SEL list (navigates HOME to Song, opens SEL, resolves the row by live name, then SELs it or picks option index " +
        "after requesting MENU_OPTS). If the action opens a yes/no question, it is answered YES only with confirm=true, otherwise NO and the ask title is returned. " +
        "Ambiguous/unresolved names return the live row list so the model can retry with fm1_lcp_menu_action."
)
class Fm1LcpSongActionTool(set: AssistantToolSet) : LcpMenuArgsTool<Fm1LcpSongActionArgs>(set) {
    override val argsSerializer: KSerializer<Fm1LcpSongActionArgs> = Fm1LcpSongActionArgs.serializer()
    override val name: String = "fm1_lcp_song_action"
    override val description: String = "Invokes an action row on the Song page's mirrored SEL list (navigates HOME to Song, opens SEL, resolves the row by live name, then SELs it or picks option index after requesting MENU_OPTS). If the action opens a yes/no question, it is answered YES only with confirm=true, otherwise NO and the ask title is returned. Ambiguous/unresolved names return the live row list so the model can retry with fm1_lcp_menu_action."
    override fun summary(args: Fm1LcpSongActionArgs): String = "{\"action\":\"${args.action}\",\"pick\":${args.pick},\"confirm\":${args.confirm}}"

    override suspend fun run(args: Fm1LcpSongActionArgs): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        if (args.action.isBlank()) return "action is required"
        LcpMenuH.openSongList(d)?.let { return it }
        val s = d.lcpState()
        val m = s.menu.menu ?: return "no Song SEL"
        val (row, err) = LcpMenuH.findSongRow(s, args.action)
        if (row == null) return err ?: "Song action row not found"
        if (args.pick >= 0) {
            val (optErr, opts) = LcpMenuH.requestOptions(d, m.gen, row.row, 1400)
            if (optErr != null) return optErr
            if (opts == null || args.pick >= opts.names.size) return "pick ${args.pick} out of range for row ${row.row} (${row.name}); options: ${LcpH.optsText(opts)}"
            val pickRes = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(m.gen, row.row, 0, args.pick), 800)
            LcpH.ackError(pickRes)?.let { return it }
            d.lcpAwait(700) { st -> st.menu.gen != m.gen || st.menu.ask || st.menu.rows[row.row]?.value == opts.names[args.pick] || st.menu.menu?.open != true }
            return "picked option ${args.pick} (${opts.names[args.pick]}) on row ${row.row} (${row.name}).\n" + LcpH.statusJson(d.lcpState())
        }
        val res = d.lcpCommand(Lcp.CMD_MENU_ROW, LcpCmd.menuRow(m.gen, row.row, 0), 800)
        LcpH.ackError(res)?.let { return it }
        val after = d.lcpAwait(900) { st -> st.menu.ask || st.menu.gen != m.gen || st.menu.menu?.open != true || st.transport != s.transport } ?: d.lcpState()
        if (after.menu.ask) {
            val q = after.menu.menu?.title.orEmpty()
            if (!args.confirm) {
                LcpMenuH.confirmAsk(d, false)?.let { return it }
                return "action '${row.name}' opened a question \"$q\"; answered NO (confirm=false). Re-run with confirm=true to confirm."
            }
            LcpMenuH.confirmAsk(d, true)?.let { return it }
            d.lcpAwait(800) { it.menu.menu?.ask != true } ?: delay(50)
        }
        return "song action '${row.name}' sent.\n" + LcpH.statusJson(d.lcpState())
    }
}

@LLMDescription("Stops song/sequencer playback (TRANSPORT_SET 0) and returns TRANSPORT_STATE (play/song_on/rec/bpm).")
class Fm1LcpSongStopTool(set: AssistantToolSet) : LcpNoArgTool(set, "fm1_lcp_song_stop", "Stop song playback (TRANSPORT_SET 0).") {
    override suspend fun run(): String {
        val d = set.device
        LcpMenuH.readyError(d.lcpState())?.let { return it }
        val res = d.lcpCommand(Lcp.CMD_TRANSPORT_SET, LcpCmd.transportSet(0), 800)
        LcpH.ackError(res)?.let { return it }
        val st = d.lcpAwait(900) { it.transport?.play == 0 && it.transport?.songOn == 0 } ?: d.lcpState()
        return buildJsonObject {
            val t = st.transport
            put("play", t?.play); put("songOn", t?.songOn); put("rec", t?.rec); put("bpm", (t?.bpmX10 ?: 0) / 10.0)
        }.toString()
    }
}
