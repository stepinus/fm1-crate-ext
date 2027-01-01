package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Raw MIDI stream demultiplexing shared by the Android (MidiTransport) and web (WebMidi) links:
 * SysEx keeps its old path while channel messages, system common and real-time bytes come out as
 * separate complete messages; builders and descriptors for what the assistant sends/reports.
 */
class MidiRawTest {
    private fun hex(b: ByteArray): List<Int> = b.map { it.toInt() and 0xFF }

    private fun summarize(msgs: List<MidiMessage>): List<String> = msgs.map { m ->
        when (m) {
            is MidiMessage.SysEx -> "sysex:" + hex(m.bytes).joinToString(",")
            is MidiMessage.Channel -> "ch:" + hex(m.bytes).joinToString(",")
            is MidiMessage.System -> "sys:" + hex(m.bytes).joinToString(",")
            is MidiMessage.Realtime -> "rt:${m.status}"
        }
    }

    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    @Test fun parserSplitsSysExChannelRealtimeAndSystemCommon() {
        val p = MidiStreamParser()
        // SysEx frame, note-on, real-time interleaved inside a note, note-off, CC, pitch bend, program change.
        val stream = bytes(
            0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x01, 0x00, 0xF7,
            0x90, 0x3C, 0x64,
            0x90, 0xF8, 0x3C, 0x64,
            0x80, 0x3C, 0x00,
            0xB0, 0x4A, 0x40,
            0xE0, 0x00, 0x40,
            0xC0, 0x05,
            0xFA, 0xF2, 0x10, 0x20, 0xF6,
        )
        val out = p.feed(stream)
        assertEquals(
            listOf(
                "sysex:240,125,76,67,1,1,0,247",
                "ch:144,60,100",
                "rt:248",
                "ch:144,60,100",
                "ch:128,60,0",
                "ch:176,74,64",
                "ch:224,0,64",
                "ch:192,5",
                "rt:250",
                "sys:242,16,32",
                "sys:246",
            ),
            summarize(out),
        )
    }

    @Test fun parserHandlesSplitFeedsStrayBytesAndAbortedSysex() {
        // Byte-by-byte feeding yields the same complete messages.
        val p = MidiStreamParser()
        val got = ArrayList<MidiMessage>()
        for (b in bytes(0xF0, 0x7D, 0x53, 0x52, 0x02, 0xF7, 0x90, 0x3C, 0x64)) got += p.feed(byteArrayOf(b))
        assertEquals(listOf("sysex:240,125,83,82,2,247", "ch:144,60,100"), summarize(got))

        // Real-time inside SysEx does not break the frame.
        val p2 = MidiStreamParser()
        assertEquals(
            listOf("rt:248", "sysex:240,125,76,67,247"),
            summarize(p2.feed(bytes(0xF0, 0x7D, 0xF8, 0x4C, 0x43, 0xF7))),
        )

        // Another status byte aborts an incomplete SysEx and starts its own message.
        val p3 = MidiStreamParser()
        assertEquals(listOf("ch:144,60,100"), summarize(p3.feed(bytes(0xF0, 0x7D, 0x90, 0x3C, 0x64))))

        // Stray data bytes and stray EOX are ignored; a repeated status keeps only the latest message.
        val p4 = MidiStreamParser()
        assertEquals(
            listOf("ch:144,60,100"),
            summarize(p4.feed(bytes(0x3C, 0x64, 0xF7, 0x90, 0x11, 0x90, 0x3C, 0x64))),
        )

        // A channel message completed on the next feed call.
        val p5 = MidiStreamParser()
        assertTrue(p5.feed(bytes(0x90, 0x3C)).isEmpty())
        assertEquals(listOf("ch:144,60,100"), summarize(p5.feed(bytes(0x64))))
    }

    @Test fun buildersAndDescriptorsMatchTheWireFormat() {
        assertEquals(listOf(0x9D, 60, 100), hex(MidiRaw.noteOn(13, 60, 100)))
        assertEquals(listOf(0x8D, 60, 0), hex(MidiRaw.noteOff(13, 60)))
        assertEquals(listOf(0xBD, 74, 64), hex(MidiRaw.cc(13, 74, 64)))
        // Channel 0 / T1 and the selected-track channel 13.
        assertEquals(listOf(0x90, 36, 1), hex(MidiRaw.noteOn(0, 36, 1)))
        val chord = MidiRaw.chord(listOf(MidiNoteSpec(60, 100), MidiNoteSpec(64, 90)), 13, on = true)
        assertEquals(listOf(0x9D, 60, 100, 0x9D, 64, 90), hex(chord))
        val offs = MidiRaw.chord(listOf(MidiNoteSpec(60, 100), MidiNoteSpec(64, 90)), 13, on = false)
        assertEquals(listOf(0x8D, 60, 0, 0x8D, 64, 0), hex(offs))

        val on = MidiRaw.describe(MidiRaw.noteOn(13, 60, 100))
        assertNotNull(on)
        assertEquals(MidiRaw.KIND_NOTE_ON, on.kind)
        assertEquals(13, on.channel); assertEquals(60, on.data1); assertEquals(100, on.data2)
        // velocity 0 note-on is a note-off
        assertEquals(MidiRaw.KIND_NOTE_OFF, MidiRaw.describe(byteArrayOf(0x9D.toByte(), 60, 0))!!.kind)
        val cc = MidiRaw.describe(MidiRaw.cc(13, 74, 64))!!
        assertEquals(MidiRaw.KIND_CC, cc.kind); assertEquals(74, cc.data1); assertEquals(64, cc.data2)
        assertEquals(MidiRaw.KIND_PITCH_BEND, MidiRaw.describe(bytes(0xE0, 0, 64))!!.kind)
        assertEquals(MidiRaw.KIND_PROGRAM, MidiRaw.describe(bytes(0xC0, 5))!!.kind)
        assertEquals(MidiRaw.KIND_CLOCK, MidiRaw.describe(bytes(0xF8))!!.kind)
        assertEquals(MidiRaw.KIND_START, MidiRaw.describe(bytes(0xFA))!!.kind)
        assertEquals(MidiRaw.KIND_STOP, MidiRaw.describe(bytes(0xFC))!!.kind)
        assertNull(MidiRaw.describe(ByteArray(0)))
    }
}