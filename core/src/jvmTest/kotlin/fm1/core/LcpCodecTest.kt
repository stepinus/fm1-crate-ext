package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Synthetic LCP v1 frames (no hardware): request encoding, reply parsing for every reply id and
 * body shape, p14/signed7/strings, ACK status names, snapshot buffering/merge and menu reassembly.
 */
class LcpCodecTest {
    private fun reply(msg: Int, payload: List<Int>): ByteArray {
        val out = ArrayList<Byte>()
        out += 0xF0.toByte(); out += 0x7D; out += 0x4C; out += 0x50; out += 0x01
        out += (msg and 0x7F).toByte()
        for (v in payload) out += (v and 0x7F).toByte()
        out += 0xF7.toByte()
        return out.toByteArray()
    }

    private fun str(s: String): List<Int> = listOf(s.length) + s.map { it.code and 0x7F }

    @Test fun requestFramingHelloAndP14() {
        val frame = Lcp.encode(Lcp.CMD_HELLO, 1, LcpCmd.hello())
        assertEquals(
            listOf(0xF0, 0x7D, 0x4C, 0x50, 0x01, 0x01, 0x01, 0x1F, 0x01, 0x43, 0xF7),
            frame.map { it.toInt() and 0xFF },
        )
        assertTrue(Lcp.isLcpFrame(frame))
        // Reply frames are not requests for isLcpFrame; parse still accepts them.
        val get = Lcp.encode(Lcp.CMD_GET_STATE, 2, LcpCmd.getState(0x7F))
        assertEquals(listOf(0xF0, 0x7D, 0x4C, 0x50, 0x01, 0x02, 0x02, 0x7F, 0xF7), get.map { it.toInt() and 0xFF })
        assertEquals(listOf(0x00, 0x00), Lcp.p14(0).toList())
        assertEquals(listOf(91, 7), Lcp.p14(987).toList())
        assertEquals(987, Lcp.u14(listOf(91, 7), 0))
        assertEquals(-1, Lcp.signed7Decode(Lcp.signed7(-1)))
        assertEquals(63, Lcp.signed7Decode(Lcp.signed7(63)))
        assertEquals(-64, Lcp.signed7Decode(Lcp.signed7(-64)))
        assertEquals(1, Lcp.signed7Decode(Lcp.signed7(1)))
    }

    @Test fun helloReplyAndAckParse() {
        val f = reply(Lcp.MSG_HELLO_REPLY, listOf(1, 1, 0, 46, 0x1F, 0x01, 8, 32, 36, 3, 0x7F, 5))
        val h = Lcp.parse(f) as LcpReply.HelloReply
        assertEquals(1, h.req); assertEquals(1, h.ver); assertEquals(0, h.fwMajor); assertEquals(46, h.fwMinor)
        assertEquals(0x9F, h.caps); assertEquals(8, h.ntrk); assertEquals(32, h.nscene); assertEquals(36, h.kit0)
        assertEquals(3, h.projGen); assertEquals(0x7F, h.projSlot); assertEquals(5, h.rev)

        for (status in 0..7) {
            val ack = Lcp.parse(reply(Lcp.MSG_ACK, listOf(2, Lcp.CMD_PARAM_SET, status, 9))) as LcpReply.Ack
            assertEquals(2, ack.req); assertEquals(Lcp.CMD_PARAM_SET, ack.cmd); assertEquals(status, ack.status); assertEquals(9, ack.rev)
            assertTrue(Lcp.errName(status).isNotBlank())
        }
        assertEquals("RANGE", Lcp.errName(Lcp.ERR_RANGE))
        assertEquals("PART", Lcp.errName(Lcp.ERR_PART))
        val b = Lcp.parse(reply(Lcp.MSG_STATE_BOUNDARY, listOf(0, 4, 6, 2, 11))) as LcpReply.Boundary
        assertEquals(0, b.kind); assertEquals(4, b.req); assertEquals(6, b.gen); assertEquals(2, b.slot); assertEquals(11, b.rev)
        assertTrue(Lcp.isLcpFrame(reply(Lcp.MSG_ACK, listOf(1, 1, 0, 0))))
        assertNull(Lcp.parse(byteArrayOf(0xF0.toByte(), 0x7D, 0x00, 0xF7.toByte())))
    }

    @Test fun stateRepliesParseExactBodies() {
        val ts = Lcp.parse(reply(Lcp.MSG_TRACK_SELECTED, listOf(7, 2, 1, 3, 5))) as LcpReply.TrackSelected
        assertEquals(7, ts.rev); assertEquals(2, ts.uiTrk); assertEquals(1, ts.instTrk); assertEquals(3, ts.dsound); assertEquals(5, ts.r2Page)

        val tiBody = listOf(7, 1, 2, 1, 4, 0x7F, 1, 2, 3, Lcp.PK_EDITED, 0x7F, 0x7F) + str("BASS") + listOf(36)
        val ti = Lcp.parse(reply(Lcp.MSG_TRACK_INFO, tiBody)) as LcpReply.TrackInfo
        assertEquals("BASS", ti.name); assertEquals(36, ti.kit0); assertEquals(Lcp.PK_EDITED, ti.pkind); assertEquals(4, ti.eng)

        val pdBody = listOf(8, 1, 4, Lcp.PF_AVAIL or Lcp.PF_BIPOLAR) + Lcp.p14(0).toList() + Lcp.p14(127).toList() + Lcp.p14(64).toList() + str("K1 Cut") + str("64.0")
        val pd = Lcp.parse(reply(Lcp.MSG_PARAM_DESC, pdBody)) as LcpReply.ParamDesc
        assertEquals("K1 Cut", pd.name); assertEquals("64.0", pd.txt); assertEquals(127, pd.hi); assertEquals(64, pd.valRaw)

        val psBody = listOf(8, 1, 4, Lcp.PF_AVAIL or Lcp.PF_LIVE) + Lcp.p14(100).toList() + Lcp.p14(0x3FFF).toList() + str("low")
        val ps = Lcp.parse(reply(Lcp.MSG_PARAM_STATE, psBody)) as LcpReply.ParamState
        assertEquals(100, ps.valRaw); assertEquals(Lcp.NONE_14, ps.live); assertEquals("low", ps.txt)

        val mask = (1 shl 0) or (1 shl 5) or (1 shl 31)
        val mb = (0 until 5).map { (mask shr (7 * it)) and 0x7F }
        val sm = Lcp.parse(reply(Lcp.MSG_SCENE_MASK, listOf(3) + mb)) as LcpReply.SceneMask
        assertEquals(mask, sm.mask)

        val sc = Lcp.parse(reply(Lcp.MSG_SCENE_STATE, listOf(3, 4, 5, 2, 1, 0))) as LcpReply.SceneState
        assertEquals(4, sc.active); assertEquals(5, sc.cued); assertEquals(2, sc.policy); assertEquals(1, sc.page)

        val tr = Lcp.parse(reply(Lcp.MSG_TRANSPORT_STATE, listOf(9, 1, 3, 1, 4, 0x45, 1) + Lcp.p14(985).toList())) as LcpReply.TransportState
        assertEquals(1, tr.play); assertEquals(3, tr.rec); assertEquals(1, tr.songOn); assertEquals(985, tr.bpmX10)

        val mute = Lcp.parse(reply(Lcp.MSG_MUTE_STATE, listOf(2) + Lcp.p14(0x401).toList() + Lcp.p14(3).toList() + listOf(0x18, 0, 0) + Lcp.p14(0x123).toList() + Lcp.p14(0x0FF).toList())) as LcpReply.MuteState
        assertEquals(0x401, mute.noteMask); assertEquals(3, mute.solo); assertEquals(2, mute.mix[1]); assertEquals(1, mute.mix[2]); assertEquals(0x123, mute.kitNoteMask); assertEquals(0x0FF, mute.kitKeyMask)

        val met = Lcp.parse(reply(Lcp.MSG_TRACK_METERS, listOf(4, 1, 2, 3, 4, 5, 6, 7, 8, 9))) as LcpReply.TrackMeters
        assertEquals(4, met.seq); assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8), met.peaks)

        val hits = Lcp.parse(reply(Lcp.MSG_DRUM_HITS, listOf(5) + Lcp.p14(0x2A5).toList())) as LcpReply.DrumHits
        assertEquals(5, hits.trk); assertEquals(0x2A5, hits.mask)

        val phStopped = Lcp.parse(reply(Lcp.MSG_PLAYHEAD, listOf(0x7F) + Lcp.p14(0x3FFF).toList())) as LcpReply.Playhead
        assertTrue(phStopped.stopped)
        val ph = Lcp.parse(reply(Lcp.MSG_PLAYHEAD, listOf(2) + Lcp.p14((5 shl 9) or 17).toList())) as LcpReply.Playhead
        assertFalse(ph.stopped); assertEquals((5 shl 9) or 17, ph.ph)

        // Pattern state: track 1 pat 3, cue none, used bits track 0 pat 2 and track 7 pat 5.
        val used = (1L shl 2) or (1L shl (7 * 8 + 5))
        val ub = (0 until 10).map { i ->
            var v = 0
            for (b in 0 until 7) if ((used shr (i * 7 + b)) and 1L == 1L) v = v or (1 shl b)
            v
        }
        val pBody = listOf(6) + listOf(3, 0x7F, 0x7F, 0x7F, 0x7F, 0x7F, 0x7F, 0x7F) + List(8) { 0x7F } + ub
        val pat = Lcp.parse(reply(Lcp.MSG_PATTERN_STATE, pBody)) as LcpReply.PatternState
        assertEquals(3, pat.pat[0]); assertEquals(Lcp.NONE_7, pat.cued[0]); assertEquals(used, pat.usedMask)
        val aux = Lcp.parse(reply(Lcp.MSG_AUX_PATTERN_STATE, listOf(6, 0, 0x7F, 2, 1, 0x7F, 0x7F, 0x7F, 0x7F, 0x01, 0, 0, 0, 0))) as LcpReply.AuxPatternState
        assertEquals(1, aux.usedMask); assertEquals(2, aux.pat[2])

        val mask16 = 0x4001
        val dsBody = listOf(6, 1, 4, 2) + Lcp.p14(32).toList() + Lcp.p14(mask16 and 0x3FFF).toList() + listOf((mask16 shr 14) and 3)
        val ds = Lcp.parse(reply(Lcp.MSG_DRUM_STEPS, dsBody)) as LcpReply.DrumSteps
        assertEquals(1, ds.trk); assertEquals(4, ds.sound); assertEquals(2, ds.page); assertEquals(32, ds.len)
        assertEquals(mask16, ds.masks[4])
        val allBody = listOf(6, 1, 0x7F, 0) + Lcp.p14(16).toList() + (0 until 11).flatMap { s -> Lcp.p16(1 shl s).toList() }
        val dsAll = Lcp.parse(reply(Lcp.MSG_DRUM_STEPS, allBody)) as LcpReply.DrumSteps
        assertEquals(11, dsAll.masks.size); assertEquals(1 shl 10, dsAll.masks[10])

        // Real controller.c ctl_send_track_steps body: trk, page, p14(len), p16(step), p16(tail), p16(held) = 13 bytes (+rev)
        val m0 = 0x0055; val m1 = 0x4002; val m2 = 0x8104
        val tsBody = listOf(2, 3) + Lcp.p14(24).toList() + Lcp.p16(m0).toList() + Lcp.p16(m1).toList() + Lcp.p16(m2).toList()
        assertEquals(13, tsBody.size)
        val frame = reply(Lcp.MSG_TRACK_STEPS, listOf(6) + tsBody)
        assertEquals(14 + 7, frame.size) // F0 7D 4C 50 01 msg + 14 body/rev + F7
        val st = Lcp.parse(frame) as LcpReply.TrackSteps
        assertEquals(2, st.trk); assertEquals(3, st.page); assertEquals(24, st.len)
        assertEquals(m0, st.step); assertEquals(m1, st.tail); assertEquals(m2, st.held)
        // a short invented 32-byte layout is no longer accepted; truncated body must be Unknown
        val shortBody = listOf(6, 2, 3) + Lcp.p14(24).toList() + Lcp.p16(m0).toList() + Lcp.p16(m1).toList()
        assertTrue(Lcp.parse(reply(Lcp.MSG_TRACK_STEPS, shortBody)) is LcpReply.Unknown)

        val (s, n) = Lcp.decodeString(listOf(5, 0x41, 0x42, 0x43, 0x44, 0x45), 0)
        assertEquals("ABCDE", s); assertEquals(6, n)
    }

    @Test fun realTrackStepsFrameParsesAndLandsInState() {
        val body = listOf(4, 2) + Lcp.p14(16).toList() + Lcp.p16(0x8001).toList() + Lcp.p16(0x0010).toList() + Lcp.p16(0x0003).toList()
        assertEquals(13, body.size)
        val frame = reply(Lcp.MSG_TRACK_STEPS, listOf(7) + body)
        val parsed = Lcp.parse(frame) as LcpReply.TrackSteps
        val s = LcpState().apply(parsed, 99)
        val got = s.steps(4, 2) ?: error("TRACK_STEPS not stored under trk:page")
        assertEquals(7, got.rev)
        assertEquals(16, got.len)
        assertEquals(0x8001, got.step); assertEquals(0x0010, got.tail); assertEquals(0x0003, got.held)
        assertEquals(got, parsed)
        // parseBody is exact: a 14-byte rev+body block parses; one byte short is Unknown
        val chunk = body.toMutableList().also { it.add(0, 7) }
        assertTrue(Lcp.parseBody(Lcp.MSG_TRACK_STEPS, chunk) is LcpReply.TrackSteps)
        assertTrue(Lcp.parseBody(Lcp.MSG_TRACK_STEPS, chunk.dropLast(1)) is LcpReply.Unknown)
    }

    @Test fun snapshotIsBufferedAndMergedAtBoundaryEnd() {
        var s = LcpState().apply(Lcp.parse(reply(Lcp.MSG_HELLO_REPLY, listOf(1, 1, 0, 46, 0x1F, 0x01, 8, 32, 36, 1, 0x7F, 5)))!!, 10)
        assertTrue(s.available)
        assertEquals(1, s.projGen); assertEquals(-1, s.projSlot)

        s = s.apply(LcpReply.Boundary(0, 77, 2, 3, 6), 20)
        assertTrue(s.snapshot!!.inProgress)
        val ti = Lcp.parse(reply(Lcp.MSG_TRACK_INFO, listOf(6, 0, 1, 0, 2, 0x7F, 0, 0, 0, 0, 0x7F, 0x7F) + str("LEAD") + listOf(0x7F)))!!
        val pd = Lcp.parse(reply(Lcp.MSG_PARAM_DESC, listOf(6, 0, 4, 1) + Lcp.p14(0).toList() + Lcp.p14(127).toList() + Lcp.p14(50).toList() + str("K1") + str("50")))!!
        val sd = Lcp.parse(reply(Lcp.MSG_SCENE_STATE, listOf(6, 3, 0x7F, 1, 0, 0)))!!
        s = s.apply(ti, 21).apply(pd, 22).apply(sd, 23)
        assertTrue(s.tracks.isEmpty(), "snapshot section frames stay buffered until the boundary end")
        assertNull(s.param(0, 4))
        assertNull(s.scene)

        s = s.apply(LcpReply.Boundary(1, 77, 2, 3, 7), 30)
        assertFalse(s.snapshot!!.inProgress)
        assertEquals("LEAD", s.tracks[0]?.name)
        assertEquals(50, s.param(0, 4)?.value)
        assertEquals(3, s.scene?.active)
        assertEquals(2, s.projGen); assertEquals(3, s.projSlot); assertEquals(7, s.rev)
        assertTrue(s.pending.isEmpty())

        // Live deltas outside a snapshot apply immediately.
        val pr = Lcp.parse(reply(Lcp.MSG_PARAM_STATE, listOf(8, 0, 4, 1) + Lcp.p14(88).toList() + Lcp.p14(0x3FFF).toList() + str("88")))!!
        s = s.apply(pr, 40)
        assertEquals(88, s.param(0, 4)?.value); assertNull(s.param(0, 4)?.live); assertEquals("K1", s.param(0, 4)?.name)

        // A new begin while one is in progress drops the old partial buffer.
        s = s.apply(LcpReply.Boundary(0, 78, 2, 3, 8), 50).apply(ti, 51)
        assertEquals(1, s.pending.size)
        s = s.apply(LcpReply.Boundary(0, 79, 5, 1, 9), 60)
        assertTrue(s.pending.isEmpty()); assertEquals(79, s.snapshot?.req); assertEquals(5, s.projGen); assertEquals(1, s.projSlot)
        s = s.apply(LcpReply.Boundary(1, 79, 5, 1, 10), 70)
        assertEquals("LEAD", s.tracks[0]?.name, "state keeps previous snapshot data when the new buffer is empty")
        assertEquals(88, s.param(0, 4)?.value, "live PARAM_STATE wins over the older snapshot value")

        // Drum pages merge single-sound updates into the stored page.
        val ds = Lcp.parse(reply(Lcp.MSG_DRUM_STEPS, listOf(1, 0, 3, 0) + Lcp.p14(16).toList() + Lcp.p16(5).toList()))!!
        s = s.apply(ds, 80)
        assertEquals(5, s.drum(0, 0)?.masks?.get(3))
        val ds2 = Lcp.parse(reply(Lcp.MSG_DRUM_STEPS, listOf(1, 0, 4, 0) + Lcp.p14(16).toList() + Lcp.p16(9).toList()))!!
        s = s.apply(ds2, 81)
        assertEquals(5, s.drum(0, 0)?.masks?.get(3)); assertEquals(9, s.drum(0, 0)?.masks?.get(4))
    }

    @Test fun menuRowsAndOptionsReassembleAcrossChunks() {
        var s = LcpState(available = true)
        fun menu(flags: Int, gen: Int, n: Int, sel: Int, title: String) =
            listOf(flags, gen, 1, n, sel) + Lcp.p14(0).toList() + Lcp.p14(n).toList() + str(title)
        fun row(gen: Int, idx: Int, type: Int, name: String, value: String) = listOf(gen, idx, type) + str(name) + str(value)

        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU, menu(Lcp.MF_OPEN, 10, 3, 0, "Projects")))!!, 1)
        assertTrue(s.menu.open); assertFalse(s.menu.rowsComplete)
        assertEquals("Projects", s.menu.menu?.title)
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_ROW, row(10, 0, Lcp.MR_ACTION, "PROJECT 1", "open, 2 scenes")))!!, 2)
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_ROW, row(10, 1, Lcp.MR_ACTION, "PROJECT 2", "empty")))!!, 3)
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_ROW, row(99, 2, Lcp.MR_ACTION, "WRONG GEN", "x")))!!, 4)
        assertNull(s.menu.row(2), "rows from a stale generation are dropped")
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_ROW, row(10, 2, Lcp.MR_CHOICE, "SAVE TO", "Project 2")))!!, 5)
        assertTrue(s.menu.rowsComplete)
        assertEquals("SAVE TO", s.menu.row(2)?.name); assertEquals(Lcp.MR_CHOICE, s.menu.row(2)?.kind)

        // Options in two chunks (a 4-row list): n=4, chunk from 0 count 2, then from 2 count 2.
        val o1 = listOf(10, 2, 4, 1, 0, 2) + str("Project 1") + str("Project 2")
        val o2 = listOf(10, 2, 4, 1, 2, 2) + str("Project 3") + str("Project 4")
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, o1))!!, 6)
        assertFalse(s.menu.opts!!.complete)
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, o2))!!, 7)
        val op = s.menu.opts!!
        assertTrue(op.complete); assertEquals(listOf("Project 1", "Project 2", "Project 3", "Project 4"), op.names); assertEquals(1, op.cur)
        // Duplicate resend of a chunk replaces by index, does not duplicate names.
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, o1))!!, 8)
        assertEquals(4, s.menu.opts!!.names.size)
        // A row update for the same row invalidates cached options.
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_ROW, row(10, 2, Lcp.MR_CHOICE, "SAVE TO", "Project 3")))!!, 9)
        assertNull(s.menu.opts)

        // Amount-mode options: two chunks, first/last names + hi/val on the final chunk.
        val a1 = listOf(10, 5, 0, 0x7F, 0, 1) + str("off")
        val a2 = listOf(10, 5, 0, 0x7F, 1, 1) + str("on") + Lcp.p14(1).toList() + Lcp.p14(1).toList()
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, a1))!!, 10)
        val partial = s.menu.opts!!
        assertTrue(partial.amount); assertFalse(partial.complete)
        assertNull(partial.hi)
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, a2))!!, 11)
        val complete = s.menu.opts!!
        assertTrue(complete.complete); assertEquals(listOf("off", "on"), complete.names); assertEquals(1, complete.hi); assertEquals(1, complete.valCur)

        // New menu generation clears rows/options; closing clears them too.
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU, menu(Lcp.MF_OPEN or Lcp.MF_ASK, 11, 0, 0, "Lose unsaved changes?")))!!, 12)
        assertTrue(s.menu.ask); assertTrue(s.menu.rows.isEmpty()); assertNull(s.menu.opts); assertEquals("Lose unsaved changes?", s.menu.menu?.title)
        s = s.apply(Lcp.parse(reply(Lcp.MSG_MENU, menu(0, 12, 0, 0, "")))!!, 13)
        assertFalse(s.menu.open); assertTrue(s.menu.rows.isEmpty())

        // Parameter option rows (0x40+pid) may arrive with no menu open (param_options tool).
        var s2 = LcpState(available = true)
        s2 = s2.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, listOf(11, 0x40 + 8, 3, 0, 0, 3) + str("FM") + str("FM2") + str("FB")))!!, 14)
        assertEquals(3, s2.menu.opts?.names?.size)
        assertEquals(0x40 + 8, s2.menu.opts?.row)
        s2 = s2.apply(Lcp.parse(reply(Lcp.MSG_MENU, menu(Lcp.MF_OPEN, 11, 1, 0, "Engine")))!!, 15)
        assertNull(s2.menu.opts, "opening a fresh MENU drops options not tied to an open menu gen")
        s2 = s2.apply(Lcp.parse(reply(Lcp.MSG_MENU_OPTS, listOf(11, 0x40 + 8, 3, 0, 0, 3) + str("FM") + str("FM2") + str("FB")))!!, 16)
        assertEquals(3, s2.menu.opts?.names?.size)
        assertNotNull(s2.menu.opts?.complete)
    }

    @Test fun helloReplyFromMirrorFork047HasCaps0x19FAndFw47() {
        // Mirror-enabled Control fork build (fm1-mirror-ble-047) real v0.47 HELLO_REPLY body:
        // req=1, ver=1, fw 0.47, caps 0x1F|0x03 (CAP_MIRROR), ntrk=8, nscene=32, kit0=36,
        // projGen=5, slot=0, rev=10. Caps bit 8 must survive the 7-bit pair.
        // Official lc-0.47 (no CAP_MIRROR) answers caps 0x9F = 0x1F|0x01, same as 0.46 below.
        val frame = intArrayOf(
            0xF0, 0x7D, 0x4C, 0x50, 0x01, 0x40,
            0x01, 0x01, 0x00, 0x2F, 0x1F, 0x03, 0x08, 0x20, 0x24, 0x05, 0x00, 0x0A,
            0xF7,
        ).map { it.toByte() }.toByteArray()
        val reply = Lcp.parse(frame) as? LcpReply.HelloReply ?: error("v0.47 HELLO_REPLY must parse")
        assertEquals(1, reply.req)
        assertEquals(0, reply.fwMajor)
        assertEquals(47, reply.fwMinor)
        assertEquals(Lcp.CAPS_047, reply.caps)
        assertEquals(0x19F, reply.caps)
        assertEquals(Lcp.CAP_MIRROR, reply.caps and Lcp.CAP_MIRROR)
        assertEquals(8, reply.ntrk); assertEquals(32, reply.nscene); assertEquals(36, reply.kit0)
        assertEquals(5, reply.projGen); assertEquals(0, reply.projSlot); assertEquals(10, reply.rev)
        val state = LcpState().apply(reply, 1L)
        assertTrue(state.available, "v0.47 Control HELLO_REPLY makes LCP available")
        assertEquals("0.47", LcpH.fwVersion(state.hello))
        assertEquals(0x19F, state.hello?.caps)
    }

    @Test fun helloReplyFromControl046StillParsesWithoutMirrorCap() {
        val frame = intArrayOf(
            0xF0, 0x7D, 0x4C, 0x50, 0x01, 0x40,
            0x01, 0x01, 0x00, 0x2E, 0x1F, 0x01, 0x08, 0x20, 0x24, 0x03, 0x00, 0x05,
            0xF7,
        ).map { it.toByte() }.toByteArray()
        val reply = Lcp.parse(frame) as? LcpReply.HelloReply ?: error("v0.46 HELLO_REPLY must parse")
        assertEquals(46, reply.fwMinor)
        assertEquals(Lcp.CAPS_046, reply.caps)
        assertEquals(0, reply.caps and Lcp.CAP_MIRROR, "0.46 Control has no CAP_MIRROR bit")
        assertTrue(LcpState().apply(reply, 1L).available)
    }
}