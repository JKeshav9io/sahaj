from __future__ import annotations

import asyncio
from collections.abc import Callable
from contextlib import aclosing
from dataclasses import dataclass, field
from time import monotonic

from websockets.exceptions import ConnectionClosed

from app.orchestration.assistance_session import PHRASES, AssistanceSession
from app.providers.sarvam.bulbul import STALL_SECONDS, START_SECONDS, TOTAL_SECONDS, SpeechStream
from app.providers.sarvam.chat import DEADLINE_SECONDS, ProviderError
from app.reasoning.settings_guidance import Complete, classify_intent, propose_guidance
from app.schemas.assistance import Proposal, parse
from app.schemas.settings_guidance import (
    FONT_SIZE_INSTRUCTION,
    OUTPUT_CHUNK_BYTES,
    OUTPUT_HEADER,
    OUTPUT_MAX_BYTES,
    OUTPUT_WINDOW,
    Binding,
    Guidance,
    Intent,
    Request,
)
from app.session_protocol import ProtocolError


@dataclass
class Output:
    binding: Binding
    stream_id: int
    sent: int = 0
    acknowledged: int = 0
    capacity: asyncio.Event = field(default_factory=asyncio.Event)


async def run_guidance(
    client,
    complete: Complete,
    log: Callable[[str], None] = print,
    *,
    synthesize: SpeechStream | None = None,
    assistance: AssistanceSession | None = None,
    speak_assistance=None,
) -> None:
    """One authenticated socket, one active request, no retained transcript."""
    job: asyncio.Task | None = None
    current: Binding | None = None
    supported_goal: tuple[int, int, int] | None = None
    proposal: tuple[Binding, str | Proposal] | None = None
    output: Output | None = None
    stream_id = 0
    writer = asyncio.Lock()

    async def send(binding: Binding, message: str | bytes) -> None:
        async with writer:
            if current == binding:
                await client.send(message)

    async def cancel_work() -> None:
        nonlocal job
        if job is not None:
            if not job.done():
                if job.get_name() == "105B inference":
                    log("105B inference cancelled")
                job.cancel()
            await asyncio.gather(job, return_exceptions=True)
            job = None

    async def infer(request: Request) -> None:
        nonlocal supported_goal, proposal
        binding = request.binding
        log(f"105B inference started type={request.kind}")
        try:
            async with asyncio.timeout(DEADLINE_SECONDS):
                if request.kind == "intent.request":
                    decision = await classify_intent(complete, request.evidence.pop("text"))
                    if current != binding:
                        return
                    supported_goal = binding.goal if decision == Intent.INCREASE_FONT_SIZE else None
                    await send(binding, binding.reply("intent.result", decision=decision))
                else:
                    result = await propose_guidance(complete, request.evidence)
                    if current != binding:
                        return
                    if result["decision"] == Guidance.INCREASE_ONE_STEP:
                        proposal = binding, FONT_SIZE_INSTRUCTION
                        result = {**result, "instruction": proposal[1]}
                    await send(binding, binding.reply("guidance.result", **result))
        except (TimeoutError, ProtocolError, ProviderError):
            log("105B inference unavailable")
            if current == binding:
                await send(binding, binding.reply("guidance.error"))
        except ConnectionClosed:
            return

    async def play(stream: Output, text: str, language: str | None = None) -> None:
        nonlocal output
        assert synthesize is not None or (language and speak_assistance is not None)
        binding, identifier = stream.binding, stream.stream_id
        started = monotonic()
        announced = False
        total = 0
        short = False
        log("Bulbul stream started")
        try:
            if language and speak_assistance is not None:
                audio = speak_assistance(text, language)
            else:
                assert synthesize is not None
                audio = synthesize(text)
            async with asyncio.timeout(TOTAL_SECONDS), aclosing(audio) as pcm:
                chunk = await asyncio.wait_for(anext(pcm, b""), START_SECONDS)
                if not chunk:
                    raise ProviderError("empty_pcm")
                while chunk and output is stream and current == binding:
                    if short or len(chunk) % 2 or len(chunk) > OUTPUT_CHUNK_BYTES:
                        raise ProviderError("invalid_pcm")
                    short = len(chunk) < OUTPUT_CHUNK_BYTES
                    total += len(chunk)
                    if total > OUTPUT_MAX_BYTES:
                        raise ProviderError("audio_limit")
                    if not announced:
                        log(f"Bulbul first PCM ms={round((monotonic() - started) * 1000)}")
                        await send(
                            binding,
                            binding.reply(
                                "audio.output.start",
                                stream_id=identifier,
                                encoding="pcm_s16le",
                                sample_rate=16000,
                                channels=1,
                                chunk_bytes=OUTPUT_CHUNK_BYTES,
                            ),
                        )
                        announced = True
                    sequence = stream.sent
                    stream.sent += 1
                    await send(binding, OUTPUT_HEADER.pack(1, 2, identifier, sequence) + chunk)
                    if stream.sent - stream.acknowledged >= OUTPUT_WINDOW:
                        stream.capacity.clear()
                        await asyncio.wait_for(stream.capacity.wait(), STALL_SECONDS)
                    chunk = await asyncio.wait_for(anext(pcm, b""), STALL_SECONDS)
                if output is stream:
                    await send(
                        binding,
                        binding.reply(
                            "audio.output.end",
                            stream_id=identifier,
                            chunks=stream.sent,
                            pcm_bytes=total,
                        ),
                    )
        except (TimeoutError, ProviderError) as error:
            if output is stream and current == binding:
                category = "timeout" if isinstance(error, TimeoutError) else "provider"
                log(f"Bulbul output error category={category}")
                await send(
                    binding,
                    binding.reply(
                        "audio.output.error",
                        stream_id=identifier if announced else None,
                        category=category,
                    ),
                )
        except ConnectionClosed:
            pass
        finally:
            if output is stream:
                output = None
            log("Bulbul stream closed")

    try:
        async for raw in client:
            request = parse(raw) if assistance is not None else Request.parse(raw)
            binding = request.binding
            if current is not None and binding.session_id != current.session_id:
                raise ProtocolError("wrong_guidance_session")
            if request.kind in ("audio.output.ack", "audio.output.cancel"):
                stream = output
                if (
                    stream is None
                    or binding != stream.binding
                    or request.evidence["stream_id"] != stream.stream_id
                ):
                    continue
                if request.kind == "audio.output.cancel":
                    output = None
                    await cancel_work()
                else:
                    acknowledged = request.evidence["sequence"] + 1
                    if stream.acknowledged < acknowledged <= stream.sent:
                        stream.acknowledged = acknowledged
                        stream.capacity.set()
                continue
            if request.kind in ("guidance.accepted", "guidance.rejected"):
                if proposal is not None and binding == proposal[0] == current:
                    _, text = proposal
                    proposal = None
                    log(f"105B {request.kind}")
                    speak = request.kind == "guidance.accepted"
                    language = None
                    if speak and isinstance(text, Proposal):
                        assert assistance is not None
                        assistance.commit(text)
                        speak = request.evidence["speak"] and text.template != "wait"
                        language = text.language
                        text = PHRASES[text.template][language]
                    if speak and (synthesize is not None or speak_assistance is not None):
                        assert isinstance(text, str)
                        stream_id += 1
                        output = Output(binding, stream_id)
                        job = asyncio.create_task(play(output, text, language))
                continue
            if current is not None and (
                binding.generation <= current.generation
                or binding.screen_revision < current.screen_revision
                or any(new < old for new, old in zip(binding.goal, current.goal, strict=True))
            ):
                continue
            if assistance is not None and not assistance.admits(request):
                continue
            current = binding  # Retire results before attempting cancellation.
            proposal = None
            output = None
            if supported_goal != binding.goal or request.kind == "intent.request":
                supported_goal = None
            await cancel_work()
            if assistance is not None:
                if request.kind == "session.stop":
                    await client.close(1000, "stopped")
                    break
                decision = assistance.propose(request)
                if decision is not None:
                    proposal = binding, decision
                    await send(binding, binding.reply("guidance.proposed", **vars(decision)))
                continue
            if request.kind == "guidance.cancel":
                continue
            if request.kind == "guidance.request" and supported_goal != binding.goal:
                await send(binding, binding.reply("guidance.error"))
                continue
            job = asyncio.create_task(infer(request), name="105B inference")
    except ProtocolError:
        await client.close(1008, "invalid_guidance_message")
    except ConnectionClosed:
        pass
    finally:
        current = None
        output = None
        await cancel_work()
        log("105B guidance connection closed")
