"""Validate Day 2 client frames for one connection. Retains only protocol state."""

from __future__ import annotations

import json
import struct

VERSION = 1
MAX_CONTROL_BYTES = 1024
# Header: version, epoch, turn ID, stream ID, sequence. Payload: 20 ms of mono PCM16LE at 16 kHz.
AUDIO_HEADER = struct.Struct(">BIIII")
PCM_BYTES = 640
MAX_EPOCH = 2**32 - 1


class ProtocolError(ValueError):
    """Fixed error code suitable for a transport close reason."""


class ClientFrames:
    """One instance per authenticated connection, used by a single receive task."""

    def __init__(self) -> None:
        self.epoch = 0
        self.turn_id = 0
        self.stream_id = 0
        self.next_sequence = 0
        self.recording = False
        self.closed = False

    def control(self, raw: str) -> str:
        if self.closed:
            raise ProtocolError("session_closed")
        if len(raw) > MAX_CONTROL_BYTES or len(raw.encode("utf-8")) > MAX_CONTROL_BYTES:
            raise ProtocolError("control_too_large")
        try:
            frame = json.loads(raw, object_pairs_hook=_unique_object)
        except (ValueError, RecursionError):
            raise ProtocolError("invalid_control") from None

        if not isinstance(frame, dict):
            raise ProtocolError("invalid_control")
        kind = frame.get("type")
        fields = {"v", "type", "epoch"}
        if kind in ("turn.begin", "turn.end", "turn.cancel"):
            fields |= {"turn_id", "stream_id"}
        if frame.keys() != fields:
            raise ProtocolError("invalid_control")
        version, epoch = frame["v"], frame["epoch"]
        turn, stream = frame.get("turn_id", 0), frame.get("stream_id", 0)
        if kind != "session.stop" and not all(
            type(value) is int and 1 <= value <= MAX_EPOCH for value in (turn, stream)
        ):
            raise ProtocolError("invalid_control")
        if (
            type(version) is not int
            or version != VERSION
            or type(epoch) is not int
            or not 0 <= epoch <= MAX_EPOCH
        ):
            raise ProtocolError("invalid_control")

        if kind == "turn.begin":
            if self.recording or epoch != self.epoch + 1:
                raise ProtocolError("invalid_transition")
            if turn <= self.turn_id or stream <= self.stream_id:
                raise ProtocolError("stale_binding")
            self.epoch = epoch
            self.turn_id, self.stream_id = turn, stream
            self.next_sequence = 0
            self.recording = True
        elif kind in ("turn.end", "turn.cancel", "session.stop"):
            if epoch != self.epoch or (epoch == 0 and kind != "session.stop"):
                raise ProtocolError("stale_epoch")
            if kind != "session.stop" and (turn, stream) != (self.turn_id, self.stream_id):
                raise ProtocolError("stale_binding")
            if kind == "turn.end" and not self.recording:
                raise ProtocolError("invalid_transition")
            self.recording = False
            self.closed = kind == "session.stop"
        else:
            raise ProtocolError("invalid_control")
        return kind

    def audio(self, raw: bytes) -> memoryview:
        if self.closed:
            raise ProtocolError("session_closed")
        if len(raw) != AUDIO_HEADER.size + PCM_BYTES:
            raise ProtocolError("invalid_audio_size")
        version, epoch, turn, stream, sequence = AUDIO_HEADER.unpack_from(raw)
        if version != VERSION or epoch != self.epoch:
            raise ProtocolError("stale_epoch")
        if (turn, stream) != (self.turn_id, self.stream_id):
            raise ProtocolError("stale_binding")
        if not self.recording or sequence != self.next_sequence:
            raise ProtocolError("invalid_audio_order")
        self.next_sequence += 1
        return memoryview(raw)[AUDIO_HEADER.size :]


def _unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    frame: dict[str, object] = {}
    for key, value in pairs:
        if key in frame:
            raise ProtocolError("duplicate_field")
        frame[key] = value
    return frame


def guidance_rejection(
    epoch: int, revision: int, target: str, current_epoch: int, screen: dict[str, object]
) -> str | None:
    """Match the native gate against a classified, current screen snapshot."""
    if epoch != current_epoch:
        return "STALE_EPOCH"
    if screen["eligible"] is not True:
        return "UNSAFE_SCREEN"
    if revision != screen["screen_revision"]:
        return "STALE_SCREEN"
    if target != screen["target_id"]:
        return "MISSING_TARGET"
    return None


def validate_screen(frame: dict[str, object]) -> None:
    if (
        frame.keys()
        != {
            "v",
            "type",
            "screen_revision",
            "eligible",
            "target_id",
            "baseline_font_scale",
            "font_scale",
        }
        or frame["type"] != "screen.updated"
        or type(frame["v"]) is not int
        or frame["v"] != VERSION
    ):
        raise ProtocolError("invalid_screen")
    revision = frame["screen_revision"]
    if type(revision) is not int or not 1 <= revision <= MAX_EPOCH:
        raise ProtocolError("invalid_screen")
    if type(frame["eligible"]) is not bool:
        raise ProtocolError("invalid_screen")
    target = frame["target_id"]
    if target not in (None, "font_size") or (target is not None and not frame["eligible"]):
        raise ProtocolError("invalid_screen")
    values = (frame["baseline_font_scale"], frame["font_scale"])
    if target is None:
        if values != (None, None):
            raise ProtocolError("invalid_screen")
        return
    for value in values:
        if type(value) not in (int, float) or not 0 < value <= 3.4028234663852886e38:
            raise ProtocolError("invalid_screen")
