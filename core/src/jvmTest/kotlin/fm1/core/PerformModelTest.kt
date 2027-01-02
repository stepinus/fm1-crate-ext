package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stage 8 (beta.15, experimental): pure Perform-screen model — buffer segments, ASSIST/STOP/PANIC
 * transitions, keep-screen-on flags, link-loss/heartbeat honesty, notification/status formats and
 * the manual-only model rule. No Android, no device, no network.
 */
class PerformModelTest {

    private fun status(
        on: Boolean = true,
        trk: Int = 1,
        modelId: String = MidiLoopModels.DRUMS_EDGE,
        bars: Int = 2,
        ahead: Int = 2,
        staged: Int = 2,
        queued: Int = 2,
        appliedSlot: Int = 0,
        appliedBar: Int = 4,
        bar: Int = 17,
        playing: Boolean = true,
        lag: Boolean = false,
        missed: Int = 0,
    ) = LiveAssistStatus(
        on = on, trk = trk, modelId = modelId, mode = "continuation", bars = bars, ahead = ahead,
        bufferBars = ahead * bars, bar = bar, playing = playing, staged = staged, queued = queued,
        applied = 1, appliedSlot = appliedSlot, appliedBar = appliedBar, lag = lag, missed = missed,
    )

    @Test fun segmentsStartEmptyWhenAssistIsOff() {
        val segs = PerformModel.segments(status(on = false, staged = 3, queued = 3, appliedSlot = 1))
        assertEquals(listOf(PerformSegment.EMPTY, PerformSegment.EMPTY, PerformSegment.EMPTY, PerformSegment.EMPTY), segs)
        assertEquals(0, PerformModel.bufferCount(status(on = false, staged = 3, queued = 3)))
    }

    @Test fun segmentsMarkTheAppliedSlotAsPlaying() {
        val segs = PerformModel.segmentsOf(staged = 1, queued = 3, appliedSlot = 1, on = true)
        assertEquals(PerformSegment.QUEUED, segs[0])
        assertEquals(PerformSegment.PLAYING, segs[1])
        assertEquals(PerformSegment.STAGED, segs[2])
        assertEquals(PerformSegment.QUEUED, segs[3])
    }

    @Test fun segmentsWithoutAppliedSlotShowStagedThenQueued() {
        val segs = PerformModel.segmentsOf(staged = 1, queued = 3, appliedSlot = -1, on = true)
        assertEquals(PerformSegment.STAGED, segs[0])
        assertEquals(PerformSegment.QUEUED, segs[1])
        assertEquals(PerformSegment.QUEUED, segs[2])
        assertEquals(PerformSegment.EMPTY, segs[3])
        assertEquals(3, PerformModel.bufferCount(segs))
    }

    @Test fun segmentsNeverOverflowFourSlots() {
        val segs = PerformModel.segmentsOf(staged = 9, queued = 9, appliedSlot = 0, on = true)
        assertEquals(4, segs.size)
        assertEquals(1, segs.count { it == PerformSegment.PLAYING })
        assertEquals(0, segs.count { it == PerformSegment.EMPTY })
        assertEquals(4, PerformModel.bufferCount(segs))
        // all staged beyond the four slots fill the four segments and never overflow
        assertEquals(4, PerformModel.segmentsOf(staged = 9, queued = 0, appliedSlot = -1, on = true).count { it != PerformSegment.EMPTY })
    }

    @Test fun segmentsShowPlayingOnlyWhenTheTransportPlays() {
        // appliedSlot belongs to the device state; the status carries it regardless of playing
        val segs = PerformModel.segments(status(playing = false, appliedSlot = 2, staged = 0, queued = 0))
        assertEquals(PerformSegment.PLAYING, segs[2])
        assertEquals(0, segs.count { it == PerformSegment.STAGED || it == PerformSegment.QUEUED })
    }

    @Test fun assistTileIsPrimaryOnlyWhenOffAndStopOnlyWhenOn() {
        val off = PerformModel.tiles(status(on = false), connected = true, loopSending = false, hasLoop = false, busy = false)
        assertEquals("ASSIST ▶", off.first { it.action == PerformAction.ASSIST }.label)
        assertTrue(off.first { it.action == PerformAction.ASSIST }.enabled)
        assertFalse(off.first { it.action == PerformAction.STOP }.enabled)

        val on = PerformModel.tiles(status(on = true), connected = true, loopSending = false, hasLoop = false, busy = false)
        assertEquals("ASSIST ■", on.first { it.action == PerformAction.ASSIST }.label)
        assertFalse(on.first { it.action == PerformAction.ASSIST }.enabled)
        assertTrue(on.first { it.action == PerformAction.STOP }.enabled)
    }

    @Test fun busyDisablesStartStopUndoButNotPanic() {
        val t = PerformModel.tiles(status(on = true), connected = true, loopSending = false, hasLoop = true, busy = true)
        assertFalse(t.first { it.action == PerformAction.STOP }.enabled)
        assertFalse(t.first { it.action == PerformAction.UNDO }.enabled)
        assertFalse(t.first { it.action == PerformAction.ASSIST }.enabled)
        assertTrue(t.first { it.action == PerformAction.PANIC }.enabled)
        assertTrue(t.first { it.action == PerformAction.PANIC }.danger)
    }

    @Test fun fmTransportTilesFollowConnectionAndLoopTileFollowsState() {
        val offline = PerformModel.tiles(status(on = false), connected = false, loopSending = false, hasLoop = true, busy = false)
        assertFalse(offline.first { it.action == PerformAction.FM_PLAY }.enabled)
        assertFalse(offline.first { it.action == PerformAction.FM_STOP }.enabled)
        assertTrue(offline.first { it.action == PerformAction.LOOP_TOGGLE }.enabled)
        assertEquals("Играть луп", offline.first { it.action == PerformAction.LOOP_TOGGLE }.label)

        val sending = PerformModel.tiles(status(on = true), connected = true, loopSending = true, hasLoop = false, busy = false)
        assertTrue(sending.first { it.action == PerformAction.FM_PLAY }.enabled)
        val loop = sending.first { it.action == PerformAction.LOOP_TOGGLE }
        assertTrue(loop.enabled && loop.active)
        assertEquals("ЛУП ■", loop.label)

        val noLoop = PerformModel.tiles(status(on = true), connected = true, loopSending = false, hasLoop = false, busy = false)
        assertFalse(noLoop.first { it.action == PerformAction.LOOP_TOGGLE }.enabled)
    }

    @Test fun panicOrderIsAssistStopThenLoopReleaseThenAllNotesOff() {
        assertEquals(listOf("assist-stop", "loop-release", "all-notes-off"), PerformModel.panicSteps())
        assertEquals((0..15).toList(), PerformModel.panicChannels())
        assertEquals(listOf(123, 120), PerformModel.panicCcs())
        assertTrue(PerformModel.PANIC_SUMMARY.contains("последнюю валидную фразу"))
    }

    @Test fun keepScreenOnFollowsScreenAssistLoopAndPreference() {
        assertTrue(PerformModel.keepScreenOn(performVisible = true, assistOn = false, loopSending = false, prefKeepOn = true))
        assertFalse(PerformModel.keepScreenOn(performVisible = true, assistOn = false, loopSending = false, prefKeepOn = false))
        assertTrue(PerformModel.keepScreenOn(performVisible = false, assistOn = true, loopSending = false, prefKeepOn = false))
        assertTrue(PerformModel.keepScreenOn(performVisible = false, assistOn = false, loopSending = true, prefKeepOn = false))
        assertFalse(PerformModel.keepScreenOn(performVisible = false, assistOn = false, loopSending = false, prefKeepOn = true))
    }

    @Test fun heartbeatReportsNoClockAfterThreeSecondsOnlyWhenOn() {
        assertFalse(PerformModel.heartbeatLost(on = false, lastClockAt = 0, nowMs = 10_000))
        assertFalse(PerformModel.heartbeatLost(on = true, lastClockAt = 1_000, nowMs = 3_999))
        assertTrue(PerformModel.heartbeatLost(on = true, lastClockAt = 1_000, nowMs = 4_001))
        assertTrue(PerformModel.heartbeatLost(on = true, lastClockAt = 0, nowMs = 1))
        assertTrue(PerformModel.transportLine(status(), heartbeatLost = true).contains("нет CLOCK"))
    }

    @Test fun statusFormatShowsTrackTransportLagAndMissed() {
        val line = PerformModel.transportLine(status(bar = 17, playing = true, lag = true, missed = 2))
        assertEquals("такт 17 · играет · модель не успевает · пропущено 2", line)
        val stopped = PerformModel.transportLine(status(playing = false, lag = false, missed = 0))
        assertEquals("такт 17 · стоп", stopped)
        assertEquals("FM-1: USB · LOOM-8 v0.47", PerformModel.statusLine(true, "USB", "LOOM-8 v0.47"))
        assertEquals("FM-1: не подключён", PerformModel.statusLine(false, "", ""))
    }

    @Test fun notificationFormatIsTrackBarBufferAndNoFalseNotificationWhenOff() {
        val s = status(on = true, trk = 1, bar = 17, staged = 2, queued = 2)
        assertEquals("Live-assist: T2 · такт 17 · буфер 2", PerformModel.notificationTitle(s))
        assertTrue(PerformModel.notificationText(s).contains("Drums Edge"))
        assertTrue(PerformModel.notificationText(s).contains("2 такта"))
        assertEquals("Live-assist выключен", PerformModel.notificationTitle(status(on = false, staged = 3, queued = 3)))
        assertEquals(0, PerformModel.bufferCount(status(on = false, staged = 3)))
    }

    @Test fun linkLossAndHeartbeatGiveHonestNoticesInsteadOfHanging() {
        assertNull(PerformModel.linkNotice(connected = true, assistOn = true, heartbeatLost = false))
        val lost = PerformModel.linkNotice(connected = false, assistOn = true)
        assertNotNull(lost)
        assertTrue(lost.contains("последнюю валидную фразу"))
        assertTrue(PerformModel.linkNotice(connected = false, assistOn = false)!!.contains("не подключён"))
        assertTrue(PerformModel.linkNotice(connected = true, assistOn = true, heartbeatLost = true)!!.contains("нет CLOCK"))
    }

    @Test fun viewCombinesTrackModelSegmentsStatusAndManualModelOnly() {
        val v = PerformModel.view(
            status = status(on = true, trk = 1, bar = 17),
            trk = 0,
            connected = true,
            transportLabel = "USB",
            firmwareLabel = "LOOM-8 v0.47",
            loopSending = false,
            hasLoop = false,
            busy = false,
            lastClockAt = 1_000,
            nowMs = 2_000,
        )
        assertEquals("T2", v.trackLabel)
        assertEquals("Drums Edge", v.modelLabel)
        assertEquals(4, v.segments.size)
        assertEquals(3, v.segments.count { it != PerformSegment.EMPTY })
        assertTrue(v.keepScreenOn)
        assertFalse(v.heartbeatLost)
        assertNull(v.linkNotice)

        assertEquals(
            listOf(MidiLoopModels.DRUMS_EDGE, MidiLoopModels.MIDIMUS_V2),
            PerformModel.manualModels().map { it.first },
        )
        assertEquals("модель не выбрана", PerformModel.modelLabel(""))
        assertEquals("T?", PerformModel.trackLabel(-1))
    }

    @Test fun viewUsesSelectedTrackBeforeAssistStartsAndShowsModelByHand() {
        val v = PerformModel.view(
            status = status(on = false, trk = -1, modelId = ""),
            trk = 3,
            connected = true,
            transportLabel = "BLE MIDI",
            firmwareLabel = "LOOM-8",
            loopSending = false,
            hasLoop = false,
            busy = false,
            lastClockAt = 0,
            nowMs = 1_000,
        )
        assertEquals("T4", v.trackLabel)
        assertEquals("Drums Edge", v.modelLabel)
        assertFalse(v.heartbeatLost)
        assertTrue(v.bufferLine.contains("assist выключен"))
    }
}