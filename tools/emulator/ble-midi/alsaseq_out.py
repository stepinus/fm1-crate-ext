"""Minimal ALSA sequencer output via ctypes (works for SysEx, unlike python-rtmidi's MidiOutAlsa).

Uses the ALSA seq API directly: snd_seq_open(OUTPUT), a WRITE/SUBS_WRITE port, connect to the
destination port, then snd_seq_event_output() with SND_SEQ_EVENT_SYSEX (variable-length event)
for SysEx and SND_SEQ_EVENT_* events encoded through snd_midi_event_encode for short messages.
"""

import ctypes
import struct

lib = ctypes.CDLL("libasound.so.2")

SND_SEQ_OPEN_OUTPUT = 1
SND_SEQ_PORT_CAP_WRITE = 1 << 1
SND_SEQ_PORT_CAP_SUBS_WRITE = 1 << 6
SND_SEQ_PORT_TYPE_MIDI_GENERIC = 1 << 1
SND_SEQ_PORT_TYPE_APPLICATION = 1 << 20
SND_SEQ_EVENT_SYSEX = 130
SND_SEQ_QUEUE_DIRECT = 253
SND_SEQ_EVENT_LENGTH_VARIABLE = 1 << 2

lib.snd_seq_open.argtypes = [ctypes.POINTER(ctypes.c_void_p), ctypes.c_char_p, ctypes.c_int, ctypes.c_int]
lib.snd_seq_set_client_name.argtypes = [ctypes.c_void_p, ctypes.c_char_p]
lib.snd_seq_create_simple_port.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_uint, ctypes.c_uint]
lib.snd_seq_create_simple_port.restype = ctypes.c_int
lib.snd_seq_connect_to.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_int, ctypes.c_int]
lib.snd_seq_client_id.argtypes = [ctypes.c_void_p]
lib.snd_seq_client_id.restype = ctypes.c_int
lib.snd_seq_event_output.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
lib.snd_seq_drain_output.argtypes = [ctypes.c_void_p]
lib.snd_midi_event_new.argtypes = [ctypes.c_size_t, ctypes.POINTER(ctypes.c_void_p)]
lib.snd_midi_event_encode.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_long, ctypes.c_void_p]
lib.snd_midi_event_encode.restype = ctypes.c_int


class AlsaSeqOut:
    def __init__(self, dest_client: int, dest_port: int = 0, name: str = "fm1-ble-bridge"):
        self._dest = (dest_client, dest_port)
        self.seq = ctypes.c_void_p()
        err = lib.snd_seq_open(ctypes.byref(self.seq), b"default", SND_SEQ_OPEN_OUTPUT, 0)
        if err < 0:
            raise OSError(f"snd_seq_open failed: {err}")
        lib.snd_seq_set_client_name(self.seq, name.encode())
        self.port = lib.snd_seq_create_simple_port(
            self.seq,
            b"out",
            SND_SEQ_PORT_CAP_WRITE | SND_SEQ_PORT_CAP_SUBS_WRITE | (1 << 0) | (1 << 7),
            SND_SEQ_PORT_TYPE_MIDI_GENERIC | SND_SEQ_PORT_TYPE_APPLICATION,
        )
        if self.port < 0:
            raise OSError(f"snd_seq_create_simple_port failed: {self.port}")
        err = lib.snd_seq_connect_to(self.seq, self.port, dest_client, dest_port)
        if err < 0:
            raise OSError(f"snd_seq_connect_to {dest_client}:{dest_port} failed: {err}")
        self.client = lib.snd_seq_client_id(self.seq)
        self.coder = ctypes.c_void_p()
        lib.snd_midi_event_new(512, ctypes.byref(self.coder))

    def _emit(self, ev: bytearray) -> None:
        payload = ctypes.create_string_buffer(bytes(ev), 28)
        err = lib.snd_seq_event_output(self.seq, payload)
        if err < 0:
            raise OSError(f"snd_seq_event_output failed: {err}")
        lib.snd_seq_drain_output(self.seq)

    def _base_event(self, ev: bytearray) -> None:
        ev[0:4] = b"\x00\x00\x00" + bytes([SND_SEQ_QUEUE_DIRECT])
        struct.pack_into("<HH", ev, 12, self.client, self.port)  # source
        struct.pack_into("<HH", ev, 14, self._dest[0], self._dest[1])  # dest

    def send(self, message: bytes) -> None:
        message = bytes(message)
        if not message:
            return
        if message[0] == 0xF0:
            ev = bytearray(28)
            ev[0] = SND_SEQ_EVENT_SYSEX
            ev[1] = SND_SEQ_EVENT_LENGTH_VARIABLE
            ev[3] = SND_SEQ_QUEUE_DIRECT
            struct.pack_into("<HH", ev, 12, self.client, self.port)
            struct.pack_into("<HH", ev, 14, self._dest[0], self._dest[1])
            payload = ctypes.create_string_buffer(message, len(message))
            struct.pack_into("<I", ev, 16, len(message))
            struct.pack_into("<Q", ev, 20, ctypes.addressof(payload))
            self._emit(ev)
            # keep payload alive until after output+drain (already done in _emit)
            return
        evbuf = (ctypes.c_uint8 * 28)()  # mutable buffer: snd_midi_event_encode writes the struct here
        buf = ctypes.create_string_buffer(message, len(message))
        n = lib.snd_midi_event_encode(self.coder, buf, len(message), evbuf)
        if n <= 0:
            raise ValueError(f"cannot encode MIDI message {message.hex()}")
        ev = bytearray(bytes(evbuf))
        ev[3] = SND_SEQ_QUEUE_DIRECT
        struct.pack_into("<HH", ev, 12, self.client, self.port)
        struct.pack_into("<HH", ev, 14, self._dest[0], self._dest[1])
        self._emit(ev)

    def set_dest(self, client: int, port: int = 0) -> None:
        self._dest = (client, port)

def _bind():
    lib.snd_seq_client_info_malloc.argtypes = [ctypes.POINTER(ctypes.c_void_p)]
    lib.snd_seq_client_info_free.argtypes = [ctypes.c_void_p]
    lib.snd_seq_port_info_malloc.argtypes = [ctypes.POINTER(ctypes.c_void_p)]
    lib.snd_seq_port_info_free.argtypes = [ctypes.c_void_p]
    lib.snd_seq_query_next_client.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
    lib.snd_seq_query_next_port.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
    lib.snd_seq_client_info_set_client.argtypes = [ctypes.c_void_p, ctypes.c_int]
    lib.snd_seq_port_info_set_client.argtypes = [ctypes.c_void_p, ctypes.c_int]
    lib.snd_seq_port_info_set_port.argtypes = [ctypes.c_void_p, ctypes.c_int]
    lib.snd_seq_client_info_get_client.argtypes = [ctypes.c_void_p]
    lib.snd_seq_client_info_get_name.argtypes = [ctypes.c_void_p]
    lib.snd_seq_client_info_get_name.restype = ctypes.c_char_p
    lib.snd_seq_port_info_get_client.argtypes = [ctypes.c_void_p]
    lib.snd_seq_port_info_get_port.argtypes = [ctypes.c_void_p]
    lib.snd_seq_port_info_get_name.argtypes = [ctypes.c_void_p]
    lib.snd_seq_port_info_get_name.restype = ctypes.c_char_p
    lib.snd_seq_port_info_get_capability.argtypes = [ctypes.c_void_p]
    lib.snd_seq_port_info_get_capability.restype = ctypes.c_uint


_bind()
SND_SEQ_ADDRESS_SUBSCRIBERS = 254
_SND_SEQ_PORT_CAP_WRITE = 1 << 1


def find_port(client_name_substr: str, port_name_substr: str, writable: bool = True):
    """(client, port) of an ALSA sequencer port by client/port name substring."""
    seq = ctypes.c_void_p()
    if lib.snd_seq_open(ctypes.byref(seq), b"default", 1, 0) < 0:
        return None
    ci = ctypes.c_void_p()
    pinfo = ctypes.c_void_p()
    lib.snd_seq_client_info_malloc(ctypes.byref(ci))
    lib.snd_seq_port_info_malloc(ctypes.byref(pinfo))
    lib.snd_seq_client_info_set_client(ci, -1)
    found = None
    while lib.snd_seq_query_next_client(seq, ci) >= 0:
        name = lib.snd_seq_client_info_get_name(ci) or b""
        cid = lib.snd_seq_client_info_get_client(ci)
        if client_name_substr.encode() in name:
            lib.snd_seq_port_info_set_client(pinfo, cid)
            lib.snd_seq_port_info_set_port(pinfo, -1)
            while lib.snd_seq_query_next_port(seq, pinfo) >= 0:
                pname = lib.snd_seq_port_info_get_name(pinfo) or b""
                caps = lib.snd_seq_port_info_get_capability(pinfo)
                if port_name_substr.encode() in pname and (not writable or caps & SND_SEQ_PORT_CAP_WRITE):
                    found = (cid, lib.snd_seq_port_info_get_port(pinfo))
                    break
        if found:
            break
    lib.snd_seq_port_info_free(pinfo)
    lib.snd_seq_client_info_free(ci)
    # no snd_seq_close binding needed for a short-lived query handle
    return found
