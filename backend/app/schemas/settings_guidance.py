from __future__ import annotations

import json
import struct
from dataclasses import dataclass
from enum import StrEnum

from app.session_protocol import ProtocolError, _unique_object, validate_screen


class Intent(StrEnum):
    INCREASE_FONT_SIZE = "INCREASE_FONT_SIZE"
    ASK_CLARIFICATION = "ASK_CLARIFICATION"
    OUT_OF_SCOPE = "OUT_OF_SCOPE"


class Guidance(StrEnum):
    INCREASE_ONE_STEP = "INCREASE_ONE_STEP"
    WAIT = "WAIT"


FONT_SIZE = "font_size"
FONT_SCALE_INCREASE = "FONT_SCALE_INCREASE"
FONT_SIZE_INSTRUCTION = "Increase Font size one step."
OUTPUT_HEADER = struct.Struct(">BBII")
OUTPUT_CHUNK_BYTES = 640
OUTPUT_WINDOW = 12
OUTPUT_MAX_BYTES = 256_000
MAX_MESSAGE_BYTES = 8192
IDENTIFIERS = ("epoch", "turn_id", "goal_revision", "screen_revision", "generation")
OUTPUT_CONTROLS = {
    "audio.output.ack": {"stream_id", "sequence"},
    "audio.output.cancel": {"stream_id"},
}


def json_object(raw: str) -> dict:
    try:
        message = json.loads(raw, object_pairs_hook=_unique_object)
    except (ValueError, RecursionError):
        raise ProtocolError("invalid_guidance_json") from None
    if not isinstance(message, dict):
        raise ProtocolError("invalid_guidance_json")
    return message


@dataclass(frozen=True)
class Binding:
    session_id: str
    epoch: int
    turn_id: int
    goal_revision: int
    screen_revision: int
    generation: int
    v: int = 1

    @property
    def goal(self) -> tuple[int, int, int]:
        return self.epoch, self.turn_id, self.goal_revision

    @classmethod
    def from_message(cls, message: dict) -> Binding:
        session = message["session_id"]
        if (
            not isinstance(session, str)
            or not (1 <= len(session) <= 20)
            or not (session.isascii() and session.isdecimal())
        ):
            raise ProtocolError("invalid_guidance_session")
        values = [message[key] for key in IDENTIFIERS]
        if any(type(value) is not int or not 0 <= value < 2**63 for value in values):
            raise ProtocolError("invalid_guidance_binding")
        positive = (0, 1, 2, 4) if message["v"] == 1 else (0, 4)
        if not all(values[index] for index in positive):
            raise ProtocolError("invalid_guidance_binding")
        return cls(session, *values, v=message["v"])

    def reply(self, kind: str, **fields) -> str:
        return json.dumps({"type": kind, **vars(self), **fields})


@dataclass(frozen=True)
class Request:
    kind: str
    binding: Binding
    evidence: dict

    @classmethod
    def envelope(cls, raw: str | bytes, version: int, fields: dict[str, set[str]]) -> Request:
        if not isinstance(raw, str) or len(raw.encode("utf-8", "replace")) > MAX_MESSAGE_BYTES:
            raise ProtocolError("invalid_guidance_size")
        message = json_object(raw)
        kind = message.get("type")
        if not isinstance(kind, str):
            raise ProtocolError("invalid_guidance_message")
        extra = fields.get(kind, OUTPUT_CONTROLS.get(kind))
        if (
            extra is None
            or message.keys() != {"v", "type", "session_id", *IDENTIFIERS} | extra
            or type(message["v"]) is not int
            or message["v"] != version
        ):
            raise ProtocolError("invalid_guidance_message")
        binding = Binding.from_message(message)
        evidence = {name: message[name] for name in extra}
        if kind in OUTPUT_CONTROLS:
            stream = evidence["stream_id"]
            sequence = evidence.get("sequence", 0)
            if (
                type(stream) is not int
                or not 1 <= stream < 2**32
                or type(sequence) is not int
                or not 0 <= sequence < OUTPUT_MAX_BYTES // OUTPUT_CHUNK_BYTES
            ):
                raise ProtocolError("invalid_output_control")
        return cls(kind, binding, evidence)

    @classmethod
    def parse(cls, raw: str | bytes) -> Request:
        request = cls.envelope(
            raw,
            1,
            {
                "intent.request": {"text"},
                "guidance.request": {"target_id", "baseline_font_scale", "font_scale"},
                "guidance.cancel": set(),
                "guidance.accepted": set(),
                "guidance.rejected": set(),
            },
        )
        kind, binding, evidence = request.kind, request.binding, request.evidence
        if kind == "intent.request":
            text = evidence["text"]
            if not isinstance(text, str) or not 0 < len(text.strip()) <= 1024:
                raise ProtocolError("invalid_intent_text")
        elif kind == "guidance.request":
            validate_screen(
                {
                    **evidence,
                    "v": 1,
                    "type": "screen.updated",
                    "eligible": True,
                    "screen_revision": binding.screen_revision,
                }
            )
            if evidence["target_id"] != FONT_SIZE:
                raise ProtocolError("invalid_guidance_target")
        return request
