#!/usr/bin/env python3
"""Virtual SHRUB on a real MIDI wire (ALSA 'Midi Through', loopback) for e2e tests.

Parses what the assistant sends (CC, NRPN, Program Change, notes, clock, start/stop),
keeps the SHRUB state and writes it as JSON to --state so a JVM test (ShrubWireE2eTest)
can assert on what actually crossed the wire. Optional MIDI OUT (--midi-out, default on)
echoes PROGRAM / CC back so `shrub_listen` sees them.

Appendix C (only the subset the tools use is named; everything else is kept in `cc`).
Never answers SysEx: any SysEx is recorded in `sysex` (the tests assert it stays empty).

Usage:
  python3 scripts/shrub_midi_bridge.py --state /tmp/shrub_wire_state.json [--port "Midi Through"]
Runs until killed (SIGTERM) or until a CC 123 + notes-off storm settles; state is rewritten on change.
"""
import argparse, json, os, sys, threading, time

import rtmidi

GLIDE, LEVEL, PLAY_STOP, REC = 5, 7, 8, 9
BASS_LVL, BASS_GLD, SEQ_SELECT, DRUM_PATTERN = 12, 13, 14, 15
MACRO = [16, 17, 18, 19]


class ShrubState:
    def __init__(self):
        self.cc = {}
        self.preset = None
        self.seq = 0
        self.drum = 0
        self.macros = [None] * 4
        self.playing = False
        self.recording = False
        self.nrpn = {}
        self.nrpn_msb = 0
        self.nrpn_lsb = 0
        self.data_msb = 0
        self.clock = 0
        self.clock_starts = 0
        self.clock_stops = 0
        self.clock_cont = 0
        self.notes = []          # [ch, note, velocity]
        self.rec_notes = []      # notes captured while REC is on
        self.held = {}           # (ch, note) -> velocity
        self.sysex = []
        self.programs = []
        self.cc_log = []         # [ch, cc, value]
        self.log = []            # chronological summary
        self.errs = []


def parse_args():
    ap = argparse.ArgumentParser()
    ap.add_argument("--state", required=True)
    ap.add_argument("--port", default="Midi Through")
    ap.add_argument("--midi-out", dest="midi_out", action="store_true", default=True)
    ap.add_argument("--no-midi-out", dest="midi_out", action="store_false")
    ap.add_argument("--log", default="")
    ap.add_argument("--tcp-port", dest="tcp_port", type=int, default=0,
                    help="also expose the wire as a hex-line TCP socket (for JVM e2e without ALSA MIDI in the JDK)")
    return ap.parse_args()


def serve_tcp(port, on_message, on_connect):
    import socket
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", port))
    srv.listen(4)
    print("wire TCP on 127.0.0.1:%d" % port, flush=True)
    while True:
        conn, _addr = srv.accept()
        on_connect(conn)
        threading.Thread(target=tcp_read_loop, args=(conn, on_message), daemon=True).start()


def tcp_read_loop(conn, on_message):
    buf = b""
    try:
        while True:
            data = conn.recv(4096)
            if not data:
                return
            buf += data
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                line = line.strip()
                if not line:
                    continue
                try:
                    msg = [int(x, 16) for x in line.decode().split()]
                except ValueError:
                    continue
                if msg:
                    on_message(msg)
    except OSError:
        return


def main():
    args = parse_args()
    st = ShrubState()
    lock = threading.Lock()
    wire_conn = [None]
    mi = rtmidi.MidiIn()
    mo = rtmidi.MidiOut()
    ins = [n for i, n in enumerate(mi.get_ports()) if args.port in n]
    outs = [n for i, n in enumerate(mo.get_ports()) if args.port in n]
    if not ins or not outs:
        print("no MIDI port named %r: in=%r out=%r" % (args.port, mi.get_ports(), mo.get_ports()), file=sys.stderr)
        sys.exit(2)
    mi.open_port([i for i, n in enumerate(mi.get_ports()) if args.port in n][0])
    mo.open_port([i for i, n in enumerate(mo.get_ports()) if args.port in n][0])
    mi.ignore_types(sysex=False, timing=False, active_sense=False)

    def send(data):
        if not args.midi_out:
            return
        try:
            mo.send_message(data)
        except Exception as e:  # pragma: no cover
            with lock:
                st.errs.append("send %r: %s" % (data, e))
        conn = wire_conn[0]
        if conn is not None:
            try:
                conn.sendall((" ".join("%02X" % b for b in data) + "\n").encode())
            except OSError:
                pass

    def apply_cc(ch, cc, v):
        st.cc[cc] = v
        st.cc_log.append([ch, cc, v])
        if cc == PLAY_STOP:
            st.playing = not st.playing
            st.log.append("PLAY" if st.playing else "STOP")
        elif cc == REC:
            st.recording = not st.recording
            st.log.append("REC ON" if st.recording else "REC OFF")
        elif cc == SEQ_SELECT:
            st.seq = 0 if v == 0 else max(1, min(19, round(v / 5)))
            st.log.append("SEQ %s" % st.seq)
        elif cc == DRUM_PATTERN:
            st.drum = 0 if v == 0 else max(1, min(8, round(v / 10)))
            st.log.append("DRUM %s" % st.drum)
        elif cc in MACRO:
            st.macros[MACRO.index(cc)] = v
        elif cc == 99:
            st.nrpn_msb = v
        elif cc == 98:
            st.nrpn_lsb = v
        elif cc == 6:
            st.data_msb = v
        elif cc == 38:
            param = (st.nrpn_msb << 7) | st.nrpn_lsb
            st.nrpn[param] = (st.data_msb << 7) | v
            st.log.append("NRPN %d=%d" % (param, st.nrpn[param]))
        elif cc == 120:
            st.held.clear()
            st.log.append("ALL NOTES OFF")
        elif cc == 123:
            st.held.clear()
            st.log.append("ALL SOUND OFF")

    def handle_event(event, _data=None):
        msg, _dt = event
        if not msg:
            return
        with lock:
            status = msg[0]
            kind = status & 0xF0
            ch = status & 0x0F
            if status == 0xF0:
                st.sysex.append(list(msg))
                st.errs.append("SysEx received: %s" % list(msg))
            elif status == 0xFA:
                st.playing = True
                st.clock_starts += 1
                st.log.append("START")
            elif status == 0xFB:
                st.playing = True
                st.clock_cont += 1
                st.log.append("CONTINUE")
            elif status == 0xFC:
                st.playing = False
                st.clock_stops += 1
                st.log.append("STOP")
            elif status == 0xF8:
                st.clock += 1
            elif kind in (0x90, 0x80) and len(msg) >= 3:
                note, vel = msg[1], msg[2] & 0x7F
                if kind == 0x90 and vel > 0:
                    st.notes.append([ch, note, vel])
                    st.held[(ch, note)] = vel
                    if st.recording:
                        st.rec_notes.append([ch, note, vel])
                else:
                    st.held.pop((ch, note), None)
            elif kind == 0xB0 and len(msg) >= 3:
                apply_cc(ch, msg[1], msg[2] & 0x7F)
            elif kind == 0xC0 and len(msg) >= 2:
                st.preset = msg[1] + 1
                st.programs.append(msg[1])
                st.log.append("PC %d" % st.preset)
                threading.Timer(0.02, lambda val=msg[1]: send([0xC0, val])).start()
                return
            write_state(st, args.state)

    def write_state(s, path):
        payload = {
            "preset": s.preset, "seq": s.seq, "drum": s.drum, "macros": s.macros,
            "playing": s.playing, "recording": s.recording, "nrpn": {str(k): v for k, v in s.nrpn.items()},
            "clock": s.clock, "clock_starts": s.clock_starts, "clock_stops": s.clock_stops,
            "clock_cont": s.clock_cont,
            "notes": s.notes, "rec_notes": s.rec_notes, "held": len(s.held),
            "sysex": s.sysex, "programs": s.programs, "cc_log": s.cc_log, "log": s.log, "cc": {str(k): v for k, v in s.cc.items()},
            "errs": s.errs, "updated": time.time(),
        }
        tmp = path + ".tmp"
        with open(tmp, "w") as f:
            json.dump(payload, f)
        os.replace(tmp, path)

    mi.set_callback(handle_event)
    with lock:
        write_state(st, args.state)
    print("virtual SHRUB bridge on %r (state %s)" % (args.port, args.state), flush=True)
    if args.tcp_port:
        def on_conn(c):
            wire_conn[0] = c
        threading.Thread(
            target=serve_tcp,
            args=(args.tcp_port, lambda msg: handle_event((msg, 0)), on_conn),
            daemon=True,
        ).start()
    while True:
        time.sleep(0.1)
        with lock:
            write_state(st, args.state)
            if args.log:
                with open(args.log, "w") as f:
                    f.write("\n".join(st.log))


if __name__ == "__main__":
    main()
