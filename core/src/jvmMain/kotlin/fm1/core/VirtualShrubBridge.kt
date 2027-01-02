package fm1.core

/**
 * Стэйтфул «виртуальный SHRUB»: эмулятор FM-1 с прошивкой SHRUB по тому же интерфейсу
 * [AssistantDevice], что и реальный инструмент. Он ведёт себя как SHRUB по документированным
 * MIDI-входам (Appendix C): CC-карта, NRPN (411), Program Change 1..128, DRUM/BASS/IN канальные
 * раскладки, REC/PLAY, clock/transport и GM-карта DRUM CH.
 *
 * Для чего: unit-тесты SHRUB-инструментов, e2e-прогон ассистента и локальный «стенд» без железа.
 * Он НЕ форкает SHRUB и не пользуется SysEx: любой присланный SysEx считается ошибкой и
 * складывается в [sysexLog] (проверка «нет пользовательского SysEx» в тестах).
 */
class VirtualShrubBridge(
    private val portName: String = "SHRUB USB MIDI",
    initialChannels: ShrubChannels = ShrubChannels(),
    override val kind: TransportKind = TransportKind.USB_MIDI,
    /** Куда «записывает» SHRUB, когда REC включён и REC NOTES = ON. */
    var recTrack: Int = 1,
) : AssistantDevice {

    var channels: ShrubChannels = initialChannels
        private set
    var connected: Boolean = false
        private set

    // --- состояние устройства (то, что реально видно на SHRUB) ---
    var preset: Int = 1
    var seq: Int = 0
    var drumPattern: Int = 0
    var playing: Boolean = false
    var recording: Boolean = false
    /** «REC NOTES = ON» на SHRUB: при записи ноты попадают в выбранную дорожку. */
    var recNotes: Boolean = true
    /** Средний темп по входящему clock, если SHRUB ведёт (clock-follow). */
    var tempo: Double? = null
    var macro: IntArray = intArrayOf(64, 64, 64, 64)
    var ccValues: MutableMap<Int, Int> = mutableMapOf()
    var nrpnValues: MutableMap<Int, Int> = mutableMapOf()
    var nrpnDecodedOk: Int = 0

    // --- MIDI OUT: PROGRAM / CC ---
    var midiOutProgram: Boolean = false
    var midiOutCc: Boolean = false

    /** Полный журнал отправленных приложением байт (кадры как есть). */
    val rawLog: MutableList<IntArray> = mutableListOf()
    /** Семантический журнал: что именно приложение попросило у SHRUB. */
    val log: MutableList<ShrubEvent> = mutableListOf()
    /** SysEx, присланные приложением: SHRUB их не использует, тест проверяет, что он пуст. */
    val sysexLog: MutableList<IntArray> = mutableListOf()
    /** Включённые ноты по каналам (канал → набор нот). */
    val held: MutableMap<Int, MutableSet<Int>> = mutableMapOf()
    /** Записанные через REC ноты (канал, нота, velocity, дорожка). */
    val recorded: MutableList<RecordedNote> = mutableListOf()
    val clockStarts: Int get() = _clockStarts
    val clockStops: Int get() = _clockStops
    val clockTicks: Int get() = _clockTicks
    private var _clockStarts = 0
    private var _clockStops = 0
    private var _clockTicks = 0

    private val midiIn: ArrayDeque<MidiInMessage> = ArrayDeque()
    private var nrpnParam: Int = -1
    private var nrpnMsb: Int = 0
    private var nrpnPendingLsb: Boolean = false

    data class ShrubEvent(val type: String, val channel: Int? = null, val a: Int = 0, val b: Int = 0)

    data class RecordedNote(val channel: Int, val note: Int, val velocity: Int, val track: Int)

    override suspend fun connect(): DeviceSnapshot {
        connected = true
        return snapshot()
    }

    override suspend fun disconnect() {
        releaseAllInternal()
        connected = false
    }

    override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(
        connected = connected,
        name = portName,
        firmware = Fm1Firmware.SHRUB.id,
        version = "2.94",
        source = if (connected) "usb-name" else "none",
        transport = if (connected) kind.id else "",
        playing = playing,
        tempo = tempo?.toInt(),
        lcp = false,
        lcpReason = if (connected) "not_loom8" else null,
    )

    override suspend fun drainEvents(): List<AssistantEvent> = emptyList()

    override suspend fun press(id: Int, down: Boolean): Boolean = false

    override suspend fun turn(encoder: Int, clicks: Int): Boolean = false

    override suspend fun master(value: Int): Boolean = false

    override suspend fun releaseAll() = releaseAllInternal()

    override suspend fun play(): Boolean {
        playing = true
        _clockStarts++
        log += ShrubEvent("start")
        pushIn(MidiInMessage(kind = "start", bytes = listOf(0xFA)))
        return true
    }

    override suspend fun stop(): Boolean {
        playing = false
        _clockStops++
        log += ShrubEvent("stop")
        pushIn(MidiInMessage(kind = "stop", bytes = listOf(0xFC)))
        return true
    }

    override suspend fun setFirmware(fw: Fm1Firmware) {
        // Виртуальный SHRUB всегда SHRUB: смена профиля не меняет, что эмулирует мост.
    }

    override suspend fun midiRaw(bytes: ByteArray): DeviceResult {
        if (!connected) return DeviceResult(ok = false, error = "not connected")
        rawLog += bytes.map { it.toInt() and 0xFF }.toIntArray()
        var i = 0
        while (i < bytes.size) {
            val status = bytes[i].toInt() and 0xFF
            when {
                status == 0xF0 -> {
                    // SysEx: только фиксируем (SHRUB не принимает пользовательский SysEx).
                    val frame = ArrayList<Int>()
                    frame += status
                    i++
                    while (i < bytes.size) {
                        val b = bytes[i].toInt() and 0xFF
                        frame += b
                        i++
                        if (b == 0xF7) break
                    }
                    sysexLog += frame.toIntArray()
                    log += ShrubEvent("sysex", a = frame.size)
                }
                status >= 0xF8 -> {
                    handleRealtime(status)
                    i++
                }
                status and 0xF0 in 0x80..0xE0 -> {
                    val type = status and 0xF0
                    val ch = status and 0x0F
                    val need = if (type == 0xC0 || type == 0xD0) 1 else 2
                    if (i + need >= bytes.size) {
                        // неполное сообщение — игнорируем хвост
                        i++
                        continue
                    }
                    val d1 = bytes[i + 1].toInt() and 0x7F
                    val d2 = if (need == 2) bytes[i + 2].toInt() and 0x7F else 0
                    when (type) {
                        0x80 -> noteOff(ch, d1)
                        0x90 -> if (d2 == 0) noteOff(ch, d1) else noteOn(ch, d1, d2)
                        0xB0 -> controlChange(ch, d1, d2)
                        0xC0 -> programChange(d1)
                        0xD0 -> log += ShrubEvent("pressure", ch, d1)
                        0xE0 -> log += ShrubEvent("pitch_bend", ch, d1, d2)
                    }
                    i += 1 + need
                }
                else -> i++
            }
        }
        return DeviceResult(ok = true)
    }

    override suspend fun midiNote(notes: List<MidiNoteSpec>, channel: Int, on: Boolean): DeviceResult {
        if (!connected) return DeviceResult(ok = false, error = "not connected")
        val out = ArrayList<Byte>()
        for (n in notes) {
            out += if (on) (0x90 or (channel and 0x0F)).toByte() else (0x80 or (channel and 0x0F)).toByte()
            out += n.note.coerceIn(0, 127).toByte()
            out += (if (on) n.velocity.coerceIn(1, 127) else 0).toByte()
        }
        return midiRaw(out.toByteArray())
    }

    override suspend fun midiCc(channel: Int, cc: Int, value: Int): DeviceResult {
        if (!connected) return DeviceResult(ok = false, error = "not connected")
        return midiRaw(byteArrayOf((0xB0 or (channel and 0x0F)).toByte(), cc.coerceIn(0, 127).toByte(), value.coerceIn(0, 127).toByte()))
    }

    override suspend fun drainMidiIn(): List<MidiInMessage> {
        val out = midiIn.toList()
        midiIn.clear()
        return out
    }

    // ---- SHRUB логика входящих сообщений (Appendix C) ----

    private fun handleRealtime(status: Int) {
        when (status) {
            0xF8 -> {
                _clockTicks++
                pushIn(MidiInMessage(kind = "clock", bytes = listOf(0xF8)))
            }
            0xFA -> {
                playing = true
                _clockStarts++
                log += ShrubEvent("start")
                pushIn(MidiInMessage(kind = "start", bytes = listOf(0xFA)))
            }
            0xFC -> {
                playing = false
                _clockStops++
                log += ShrubEvent("stop")
                pushIn(MidiInMessage(kind = "stop", bytes = listOf(0xFC)))
            }
            0xFB -> pushIn(MidiInMessage(kind = "continue", bytes = listOf(0xFB)))
            0xFE -> pushIn(MidiInMessage(kind = "active_sense", bytes = listOf(0xFE)))
            0xFF -> pushIn(MidiInMessage(kind = "reset", bytes = listOf(0xFF)))
        }
    }

    private fun noteOn(ch: Int, note: Int, vel: Int) {
        held.getOrPut(ch) { mutableSetOf() } += note
        log += ShrubEvent("note_on", ch, note, vel)
        if (recording && recNotes) recorded += RecordedNote(ch, note, vel, recTrack)
    }

    private fun noteOff(ch: Int, note: Int) {
        held[ch]?.remove(note)
        log += ShrubEvent("note_off", ch, note)
    }

    private fun programChange(preset: Int) {
        this.preset = preset + 1
        log += ShrubEvent("program", a = preset, b = this.preset)
        if (midiOutProgram) pushIn(MidiInMessage(kind = "program", bytes = listOf(0xC0, preset), channel = 0, data1 = preset))
    }

    private fun controlChange(ch: Int, cc: Int, value: Int) {
        // NRPN: 99/98 — номер параметра (MSB/LSB), 6/38 — данные (MSB/LSB).
        when (cc) {
            99 -> {
                nrpnParam = (value shl 7) or (nrpnParam and 0x7F)
                nrpnPendingLsb = true
                return
            }
            98 -> {
                nrpnParam = (nrpnParam and 0x3F80) or value
                nrpnPendingLsb = false
                return
            }
            6 -> {
                nrpnMsb = value
                return
            }
            38 -> {
                val param = nrpnParam
                if (param >= 0) {
                    nrpnValues[param] = (nrpnMsb shl 7) or value
                    nrpnDecodedOk++
                    log += ShrubEvent("nrpn", ch, param, nrpnValues.getValue(param))
                    if (midiOutCc) pushIn(MidiInMessage(kind = "cc", channel = ch, data1 = 38, data2 = value, bytes = listOf(0xB0 or ch, 38, value)))
                }
                return
            }
        }
        ccValues[cc] = value
        log += ShrubEvent("cc", ch, cc, value)
        when (cc) {
            8 -> if (value >= 64) {
                playing = !playing
                log += ShrubEvent(if (playing) "play_pressed" else "stop_pressed")
            }
            9 -> if (value >= 64) recording = !recording
            14 -> ShrubProfile.seqOfValue(value)?.let { seq = it }
            15 -> ShrubProfile.drumOfValue(value)?.let { drumPattern = it }
            in 16..19 -> macro[cc - 16] = value
            120, 123 -> releaseAllInternal()
            121 -> {
                macro = intArrayOf(64, 64, 64, 64)
                ccValues.clear()
            }
            else -> {}
        }
        if (midiOutCc) pushIn(MidiInMessage(kind = "cc", channel = ch, data1 = cc, data2 = value, bytes = listOf(0xB0 or ch, cc, value)))
    }

    private fun releaseAllInternal() {
        held.values.forEach { it.clear() }
    }

    private fun pushIn(msg: MidiInMessage) {
        midiIn.addLast(msg)
    }

    // ---- Стенд: что SHRUB сам шлёт в MIDI OUT ----

    /** SHRUB (clock-follow): эмитит [ticks] сообщений clock с интервалом для [bpm] (24 ppqn). */
    suspend fun emitClock(ticks: Int, bpm: Double) {
        val intervalMs = 60_000.0 / (bpm * 24.0)
        tempo = bpm
        for (i in 0 until ticks) {
            pushIn(MidiInMessage(kind = "clock", bytes = listOf(0xF8)))
            if (i < ticks - 1) kotlinx.coroutines.delay(intervalMs.toLong().coerceAtLeast(1))
        }
    }

    /** SHRUB (clock-leader) стартует: Start + [ticks] клоков. */
    suspend fun emitStartAndClock(ticks: Int, bpm: Double) {
        pushIn(MidiInMessage(kind = "start", bytes = listOf(0xFA)))
        emitClock(ticks, bpm)
    }

    /** SHRUB сообщает о смене пресета (MIDI OUT: PROGRAM ON). */
    fun emitProgram(preset: Int) {
        this.preset = preset
        pushIn(MidiInMessage(kind = "program", bytes = listOf(0xC0, (preset - 1) and 0x7F), channel = 0, data1 = (preset - 1) and 0x7F))
    }

    /** SHRUB сообщает текущее значение CC (MIDI OUT: CC ON). */
    fun emitCc(cc: Int, value: Int) {
        ccValues[cc] = value
        pushIn(MidiInMessage(kind = "cc", channel = 0, data1 = cc, data2 = value, bytes = listOf(0xB0, cc, value)))
    }

    /** Сбрасывает журналы, оставляя состояние (для повторных прогонов). */
    fun clearLog() {
        rawLog.clear()
        log.clear()
        sysexLog.clear()
        recorded.clear()
    }
}
