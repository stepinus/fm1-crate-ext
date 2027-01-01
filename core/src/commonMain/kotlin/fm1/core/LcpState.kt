package fm1.core

/** One cached parameter (merged from PARAM_DESC and PARAM_STATE). */
data class LcpParam(
    val trk: Int,
    val pid: Int,
    val flags: Int = 0,
    val lo: Int = 0,
    val hi: Int = 0,
    val value: Int = 0,
    val live: Int? = null,
    val name: String = "",
    val text: String = "",
)

/** Live SEL menu mirrored through MENU / MENU_ROW / MENU_OPTS. */
data class LcpMenuState(
    val menu: LcpReply.Menu? = null,
    val rows: Map<Int, LcpReply.MenuRow> = emptyMap(),
    val opts: LcpReply.MenuOpts? = null,
) {
    val open: Boolean get() = menu?.open == true
    val ask: Boolean get() = menu?.ask == true
    val gen: Int get() = menu?.gen ?: -1
    val rowCount: Int get() = menu?.n ?: 0
    val rowsComplete: Boolean get() = menu != null && menu.open && rowCount > 0 && (0 until rowCount).all { rows.containsKey(it) }
    fun row(i: Int): LcpReply.MenuRow? = rows[i]
}

/** Accumulator for one drum bar page (masks keyed by kit sound 0..10). */
data class LcpDrumPage(val trk: Int, val page: Int, val len: Int = 0, val masks: Map<Int, Int> = emptyMap())

/** Partial snapshot bookkeeping. */
data class LcpSnapshot(val inProgress: Boolean, val req: Int, val gen: Int, val slot: Int, val rev: Int, val startedAt: Long = 0)

/**
 * Everything the assistant knows about the FM-1 through LCP, built by folding replies.
 * Immutable: [apply] returns the next state, so the controller can publish it atomically.
 *
 * Snapshot merge: between STATE_BOUNDARY begin/end the state-bearing replies are buffered in
 * [pending]; at the matching end they are applied atomically (the boundary's gen/slot/rev become
 * the session's). Live deltas outside a snapshot are applied immediately. If a new snapshot
 * begins while one is in progress the partial buffer is dropped.
 */
data class LcpState(
    val available: Boolean = false,
    val hello: LcpReply.HelloReply? = null,
    val lastAck: LcpReply.Ack? = null,
    val selected: LcpReply.TrackSelected? = null,
    val tracks: Map<Int, LcpReply.TrackInfo> = emptyMap(),
    val params: Map<String, LcpParam> = emptyMap(),
    val sceneMask: Int = 0,
    val scene: LcpReply.SceneState? = null,
    val transport: LcpReply.TransportState? = null,
    val mute: LcpReply.MuteState? = null,
    val patterns: LcpReply.PatternState? = null,
    val auxPatterns: LcpReply.AuxPatternState? = null,
    val drumSteps: Map<String, LcpDrumPage> = emptyMap(),
    val trackSteps: Map<String, LcpReply.TrackSteps> = emptyMap(),
    val playhead: LcpReply.Playhead? = null,
    val menu: LcpMenuState = LcpMenuState(),
    val projGen: Int = 0,
    val projSlot: Int = -1,
    val rev: Int = 0,
    val snapshot: LcpSnapshot? = null,
    val pending: List<LcpReply> = emptyList(),
    val lastUpdate: Long = 0,
    /** Counts DRUM_STEPS replies applied; lets callers wait for a fresh page without relying on wall-clock ms. */
    val drumSeq: Long = 0,
) {
    fun param(trk: Int, pid: Int): LcpParam? = params["$trk:$pid"]
    fun currentInstTrk(): Int = selected?.instTrk ?: 0
    fun currentParam(pid: Int): LcpParam? = param(currentInstTrk(), pid)
    fun drum(trk: Int, page: Int): LcpDrumPage? = drumSteps["$trk:$page"]
    fun steps(trk: Int, page: Int): LcpReply.TrackSteps? = trackSteps["$trk:$page"]

    /**
     * Folds one reply into the state. [now] only stamps bookkeeping.
     * STATE_BOUNDARY begin clears [pending]; state messages while [snapshot] is active are buffered;
     * the matching end applies them.
     */
    fun apply(reply: LcpReply, now: Long = 0): LcpState {
        return when (reply) {
            is LcpReply.Boundary -> when (reply.kind) {
                0 -> {
                    val slot = if (reply.slot == Lcp.NONE_7) projSlot else reply.slot
                    copy(
                        projGen = reply.gen, projSlot = slot, rev = reply.rev,
                        snapshot = LcpSnapshot(true, reply.req, reply.gen, slot, reply.rev, now),
                        pending = emptyList(), lastUpdate = now,
                    )
                }
                1 -> {
                    val snap = snapshot
                    if (snap == null || !snap.inProgress || snap.req != reply.req) {
                        // A stray end: still take the session numbers if they changed.
                        val slot = if (reply.slot == Lcp.NONE_7) projSlot else reply.slot
                        copy(projGen = reply.gen, projSlot = slot, rev = reply.rev, lastUpdate = now)
                    } else {
                        val slot = if (reply.slot == Lcp.NONE_7) snap.slot else reply.slot
                        var base = copy(
                            projGen = reply.gen, projSlot = slot, rev = reply.rev,
                            snapshot = snap.copy(inProgress = false, gen = reply.gen, slot = slot, rev = reply.rev),
                            pending = emptyList(),
                        )
                        for (p in pending) base = base.applyImmediate(p, now)
                        base.copy(lastUpdate = now)
                    }
                }
                else -> this
            }
            is LcpReply.Menu -> applyMenu(reply, now)
            is LcpReply.MenuRow -> applyMenuRow(reply, now)
            is LcpReply.MenuOpts -> applyMenuOpts(reply, now)
            is LcpReply.HelloReply, is LcpReply.Ack, is LcpReply.TrackMeters, is LcpReply.DrumHits,
            is LcpReply.Playhead, is LcpReply.Unknown -> applyImmediate(reply, now)
            else -> {
                val snap = snapshot
                if (snap != null && snap.inProgress) copy(pending = pending + reply, lastUpdate = now)
                else applyImmediate(reply, now)
            }
        }
    }

    private fun applyImmediate(reply: LcpReply, now: Long): LcpState = when (reply) {
        is LcpReply.HelloReply -> copy(
            available = true,
            hello = reply,
            projGen = reply.projGen,
            projSlot = if (reply.projSlot == Lcp.NONE_7) -1 else reply.projSlot,
            rev = reply.rev,
            lastUpdate = now,
        )
        is LcpReply.Ack -> copy(lastAck = reply, lastUpdate = now)
        is LcpReply.TrackSelected -> copy(selected = reply, lastUpdate = now)
        is LcpReply.TrackInfo -> copy(tracks = tracks + (reply.trk to reply), lastUpdate = now)
        is LcpReply.ParamDesc -> {
            val key = "${reply.trk}:${reply.pid}"
            val old = params[key]
            val merged = LcpParam(
                trk = reply.trk, pid = reply.pid, flags = reply.flags, lo = reply.lo, hi = reply.hi,
                value = reply.valRaw, live = old?.live, name = reply.name, text = reply.txt,
            )
            copy(params = params + (key to merged), lastUpdate = now)
        }
        is LcpReply.ParamState -> {
            val key = "${reply.trk}:${reply.pid}"
            val old = params[key] ?: LcpParam(reply.trk, reply.pid)
            val live = if (reply.live == Lcp.NONE_14) null else reply.live
            val merged = old.copy(
                flags = reply.flags, value = reply.valRaw, live = live,
                text = reply.txt.ifBlank { old.text },
            )
            copy(params = params + (key to merged), lastUpdate = now)
        }
        is LcpReply.SceneMask -> copy(sceneMask = reply.mask, lastUpdate = now)
        is LcpReply.SceneState -> copy(scene = reply, lastUpdate = now)
        is LcpReply.TransportState -> copy(transport = reply, lastUpdate = now)
        is LcpReply.MuteState -> copy(mute = reply, lastUpdate = now)
        is LcpReply.PatternState -> copy(patterns = reply, lastUpdate = now)
        is LcpReply.AuxPatternState -> copy(auxPatterns = reply, lastUpdate = now)
        is LcpReply.DrumSteps -> {
            val key = "${reply.trk}:${reply.page}"
            val old = drumSteps[key] ?: LcpDrumPage(reply.trk, reply.page)
            val masks = if (reply.sound == Lcp.NONE_7) reply.masks else old.masks + reply.masks
            copy(
                drumSteps = drumSteps + (key to LcpDrumPage(reply.trk, reply.page, reply.len, masks)),
                lastUpdate = now,
                drumSeq = drumSeq + 1,
            )
        }
        is LcpReply.TrackSteps -> {
            val key = "${reply.trk}:${reply.page}"
            copy(trackSteps = trackSteps + (key to reply), lastUpdate = now)
        }
        is LcpReply.Playhead -> copy(playhead = reply, lastUpdate = now)
        is LcpReply.Menu -> applyMenu(reply, now)
        is LcpReply.MenuRow -> applyMenuRow(reply, now)
        is LcpReply.MenuOpts -> applyMenuOpts(reply, now)
        else -> this
    }

    private fun applyMenu(m: LcpReply.Menu, now: Long): LcpState {
        val old = menu.menu
        if (!m.open) {
            return copy(
                menu = LcpMenuState(m, emptyMap(), null),
                lastUpdate = now,
            )
        }
        if (old == null || old.gen != m.gen) {
            return copy(menu = LcpMenuState(m, emptyMap(), null), lastUpdate = now)
        }
        var rows = menu.rows
        if (rows.isNotEmpty() && m.n < rows.size) rows = rows.filterKeys { it < m.n }
        var opts = menu.opts
        if (opts != null && opts.gen != m.gen) opts = null
        return copy(menu = LcpMenuState(m, rows, opts), lastUpdate = now)
    }

    private fun applyMenuRow(r: LcpReply.MenuRow, now: Long): LcpState {
        val m = menu.menu ?: return this
        if (!m.open || r.gen != m.gen || r.row < 0 || r.row >= m.n) return this
        val opts = if (menu.opts != null && menu.opts!!.row == r.row) null else menu.opts
        return copy(menu = menu.copy(rows = menu.rows + (r.row to r), opts = opts), lastUpdate = now)
    }

    private fun applyMenuOpts(m: LcpReply.MenuOpts, now: Long): LcpState {
        val menu0 = menu.menu
        val paramRow = m.row >= 0x40
        if (menu0 != null && menu0.open && m.gen != menu0.gen) return this
        if (!paramRow && (menu0 == null || !menu0.open)) return this
        if (m.row < 0) return this
        val old = menu.opts
        val merged: LcpReply.MenuOpts = if (old != null && old.gen == m.gen && old.row == m.row && old.n == m.n && m.from <= old.from + old.count && m.from >= old.from && m.from <= old.names.size) {
            val list = old.names.toMutableList()
            for (i in m.names.indices) {
                val idx = m.from + i
                if (idx < list.size) list[idx] = m.names[i] else if (idx == list.size) list.add(m.names[i]) else break
            }
            old.copy(
                cur = m.cur, from = old.from, count = (m.from - old.from) + m.count,
                names = list, amount = m.amount,
                hi = m.hi ?: old.hi, valCur = m.valCur ?: old.valCur,
            )
        } else {
            m
        }
        return copy(menu = menu.copy(opts = merged), lastUpdate = now)
    }
}

/** Builders for controller -> firmware LCP command arguments (already 7-bit encoded). */
object LcpCmd {
    fun hello(caps: Int = Lcp.DEFAULT_CAPS, meterMs: Int = 67): IntArray =
        intArrayOf(caps and 0x7F, (caps shr 7) and 0x7F, meterMs.coerceIn(30, 127))

    fun getState(sections: Int = 0x7F): IntArray = intArrayOf(sections and 0x7F)

    fun selectTrack(trk: Int): IntArray = intArrayOf(trk and 0x7F)

    fun paramDelta(trk: Int, pid: Int, delta: Int): IntArray =
        intArrayOf(trk and 0x7F, pid and 0x7F, Lcp.signed7(delta))

    fun paramSet(trk: Int, pid: Int, value: Int): IntArray {
        val v = Lcp.clamp14(value)
        return intArrayOf(trk and 0x7F, pid and 0x7F, v and 0x7F, (v shr 7) and 0x7F)
    }

    fun sceneSelect(scene: Int, flags: Int = 0): IntArray = intArrayOf(scene and 0x1F, flags and 0x7F)
    fun sceneCreate(scene: Int, flags: Int = 0): IntArray = intArrayOf(scene and 0x1F, flags and 0x7F)
    fun sceneClear(scene: Int): IntArray = intArrayOf(scene and 0x1F)
    fun scenePage(page: Int): IntArray = intArrayOf(page and 0x7F)

    /** PRESET_STEP: trk (0x7F active), signed non-zero dir, optional drum sound (only when [snd] >= 0). */
    fun presetStep(trk: Int, dir: Int, snd: Int = -1): IntArray =
        if (snd < 0) intArrayOf(trk and 0x7F, Lcp.signed7(dir))
        else intArrayOf(trk and 0x7F, Lcp.signed7(dir), snd and 0x7F)

    fun transportSet(mode: Int): IntArray = intArrayOf(mode and 0x7F)
    fun recordSet(mode: Int): IntArray = intArrayOf(mode and 0x7F)
    fun panic(): IntArray = IntArray(0)
    fun tempoSet(bpmX10: Int): IntArray = Lcp.p14(Lcp.clamp14(bpmX10))

    fun muteSet(kind: Int, trk: Int, sub: Int, value: Int): IntArray =
        intArrayOf(kind and 0x7F, trk and 0x7F, sub and 0x7F, value and 0x7F)

    fun patternSelect(trk: Int, pat: Int): IntArray = intArrayOf(trk and 0x7F, pat and 0x7F)
    fun patternClear(trk: Int, pat: Int): IntArray = intArrayOf(trk and 0x7F, pat and 0x7F)

    fun patternClone(trk: Int, src: Int, dst: Int, flags: Int = 1): IntArray =
        intArrayOf(trk and 0x7F, src and 0x7F, dst and 0x7F, flags and 0x7F)

    fun patternLen(trk: Int, len: Int): IntArray {
        val v = Lcp.clamp14(len)
        return intArrayOf(trk and 0x7F, v and 0x7F, (v shr 7) and 0x7F)
    }

    fun drumStepsGet(trk: Int, sound: Int, page: Int): IntArray =
        intArrayOf(trk and 0x7F, sound and 0x7F, page and 0x7F)

    fun drumStepToggle(trk: Int, sound: Int, step: Int): IntArray {
        val v = Lcp.clamp14(step)
        return intArrayOf(trk and 0x7F, sound and 0x7F, v and 0x7F, (v shr 7) and 0x7F)
    }

    fun uiNav(op: Int): IntArray = intArrayOf(op and 0x7F)

    fun trackStepsGet(trk: Int, page: Int): IntArray = intArrayOf(trk and 0x7F, page and 0x7F)

    fun stepPad(trk: Int, page: Int, step: Int, down: Boolean): IntArray =
        intArrayOf(trk and 0x7F, page and 0x7F, step and 0x0F, if (down) 1 else 0)

    fun brainKey(note: Int, on: Boolean): IntArray = intArrayOf(note and 0x7F, if (on) 1 else 0)

    fun clipPaste(kind: Int, srcTrk: Int, srcPat: Int, srcIdx: Int, dstTrk: Int, dstPat: Int, dstIdx: Int, flags: Int): IntArray =
        intArrayOf(
            kind and 0x03, srcTrk and 0x7F, srcPat and 0x7F, srcIdx and 0x7F,
            dstTrk and 0x7F, dstPat and 0x7F, dstIdx and 0x7F, flags and 0x7F,
        )

    /**
     * MENU_ROW args. [delta] != 0 turns the row; [opt] picks option index (<128 → 4 args, ≥128 → 6 args);
     * [opt] == 0x7F asks the firmware to send the row's option names / range.
     */
    fun menuRow(gen: Int, row: Int, delta: Int = 0, opt: Int? = null): IntArray {
        val base = intArrayOf(gen and 0x7F, row and 0x7F, Lcp.signed7(delta))
        if (opt == null) return base
        return if (opt >= 0x100 || opt >= 128) {
            val v = Lcp.clamp14(opt)
            intArrayOf(gen and 0x7F, row and 0x7F, 0, 0, v and 0x7F, (v shr 7) and 0x7F)
        } else {
            intArrayOf(gen and 0x7F, row and 0x7F, 0, opt and 0x7F)
        }
    }
}