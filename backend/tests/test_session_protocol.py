import json
from pathlib import Path

import pytest

from app.session_protocol import (
    AUDIO_HEADER,
    PCM_BYTES,
    ClientFrames,
    ProtocolError,
    guidance_rejection,
    validate_screen,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
FIXTURE = json.loads((CONTRACTS / "voice-v1-fixture.json").read_text(encoding="utf-8"))
SHARED = dict(
    line.split("=", 1)
    for line in (CONTRACTS / "voice-v1-shared.properties").read_text(encoding="utf-8").splitlines()
)


def test_shared_audio_header_and_press_binding():
    frames = ClientFrames()
    begin, cancel, next_begin, end, stop = FIXTURE["controls"]
    assert frames.control(json.dumps(begin)) == "turn.begin"
    header = AUDIO_HEADER.pack(
        1, *(int(SHARED[field]) for field in ("epoch", "turn_id", "stream_id", "sequence"))
    )
    assert header.hex() == SHARED["header_hex"] == FIXTURE["first_audio"]["header_hex"]
    payload = bytes(PCM_BYTES)
    assert len(payload) == int(SHARED["payload_bytes"])
    assert frames.audio(header + payload) == payload
    with pytest.raises(ProtocolError, match="invalid_audio_order"):
        frames.audio(header + payload)
    frames.control(json.dumps(cancel))
    with pytest.raises(ProtocolError, match="stale_binding"):
        frames.control(json.dumps({**next_begin, "stream_id": begin["stream_id"]}))
    frames.control(json.dumps(next_begin))
    with pytest.raises(ProtocolError, match="stale_binding"):
        frames.control(json.dumps({**end, "turn_id": begin["turn_id"]}))
    wrong_stream = AUDIO_HEADER.pack(1, next_begin["epoch"], next_begin["turn_id"], 9, 0)
    with pytest.raises(ProtocolError, match="stale_binding"):
        frames.audio(wrong_stream + payload)
    frames.control(json.dumps(end))
    frames.control(json.dumps(stop))
    with pytest.raises(ProtocolError, match="session_closed"):
        frames.audio(header + payload)


def test_shared_guidance_reasons_and_scale():
    screen = {
        **FIXTURE["screen"],
        "baseline_font_scale": float(SHARED["baseline_font_scale"]),
        "font_scale": float(SHARED["font_scale"]),
    }
    validate_screen(screen)
    epoch = int(SHARED["epoch"])
    revision = int(SHARED["screen_revision"])
    target = SHARED["target_id"]
    assert guidance_rejection(epoch, revision, target, epoch, screen) is None
    assert guidance_rejection(epoch, revision, target, epoch + 1, screen) == SHARED["stale_epoch"]
    assert guidance_rejection(epoch, revision - 1, target, epoch, screen) == SHARED["stale_screen"]
    assert (
        guidance_rejection(epoch, revision, target, epoch, {**screen, "target_id": None})
        == (SHARED["missing_target"])
    )
    assert (
        guidance_rejection(epoch, revision, target, epoch, {**screen, "eligible": False})
        == (SHARED["unsafe_screen"])
    )


@pytest.mark.parametrize("invalid", [None, True, 0, -1, float("nan"), float("inf")])
def test_reject_unusable_baseline(invalid):
    with pytest.raises(ProtocolError, match="invalid_screen"):
        validate_screen({**FIXTURE["screen"], "baseline_font_scale": invalid})
