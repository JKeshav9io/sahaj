import asyncio
import hashlib
import json
import time
from contextlib import asynccontextmanager
from functools import partial
from threading import Event

import jwt
import pytest
from starlette.testclient import TestClient, WebSocketDenialResponse
from websockets.asyncio.client import connect
from websockets.asyncio.server import serve

from app import saaras_probe
from app.hosted import create_app
from app.hosted_sessions import AUDIENCE, DemoSessions
from app.orchestration.guidance_session import run_guidance
from app.providers.sarvam.bulbul import BulbulConfig
from app.saaras_probe import receive_turn_begin, run_turn
from app.schemas.settings_guidance import FONT_SIZE_INSTRUCTION
from app.session_protocol import AUDIO_HEADER

INVITE = "test-only-demo-invite"
SIGNING_KEY = "synthetic-test-signing-key-not-for-deployment"
PTT = "/ptt?language=auto"


def auth(token):
    return {"Authorization": f"Bearer {token}"}


def demo_client(guidance, saaras):
    sessions = DemoSessions(hashlib.sha256(INVITE.encode()).hexdigest(), SIGNING_KEY)
    return TestClient(create_app(sessions, guidance, saaras))


def issue(client):
    response = client.post("/v1/auth/demo", headers=auth(INVITE))
    assert response.status_code == 200
    assert response.headers["cache-control"] == "no-store"
    return response.json()["token"]


def denied(client, path, headers=None, status=401):
    with (
        pytest.raises(WebSocketDenialResponse) as rejected,
        client.websocket_connect(path, headers=headers or {}),
    ):
        pytest.fail("Unauthorized socket was accepted")
    assert rejected.value.status_code == status


@pytest.mark.parametrize("version", [1, 2])
def test_hosted_admission_and_disconnect_clean_up_both_routes(version):
    calls = []
    guidance_started, guidance_cancelled = Event(), Event()
    press_started, press_cancelled = Event(), Event()

    async def guidance(client, admit, v2=False):
        assert v2 == (version == 2)
        first = await client.recv()
        assert admit()
        if first == "fresh":
            await client.close()
            return
        calls.append("guidance")
        guidance_started.set()
        try:
            await asyncio.Future()
        finally:
            guidance_cancelled.set()

    async def saaras(client, language):
        assert language == "auto"
        calls.append("saaras")
        press_started.set()
        try:
            await asyncio.Future()
        finally:
            press_cancelled.set()

    with demo_client(guidance, saaras) as client:
        assert client.get("/ready").json() == {"status": "ok"}
        assert client.post("/v1/auth/demo", headers=auth("wrong")).status_code == 401
        owner, other = issue(client), issue(client)
        claims = jwt.decode(owner, SIGNING_KEY, algorithms=["HS256"], audience=AUDIENCE)
        expired = jwt.encode(
            {**claims, "exp": int(time.time()) - 1}, SIGNING_KEY, algorithm="HS256"
        )
        for route in ("/guidance", PTT):
            for headers in (None, auth("invalid"), auth(expired)):
                denied(client, route, headers)
        denied(client, PTT, auth(owner))
        assert calls == []

        active_route = "/guidance/v2" if version == 2 else "/guidance"
        with client.websocket_connect(active_route, headers=auth(owner)) as guide:
            denied(client, PTT, auth(other))
            other_route = "/guidance" if version == 2 else "/guidance/v2"
            denied(client, other_route, auth(other), status=409)
            assert calls == []
            guide.send_text("begin")
            assert guidance_started.wait(2)
            with client.websocket_connect(PTT, headers=auth(owner)) as press:
                assert press_started.wait(2)
                guide.close()
                assert guidance_cancelled.wait(2)
                assert press_cancelled.wait(2)
                assert press.receive()["type"] == "websocket.close"

        for route in ("/guidance", PTT):
            denied(client, route, auth(owner))
        fresh = issue(client)
        with client.websocket_connect(active_route, headers=auth(fresh)) as guide:
            guide.send_text("fresh")
            assert guide.receive()["type"] == "websocket.close"
        assert calls == ["guidance", "saaras"]


@pytest.mark.parametrize(
    ("first", "close_reason"),
    [
        (None, "first_frame_timeout"),
        ("not json", "invalid_turn"),
        (b"audio before begin", "invalid_turn"),
        (
            json.dumps({"v": 1, "type": "turn.begin", "epoch": 2, "turn_id": 1, "stream_id": 1}),
            "invalid_turn",
        ),
        (json.dumps({"v": 1, "type": "session.stop", "epoch": 0}), "invalid_turn"),
    ],
)
def test_hosted_first_frame_failure_never_opens_saaras(monkeypatch, first, close_reason):
    calls = []

    def provider(*args, **kwargs):
        calls.append("saaras")
        pytest.fail("Provider opened without a valid first frame")

    async def guidance(client, admit):
        await client.wait_closed()

    monkeypatch.setattr(saaras_probe, "connect", provider)
    monkeypatch.setattr(saaras_probe, "FIRST_FRAME_SECONDS", 0.25)
    relay = partial(saaras_probe.relay_saaras, key="synthetic-key")
    with demo_client(guidance, relay) as client:
        headers = auth(issue(client))
        with client.websocket_connect("/guidance", headers=headers):
            with client.websocket_connect(PTT, headers=headers) as press:
                if isinstance(first, bytes):
                    press.send_bytes(first)
                elif first is not None:
                    press.send_text(first)
                assert press.receive() == {
                    "type": "websocket.close",
                    "code": 1008,
                    "reason": close_reason,
                }
        assert calls == []


def test_stopping_guidance_before_first_frame_never_opens_saaras(monkeypatch):
    calls = []

    def provider(*args, **kwargs):
        calls.append("saaras")
        pytest.fail("Cancelled press opened a provider")

    async def guidance(client, admit):
        await client.wait_closed()

    monkeypatch.setattr(saaras_probe, "connect", provider)
    relay = partial(saaras_probe.relay_saaras, key="synthetic-key")
    with demo_client(guidance, relay) as client:
        headers = auth(issue(client))
        with client.websocket_connect("/guidance", headers=headers) as guide:
            with client.websocket_connect(PTT, headers=headers) as press:
                guide.close()
                assert press.receive()["type"] == "websocket.close"
        denied(client, PTT, headers)
    assert calls == []


class FakeSaaras:
    def __init__(self):
        self.events = asyncio.Queue()
        self.events.put_nowait(json.dumps({"event": "session.begin"}))
        self.audio = []

    async def recv(self):
        return await self.events.get()

    def __aiter__(self):
        return self

    async def __anext__(self):
        return await self.recv()

    async def send(self, data):
        if isinstance(data, bytes):
            self.audio.append(data)
        elif json.loads(data)["event"] == "speech_end":
            self.events.put_nowait(
                json.dumps({"event": "transcript.final", "text": "Increase font size"})
            )


async def fake_guidance(client, admit=lambda: True):
    async def complete(kind, schema, messages):
        assert admit()
        if kind == "settings_intent":
            return '{"decision":"INCREASE_FONT_SIZE"}'
        return json.dumps(
            {
                "decision": "INCREASE_ONE_STEP",
                "target_id": "font_size",
                "expected_outcome": "FONT_SCALE_INCREASE",
            }
        )

    async def synthesize(text):
        assert admit()
        assert text == FONT_SIZE_INSTRUCTION
        yield bytes(640)

    await run_guidance(client, complete, lambda _: None, synthesize=synthesize)


def test_usb_gateway_preserves_loopback_routes_with_fake_providers(monkeypatch):
    async def exercise():
        ready = asyncio.Future()
        fake = FakeSaaras()

        @asynccontextmanager
        async def loopback(handler, host, port, **options):
            assert (host, port) == ("127.0.0.1", 8765)
            async with serve(handler, host, 0, **options) as server:
                ready.set_result(server.sockets[0].getsockname()[1])
                yield server

        @asynccontextmanager
        async def provider(url, **options):
            assert url.startswith("wss://api.sarvam.ai/")
            yield fake

        async def guidance(client, key, model, bulbul):
            await fake_guidance(client)

        monkeypatch.setattr(saaras_probe, "serve", loopback)
        monkeypatch.setattr(saaras_probe, "connect", provider)
        monkeypatch.setattr(saaras_probe, "relay_guidance", guidance)
        token = "syntheticusbtoken12345678"
        server = asyncio.create_task(
            saaras_probe.serve_probe(
                "fake-key",
                token,
                "sarvam-105b-conversations",
                BulbulConfig("bulbul:v4-flash", "simran_en_customer", "en-IN"),
            )
        )
        try:
            async with asyncio.timeout(5):
                origin = f"ws://127.0.0.1:{await ready}"
                headers = auth(token)
                async with connect(origin + "/guidance", additional_headers=headers) as guide:
                    async with connect(origin + PTT, additional_headers=headers) as press:
                        turn = {"v": 1, "epoch": 1, "turn_id": 1, "stream_id": 1}
                        await press.send(json.dumps({**turn, "type": "turn.begin"}))
                        assert json.loads(await press.recv())["type"] == "turn.ready"
                        await press.send(AUDIO_HEADER.pack(1, 1, 1, 1, 0) + bytes(640))
                        await press.send(json.dumps({**turn, "type": "turn.end"}))
                        transcript = json.loads(await press.recv())["text"]
                    await guide.send(
                        json.dumps(
                            {
                                "v": 1,
                                "type": "intent.request",
                                "session_id": "1",
                                "epoch": 1,
                                "turn_id": 1,
                                "goal_revision": 1,
                                "screen_revision": 0,
                                "generation": 1,
                                "text": transcript,
                            }
                        )
                    )
                    assert json.loads(await guide.recv())["decision"] == "INCREASE_FONT_SIZE"
                    binding = {
                        "v": 1,
                        "session_id": "1",
                        "epoch": 1,
                        "turn_id": 1,
                        "goal_revision": 1,
                        "screen_revision": 1,
                        "generation": 2,
                    }
                    await guide.send(
                        json.dumps(
                            {
                                **binding,
                                "type": "guidance.request",
                                "target_id": "font_size",
                                "font_scale": 1.0,
                                "baseline_font_scale": 1.0,
                            }
                        )
                    )
                    assert json.loads(await guide.recv())["instruction"] == FONT_SIZE_INSTRUCTION
                    await guide.send(json.dumps({**binding, "type": "guidance.accepted"}))
                    assert json.loads(await guide.recv())["type"] == "audio.output.start"
                    assert len(await guide.recv()) == 650
                    assert json.loads(await guide.recv())["type"] == "audio.output.end"
            assert fake.audio == [bytes(640)]
        finally:
            server.cancel()
            await asyncio.gather(server, return_exceptions=True)

    asyncio.run(exercise())


def test_hosted_settings_wire_flow_with_fake_providers():
    async def saaras(client, language):
        fake = FakeSaaras()
        await run_turn(client, fake, await receive_turn_begin(client))
        assert fake.audio == [bytes(640)]

    with demo_client(fake_guidance, saaras) as client:
        headers = auth(issue(client))
        with client.websocket_connect("/guidance", headers=headers) as guide:
            with client.websocket_connect(PTT, headers=headers) as press:
                turn = {"v": 1, "epoch": 1, "turn_id": 1, "stream_id": 1}
                press.send_json({**turn, "type": "turn.begin"})
                assert press.receive_json()["type"] == "turn.ready"
                press.send_bytes(AUDIO_HEADER.pack(1, 1, 1, 1, 0) + bytes(640))
                press.send_json({**turn, "type": "turn.end"})
                transcript = press.receive_json()["text"]
            binding = {
                "v": 1,
                "session_id": "1",
                "epoch": 1,
                "turn_id": 1,
                "goal_revision": 1,
                "screen_revision": 0,
                "generation": 1,
            }
            guide.send_json({**binding, "type": "intent.request", "text": transcript})
            assert guide.receive_json()["decision"] == "INCREASE_FONT_SIZE"
            binding.update(screen_revision=1, generation=2)
            guide.send_json(
                {
                    **binding,
                    "type": "guidance.request",
                    "target_id": "font_size",
                    "font_scale": 1.0,
                    "baseline_font_scale": 1.0,
                }
            )
            assert guide.receive_json()["instruction"] == FONT_SIZE_INSTRUCTION
            guide.send_json({**binding, "type": "guidance.accepted"})
            assert guide.receive_json()["type"] == "audio.output.start"
            assert len(guide.receive_bytes()) == 650
            assert guide.receive_json()["type"] == "audio.output.end"
