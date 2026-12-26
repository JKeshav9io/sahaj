import asyncio
import json
from pathlib import Path
from types import SimpleNamespace

import httpx
import pytest

from app.orchestration import guidance_session
from app.orchestration.guidance_session import run_guidance
from app.providers.sarvam.bulbul import BulbulConfig, SarvamBulbul
from app.providers.sarvam.chat import ProviderError, SarvamChat
from app.reasoning.settings_guidance import classify_intent, propose_guidance
from app.schemas.settings_guidance import IDENTIFIERS, OUTPUT_CHUNK_BYTES, OUTPUT_WINDOW, Request
from app.session_protocol import ProtocolError
from scripts import benchmark_105b

FIXTURE = dict(
    row.split("=", 1)
    for row in (Path(__file__).resolve().parents[2] / "contracts/settings-guidance-v1.properties")
    .read_text(encoding="utf-8")
    .splitlines()
)
BINDING = {
    "v": 1,
    "session_id": FIXTURE["session_id"],
    **{key: int(FIXTURE[key]) for key in IDENTIFIERS},
}
EVIDENCE = {
    "target_id": FIXTURE["target_id"],
    **{key: float(FIXTURE[key]) for key in ("baseline_font_scale", "font_scale")},
}
PROPOSAL = {
    "decision": FIXTURE["guidance"],
    "target_id": FIXTURE["target_id"],
    "expected_outcome": FIXTURE["expected_outcome"],
}


def wire(kind, **fields):
    return json.dumps({**BINDING, "type": kind, **fields})


def fake(response):
    async def complete(name, schema, messages):
        assert name in {"settings_intent", "settings_guidance"}
        assert schema["additionalProperties"] is False
        assert len(messages) == 2
        return json.dumps(response)

    return complete


@pytest.mark.parametrize("intent", [FIXTURE["intent"], "ASK_CLARIFICATION", "OUT_OF_SCOPE"])
def test_intent_decisions(intent):
    assert asyncio.run(classify_intent(fake({"decision": intent}), "Synthetic input")) == intent


@pytest.mark.parametrize("text", ["Size बड़ा कर दो", "Make it bigger", "  MAKE IT BIGGER!  "])
def test_ambiguous_size_prompts_clarification_without_asking_model(text):
    async def unexpected_call(*args):
        pytest.fail("Unqualified size request must not open a model turn")

    assert asyncio.run(classify_intent(unexpected_call, text)) == "ASK_CLARIFICATION"


@pytest.mark.parametrize(
    "text", ["Increase Display size", "Make the display bigger, keep the font unchanged"]
)
def test_explicit_display_request_cannot_open_settings(text):
    async def unexpected_call(*args):
        pytest.fail("Explicit Display size request must remain out of scope")

    assert asyncio.run(classify_intent(unexpected_call, text)) == "OUT_OF_SCOPE"


def test_explicit_font_size_request_reaches_model():
    async def model(name, schema, messages):
        assert name == "settings_intent"
        assert messages[-1] == {"role": "user", "content": "Font size badha do"}
        return '{"decision":"INCREASE_FONT_SIZE"}'

    assert asyncio.run(classify_intent(model, "Font size badha do")) == "INCREASE_FONT_SIZE"


def test_benchmark_reports_expected_and_actual_raw_model_decisions(monkeypatch, capsys):
    monkeypatch.setattr(benchmark_105b, "INTENTS", (("Make it bigger", "ASK_CLARIFICATION"),))
    monkeypatch.setattr(benchmark_105b, "SCREENS", ())
    chat = SimpleNamespace(
        model="fake-model", reasoning_tokens=None, complete=fake({"decision": "INCREASE_FONT_SIZE"})
    )
    asyncio.run(benchmark_105b.evaluate(chat))
    assert "expected=ASK_CLARIFICATION actual=INCREASE_FONT_SIZE" in capsys.readouterr().out


def test_guidance_and_wait():
    wait = {"decision": "WAIT", "target_id": None, "expected_outcome": None}
    assert asyncio.run(propose_guidance(fake(PROPOSAL), EVIDENCE)) == PROPOSAL
    assert asyncio.run(propose_guidance(fake(wait), {**EVIDENCE, "font_scale": 1.15})) == wait


@pytest.mark.parametrize(
    "response", [{**PROPOSAL, "target_id": "display_size"}, {**PROPOSAL, "caption": "Tap here"}, {}]
)
def test_reject_untrusted_guidance(response):
    with pytest.raises(ProtocolError, match="invalid_guidance_result"):
        asyncio.run(propose_guidance(fake(response), EVIDENCE))


def test_reject_increase_after_goal_already_complete():
    with pytest.raises(ProtocolError):
        asyncio.run(propose_guidance(fake(PROPOSAL), {**EVIDENCE, "font_scale": 1.15}))


def test_shared_binding_and_message_limits():
    request = Request.parse(wire("guidance.request", **EVIDENCE))
    assert request.binding.screen_revision == int(FIXTURE["screen_revision"])
    assert request.evidence == EVIDENCE
    with pytest.raises(ProtocolError):
        Request.parse(wire("guidance.request", **EVIDENCE, screen_revision=0))
    with pytest.raises(ProtocolError):
        Request.parse(wire("intent.request", text="a" * 1025))


class GuidanceSocket:
    def __init__(self):
        self.incoming = asyncio.Queue()
        self.sent = asyncio.Queue()

    async def __aiter__(self):
        while (item := await self.incoming.get()) is not None:
            yield item

    async def send(self, data):
        await self.sent.put(json.loads(data) if isinstance(data, str) else data)


async def request_playable(client, generation=2):
    await client.incoming.put(
        wire("intent.request", generation=1, screen_revision=0, text="Larger text")
    )
    assert (await client.sent.get())["type"] == "intent.result"
    await client.incoming.put(wire("guidance.request", generation=generation, **EVIDENCE))
    reply = await client.sent.get()
    assert reply["instruction"] == FIXTURE["instruction"]


async def complete_font_size(name, _schema, _messages):
    return json.dumps({"decision": FIXTURE["intent"]} if name == "settings_intent" else PROPOSAL)


def test_only_current_acceptance_speaks_once_then_ends():
    async def scenario():
        client = GuidanceSocket()
        calls = []

        async def synthesize(text):
            calls.append(text)
            yield bytes.fromhex("3412cced")

        running = asyncio.create_task(
            run_guidance(client, complete_font_size, synthesize=synthesize)
        )
        await request_playable(client)
        await client.incoming.put(wire("guidance.accepted", generation=1))
        await asyncio.sleep(0)
        assert calls == []
        await client.incoming.put(wire("guidance.accepted", generation=2))
        await client.incoming.put(wire("guidance.accepted", generation=2))
        start = await client.sent.get()
        assert start["type"] == "audio.output.start"
        assert start["generation"] == 2
        assert (await client.sent.get()).hex() == FIXTURE["output_chunk_hex"]
        end = await client.sent.get()
        assert end["type"] == "audio.output.end"
        assert (end["chunks"], end["pcm_bytes"]) == (1, 4)
        await client.incoming.put(None)
        await running
        assert calls == [FIXTURE["instruction"]]
        assert client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 2))


@pytest.mark.parametrize("retire", ["guidance.cancel", "disconnect"])
def test_output_window_and_retirement(retire):
    async def scenario():
        client = GuidanceSocket()
        closed = asyncio.Event()
        reads = 0

        async def synthesize(_text):
            nonlocal reads
            try:
                while True:
                    reads += 1
                    yield bytes(OUTPUT_CHUNK_BYTES)
            finally:
                closed.set()

        running = asyncio.create_task(
            run_guidance(client, complete_font_size, synthesize=synthesize)
        )
        await request_playable(client)
        await client.incoming.put(wire("guidance.accepted", generation=2))
        assert (await client.sent.get())["type"] == "audio.output.start"
        for _ in range(OUTPUT_WINDOW):
            assert isinstance(await client.sent.get(), bytes)
        assert reads == OUTPUT_WINDOW
        await client.incoming.put(wire("audio.output.ack", generation=2, stream_id=1, sequence=0))
        assert isinstance(await client.sent.get(), bytes)
        assert reads == OUTPUT_WINDOW + 1
        if retire == "guidance.cancel":
            await client.incoming.put(wire(retire, generation=3))
            await closed.wait()
        await client.incoming.put(None)
        await running
        assert closed.is_set() and client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 2))


def test_startup_budget_is_separate_from_stall(monkeypatch):
    monkeypatch.setattr(guidance_session, "START_SECONDS", 0.8)
    monkeypatch.setattr(guidance_session, "STALL_SECONDS", 0.03)

    async def scenario():
        client = GuidanceSocket()

        async def synthesize(_text):
            await asyncio.sleep(0.06)
            yield bytes(OUTPUT_CHUNK_BYTES)
            await asyncio.Event().wait()

        running = asyncio.create_task(
            run_guidance(client, complete_font_size, synthesize=synthesize)
        )
        await request_playable(client)
        await client.incoming.put(wire("guidance.accepted", generation=2))
        assert (await client.sent.get())["type"] == "audio.output.start"
        assert isinstance(await client.sent.get(), bytes)
        error = await client.sent.get()
        assert (error["type"], error["stream_id"], error["category"]) == (
            "audio.output.error",
            1,
            "timeout",
        )
        await client.incoming.put(None)
        await running

    asyncio.run(asyncio.wait_for(scenario(), 2))


@pytest.mark.parametrize("started", [False, True])
def test_synthesis_failure_keeps_guidance_socket_available(started):
    async def scenario():
        client = GuidanceSocket()

        async def synthesize(_text):
            if started:
                yield bytes(OUTPUT_CHUNK_BYTES)
            raise ProviderError("provider_http_400")

        running = asyncio.create_task(
            run_guidance(client, complete_font_size, synthesize=synthesize)
        )
        await request_playable(client)
        await client.incoming.put(wire("guidance.accepted", generation=2))
        if started:
            assert (await client.sent.get())["type"] == "audio.output.start"
            assert isinstance(await client.sent.get(), bytes)
        error = await client.sent.get()
        assert error["type"] == "audio.output.error"
        assert error["generation"] == 2
        assert error["stream_id"] == (1 if started else None)
        assert error["category"] == "provider"
        await client.incoming.put(wire("guidance.request", generation=3, **EVIDENCE))
        assert (await client.sent.get())["instruction"] == FIXTURE["instruction"]
        await client.incoming.put(wire("guidance.rejected", generation=3))
        await client.incoming.put(wire("guidance.accepted", generation=3))
        await client.incoming.put(None)
        await running
        assert client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), 2))


def test_bulbul_adapter_aligns_split_pcm_and_closes_http_stream():
    class SplitBody(httpx.AsyncByteStream):
        closed = False

        async def __aiter__(self):
            yield b"\x01"
            yield bytes(638)
            yield b"\x02\x03\x04"

        async def aclose(self):
            self.closed = True

    async def scenario():
        body = SplitBody()

        def handle(request):
            assert request.url.path == "/text-to-speech/stream"
            assert json.loads(request.content) == {
                "text": FIXTURE["instruction"],
                "model": "bulbul:v4-flash",
                "speaker": "simran_en_customer",
                "language_code": "en-IN",
                "speech_sample_rate": 16000,
                "output_audio_codec": "linear16",
            }
            return httpx.Response(200, headers={"Content-Type": "audio/pcm"}, stream=body)

        async with httpx.AsyncClient(
            transport=httpx.MockTransport(handle), base_url="https://example.invalid"
        ) as http:
            provider = SarvamBulbul(
                http, BulbulConfig("bulbul:v4-flash", "simran_en_customer", "en-IN")
            )
            chunks = [chunk async for chunk in provider.pcm(FIXTURE["instruction"])]
            assert chunks == [b"\x01" + bytes(638) + b"\x02", b"\x03\x04"]
            assert body.closed

    asyncio.run(scenario())


def test_fake_provider_session_rebinds_same_screen_and_cancels_on_disconnect():
    async def scenario():
        client = GuidanceSocket()
        calls = asyncio.Queue()
        cancellations = asyncio.Queue()

        async def complete(name, schema, messages):
            result = asyncio.get_running_loop().create_future()
            await calls.put((name, result))
            try:
                return await result
            except asyncio.CancelledError:
                cancellations.put_nowait(name)
                # Simulate a provider that returns a result despite cancellation.
                return json.dumps(PROPOSAL)

        task = asyncio.create_task(run_guidance(client, complete, lambda _: None))
        await client.incoming.put(
            wire("intent.request", generation=1, screen_revision=0, text="Larger text")
        )
        name, result = await calls.get()
        assert name == "settings_intent"
        result.set_result(json.dumps({"decision": "INCREASE_FONT_SIZE"}))
        assert (await client.sent.get())["type"] == "intent.result"
        await client.incoming.put(wire("guidance.request", **EVIDENCE, generation=2))
        name, _ = await calls.get()
        assert name == "settings_guidance"
        await client.incoming.put(wire("guidance.cancel", screen_revision=6, generation=3))
        assert await cancellations.get() == "settings_guidance"
        await client.incoming.put(
            wire("guidance.request", **EVIDENCE, screen_revision=7, generation=4)
        )
        _, result = await calls.get()
        result.set_result(json.dumps(PROPOSAL))
        reply = await client.sent.get()
        assert reply["type"] == "guidance.result"
        assert reply["screen_revision"] == 7
        assert reply["decision"] == "INCREASE_ONE_STEP"
        await client.incoming.put(wire("guidance.accepted", screen_revision=7, generation=4))
        await client.incoming.put(
            wire("guidance.request", **EVIDENCE, screen_revision=8, generation=5)
        )
        await calls.get()
        # Both Android Stop actions close the guidance socket immediately.
        await client.incoming.put(None)
        await task
        assert await cancellations.get() == "settings_guidance"
        assert client.sent.empty()

    asyncio.run(asyncio.wait_for(scenario(), timeout=2))


def test_v2_payload_and_truncated_response():
    async def scenario():
        calls = []

        def respond(request):
            payload = json.loads(request.content)
            calls.append(payload)
            assert request.url.path == "/v2/chat/completions"
            result = {"content": '{"decision":"INCREASE_FONT_SIZE"}'}
            finish = "stop" if len(calls) < 3 else "length"
            return httpx.Response(
                200, json={"choices": [{"message": result, "finish_reason": finish}]}
            )

        async with httpx.AsyncClient(
            base_url="https://example.invalid", transport=httpx.MockTransport(respond)
        ) as client:
            for model in ("sarvam-105b", "sarvam-105b-conversations"):
                chat = SarvamChat(client, model)
                assert await classify_intent(chat.complete, "Larger text") == "INCREASE_FONT_SIZE"
            assert calls[0]["reasoning_effort"] is None
            assert "reasoning_effort" not in calls[1]
            assert calls[0]["response_format"]["json_schema"]["strict"] is True
            with pytest.raises(ProviderError, match="unusable_completion"):
                await classify_intent(chat.complete, "Larger text")

    asyncio.run(scenario())
