package fm1.core

import ai.koog.agents.core.tools.ToolArgs
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End-to-end LCP tool flows on a fake LOOM-8 Control: a tiny synchronous device that mirrors MENU /
 * MENU_ROW / MENU_OPTS, ACKs commands and keeps proj_gen/slot and transport state. No hardware.
 */
private fun u14a(a: IntArray, pos: Int): Int = (a[pos] and 0x7F) or ((a[pos + 1] and 0x7F) shl 7)

class LcpToolsTest {
    private class FakeLcpDevice(val available: Boolean = true) : AssistantDevice {
        var state: LcpState = LcpState()
        val commands = ArrayList<Pair<Int, List<Int>>>()
        var revision = 10
        var clock = 1L
        var reqSeq = 0
        var projGen = 5
        var projSlot = 0
        var dirty = false
        val projectValues = mutableListOf("open, 3 scenes", "3 scenes", "empty")
        var projectPick = -1
        var pendingAsk: Pending? = null
        var nextAckOverride: Int? = null
        var trackStepMasks = Triple(0x0005, 0x0002, 0x0004)
        var brainDown = mutableSetOf<Int>()
        var songCleared = 0
        val song = intArrayOf(0, 0, 8, 0) // K1 slot, K2 scene, K3 bars, K4 loop

        sealed class Pending {
            data class Replace(val slot: Int) : Pending()
            data class Load(val slot: Int, val create: Boolean) : Pending()
            data object ClearSong : Pending()
        }

        private val page get() = state.selected?.r2Page ?: 0

        init {
            resetState()
        }

        fun resetState() {
            state = LcpState(
                available = available,
                hello = LcpReply.HelloReply(1, 1, 0, 46, 0x9F, 8, 32, 36, projGen, if (projSlot < 0) 0x7F else projSlot, revision),
                lastAck = null,
                selected = LcpReply.TrackSelected(revision, 0, 0, 0, 0),
                transport = LcpReply.TransportState(revision, 0, 0, 0, 0, 0, 0, 1200),
                scene = LcpReply.SceneState(revision, 0, 0x7F, 0, 0, 0),
                sceneMask = 1,
                patterns = LcpReply.PatternState(revision, List(8) { 0 }, List(8) { Lcp.NONE_7 }, 1L),
                projGen = projGen,
                projSlot = projSlot,
                rev = revision,
                params = paramsFor(page),
                lastUpdate = clock,
            )
        }

        private fun paramsFor(p: Int): Map<String, LcpParam> {
            val m = LinkedHashMap<String, LcpParam>()
            fun put(pid: Int, lo: Int, hi: Int, value: Int, name: String) {
                m["0:$pid"] = LcpParam(0, pid, Lcp.PF_AVAIL, lo, hi, value, null, name, value.toString())
            }
            put(0, 0, 127, 0, "MASTER")
            put(1, 0, 127, 0, "SELECT")
            if (p == Lcp.PAGE_SONG) {
                put(4, 0, 63, song[0], "K1")
                put(5, 0, 31, song[1], "K2")
                put(6, 1, 64, song[2], "K3")
                put(7, 0, 1, song[3], "K4")
            } else {
                for (pid in 4..7) put(pid, 0, 127, 0, "K${pid - 3}")
            }
            return m
        }

        private fun setPage(p: Int) {
            val s = state.selected ?: LcpReply.TrackSelected(revision, 0, 0, 0, p)
            state = state.copy(selected = s.copy(rev = revision, r2Page = p), params = paramsFor(p), lastUpdate = ++clock)
        }

        private fun row(gen: Int, idx: Int, type: Int, name: String, value: String) = LcpReply.MenuRow(gen, idx, type, name, value)

        private fun openMenu(gen: Int, title: String, rows: List<LcpReply.MenuRow>, ask: Boolean = false) {
            val flags = Lcp.MF_OPEN or (if (ask) Lcp.MF_ASK else 0)
            state = state.copy(
                menu = LcpMenuState(
                    menu = LcpReply.Menu(flags, gen, 1, rows.size, 0, 0, rows.size, title),
                    rows = rows.associateBy { it.row }, opts = null,
                ),
                lastUpdate = ++clock,
            )
        }

        private fun closedMenu(gen: Int) = LcpMenuState(LcpReply.Menu(0, 0, 0, 0, 0, 0, 0, ""), emptyMap(), null)

        private fun closeMenu() {
            val g = state.menu.menu?.gen ?: 0
            state = state.copy(menu = closedMenu(g), lastUpdate = ++clock)
        }

        fun openAsk(title: String, pending: Pending) {
            pendingAsk = pending
            openMenu(40, title, emptyList(), ask = true)
        }

        private fun openGlo() {
            openMenu(
                100, "GLO",
                listOf(
                    row(100, 0, Lcp.MR_MENU, "PROJECTS", "Project 1 (open)"),
                    row(100, 1, Lcp.MR_ACTION, "MIXER", ""),
                ),
            )
        }

        private fun openProjects() {
            val rows = ArrayList<LcpReply.MenuRow>()
            rows += row(101, 0, Lcp.MR_ACTION, "PROJECT 1", projectValues[0])
            rows += row(101, 1, Lcp.MR_ACTION, "PROJECT 2", projectValues[1])
            rows += row(101, 2, Lcp.MR_ACTION, "PROJECT 3", projectValues[2])
            rows += row(101, 3, Lcp.MR_CHOICE, "SAVE TO", "Project ${projectPick.coerceAtLeast(0) + 1}")
            rows += row(101, 4, Lcp.MR_ACTION, "NEW PROJECT", "")
            openMenu(101, "PROJECTS", rows)
        }

        private fun updateProjectsMenu() {
            val rows = ArrayList<LcpReply.MenuRow>()
            rows += row(101, 0, Lcp.MR_ACTION, "PROJECT 1", projectValues[0])
            rows += row(101, 1, Lcp.MR_ACTION, "PROJECT 2", projectValues[1])
            rows += row(101, 2, Lcp.MR_ACTION, "PROJECT 3", projectValues[2])
            rows += row(101, 3, Lcp.MR_CHOICE, "SAVE TO", "Project ${projectPick.coerceAtLeast(0) + 1}")
            rows += row(101, 4, Lcp.MR_ACTION, "NEW PROJECT", "")
            openMenu(101, "PROJECTS", rows)
        }

        private fun openSong() {
            openMenu(
                70, "SONG",
                listOf(
                    row(70, 0, Lcp.MR_ACTION, "PLAY SONG", ""),
                    row(70, 1, Lcp.MR_ACTION, "CLEAR SONG", ""),
                    row(70, 2, Lcp.MR_CHOICE, "LOOP LEAD", "2 bars"),
                    row(70, 3, Lcp.MR_ACTION, "INSERT SCENE", ""),
                ),
            )
        }

        private fun saveNow(slot: Int) {
            projSlot = slot
            projectPick = -1
            projectValues[slot] = "open, 3 scenes"
            dirty = false
            if (state.projSlot != slot) revision++
            state = state.copy(projSlot = slot, projGen = projGen, rev = revision, menu = closedMenu(state.menu.menu?.gen ?: 0), lastUpdate = ++clock)
            pendingAsk = null
        }

        private fun loadNow(slot: Int) {
            projGen++
            projSlot = slot
            projectValues[slot] = "open, 3 scenes"
            dirty = false
            revision++
            state = state.copy(
                projGen = projGen, projSlot = slot, rev = revision, menu = closedMenu(state.menu.menu?.gen ?: 0),
                snapshot = LcpSnapshot(false, reqSeq, projGen, slot, revision, ++clock),
                lastUpdate = ++clock,
            )
            pendingAsk = null
        }

        fun setTransport(play: Int, songOn: Int) {
            val t = state.transport ?: LcpReply.TransportState(revision, 0, 0, 0, 0, 0, 0, 1200)
            state = state.copy(transport = t.copy(rev = revision, play = play, songOn = songOn), lastUpdate = ++clock)
        }

        private fun menuRowArgs(args: List<Int>): Triple<Int, Int, Int> {
            val gen = args[0]; val r = args[1]; val delta = Lcp.signed7Decode(args[2])
            return Triple(gen, r, delta)
        }

        private fun optArg(args: List<Int>): Int = if (args.size >= 6) Lcp.u14(args, 4) else if (args.size == 4) args[3] else -1

        private fun handle(cmd: Int, a: IntArray, req: Int): Int {
            val args = a.toList()
            when (cmd) {
                Lcp.CMD_HELLO, Lcp.CMD_BYE -> return Lcp.ERR_OK
                Lcp.CMD_GET_STATE -> {
                    state = state.copy(
                        snapshot = LcpSnapshot(false, req, projGen, projSlot, revision, ++clock),
                        lastUpdate = ++clock,
                    )
                    return Lcp.ERR_OK
                }
                Lcp.CMD_UI_NAV -> {
                    when (a[0]) {
                        Lcp.NAV_SEL -> {
                            val ask = pendingAsk
                            if (ask != null) return answerAsk(true)
                            when {
                                page == Lcp.PAGE_SONG -> openSong()
                                page == 10 -> openGlo()
                                else -> return Lcp.ERR_STATE
                            }
                        }
                        Lcp.NAV_HOME -> {
                            val ask = pendingAsk
                            if (ask != null) return answerAsk(false)
                            closeMenu()
                            setPage(if (page == Lcp.PAGE_SONG) 0 else if (page == 0) Lcp.PAGE_SONG else 0)
                        }
                        Lcp.NAV_GLO -> {
                            closeMenu()
                            setPage(10)
                        }
                        Lcp.NAV_GLO_MIX -> setPage(10)
                        else -> {}
                    }
                    return Lcp.ERR_OK
                }
                Lcp.CMD_MENU_ROW -> {
                    val (gen, r, delta) = menuRowArgs(args)
                    val opt = optArg(args)
                    if (r >= 0x40) {
                        val pid = r - 0x40
                        val names = when (pid) {
                            8 -> listOf("FM", "FM2", "FB")
                            4 -> listOf("slot 0", "slot 1")
                            else -> listOf("a", "b")
                        }
                        val amount = pid != 8
                        val p = state.currentParam(pid)
                        val opts = LcpReply.MenuOpts(gen, r, if (amount) 0 else names.size, 0, 0, names.size, names, amount, p?.hi, p?.value)
                        state = state.copy(menu = state.menu.copy(opts = opts), lastUpdate = ++clock)
                        return Lcp.ERR_OK
                    }
                    val m = state.menu.menu
                    if (m == null || !m.open || m.ask || gen != m.gen) return Lcp.ERR_STATE
                    if (delta != 0) return Lcp.ERR_OK
                    if (opt == 0x7F) {
                        if (m.gen == 101 && r == 3) {
                            val names = projectValues.indices.map { "Project ${it + 1}" }
                            val cur = if (projectPick in names.indices) projectPick else projSlot
                            val opts = LcpReply.MenuOpts(gen, r, 3, cur, 0, 3, names, false, null, null)
                            state = state.copy(menu = state.menu.copy(opts = opts), lastUpdate = ++clock)
                            return Lcp.ERR_OK
                        }
                        if (m.gen == 70 && r == 2) {
                            val names = listOf("2 bars", "4 bars", "8 bars")
                            val opts = LcpReply.MenuOpts(gen, r, 3, 0, 0, 3, names, false, null, null)
                            state = state.copy(menu = state.menu.copy(opts = opts), lastUpdate = ++clock)
                            return Lcp.ERR_OK
                        }
                        return Lcp.ERR_STATE
                    }
                    if (opt >= 0) {
                        if (m.gen == 101 && r == 3) {
                            projectPick = opt
                            updateProjectsMenu()
                            return Lcp.ERR_OK
                        }
                        if (m.gen == 70 && r == 2) {
                            val names = listOf("2 bars", "4 bars", "8 bars")
                            if (opt >= names.size) return Lcp.ERR_RANGE
                            val rows = state.menu.rows.toMutableMap()
                            rows[r] = row(gen, r, Lcp.MR_CHOICE, "LOOP LEAD", names[opt])
                            state = state.copy(menu = state.menu.copy(rows = rows), lastUpdate = ++clock)
                            return Lcp.ERR_OK
                        }
                        return Lcp.ERR_STATE
                    }
                    // SEL the row.
                    if (m.gen == 100 && r == 0) { openProjects(); return Lcp.ERR_OK }
                    if (m.gen == 101) {
                        if (r == 3) {
                            val target = if (projectPick >= 0) projectPick else projSlot
                            if (target != projSlot && projectValues[target] != "empty") {
                                openAsk("Replace project ${target + 1}?", Pending.Replace(target))
                            } else saveNow(target)
                            return Lcp.ERR_OK
                        }
                        if (r in 0..2) {
                            if (r == projSlot) return Lcp.ERR_OK
                            when {
                                projectValues[r] == "empty" -> openAsk("New project in project ${r + 1}?", Pending.Load(r, create = true))
                                dirty -> openAsk("Lose unsaved changes?", Pending.Load(r, create = false))
                                else -> loadNow(r)
                            }
                            return Lcp.ERR_OK
                        }
                        return Lcp.ERR_OK
                    }
                    if (m.gen == 70) {
                        when (r) {
                            0 -> { setTransport(1, 1); closeMenu() }
                            1 -> openAsk("Clear song?", Pending.ClearSong)
                            3 -> closeMenu()
                        }
                        return Lcp.ERR_OK
                    }
                    return Lcp.ERR_OK
                }
                Lcp.CMD_TRANSPORT_SET -> {
                    val mode = a[0]
                    val t = state.transport
                    when (mode) {
                        0 -> setTransport(0, 0)
                        1 -> setTransport(1, t?.songOn ?: 0)
                        2 -> setTransport(1, t?.songOn ?: 0)
                        4 -> setTransport(if (t?.play == 1) 0 else 1, t?.songOn ?: 0)
                        else -> return Lcp.ERR_UNSUP
                    }
                    return Lcp.ERR_OK
                }
                Lcp.CMD_TEMPO_SET -> {
                    val x = u14a(a, 0)
                    if (x < 400 || x > 2200) return Lcp.ERR_RANGE
                    val t = state.transport ?: LcpReply.TransportState(revision, 0, 0, 0, 0, 0, 0, 1200)
                    state = state.copy(transport = t.copy(rev = revision, bpmX10 = x), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_SELECT_TRACK -> {
                    val trk = a[0]
                    if (trk > 13) return Lcp.ERR_RANGE
                    val s = state.selected ?: LcpReply.TrackSelected(revision, 0, 0, 0, page)
                    state = state.copy(selected = s.copy(rev = revision, uiTrk = trk, instTrk = trk), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PARAM_SET -> {
                    val trk = if (a[0] == Lcp.NONE_7) state.currentInstTrk() else a[0]
                    val pid = a[1]
                    val v = u14a(a, 2)
                    val p = state.param(trk, pid) ?: return Lcp.ERR_STATE
                    if (v > p.hi || v < p.lo) return Lcp.ERR_RANGE
                    val np = p.copy(value = v, text = v.toString())
                    state = state.copy(params = state.params + ("$trk:$pid" to np), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PARAM_DELTA -> {
                    val trk = if (a[0] == Lcp.NONE_7) state.currentInstTrk() else a[0]
                    val pid = a[1]
                    val d = Lcp.signed7Decode(a[2])
                    val p = state.param(trk, pid) ?: return Lcp.ERR_STATE
                    val nv = (p.value + d).coerceIn(p.lo, p.hi)
                    val np = p.copy(value = nv, text = nv.toString())
                    state = state.copy(params = state.params + ("$trk:$pid" to np), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_SCENE_SELECT, Lcp.CMD_SCENE_CREATE -> {
                    val scene = a[0] and 0x1F
                    val flags = if (a.size > 1) a[1] else 0
                    val bit = 1 shl scene
                    val mask = if (cmd == Lcp.CMD_SCENE_CREATE) state.sceneMask or bit else state.sceneMask
                    val s = state.scene ?: LcpReply.SceneState(revision, 0, 0x7F, 0, 0, 0)
                    val active = if (cmd == Lcp.CMD_SCENE_CREATE && flags == 0) s.active else scene
                    state = state.copy(sceneMask = mask, scene = s.copy(rev = revision, active = active, cued = if (cmd == Lcp.CMD_SCENE_SELECT && s.active != scene) scene else s.cued), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_SCENE_CLEAR -> {
                    val scene = a[0] and 0x1F
                    state = state.copy(sceneMask = state.sceneMask and (1 shl scene).inv(), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PATTERN_SELECT -> {
                    val trk = a[0]; val pat = a[1]
                    val p0 = state.patterns ?: return Lcp.ERR_STATE
                    if (trk > 7) return Lcp.ERR_RANGE
                    val pats = p0.pat.toMutableList(); pats[trk] = pat
                    val used = if (pat in 0..7) p0.usedMask or (1L shl (trk * 8 + pat)) else p0.usedMask
                    state = state.copy(patterns = p0.copy(pat = pats, usedMask = used, rev = revision), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PATTERN_CLEAR -> {
                    val trk = a[0]; val pat = a[1]
                    val p0 = state.patterns ?: return Lcp.ERR_STATE
                    if (trk > 7) return Lcp.ERR_RANGE
                    val used = p0.usedMask and (1L shl (trk * 8 + pat)).inv()
                    val pats = p0.pat.toMutableList(); if (pats[trk] == pat) pats[trk] = Lcp.NONE_7
                    state = state.copy(patterns = p0.copy(pat = pats, usedMask = used, rev = revision), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PATTERN_CLONE -> {
                    val trk = a[0]; val src = a[1]; val dst = a[2]; val flags = if (a.size > 3) a[3] else 0
                    val p0 = state.patterns ?: return Lcp.ERR_STATE
                    if (src > 7 || dst > 7) return Lcp.ERR_RANGE
                    if ((flags and 2) == 0 && (p0.usedMask shr (trk * 8 + dst) and 1L) == 1L) return Lcp.ERR_STATE
                    val used = p0.usedMask or (1L shl (trk * 8 + dst))
                    state = state.copy(patterns = p0.copy(usedMask = used, rev = revision), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PATTERN_LEN -> {
                    val trk = a[0]; val len = u14a(a, 1)
                    if (trk > 13 || len < 1 || len > 256) return Lcp.ERR_RANGE
                    return Lcp.ERR_OK
                }
                Lcp.CMD_CLIP_PASTE -> return Lcp.ERR_OK
                Lcp.CMD_TRACK_STEPS_GET -> {
                    val trk = if (a[0] == Lcp.NONE_7) state.currentInstTrk() else a[0]
                    val pgn = a[1]
                    val (sm, tm, hm) = trackStepMasks
                    val ts = LcpReply.TrackSteps(revision, trk, pgn, 16, sm, tm, hm)
                    state = state.copy(trackSteps = state.trackSteps + ("$trk:$pgn" to ts), rev = revision, lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_STEP_PAD -> {
                    val trk = if (a[0] == Lcp.NONE_7) state.currentInstTrk() else a[0]
                    val pgn = a[1]
                    val step = a[2] and 0x0F
                    val down = a[3] == 1
                    if (down) return Lcp.ERR_OK
                    val old = state.steps(trk, pgn) ?: LcpReply.TrackSteps(revision, trk, pgn, 16, 0, 0, 0)
                    val ns = old.copy(rev = revision, step = old.step xor (1 shl step))
                    state = state.copy(trackSteps = state.trackSteps + ("$trk:$pgn" to ns), rev = revision, lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_PRESET_STEP -> {
                    val trk = a[0]; val dir = Lcp.signed7Decode(a[1])
                    if (trk != Lcp.NONE_7 && trk > 7) return Lcp.ERR_RANGE
                    if (dir == 0) return Lcp.ERR_RANGE
                    if (a.size >= 3 && a[2] > 10) return Lcp.ERR_RANGE
                    return Lcp.ERR_OK
                }
                Lcp.CMD_SCENE_PAGE -> {
                    val p = a[0]
                    val sc = state.scene ?: LcpReply.SceneState(revision, 0, 0x7F, 0, 0, 0)
                    val np = when (p) { 0, 1 -> p; Lcp.NONE_7 -> sc.page xor 1; else -> return Lcp.ERR_RANGE }
                    state = state.copy(scene = sc.copy(rev = revision, page = np), lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_RECORD_SET -> {
                    val mode = a[0]
                    if (mode > 3) return Lcp.ERR_RANGE
                    val t = state.transport ?: LcpReply.TransportState(revision, 0, 0, 0, 0, 0, 0, 1200)
                    when (mode) {
                        0 -> state = state.copy(transport = t.copy(rev = revision, rec = 0), lastUpdate = ++clock)
                        1 -> state = state.copy(transport = t.copy(rev = revision, play = 1, rec = 1), lastUpdate = ++clock)
                        2 -> state = state.copy(transport = t.copy(rev = revision, rec = 1), lastUpdate = ++clock)
                        3 -> state = state.copy(transport = t.copy(rev = revision, rec = if (t.rec == 1) 0 else 1), lastUpdate = ++clock)
                    }
                    return Lcp.ERR_OK
                }
                Lcp.CMD_MUTE_SET -> {
                    val k = a[0]; val trk = a[1]; val sub = a[2]; val v = a[3]
                    if (k > 4) return Lcp.ERR_RANGE
                    if (k == 0) {
                        if (trk >= 10 && trk != 13) return Lcp.ERR_RANGE
                        val m = state.mute ?: LcpReply.MuteState(revision, 0, 0, List(8) { 0 }, 0, 0)
                        val bit = if (trk == 13) 10 else trk
                        val cur = (m.noteMask shr bit) and 1
                        val want = if (v == 2) 1 - cur else v
                        val nm = if (want == 1) m.noteMask or (1 shl bit) else m.noteMask and (1 shl bit).inv()
                        state = state.copy(mute = m.copy(rev = revision, noteMask = nm), lastUpdate = ++clock)
                    } else {
                        if (trk > 7) return Lcp.ERR_RANGE
                        if (k in 3..4 && sub > 10) return Lcp.ERR_RANGE
                    }
                    return Lcp.ERR_OK
                }
                Lcp.CMD_BRAIN_KEY -> {
                    val note = a[0]; val on = a[1]
                    if (note !in 1..127 || on > 1) return Lcp.ERR_RANGE
                    if (on == 1) brainDown += note else brainDown -= note
                    return Lcp.ERR_OK
                }
                Lcp.CMD_DRUM_STEPS_GET -> {
                    val trk = a[0]; val sound = a[1]; val pgn = a[2]
                    val len = 16
                    val masks = if (sound == Lcp.NONE_7) (0..10).associateWith { 0 } else mapOf(sound to 0)
                    val page0 = LcpDrumPage(trk, pgn, len, masks)
                    val filtered = state.drumSteps.filterKeys { it != "$trk:$pgn" }
                    state = state.copy(drumSteps = filtered + ("$trk:$pgn" to page0), rev = revision, lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                Lcp.CMD_DRUM_STEP_TOGGLE -> {
                    val trk = a[0]; val sound = a[1]; val step = u14a(a, 2)
                    val pgn = 0
                    val old = state.drum(trk, pgn) ?: LcpDrumPage(trk, pgn, 16, (0..10).associateWith { 0 })
                    val mask = (old.masks[sound] ?: 0) xor (1 shl (step % 16))
                    val np = old.copy(masks = old.masks + (sound to mask))
                    state = state.copy(drumSteps = state.drumSteps + ("$trk:$pgn" to np), rev = revision, lastUpdate = ++clock)
                    return Lcp.ERR_OK
                }
                else -> return Lcp.ERR_UNSUP
            }
        }

        private fun answerAsk(yes: Boolean): Int {
            val p = pendingAsk
            pendingAsk = null
            if (!yes) { closeMenu(); return Lcp.ERR_OK }
            when (p) {
                is Pending.Replace -> saveNow(p.slot)
                is Pending.Load -> loadNow(p.slot)
                Pending.ClearSong -> { songCleared++; closeMenu() }
                null -> {}
            }
            return Lcp.ERR_OK
        }

        override suspend fun lcpState(): LcpState = state

        override suspend fun lcpAwait(timeoutMs: Long, predicate: (LcpState) -> Boolean): LcpState? =
            state.takeIf(predicate)

        override suspend fun lcpCommand(cmd: Int, args: IntArray, timeoutMs: Long): LcpCommandResult {
            if (!available) return LcpCommandResult(ok = false, error = LCP_UNAVAILABLE)
            commands += cmd to args.toList()
            val req = ++reqSeq
            val ov = nextAckOverride
            if (ov != null) {
                nextAckOverride = null
                return LcpCommandResult(ok = false, ack = LcpReply.Ack(req, cmd, ov, revision))
            }
            val status = handle(cmd, args, req)
            return LcpCommandResult(ok = status == Lcp.ERR_OK, ack = LcpReply.Ack(req, cmd, status, revision))
        }

        override suspend fun connect(): DeviceSnapshot = DeviceSnapshot(connected = true)
        override suspend fun disconnect() {}
        var snap: DeviceSnapshot = DeviceSnapshot(
            connected = true, name = "LOOM-8 0.47", firmware = "loom8", version = "v0.47", source = "sr",
            lcp = available, lcpReason = if (available) "ok" else "no_hello_reply",
        )
        override suspend fun snapshot(): DeviceSnapshot = snap
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = true
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = true
        override suspend fun master(value: Int): Boolean = true
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = true
        override suspend fun stop(): Boolean = true
        override suspend fun setFirmware(fw: Fm1Firmware) {}
    }

    private fun set(d: FakeLcpDevice) = AssistantToolSet(d, maxOps = 500)


    private fun has(d: FakeLcpDevice, cmd: Int, pred: (List<Int>) -> Boolean): Boolean =
        d.commands.any { it.first == cmd && pred(it.second) }

    @Test fun stockLoom8ReportsLcpUnavailableAndNeverSendsCommands() = runBlocking {
        val d = FakeLcpDevice(available = false)
        val s = set(d)
        val msg = "LCP недоступен: установи/перешей LOOM-8 Control (0.47)"
        assertContains(s.lcpStatus.execute(ToolArgs.Empty()), msg)
        assertContains(s.lcpMenu.execute(ToolArgs.Empty()), msg)
        assertContains(s.lcpProjectList.execute(ToolArgs.Empty()), msg)
        assertContains(s.lcpSongStop.execute(ToolArgs.Empty()), msg)
        assertContains(s.lcpParamSet.execute(Fm1LcpParamSetArgs(trk = 0, pid = 0, value = 10)), msg)
        assertTrue(d.commands.isEmpty(), "no LCP command may be sent to a stock unit")
    }

    @Test fun stockLoom8V047StatusIsStructuredAndLatchesLcpOff() = runBlocking {
        val d = FakeLcpDevice(available = false)
        val s = set(d)
        val status = s.lcpStatus.execute(ToolArgs.Empty())
        assertContains(status, "\"available\":false")
        assertContains(status, "\"reason\":\"no_hello_reply\"")
        assertContains(status, "\"name\":\"LOOM-8 0.47\"")
        assertContains(status, "\"firmware\":\"loom8\"")
        assertContains(status, "\"version\":\"v0.47\"")
        assertContains(status, "\"source\":\"sr\"")
        assertContains(status, "\"helloTimeoutMs\":1200")
        assertContains(status, "LCP недоступен: установи/перешей LOOM-8 Control (0.47)")
        assertContains(status, "LOOM-8 Control (0.47)")
        assertFalse(status.contains("Endpoint"), "LCP unavailability is never an endpoint problem: $status")
        assertFalse(status.contains("API key"), status)
        assertFalse(status.contains("Model"), status)
        // After available:false the tool set refuses any further LCP tool without touching the device.
        val again = s.lcpMenu.execute(ToolArgs.Empty())
        assertContains(again, "не повторяй LCP-инструменты")
        val tempo = s.lcpTempo.execute(Fm1LcpTempoArgs(bpm = 130.0))
        assertContains(tempo, "не повторяй LCP-инструменты")
        assertTrue(d.commands.isEmpty(), "latched LCP tools must not send commands")
    }

    @Test fun control047HelloIsAvailableThroughStatusTool() = runBlocking {
        val d = FakeLcpDevice(available = true)
        d.state = d.state.copy(hello = LcpReply.HelloReply(1, 1, 0, 47, Lcp.CAPS_047, 8, 32, 36, d.projGen, d.projSlot, d.revision))
        d.snap = d.snap.copy(lcp = true, lcpReason = "ok")
        val out = set(d).lcpStatus.execute(ToolArgs.Empty())
        assertContains(out, "\"available\":true")
        assertContains(out, "\"firmware\":\"0.47\"")
        assertContains(out, "\"caps\":415")
    }

    @Test fun readOnlyLcpPollsAreNotBlockedByRepeatGuardButMutationsStillAre() = runBlocking {
        val d = FakeLcpDevice(available = true)
        val s = set(d)
        repeat(3) {
            val st = s.lcpStatus.execute(ToolArgs.Empty())
            assertContains(st, "\"available\":true")
            assertFalse(st.contains("повторный вызов"), st)
        }
        repeat(3) {
            val menu = s.lcpMenu.execute(ToolArgs.Empty())
            assertFalse(menu.contains("повторный вызов"), menu)
        }
        val a = Fm1LcpTempoArgs(bpm = 131.0)
        assertFalse(s.lcpTempo.execute(a).contains("повторный вызов"))
        assertFalse(s.lcpTempo.execute(a).contains("повторный вызов"))
        val third = s.lcpTempo.execute(a)
        assertContains(third, "повторный вызов")
        assertContains(third, "без прогресса")
        assertEquals(2, d.commands.count { it.first == Lcp.CMD_TEMPO_SET }, "blocked 3rd mutation must not reach the device")
    }

    @Test fun lcpUnavailableReasonCodesAndLateHelloAreReported() = runBlocking {
        val stock = DeviceSnapshot(
            connected = true, name = "LOOM-8 0.47", firmware = "loom8", version = "v0.47", source = "sr",
            lcp = false, lcpReason = "no_hello_reply",
        )
        val cases = listOf(
            DeviceSnapshot(connected = false) to "not_connected",
            DeviceSnapshot(connected = true, firmware = "x0x") to "x0x_firmware",
            DeviceSnapshot(connected = true, firmware = "loom8", lcp = false, lcpReason = "send_failed") to "send_failed",
            stock to "no_hello_reply",
            DeviceSnapshot(connected = true, firmware = "loom8", lcp = true, lcpReason = "ok") to "state_unavailable",
        )
        for ((snap, reason) in cases) {
            val out = LcpH.unavailableJson(snap)
            assertContains(out, "\"available\":false")
            assertContains(out, "\"reason\":\"$reason\"")
            assertFalse(out.contains("Endpoint"), out)
            assertFalse(out.contains("API key"), out)
        }
        val stockOut = LcpH.unavailableJson(stock)
        assertContains(stockOut, "LOOM-8 Control (0.47)")
        assertContains(stockOut, "\"helloTimeoutMs\":1200")
        assertContains(stockOut, "\"name\":\"LOOM-8 0.47\"")

        // A late HELLO_REPLY (after the handshake window) still activates LCP and the snapshot reports lcp:true/ok.
        val late = LcpState().apply(
            LcpReply.HelloReply(1, 1, 0, 47, Lcp.CAPS_047, 8, 32, 36, 5, 0, 10),
            77L,
        )
        assertTrue(late.available, "late HELLO_REPLY must flip LCP available")
        val status = LcpH.statusJson(late)
        assertContains(status, "\"available\":true")
        assertContains(status, "\"firmware\":\"0.47\"")
        val snap = stock.copy(lcp = true, lcpReason = "ok")
        val snapJson = AssistantToolSet.snapshotJson(snap)
        assertContains(snapJson, "\"lcp\":true")
        assertContains(snapJson, "\"lcpReason\":\"ok\"")

        // fm1_status on a stock unit carries the reason so the model can explain it without retrying LCP.
        val d = FakeLcpDevice(available = false)
        val statusOut = set(d).status.execute(ToolArgs.Empty())
        assertContains(statusOut, "\"lcpReason\":\"no_hello_reply\"")
        assertFalse(statusOut.contains("\"lcp\":true"), "stock unit is never reported as LCP active")
    }

    @Test fun ackErrorsAndBasicCommandsUpdateState() = runBlocking {
        val d = FakeLcpDevice()
        val s = set(d)
        val out0 = s.lcpStatus.execute(ToolArgs.Empty())
        assertContains(out0, "projGen")
        val badHi = s.lcpParamSet.execute(Fm1LcpParamSetArgs(trk = 0, pid = 0, value = 200))
        assertContains(badHi, "above cached hi 127")
        assertFalse(has(d, Lcp.CMD_PARAM_SET) { it[1] == 0 }, "invalid value is rejected before sending")
        d.nextAckOverride = Lcp.ERR_RANGE
        val badAck = s.lcpParamSet.execute(Fm1LcpParamSetArgs(trk = 0, pid = 0, value = 10))
        assertContains(badAck, "RANGE")
        assertContains(badAck, "0x08")

        val ok = s.lcpParamSet.execute(Fm1LcpParamSetArgs(trk = 0, pid = 0, value = 100))
        assertContains(ok, "100")
        assertTrue(has(d, Lcp.CMD_PARAM_SET) { it[1] == 0 && Lcp.u14(it, 2) == 100 })

        val delta = s.lcpParamDelta.execute(Fm1LcpParamDeltaArgs(trk = 0, pid = 0, delta = 3))
        assertContains(delta, "3")
        assertTrue(has(d, Lcp.CMD_PARAM_DELTA) { it[1] == 0 && Lcp.signed7Decode(it[2]) == 3 })

        val opts = s.lcpParamOptions.execute(Fm1LcpParamOptionsArgs(pid = 8))
        assertContains(opts, "FM2")
        assertTrue(has(d, Lcp.CMD_MENU_ROW) { it[1] == 0x48 && it.size == 4 && it[3] == 0x7F })

        val sel = s.lcpSelectTrack.execute(Fm1LcpSelectTrackArgs(trk = 3))
        assertContains(sel, "instTrk")
        assertEquals(3, d.state.selected?.instTrk)

        val tr = s.lcpTransport.execute(Fm1LcpTransportArgs(mode = "play"))
        assertContains(tr, "play")
        assertEquals(1, d.state.transport?.play)
        val tempo = s.lcpTempo.execute(Fm1LcpTempoArgs(bpm = 128.0))
        assertContains(tempo, "128")
        assertEquals(1280, d.state.transport?.bpmX10)

        val sc = s.lcpSceneCreate.execute(Fm1LcpSceneCreateArgs(scene = 4, switch = true))
        assertContains(sc, "sceneMask")
        assertTrue(d.state.sceneMask and (1 shl 4) != 0)
        val scs = s.lcpSceneSelect.execute(Fm1LcpSceneSelectArgs(scene = 7))
        assertContains(scs, "scene")
        val scc = s.lcpSceneClear.execute(Fm1LcpSceneClearArgs(scene = 4))
        assertContains(scc, "sceneMask")

        val pat = s.lcpPatternSelect.execute(Fm1LcpPatternSelectArgs(trk = 0, pat = 2))
        assertContains(pat, "pat")
        val clone = s.lcpPatternClone.execute(Fm1LcpPatternCloneArgs(trk = 0, src = 2, dst = 3))
        assertContains(clone, "cloned")
        val cloneAgain = s.lcpPatternClone.execute(Fm1LcpPatternCloneArgs(trk = 0, src = 2, dst = 3))
        assertContains(cloneAgain, "STATE") // firmware rejects overwriting a used destination without overwrite=true
        val cloneForce = s.lcpPatternClone.execute(Fm1LcpPatternCloneArgs(trk = 0, src = 2, dst = 3, overwrite = true))
        assertContains(cloneForce, "cloned")
        val len = s.lcpPatternLength.execute(Fm1LcpPatternLenArgs(trk = 0, len = 32))
        assertContains(len, "32")
        val clr = s.lcpPatternClear.execute(Fm1LcpPatternClearArgs(trk = 0, pat = 2))
        assertContains(clr, "cleared")
        val paste = s.lcpClipPaste.execute(Fm1LcpClipPasteArgs(kind = "pattern", srcTrk = 0, srcPat = 1, dstTrk = 1, dstPat = 2))
        assertContains(paste, "paste ok")
        assertTrue(has(d, Lcp.CMD_CLIP_PASTE) { it.isNotEmpty() })

        d.state = d.state.copy(trackSteps = d.state.trackSteps + ("5:7" to LcpReply.TrackSteps(10, 5, 7, 16, 0x0001, 0, 0)))
        val ts = s.lcpTrackSteps.execute(Fm1LcpTrackStepsArgs(trk = 0, page = 0))
        assertContains(ts, "\"trk\":0,\"page\":0")
        assertContains(ts, "\"onsets\":[0,2]")
        assertContains(ts, "\"tails\":[1]")
        assertContains(ts, "\"held\":[2]")
        assertFalse(ts.contains("\"trk\":5"), "uses steps(trk,page), not lastOrNull()")
        val stp = s.lcpStepToggle.execute(Fm1LcpStepToggleArgs(trk = 0, page = 0, step = 1))
        assertContains(stp, "step")
        assertTrue(has(d, Lcp.CMD_STEP_PAD) { it[2] == 1 && it[3] == 1 } && has(d, Lcp.CMD_STEP_PAD) { it[2] == 1 && it[3] == 0 }, "down then up tap")
        val ds = s.lcpDrumSteps.execute(Fm1LcpDrumStepsArgs(trk = 0, sound = 0, page = 0))
        assertContains(ds, "masks")
        val dt = s.lcpDrumStepToggle.execute(Fm1LcpDrumStepToggleArgs(trk = 0, sound = 0, step = 3))
        assertContains(dt, "masks")
        assertTrue(d.state.drum(0, 0)?.masks?.get(0) == (1 shl 3))
        val dr = s.lcpUiNav.execute(Fm1LcpUiNavArgs(op = "home"))
        assertContains(dr, "op")
        assertTrue(has(d, Lcp.CMD_UI_NAV) { it[0] == Lcp.NAV_HOME })
    }

    @Test fun projectSaveNeedsAllowReplaceAndStopsTransport() = runBlocking {
        val d = FakeLcpDevice()
        d.setTransport(1, 0)
        val s = set(d)
        val list = s.lcpProjectList.execute(ToolArgs.Empty())
        assertContains(list, "\"slot\":0")
        assertContains(list, "SAVE TO")
        assertContains(list, "\"projSlot\":0")

        val start = d.commands.size
        val refused = s.lcpProjectSave.execute(Fm1LcpProjectSaveArgs(slot = 1))
        assertContains(refused, "refused to replace")
        assertContains(refused, "allowReplace=true")
        assertEquals(0, d.projSlot, "refusal must not change the project")
        val tIdx = d.commands.withIndex().indexOfFirst { it.index >= start && it.value.first == Lcp.CMD_TRANSPORT_SET && it.value.second == listOf(0) }
        val gloIdx = d.commands.withIndex().indexOfFirst { it.index >= start && it.value.first == Lcp.CMD_UI_NAV && it.value.second == listOf(Lcp.NAV_GLO) }
        assertTrue(tIdx in start until gloIdx, "transport is stopped before opening GLO")
        assertTrue(has(d, Lcp.CMD_UI_NAV) { it == listOf(Lcp.NAV_SEL) || it == listOf(Lcp.NAV_HOME) }, "the refusal answered NO (HOME)")

        val saved = s.lcpProjectSave.execute(Fm1LcpProjectSaveArgs(slot = 1, allowReplace = true))
        assertContains(saved, "\"saved\":true")
        assertContains(saved, "\"slot\":1")
        assertEquals(1, d.projSlot)
    }

    @Test fun projectLoadHandlesCreateDiscardAndChecksProjGen() = runBlocking {
        val d = FakeLcpDevice()
        d.setTransport(1, 1)
        val s = set(d)
        val gen0 = d.projGen
        val list = s.lcpProjectList.execute(ToolArgs.Empty())
        assertContains(list, "\"projects\"")

        val refusedCreate = s.lcpProjectLoad.execute(Fm1LcpProjectLoadArgs(slot = 2))
        assertContains(refusedCreate, "refused to confirm")
        assertContains(refusedCreate, "allowCreate=true")
        assertEquals(gen0, d.projGen)
        assertEquals(0, d.projSlot)

        val created = s.lcpProjectLoad.execute(Fm1LcpProjectLoadArgs(slot = 2, allowCreate = true))
        assertContains(created, "\"loaded\":true")
        assertContains(created, "\"slot\":2")
        assertEquals(gen0 + 1, d.projGen)
        assertEquals(2, d.projSlot)

        d.dirty = true
        val refusedDiscard = s.lcpProjectLoad.execute(Fm1LcpProjectLoadArgs(slot = 1))
        assertContains(refusedDiscard, "Lose unsaved changes?")
        assertContains(refusedDiscard, "allowDiscard=true")
        assertEquals(2, d.projSlot)

        val loaded = s.lcpProjectLoad.execute(Fm1LcpProjectLoadArgs(slot = 1, allowDiscard = true))
        assertContains(loaded, "\"loaded\":true")
        assertEquals(gen0 + 2, d.projGen)
        assertEquals(1, d.projSlot)
        val lastTransportStop = d.commands.indexOfLast { it.first == Lcp.CMD_TRANSPORT_SET && it.second == listOf(0) }
        assertTrue(lastTransportStop >= 0, "load stops transport first")
    }

    @Test fun songPlayEditActionsAndStopThroughSyntheticMenu() = runBlocking {
        val d = FakeLcpDevice()
        val s = set(d)
        val wrong = s.lcpSongPlay.execute(Fm1LcpSongPlayArgs(slot = 1))
        assertContains(wrong, "unsupported via LCP")
        assertContains(wrong, "0x12")
        assertTrue(d.commands.isEmpty(), "unsupported slot is rejected before talking to the device")

        val play = s.lcpSongPlay.execute(Fm1LcpSongPlayArgs())
        assertContains(play, "\"songOn\":1")
        assertContains(play, "\"play\":1")
        assertContains(play, "PLAY SONG")
        assertEquals(1, d.state.transport?.songOn)
        assertTrue(has(d, Lcp.CMD_UI_NAV) { it == listOf(Lcp.NAV_HOME) }, "navigates HOME to the Song page")
        assertTrue(has(d, Lcp.CMD_UI_NAV) { it == listOf(Lcp.NAV_SEL) })

        val stop = s.lcpSongStop.execute(ToolArgs.Empty())
        assertContains(stop, "\"songOn\":0")
        assertContains(stop, "\"play\":0")
        assertEquals(0, d.state.transport?.play)

        val badEdit = s.lcpSongEditSlot.execute(Fm1LcpSongEditSlotArgs(slot = 0, bars = 0))
        assertContains(badEdit, "bars must be 1..64")
        val edit = s.lcpSongEditSlot.execute(Fm1LcpSongEditSlotArgs(slot = 3, scene = 5, bars = 8, loop = 1))
        assertContains(edit, "song slot updated")
        assertContains(edit, "K1")
        assertTrue(has(d, Lcp.CMD_PARAM_SET) { it[1] == 4 && Lcp.u14(it, 2) == 3 })
        assertTrue(has(d, Lcp.CMD_PARAM_SET) { it[1] == 5 && Lcp.u14(it, 2) == 5 })
        assertTrue(has(d, Lcp.CMD_PARAM_SET) { it[1] == 6 && Lcp.u14(it, 2) == 8 })
        assertTrue(has(d, Lcp.CMD_PARAM_SET) { it[1] == 7 && Lcp.u14(it, 2) == 1 })

        val clearNo = s.lcpSongAction.execute(Fm1LcpSongActionArgs(action = "clear"))
        assertContains(clearNo, "answered NO")
        assertContains(clearNo, "Clear song?")
        assertEquals(0, d.songCleared)

        val clearYes = s.lcpSongAction.execute(Fm1LcpSongActionArgs(action = "clear", confirm = true))
        assertContains(clearYes, "CLEAR SONG")
        assertEquals(1, d.songCleared)

        val pick = s.lcpSongAction.execute(Fm1LcpSongActionArgs(action = "loop", pick = 1))
        assertContains(pick, "picked option 1")
        assertContains(pick, "4 bars")
        assertEquals("4 bars", d.state.menu.row(2)?.value)

        val unknown = s.lcpSongAction.execute(Fm1LcpSongActionArgs(action = "zzz"))
        assertContains(unknown, "could not resolve")
        assertContains(unknown, "live SEL rows")
    }

    @Test fun lcpConfirmOnlyWhenAskOpen() = runBlocking {
        val d = FakeLcpDevice()
        val s = set(d)
        val noAsk = s.lcpConfirm.execute(Fm1LcpConfirmArgs(yes = true))
        assertContains(noAsk, "no yes/no question")
        d.openAsk("Replace project 2?", FakeLcpDevice.Pending.Replace(1))
        val yes = s.lcpConfirm.execute(Fm1LcpConfirmArgs(yes = true))
        assertContains(yes, "YES")
        assertEquals(1, d.projSlot)
        assertFalse(d.state.menu.ask)
    }
    @Test fun extraCommandToolsCoverPresetScenePageRecordMuteBrain() = runBlocking {
        val d = FakeLcpDevice()
        val s = set(d)

        val badDir = s.lcpPresetStep.execute(Fm1LcpPresetStepArgs(dir = 0))
        assertContains(badDir, "non-zero")
        assertFalse(has(d, Lcp.CMD_PRESET_STEP) { true })
        val ps = s.lcpPresetStep.execute(Fm1LcpPresetStepArgs(dir = 1))
        assertContains(ps, "PRESET_STEP")
        assertTrue(has(d, Lcp.CMD_PRESET_STEP) { it == listOf(Lcp.NONE_7, 1) })
        val psDown = s.lcpPresetStep.execute(Fm1LcpPresetStepArgs(trk = 2, dir = -1, snd = 3))
        assertContains(psDown, "PRESET_STEP")
        assertTrue(has(d, Lcp.CMD_PRESET_STEP) { it.size == 3 && it[0] == 2 && Lcp.signed7Decode(it[1]) == -1 && it[2] == 3 })
        val badSnd = s.lcpPresetStep.execute(Fm1LcpPresetStepArgs(trk = 0, dir = 1, snd = 11))
        assertContains(badSnd, "snd must be")

        val sp = s.lcpScenePage.execute(Fm1LcpScenePageArgs(page = 1))
        assertContains(sp, "\"scenePage\":1")
        assertTrue(has(d, Lcp.CMD_SCENE_PAGE) { it == listOf(1) })
        val spT = s.lcpScenePage.execute(Fm1LcpScenePageArgs(page = -1))
        assertContains(spT, "\"scenePage\":0")
        assertTrue(has(d, Lcp.CMD_SCENE_PAGE) { it == listOf(0x7F) })
        val spBad = s.lcpScenePage.execute(Fm1LcpScenePageArgs(page = 2))
        assertContains(spBad, "page must be")

        val rs = s.lcpRecordSet.execute(Fm1LcpRecordSetArgs(mode = 1))
        assertContains(rs, "\"play\":1")
        assertContains(rs, "\"rec\":1")
        assertTrue(has(d, Lcp.CMD_RECORD_SET) { it == listOf(1) })
        val rsBad = s.lcpRecordSet.execute(Fm1LcpRecordSetArgs(mode = 4))
        assertContains(rsBad, "mode must be")

        val ms = s.lcpMuteSet.execute(Fm1LcpMuteSetArgs(kind = 0, trk = 2, value = 1))
        assertContains(ms, "\"noteMask\":4")
        assertTrue(has(d, Lcp.CMD_MUTE_SET) { it == listOf(0, 2, 0, 1) })
        val ms2 = s.lcpMuteSet.execute(Fm1LcpMuteSetArgs(kind = 0, trk = 2, value = 2))
        assertContains(ms2, "\"noteMask\":0")
        assertTrue(has(d, Lcp.CMD_MUTE_SET) { it == listOf(0, 2, 0, 2) })
        val msBad = s.lcpMuteSet.execute(Fm1LcpMuteSetArgs(kind = 5, trk = 0, value = 1))
        assertContains(msBad, "kind must be 0..4")
        val msSolo = s.lcpMuteSet.execute(Fm1LcpMuteSetArgs(kind = 2, trk = 1, sub = 1, value = 1))
        assertContains(msSolo, "MUTE_SET")
        assertTrue(has(d, Lcp.CMD_MUTE_SET) { it == listOf(2, 1, 1, 1) })
        val msKitBad = s.lcpMuteSet.execute(Fm1LcpMuteSetArgs(kind = 2, trk = 1, sub = 2, value = 1))
        assertContains(msKitBad, "sub 2")
        val msNotDrum = s.lcpMuteSet.execute(Fm1LcpMuteSetArgs(kind = 3, trk = 1, sub = 1, value = 1))
        assertContains(msNotDrum, "not a known drum track")

        val bk = s.lcpBrainKey.execute(Fm1LcpBrainKeyArgs(note = 60, on = true))
        assertContains(bk, "BRAIN_KEY")
        assertTrue(60 in d.brainDown)
        assertTrue(has(d, Lcp.CMD_BRAIN_KEY) { it == listOf(60, 1) })
        val bkUp = s.lcpBrainKey.execute(Fm1LcpBrainKeyArgs(note = 60, on = false))
        assertContains(bkUp, "BRAIN_KEY")
        assertFalse(60 in d.brainDown)
        val bkBad = s.lcpBrainKey.execute(Fm1LcpBrainKeyArgs(note = 0, on = true))
        assertContains(bkBad, "note must be 1..127")
    }

    @Test fun specialParamOptionRowsWorkThroughMenuActionWithoutOpenMenu() = runBlocking {
        val d = FakeLcpDevice()
        val s = set(d)
        val out = s.lcpMenuAction.execute(Fm1LcpMenuActionArgs(row = 0x48, opt = 0x7F))
        assertContains(out, "FM2")
        assertTrue(has(d, Lcp.CMD_MENU_ROW) { it == listOf(0, 0x48, 0, 0x7F) })
        val refused = s.lcpMenuAction.execute(Fm1LcpMenuActionArgs(row = 0x48, delta = 1))
        assertContains(refused, "only accepts opt=127")
        val normal = s.lcpMenuAction.execute(Fm1LcpMenuActionArgs(row = 0))
        assertContains(normal, "no menu open")
    }

}